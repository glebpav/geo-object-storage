#!/usr/bin/env python3
"""Exercise PITR and fail-closed readmission using the schema of a running migrated demo.
Only pg_dump --schema-only reads the source. Every write is in a newly generated project.
"""

import argparse
import datetime
import hashlib
import json
import os
import subprocess
import time
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parent
S3_KEY = "folder/draft"
CONTENT = "application/octet-stream"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--schema-project", default="geo-storage-diploma")
    args = parser.parse_args()
    project = (
        "geo-catalog-incident-"
        + datetime.datetime.now().strftime("%Y%m%d%H%M%S")
        + "-"
        + str(os.getpid())
    )
    print("Isolated project", project, flush=True)
    base = [
        "docker",
        "compose",
        "-p",
        project,
        "-f",
        "compose.yaml",
        "-f",
        "compose.backup-test.yaml",
        "-f",
        "compose.catalog-recovery-test.yaml",
    ]
    operator = ["python3", "catalog-recovery.py"]
    regions = ["A", "B", "C"]
    gate = ROOT / ".local" / "catalog-recovery" / project / "gate"

    def run(*cmd, body=None, expect=0, match=None):
        result = subprocess.run(
            cmd, input=body, text=True, capture_output=True, cwd=ROOT, check=False
        )
        if result.returncode != expect or (
            match and match not in result.stdout + result.stderr
        ):
            raise RuntimeError(
                f"{cmd[0]} {list(cmd[1:4])} returned {result.returncode}:\n{result.stderr}\n{result.stdout}"
            )
        return result.stdout.strip()

    def compose(*cmd, **kwargs):
        return run(*base, *cmd, **kwargs)

    def action(name, *options, **kwargs):
        return run(*operator, name, "--project", project, *options, **kwargs)

    def sql(service, db, text):
        return compose(
            "exec",
            "-T",
            service,
            "psql",
            "-XqAt",
            "-v",
            "ON_ERROR_STOP=1",
            "-U",
            "postgres",
            "-d",
            db,
            body=text,
        )

    def center(query, node="catalog-primary"):
        return sql(node, "catalog", query)

    def regional(region, query):
        return sql("regional-db-" + region.lower(), "regional", query)

    def container(source, service):
        candidates = run(
            "docker",
            "ps",
            "--filter",
            "label=com.docker.compose.project=" + source,
            "--filter",
            "label=com.docker.compose.service=" + service,
            "--format",
            "{{.ID}}",
        ).splitlines()
        if len(candidates) != 1:
            raise RuntimeError(f"Expected one running {service} in {source}")
        return candidates[0]

    def source_schema(service, db):
        return run(
            "docker",
            "exec",
            container(args.schema_project, service),
            "pg_dump",
            "--schema-only",
            "--no-owner",
            "--no-acl",
            "-U",
            "postgres",
            "-d",
            db,
        )

    def guard(service, command, expect, writer=None):
        image = (
            "geo-object-storage/"
            + (
                {
                    "control-a": "storage-control-service",
                    "storage-a1": "regional-storage-service",
                }[service]
            )
            + ":local"
        )
        return run(
            "docker",
            "run",
            "--rm",
            "--network",
            "none",
            "--read-only",
            "--user",
            "10001:10001",
            *(["-e", "GEO_CATALOG_WRITER=" + writer] if writer else []),
            "-v",
            str(gate) + ":/run/catalog-fence:ro",
            "-v",
            str(ROOT / "config/catalog-recovery-entry.sh") + ":/recovery-entry.sh:ro",
            "--entrypoint",
            "/bin/sh",
            image,
            "/recovery-entry.sh",
            *command,
            expect=expect,
        )

    bucket, actor, storage_class, request = (str(uuid.uuid4()) for _ in range(4))
    revisions = [str(uuid.uuid4()) for _ in range(2)]
    replicas = [str(uuid.uuid4()) for _ in range(2)]
    checksums = [hashlib.sha256(text).hexdigest() for text in (b"old", b"new")]
    endpoints = {r: "https://region-" + r.lower() + ".invalid" for r in regions}

    def route(n):
        return {
            "bucketId": bucket,
            "key": S3_KEY,
            "catalogRevision": n + 1,
            "revisionId": revisions[n],
            "deleted": False,
            "sourceSize": 3,
            "contentType": CONTENT,
            "checksum": checksums[n],
            "replicas": [
                {
                    "regionId": "A",
                    "endpoint": endpoints["A"],
                    "representationId": replicas[n],
                    "physicalKey": "file/" + replicas[n],
                    "profile": "NONE",
                    "encodedLength": 3,
                    "encodedChecksum": checksums[n],
                }
            ],
        }

    def advance_center(n):
        revision, replica, checksum = revisions[n], replicas[n], checksums[n]
        center(f"""BEGIN;
          INSERT INTO object_revision VALUES('{revision}','{bucket}','{S3_KEY}',3,'{CONTENT}','{checksum}',now());
          UPDATE object_head SET current_revision_id='{revision}',catalog_revision={n + 1};
          INSERT INTO object_representation VALUES('{replica}','{revision}','A','file/{replica}','NONE',3,'{checksum}','READY');
          COMMIT;""")

    def current_projection(region):
        regional(
            region,
            f"""BEGIN;
            UPDATE bucket_acl SET applied_revision=2,read_mode='PRIVATE';
            DELETE FROM bucket_grant;
            INSERT INTO link_generation VALUES('{bucket}','{actor}',1) ON CONFLICT DO NOTHING;
            INSERT INTO route_head VALUES('{bucket}','{S3_KEY}',2,false,'{json.dumps(route(1))}')
              ON CONFLICT(bucket_id,object_key) DO UPDATE SET catalog_revision=2,snapshot=excluded.snapshot;
            COMMIT;""",
        )

    run("./configure.sh")
    central_schema = source_schema("catalog-primary", "catalog")
    regional_schema = source_schema("regional-db-a", "regional")
    try:
        compose(
            "up",
            "-d",
            "--wait",
            "catalog-primary",
            *["regional-db-" + r.lower() for r in regions],
        )
        center(central_schema)
        for r in regions:
            regional(r, regional_schema)
            regional(
                r,
                f"""INSERT INTO region_gate(region_id,state,membership_revision) VALUES('{r}','SERVING',1);
                 INSERT INTO bucket_acl VALUES('{bucket}',1,'PUBLIC');
                 INSERT INTO bucket_grant VALUES('{bucket}','{actor}','READER');
                 INSERT INTO route_head VALUES('{bucket}','{S3_KEY}',1,false,'{json.dumps(route(0))}');""",
            )
        for r in regions:
            center(f"INSERT INTO region VALUES('{r}','{endpoints[r]}','SERVING',1)")
        center(f"""INSERT INTO storage_class VALUES('{storage_class}','test');
           INSERT INTO bucket VALUES('{bucket}','pitr','{actor}','{request}',now(),1,'PUBLIC');
           INSERT INTO bucket_grant VALUES('{bucket}','{actor}','READER');
           INSERT INTO object_head VALUES('{bucket}','{S3_KEY}',NULL,0,'{storage_class}');""")
        advance_center(0)
        compose(
            "exec",
            "-T",
            "--user",
            "root",
            "catalog-primary",
            "install",
            "-d",
            "-o",
            "postgres",
            "-g",
            "postgres",
            "-m",
            "700",
            "/evidence/wal",
            "/evidence/base",
        )
        compose(
            "exec",
            "-T",
            "--user",
            "postgres",
            "catalog-primary",
            "pg_basebackup",
            "-D",
            "/evidence/base",
            "--wal-method=stream",
            "--checkpoint=fast",
        )
        center("SELECT pg_create_restore_point('stale_catalog')")
        advance_center(1)
        center(f"""BEGIN; UPDATE bucket SET acl_revision=2,read_mode='PRIVATE'; DELETE FROM bucket_grant;
             INSERT INTO link_generation VALUES('{bucket}','{actor}',1);
             UPDATE object_representation SET state='REMOVED' WHERE id='{replicas[0]}'; COMMIT;""")
        for r in regions:
            current_projection(r)
        action("hold")
        assert gate.joinpath("mode").read_text().strip() == "HOLD"
        action("check", expect=1, match="Final independent evidence unavailable")
        guard("control-a", ["java", "-jar", "/app/service.jar"], 78)
        guard("storage-a1", ["/app/start.sh"], 78)
        print(
            "HOLD blocks the actual control and region image entrypoints; missing evidence rejects admission.",
            flush=True,
        )
        print(action("seal", "--restore-point", "final_catalog"), flush=True)
        segment = center("SELECT pg_walfile_name(pg_current_wal_lsn())")
        center("SELECT pg_switch_wal()")
        for _ in range(90):
            exists = compose(
                "exec",
                "-T",
                "catalog-primary",
                "sh",
                "-c",
                'test ! -s "/evidence/wal/$1" || echo yes',
                "sh",
                segment,
            )
            if exists == "yes":
                break
            time.sleep(1)
        else:
            raise RuntimeError("Archived final WAL segment unavailable")
        compose("up", "-d", "--wait", "restored", "restored-stale")
        for node in ("restored", "restored-stale"):
            for _ in range(60):
                if center("SELECT pg_is_in_recovery()", node) == "f":
                    break
                time.sleep(1)
            else:
                raise RuntimeError(node + " did not reach target")
        assert (
            center("SELECT current_revision_id FROM object_head", "restored-stale")
            == revisions[0]
        )
        assert center("SELECT count(*) FROM bucket_grant", "restored-stale") == "1"
        action("check", "--catalog-service", "restored-stale", expect=1)
        assert gate.joinpath("mode").read_text().strip() == "HOLD"
        print(
            "The older PITR candidate still contains the revoked grant and v1; admission rejected.",
            flush=True,
        )
        current = ["--catalog-service", "restored"]
        action(
            "check",
            *current,
            "--region-db",
            "A=regional-db-a",
            "--region-db",
            "B=regional-db-b",
            expect=1,
            match="Every recorded region",
        )
        # Two regressions at the same revision counters must each independently fail in C.
        regional("C", f"INSERT INTO bucket_grant VALUES('{bucket}','{actor}','READER')")
        action("check", *current, expect=1, match="Region C diverges in: roles")
        current_projection("C")
        regional(
            "C",
            "UPDATE route_head SET snapshot=jsonb_set(snapshot,'{replicas,0,physicalKey}',to_jsonb('old-route'::text))",
        )
        action("check", *current, expect=1, match="Region C diverges in: replicas")
        print(action("repair-region", *current, "--region", "C"), flush=True)
        print(
            "Omitting C, restoring a revoked role in C, or corrupting its physical route at unchanged counters all reject admission.",
            flush=True,
        )
        print(action("check", *current), flush=True)
        assert gate.joinpath("mode").read_text().strip() == "HOLD"
        action(
            "admit",
            *current,
            "--active-writer",
            "restored",
            expect=1,
            match="previous catalog writer",
        )
        compose("stop", "catalog-primary", "restored-stale")
        action(
            "admit",
            *current,
            "--active-writer",
            "restored",
            expect=1,
            match="lacks a synchronous standby",
        )
        compose("up", "-d", "--no-deps", "--wait", "catalog-standby")
        for _ in range(60):
            if (
                center(
                    "SELECT sync_state FROM pg_stat_replication WHERE application_name='catalog_standby'",
                    "restored",
                )
                == "sync"
            ):
                break
            time.sleep(1)
        else:
            raise RuntimeError("Restored catalog has no synchronous replacement")
        print(action("admit", *current, "--active-writer", "restored"), flush=True)
        guard("control-a", ["/bin/sh", "-c", "exit 0"], 78, "catalog-primary")
        guard("control-a", ["/bin/sh", "-c", "exit 0"], 0, "restored")
        guard("storage-a1", ["/bin/sh", "-c", "exit 0"], 0)
        assert (
            center("SELECT current_revision_id FROM object_head", "restored")
            == revisions[1]
        )
        assert center("SELECT count(*) FROM bucket_grant", "restored") == "0"
        for r in regions:
            assert (
                regional(r, "SELECT snapshot->>'revisionId' FROM route_head")
                == revisions[1]
            )
            assert regional(r, "SELECT read_mode FROM bucket_acl") == "PRIVATE"
            assert regional(r, "SELECT count(*) FROM bucket_grant") == "0"
            assert regional(r, "SELECT generation FROM link_generation") == "1"
        print(
            "Verified final v2, PRIVATE bucket, no previous grant and link generation 1 in A/B/C. PASS.",
            flush=True,
        )
    finally:
        compose("stop")


if __name__ == "__main__":
    main()
