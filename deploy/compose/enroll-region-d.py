#!/usr/bin/env python3
"""Provision the optional D fixture against the running three-region demo. New service secrets are displayed only by the UI/API and stored in .local."""

import json
import os
import runpy
import secrets
import uuid
from pathlib import Path

BASE = Path(__file__).resolve().parent
shared = runpy.run_path(str(BASE / "verify-access.py"))
LOCAL = BASE / ".local"
OUT = LOCAL / "region-d"
ORIGIN = "https://localhost:18449"


def save(name, value):
    # Atomic replacement also preserves a previous good configuration on interruption.
    tmp = OUT / (name + ".tmp-" + uuid.uuid4().hex)
    with tmp.open("x") as file:
        file.write(value)
        file.flush()
        os.fsync(file.fileno())
    # JVM / PostgreSQL / S3 containers run with different UIDs. Their bind mounts are read-only.
    tmp.chmod(0o444)
    tmp.replace(OUT / name)


def secret(name):
    if not (OUT / name).exists():
        save(name, secrets.token_hex(24))
    return (OUT / name).read_text().strip()


def main():
    os.umask(0o077)
    OUT.mkdir(exist_ok=True, mode=0o700)
    for cert in ("storage-d1.pem", "storage-d2.pem"):
        if not (LOCAL / "transport" / cert).exists():
            raise SystemExit("Run deploy/compose/configure.sh first.")
    api = shared["Probe"]()
    auth = {"Authorization": "Bearer " + api.login()}
    center = shared["CENTER"]
    api.request(
        center + "/v1/admin/regions",
        method="POST",
        headers=auth,
        expect=(204,),
        payload={
            "regionId": "D",
            "endpoint": ORIGIN,
            # Explicit fixture estimates for the demo network in the same units as A/B/C.
            "links": [
                {
                    "peerRegion": peer,
                    "outbound": {"latencyMs": latency, "transferCostPerGb": price},
                    "inbound": {"latencyMs": latency, "transferCostPerGb": price},
                }
                for peer, latency, price in [("A", 45, 0.018), ("B", 60, 0.017), ("C", 80, 0.02)]
            ],
            "capacity": {
                "freeBytes": 100000000000,
                "storageCostPerGb": 0.02,
                "availability": 0.99,
                "cpuCostUnit": 1,
            },
        },
    )
    for instance in ("D1", "D2"):
        work = OUT / (instance + "-registration")
        if not work.exists():
            save(work.name, str(uuid.uuid4()))
        _, _, raw = api.request(
            center + "/v1/admin/regions/D/instances",
            method="POST",
            headers=auth,
            expect=(200, 201),
            payload={
                "registrationId": work.read_text().strip(),
                "instanceName": instance,
                "endpoint": ORIGIN,
            },
        )
        issued = json.loads(raw)
        identity = issued["clientId"]
        if issued.get("secret"):
            save(instance + "-secret", issued["secret"])
        if not (OUT / (instance + "-secret")).exists():
            # A lost initial response cannot disclose the old secret again. Request another once-only credential.
            _, _, raw = api.request(
                center + "/v1/admin/regions/D/instances/" + identity + "/credentials",
                method="POST",
                headers=auth,
                expect=(201,),
                payload={"requestId": str(uuid.uuid4())},
            )
            save(instance + "-secret", json.loads(raw)["secret"])
        save(instance + ".env", "SERVICE_CLIENT_ID=" + identity + "\n")
    secret("db-app")
    secret("db-admin")
    storage = secret("s3-secret")
    reader = secret("reader-secret")
    save(
        "storage.env",
        "AWS_ACCESS_KEY_ID=region-d\nAWS_SECRET_ACCESS_KEY="
        + storage
        + "\nAWS_REGION=us-east-1\nS3_BUCKET=physical-objects\n",
    )
    save(
        "s3.json",
        json.dumps(
            {
                "identities": [
                    {
                        "name": "regional-store",
                        "credentials": [
                            {"accessKey": "region-d", "secretKey": storage}
                        ],
                        "actions": ["Admin", "Read", "Write", "List", "Tagging"],
                    },
                    {
                        "name": "placement-reader",
                        "credentials": [{"accessKey": "reader-d", "secretKey": reader}],
                        "actions": ["Read:physical-objects"],
                    },
                ]
            }
        ),
    )
    sources = (
        (LOCAL / "sources.tsv").read_text().rstrip()
        + "\nD\thttp://s3-d:8333\tphysical-objects\treader-d\t"
        + reader
        + "\n"
    )
    save("sources.tsv", sources)
    print(
        "D, D1 and D2 are registered. The fixture credentials are under the protected .local/region-d directory."
    )


if __name__ == "__main__":
    main()
