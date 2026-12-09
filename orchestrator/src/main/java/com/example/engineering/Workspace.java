package com.example.engineering;

import static com.example.engineering.WorkflowGraph.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import java.util.zip.ZipEntry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class Workspace {
    private final Path root;
    private final Path fixtures;
    private final Path queue;

    Workspace(@Value("${engineering.workspace}") Path root, @Value("${engineering.fixtures}") Path fixtures,
              @Value("${engineering.build-queue}") Path queue) {
        this.root = root.toAbsolutePath().normalize();
        this.fixtures = fixtures.toAbsolutePath().normalize();
        this.queue = queue.toAbsolutePath().normalize();
    }

    String baseline(Scenario scenario) throws IOException {
        return hash(Files.readAllBytes(seed(scenario)));
    }

    String fixture(Scenario scenario) throws IOException {
        return Files.readString(fixtures.resolve(scenario.name().toLowerCase(Locale.ROOT) + ".patch"));
    }

    private Path seed(Scenario scenario) {
        return fixtures.resolve(scenario == Scenario.GREENFIELD ? "seed.zip" : "greenfield.zip");
    }

    String source(Scenario scenario, boolean includeContents) throws IOException {
        var output = new StringBuilder();
        try (var zip = new ZipInputStream(Files.newInputStream(seed(scenario)))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (!entry.isDirectory() && (name.equals("pom.xml") || name.startsWith("src/"))) {
                    output.append(name).append('\n');
                    if (includeContents && output.length() < 55_000) {
                        output.append(new String(zip.readNBytes(12_000), StandardCharsets.UTF_8)).append('\n');
                    }
                }
            }
        }
        return output.toString();
    }

    void validatePatch(String patch, boolean fixture) {
        if (patch.length() > 180_000 || !patch.startsWith("diff --git ") || patch.contains("\0")) {
            throw new IllegalArgumentException("Expected a bounded unified Git diff");
        }
        int files = 0;
        for (String line : patch.lines().toList()) {
            if (line.startsWith("diff --git ")) {
                String[] paths = line.split(" ");
                if (paths.length != 4 || ++files > 30) throw new IllegalArgumentException("Invalid diff path");
                for (String path : List.of(paths[2], paths[3])) {
                    if (!path.matches("[ab]/[A-Za-z0-9_.\\-/]+") || path.contains("..") ||
                            (!fixture && !path.substring(2).matches(
                                "src/(main|test)/java/[A-Za-z0-9_\\-/]+\\.java|src/main/resources/db/migration/[A-Za-z0-9_\\-]+\\.sql"))) {
                        throw new IllegalArgumentException("Path outside permitted source and migration files");
                    }
                }
            }
            if (line.startsWith("GIT binary patch") || line.startsWith("rename ") || line.startsWith("copy ")
                    || (line.contains("mode ") && (line.endsWith("120000") || line.endsWith("160000")))) {
                throw new IllegalArgumentException("Binary, symlink, submodule and relocation diffs are blocked");
            }
        }
    }

    Path prepare(WorkflowStore.Job job, Scenario scenario, String patch, boolean fixture, boolean apply)
            throws IOException, InterruptedException {
        validatePatch(patch, fixture);
        Path home = Files.createDirectories(root.resolve(job.id().toString()));
        Path checkout = Files.createTempDirectory(home, apply ? "candidate-" : "review-");
        unpack(seed(scenario), checkout);
        Path diff = Files.createTempFile(home, "reviewed-", ".patch");
        Files.writeString(diff, patch);
        try {
            git(checkout, "--check", diff);
            if (apply) git(checkout, null, diff);
            return checkout;
        } finally {
            Files.deleteIfExists(diff);
        }
    }

    private void git(Path checkout, String flag, Path diff) throws IOException, InterruptedException {
        var command = new java.util.ArrayList<>(List.of("git", "apply", "--whitespace=nowarn"));
        if (flag != null) command.add(flag);
        command.add(diff.toString());
        Path log = Files.createTempFile(checkout.getParent(), "git-", ".log");
        var builder = new ProcessBuilder(command).directory(checkout.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile());
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_"));
        builder.environment().put("GIT_CEILING_DIRECTORIES", checkout.getParent().toString());
        builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        builder.environment().put("GIT_CONFIG_GLOBAL", isWindows() ? "NUL" : "/dev/null");
        Process process = builder.start();
        try {
            if (!process.waitFor(15, TimeUnit.SECONDS)) throw new IOException("Git apply timed out");
            if (process.exitValue() != 0) {
                throw new IllegalArgumentException("Git rejected the patch: " + Files.readString(log).strip());
            }
        } finally {
            process.destroyForcibly();
            Files.deleteIfExists(log);
        }
    }

    Path checkout(UUID id, String name) throws IOException {
        if (!name.matches("candidate-[0-9]+")) throw new IllegalArgumentException("Invalid checkout ID");
        Path path = root.resolve(id.toString()).resolve(name);
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Candidate missing");
        return path;
    }

    String restore(UUID id, Scenario scenario) throws IOException {
        Path home = Files.createDirectories(root.resolve(id.toString()));
        Path checkpoint = Files.createTempDirectory(home, "checkpoint-");
        unpack(seed(scenario), checkpoint);
        String expected = treeHash(checkpoint);
        int restored = 0;
        try (var directories = Files.list(home)) {
            for (Path candidate : directories.filter(p -> p.getFileName().toString().matches("candidate-[0-9]+")).toList()) {
                if (expected.equals(treeHash(candidate))) continue;
                Path replacement = Files.createTempDirectory(home, "restore-");
                unpack(seed(scenario), replacement);
                Files.move(candidate, home.resolve("quarantine-" + UUID.randomUUID()));
                Files.move(replacement, candidate);
                if (!expected.equals(treeHash(candidate))) throw new IOException("Restored tree checksum mismatch");
                restored++;
            }
        }
        return "Baseline " + baseline(scenario) + "; verified checkpoint " + expected + "; restored candidates " + restored;
    }

    String build(WorkflowStore.Job job, Path candidate, WorkflowStore store) throws IOException, InterruptedException {
        Files.createDirectories(queue);
        String key = job.id() + "-" + job.version() + "-" + job.attempt();
        Path staged = queue.resolve(key + ".tmp");
        Path request = queue.resolve(key + ".zip");
        Path result = queue.resolve(key + ".result");
        try (var zip = new ZipOutputStream(Files.newOutputStream(staged)); var files = Files.walk(candidate)) {
            for (Path file : files.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                String relative = candidate.relativize(file).toString().replace('\\', '/');
                if (!relative.equals("pom.xml") && !relative.startsWith("src/")) continue;
                zip.putNextEntry(new ZipEntry(relative));
                Files.copy(file, zip);
                zip.closeEntry();
            }
        }
        Files.move(staged, request, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        long deadline = System.nanoTime() + Duration.ofMinutes(4).toNanos();
        try {
            while (System.nanoTime() < deadline && store.current(job)) {
                if (Files.isRegularFile(result, LinkOption.NOFOLLOW_LINKS)) {
                    String evidence = Files.readString(result);
                    if (!evidence.startsWith("Exit code: 0\n") || !evidence.contains("tests=")
                            || !evidence.contains("artifact-sha256=")) {
                        throw new IllegalArgumentException(evidence.substring(0, Math.min(evidence.length(), 2500)));
                    }
                    return evidence;
                }
                Thread.sleep(300);
            }
            if (!store.current(job)) throw new InterruptedException("Workflow was stopped or replanned");
            throw new WorkflowEngine.Retryable("Restricted build worker did not return evidence before timeout");
        } finally {
            Files.writeString(queue.resolve(key + ".cancel"), "stop");
        }
    }

    static String treeHash(Path dir) throws IOException {
        var entries = new StringBuilder();
        try (var files = Files.walk(dir)) {
            for (Path file : files.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator.comparing(p -> dir.relativize(p).toString())).toList()) {
                entries.append(dir.relativize(file).toString().replace('\\', '/')).append(' ')
                        .append(hash(Files.readAllBytes(file))).append('\n');
            }
        }
        return hash(entries.toString());
    }

    private void unpack(Path archive, Path destination) throws IOException {
        try (var zip = new ZipInputStream(Files.newInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                Path path = destination.resolve(entry.getName()).normalize();
                if (!path.startsWith(destination)) throw new IOException("Archive escapes checkout");
                if (entry.isDirectory()) Files.createDirectories(path);
                else {
                    Files.createDirectories(path.getParent());
                    Files.copy(zip, path);
                }
            }
        }
    }

    static String hash(String text) { return hash(text.getBytes(StandardCharsets.UTF_8)); }

    static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    static boolean isWindows() { return System.getProperty("os.name").startsWith("Windows"); }
}
