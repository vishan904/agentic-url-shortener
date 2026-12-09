"""Issue one short-lived local token using the demo secret from .env."""
import argparse
import base64
from hashlib import sha256
import hmac
import json
from pathlib import Path
import time

parser = argparse.ArgumentParser()
parser.add_argument("role", choices=("ENGINEER", "REVIEWER", "ADMIN"))
parser.add_argument("subject")
args = parser.parse_args()
values = dict(line.split("=", 1) for line in
              (Path(__file__).resolve().parents[1] / ".env").read_text().splitlines()
              if "=" in line)
secret = values["DEMO_JWT_SECRET"].encode()
if len(secret) < 32:
    raise SystemExit("Generate the local demo key first")


def encode(payload):
    return base64.urlsafe_b64encode(payload).rstrip(b"=")


now = int(time.time())
unsigned = b".".join((encode(json.dumps({"alg": "HS256", "typ": "JWT"}).encode()),
                      encode(json.dumps({"sub": args.subject, "roles": [args.role],
                                         "iat": now, "exp": now + 3600}).encode())))
print((unsigned + b"." + encode(hmac.new(secret, unsigned, sha256).digest())).decode())
