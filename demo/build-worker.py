"""Single-job offline worker. Candidate code runs under a separate uid."""
import hashlib
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import signal
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET
import zipfile

QUEUE = Path("/root/queue")
UID = 10001
MAX_SOURCE = 2_000_000
MAX_OUTPUT = 1_000_000
MAVEN = next(Path("/opt/maven-cache").rglob("bin/mvn"))
KEY = re.compile(r"[0-9a-f-]{36}-[0-9]+-[0-9]+")
PATH = "/opt/java/openjdk/bin:/usr/lib/postgresql/17/bin:/usr/bin:/bin"


def pg(*args):
    return subprocess.run(args, user="postgres", group="postgres", cwd="/tmp",
                          env={"PATH": PATH, "LC_ALL": "C"}, check=True,
                          stdout=subprocess.DEVNULL, timeout=20)


def extract(archive_path, source):
    with zipfile.ZipFile(archive_path) as archive:
        entries = archive.infolist()
        if len(entries) > 100 or sum(item.file_size for item in entries) > MAX_SOURCE:
            raise ValueError("Candidate exceeds worker limits")
        for entry in entries:
            path = PurePosixPath(entry.filename)
            if (path.is_absolute() or ".." in path.parts or "\\" in entry.filename or
                    not (entry.filename == "pom.xml" or path.parts[:1] == ("src",))):
                raise ValueError("Path outside permitted candidate tree")
            destination = source.joinpath(*path.parts)
            destination.parent.mkdir(parents=True, exist_ok=True)
            with archive.open(entry) as original, destination.open("xb") as output:
                shutil.copyfileobj(original, output)
    for path in [source, *source.rglob("*")]:
        os.chown(path, UID, UID)


def bounded_read(root, path, limit):
    if not path.resolve().is_relative_to(root) or path.is_symlink():
        raise ValueError("Worker output escaped candidate")
    with path.open("rb") as stream:
        payload = stream.read(limit + 1)
    if len(payload) > limit:
        raise ValueError("Worker output exceeded limit")
    return payload


def stop_candidate_processes():
    for task in Path("/proc").iterdir():
        if not task.name.isdecimal():
            continue
        try:
            if task.stat().st_uid == UID:
                os.kill(int(task.name), signal.SIGKILL)
        except (FileNotFoundError, ProcessLookupError):
            pass


def build(key):
    with tempfile.TemporaryDirectory(prefix="engineering-") as scratch:
        root = Path(scratch)
        root.chmod(0o711)
        source = root / "source"
        source.mkdir()
        extract(QUEUE / (key + ".zip"), source)
        repo = root / "repository"
        shutil.copytree("/opt/repository", repo)
        for path in [repo, *repo.rglob("*")]:
            os.chown(path, UID, UID)
        database = root / "db"
        database.mkdir()
        os.chown(database, shutil._get_uid("postgres"), shutil._get_gid("postgres"))
        pg("initdb", "-D", str(database), "-A", "trust", "-U", "runner")
        pg("pg_ctl", "-D", str(database), "-o", "-h 127.0.0.1 -k '' -p 55432", "-w", "start")
        try:
            pg("createdb", "-h", "127.0.0.1", "-p", "55432", "-U", "runner", "shortener_test")
            log = root / "build.log"
            with log.open("wb") as output:
                process = subprocess.Popen(
                    [str(MAVEN), "-o", "-B", "-ntp", "-Dmaven.repo.local=" + str(repo), "clean", "verify"],
                    cwd=source, env={"PATH": PATH, "JAVA_HOME": "/opt/java/openjdk", "HOME": str(source),
                        "POSTGRES_USER": "runner", "POSTGRES_PASSWORD": "disposable",
                        "SHORTENER_TEST_DB_URL": "jdbc:postgresql://127.0.0.1:55432/shortener_test"},
                    user=UID, group=UID, extra_groups=[], start_new_session=True,
                    stdout=output, stderr=subprocess.STDOUT)
                deadline = time.monotonic() + 180
                try:
                    while process.poll() is None:
                        if ((QUEUE / (key + ".cancel")).exists() or time.monotonic() >= deadline
                                or log.stat().st_size > MAX_OUTPUT):
                            raise TimeoutError("Cancelled, timed out or exceeded build output budget")
                        time.sleep(0.25)
                finally:
                    try:
                        os.killpg(process.pid, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                    process.wait()
                    stop_candidate_processes()
            logs = log.read_bytes()[:MAX_OUTPUT]
            (QUEUE / (key + ".log")).write_bytes(logs)
            if process.returncode != 0:
                return f"Exit code: {process.returncode}\n" + logs[-2500:].decode(errors="replace")
            lines = ["Exit code: 0", "Command: Maven offline clean verify on Java 21",
                     "Log: " + key + ".log"]
            for directory in ("surefire-reports", "failsafe-reports"):
                for report in sorted((source / "target" / directory).glob("TEST-*.xml"))[:30]:
                    payload = bounded_read(source, report, MAX_OUTPUT)
                    suite = ET.fromstring(payload).attrib
                    name = f"{key}-{report.name}"
                    (QUEUE / name).write_bytes(payload)
                    lines.append(name + " " + " ".join(f"{field}={suite.get(field, '?')}"
                           for field in ("tests", "errors", "failures", "skipped")))
            artifact, = (source / "target").glob("url-shortener-*.jar")
            jar = bounded_read(source, artifact, 100_000_000)
            (QUEUE / (key + ".jar")).write_bytes(jar)
            lines.append("artifact-sha256=" + hashlib.sha256(jar).hexdigest() + " file=" + key + ".jar")
            return "\n".join(lines) + "\n"
        finally:
            pg("pg_ctl", "-D", str(database), "-w", "stop", "-m", "immediate")


while True:
    for request in sorted(QUEUE.glob("*.zip")):
        key = request.stem
        if not KEY.fullmatch(key) or (QUEUE / (key + ".result")).exists():
            continue
        try:
            result = "Exit code: 125\nCancelled before start" if (QUEUE / (key + ".cancel")).exists() else build(key)
        except Exception as failure:
            result = f"Exit code: 125\nWorker error: {type(failure).__name__}: {failure}"
        temporary = QUEUE / (key + ".writing")
        temporary.write_text(result[:120_000])
        temporary.replace(QUEUE / (key + ".result"))
    time.sleep(0.4)
