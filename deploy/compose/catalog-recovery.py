#!/usr/bin/env python3
"""Fence a Compose demo and verify a PITR candidate against external evidence and all surviving projections."""

import argparse
import fcntl
import json
import os
import re
import subprocess
import sys
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parent
# These projections include values as well as revision numbers. An equal counter is insufficient.
CENTER = {
    "membership": "SELECT id FROM region WHERE state <> 'RETIRED'",
    "buckets": "SELECT id,acl_revision,read_mode FROM bucket",
    "roles": "SELECT bucket_id,subject_id,role_key FROM bucket_grant",
    "generations": "SELECT bucket_id,subject_id,generation FROM link_generation",
    "routes": """SELECT h.bucket_id,h.object_key,h.catalog_revision,h.current_revision_id,
             h.current_revision_id IS NULL,coalesce(r.source_size,0),r.content_type,r.checksum
             FROM object_head h LEFT JOIN object_revision r ON r.id=h.current_revision_id
             WHERE h.catalog_revision>0""",
    "replicas": """SELECT h.bucket_id,h.object_key,r.id,r.region_id,g.endpoint,r.physical_key,r.profile,
               r.encoded_length,r.encoded_checksum FROM object_head h
               JOIN object_representation r ON r.revision_id=h.current_revision_id AND r.state='READY'
               JOIN region g ON g.id=r.region_id WHERE g.state='SERVING' AND h.catalog_revision>0""",
}
REGION = {
    "buckets": "SELECT bucket_id,applied_revision,read_mode FROM bucket_acl",
    "roles": CENTER["roles"],
    "generations": CENTER["generations"],
    "routes": """SELECT bucket_id,object_key,catalog_revision,(snapshot->>'revisionId')::uuid,
             deleted,coalesce((snapshot->>'sourceSize')::bigint,0),snapshot->>'contentType',snapshot->>'checksum'
             FROM route_head""",
    "replicas": """SELECT bucket_id,object_key,(p->>'representationId')::uuid,p->>'regionId',p->>'endpoint',
             p->>'physicalKey',p->>'profile',(p->>'encodedLength')::bigint,p->>'encodedChecksum'
             FROM route_head CROSS JOIN LATERAL jsonb_array_elements(coalesce(snapshot->'replicas','[]')) p
             WHERE NOT deleted""",
}

# COPY carries PostgreSQL's escaped text format between databases; no row values are interpolated into SQL.
ROUTE_SNAPSHOT = """
    SELECT h.bucket_id,h.object_key,h.catalog_revision,h.current_revision_id IS NULL,
        jsonb_build_object('bucketId',h.bucket_id,'key',h.object_key,'catalogRevision',h.catalog_revision,
          'revisionId',h.current_revision_id,'deleted',h.current_revision_id IS NULL,
          'sourceSize',coalesce(r.source_size,0),'contentType',r.content_type,'checksum',r.checksum,
          'replicas',coalesce(reps.items,'[]'::jsonb)) FROM object_head h
    LEFT JOIN object_revision r ON r.id=h.current_revision_id
    LEFT JOIN LATERAL (
      SELECT jsonb_agg(jsonb_build_object('regionId',g.id,'endpoint',g.endpoint,'representationId',p.id,
        'physicalKey',p.physical_key,'profile',p.profile,'encodedLength',p.encoded_length,
        'encodedChecksum',p.encoded_checksum) ORDER BY p.id) items
      FROM object_representation p JOIN region g ON g.id=p.region_id AND g.state='SERVING'
      WHERE p.revision_id=h.current_revision_id AND p.state='READY') reps ON TRUE
    WHERE h.catalog_revision>0
"""


def repair_projections(node, db, regional):
    projections = {
        "bucket_acl(bucket_id,applied_revision,read_mode)": CENTER["buckets"],
        "bucket_grant(bucket_id,subject_id,role_key)": CENTER["roles"],
        "link_generation(bucket_id,subject_id,generation)": CENTER["generations"],
        "route_head(bucket_id,object_key,catalog_revision,deleted,snapshot)": ROUTE_SNAPSHOT,
    }
    statements = [
        "BEGIN;",
        "LOCK TABLE bucket_acl,bucket_grant,link_generation,route_head IN ACCESS EXCLUSIVE MODE;",
        "DELETE FROM bucket_grant; DELETE FROM link_generation; DELETE FROM bucket_acl; DELETE FROM route_head;",
    ]
    for target, source in projections.items():
        rows = psql(node, db, "COPY (" + source + ") TO STDOUT")
        statements.append("COPY " + target + " FROM STDIN;")
        if rows:
            statements.append(rows)
        statements.append(r"\.")
    statements.append("COMMIT;")
    psql(regional, "regional", "\n".join(statements))


def docker(*args, body=None):
    return subprocess.check_output(["docker", *args], input=body, text=True).strip()


def containers(project, include_stopped=False):
    lines = docker(
        "ps",
        *(["--all"] if include_stopped else []),
        "--no-trunc",
        "--filter",
        "label=com.docker.compose.project=" + project,
        "--format",
        '{{.ID}} {{.Label "com.docker.compose.service"}}',
    )
    return [tuple(row.split()) for row in lines.splitlines() if row]


def is_app(service):
    return (
        service in ("control", "policy", "console", "console-public")
        or service.startswith(("storage-", "control-", "policy-"))
        or (service.startswith("regional-") and not service.startswith("regional-db-"))
    )


def service(project, name):
    ids = [container for container, value in containers(project) if value == name]
    if len(ids) != 1:
        raise RuntimeError("Expected one running database service " + name)
    return ids[0]


def psql(container, db, query):
    return docker(
        "exec",
        "-i",
        container,
        "psql",
        "-XqAt",
        "-v",
        "ON_ERROR_STOP=1",
        "-U",
        "postgres",
        "-d",
        db,
        body="SET TIME ZONE 'UTC';\n" + query + ";\n",
    )


def digest(container, db, query):
    # Convert columns to positional rows, so the central and regional column names can differ.
    # Grouping by all values could collapse duplicate rows. The per-row lateral aggregate retains multiplicity.
    inner = (
        "SELECT (SELECT jsonb_agg(q.value ORDER BY q.ordinality) FROM json_each(row_to_json(v)) "
        "WITH ORDINALITY q(key,value,ordinality))::text AS line FROM (" + query + ") v"
    )
    return psql(
        container,
        db,
        "SELECT encode(sha256(convert_to(coalesce(string_agg(line,E'\\n' ORDER BY line COLLATE \"C\"),''),'UTF8')),'hex') FROM ("
        + inner
        + ") normalized",
    )


def full_digest(container, db):
    tables = psql(
        container,
        db,
        "SELECT tablename FROM pg_tables WHERE schemaname='public' AND tablename NOT IN "
        "('databasechangeloglock') ORDER BY tablename",
    ).splitlines()
    needed = {
        "object_head",
        "object_revision",
        "object_representation",
        "bucket",
        "bucket_grant",
        "link_generation",
        "region",
    }
    if not needed.issubset(tables):
        raise RuntimeError("The candidate does not have the catalog schema")
    values = {}
    for table in tables:
        quoted = '"' + table.replace('"', '""') + '"'
        values[table] = digest(container, db, "SELECT * FROM public." + quoted)
    sequences = psql(
        container,
        db,
        "SELECT sequencename FROM pg_sequences WHERE schemaname='public' ORDER BY sequencename",
    )
    for sequence in sequences.splitlines():
        quoted = '"' + sequence.replace('"', '""') + '"'
        values["sequence:" + sequence] = digest(
            container, db, "SELECT last_value,is_called FROM public." + quoted
        )
    return values


def write(path, value, permissions=0o600):
    candidate = path.with_suffix(".pending")
    with candidate.open("w", encoding="utf-8") as output:
        output.write(value)
        os.fchmod(output.fileno(), permissions)
        output.flush()
        os.fsync(output.fileno())
    os.replace(candidate, path)
    directory = os.open(path.parent, os.O_RDONLY)
    try:
        os.fsync(directory)
    finally:
        os.close(directory)


def db_identity(node, db):
    return psql(node, db, "SELECT system_identifier FROM pg_control_system()")


def writer_stamp(node, db):
    return {
        "container": node,
        "cluster": db_identity(node, db),
        "processStart": psql(node, db, "SELECT pg_postmaster_start_time()"),
        "timeline": psql(node, db, "SELECT timeline_id FROM pg_control_checkpoint()"),
    }


def remember_authority(project, db, incident_file, session):
    writers = []
    for container, name in containers(project):
        if name not in {"catalog-primary", "catalog-standby"}:
            continue
        try:
            if psql(container, db, "SELECT pg_is_in_recovery()") == "f":
                writers.append(writer_stamp(container, db))
        except subprocess.CalledProcessError:
            continue
    # Without a single known writer we can hold but can never manufacture a final witness from a candidate.
    write(
        incident_file,
        json.dumps(
            {"incident": session, "writer": writers[0] if len(writers) == 1 else None}
        ),
    )


def ensure_offline(project):
    running = [name for _, name in containers(project) if is_app(name)]
    if running:
        raise RuntimeError(
            "Application instances or public routes are still serving: "
            + ", ".join(running)
        )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "action", choices=["hold", "seal", "check", "repair-region", "admit"]
    )
    parser.add_argument("--project", required=True)
    parser.add_argument("--catalog-service", default="catalog-primary")
    parser.add_argument("--db", default="catalog")
    parser.add_argument(
        "--active-writer",
        help="Compose service selected by both control instances after failover",
    )
    parser.add_argument("--region-db", action="append", metavar="ID=SERVICE")
    parser.add_argument("--restore-point", default=None)
    parser.add_argument(
        "--region", help="Single target of an explicit offline projection repair"
    )
    args = parser.parse_args()
    if not re.fullmatch("[a-z0-9][a-z0-9_-]*", args.project):
        parser.error("Invalid project")
    directory = ROOT / ".local" / "catalog-recovery" / args.project
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    gate = directory / "gate"
    gate.mkdir(mode=0o755, exist_ok=True)
    gate.chmod(0o755)
    with (directory / "operator.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        mode = gate / "mode"
        incident = directory / "incident"
        evidence = directory / "final-checkpoint.json"
        authority = directory / "original-writer.json"
        if args.action == "hold":
            new_incident = not mode.is_file() or mode.read_text().strip() != "HOLD"
            if new_incident:
                write(incident, str(uuid.uuid4()))
            write(mode, "HOLD\n", 0o444)
            for container, name in containers(args.project, include_stopped=True):
                if is_app(name) and docker(
                    "inspect", "-f", "{{.HostConfig.RestartPolicy.Name}}", container
                ) not in ("", "no"):
                    docker("update", "--restart=no", container)
            targets = [
                container
                for container, name in containers(args.project)
                if is_app(name)
            ]
            if targets:
                docker("stop", *targets)
            ensure_offline(args.project)
            if new_incident:
                remember_authority(
                    args.project, args.db, authority, incident.read_text()
                )
            print(
                "HOLD. Catalog and regional data paths are offline. CATALOG_FENCE_DIR="
                + str(gate)
            )
            return
        if not mode.is_file() or mode.read_text().strip() != "HOLD":
            raise RuntimeError("Start an exclusive recovery incident with hold first")
        ensure_offline(args.project)
        node = service(args.project, args.catalog_service)
        if psql(node, args.db, "SELECT pg_is_in_recovery()") != "f":
            raise RuntimeError("Catalog service must be the fenced, recovered writer")
        session = incident.read_text().strip()
        if args.action == "seal":
            if args.catalog_service not in ("catalog-primary", "catalog-standby"):
                raise RuntimeError(
                    "Seal only a positively identified final authoritative node, never a PITR candidate"
                )
            origin = json.loads(authority.read_text()) if authority.exists() else {}
            if origin.get("incident") != session or origin.get(
                "writer"
            ) != writer_stamp(node, args.db):
                raise RuntimeError(
                    "The original authoritative process could not be verified; admission remains closed"
                )
            if (
                evidence.exists()
                and json.loads(evidence.read_text()).get("incident") == session
            ):
                raise RuntimeError(
                    "The incident already has an immutable final checkpoint"
                )
            point = args.restore_point or "catalog_fence_" + uuid.uuid4().hex
            if not re.fullmatch("[a-z][a-z0-9_]{0,60}", point):
                parser.error("Invalid restore point name")
            record = {
                "incident": session,
                "project": args.project,
                "systemId": db_identity(node, args.db),
                "tables": full_digest(node, args.db),
                "point": point,
            }
            record["lsn"] = psql(
                node, args.db, "SELECT pg_create_restore_point('" + point + "')"
            )
            ensure_offline(args.project)
            write(evidence, json.dumps(record, sort_keys=True))
            print(
                "Sealed final authoritative checkpoint",
                point,
                record["lsn"],
                "with application writers fenced.",
            )
            return
        if not evidence.is_file():
            raise RuntimeError(
                "Final independent evidence unavailable; admission remains closed"
            )
        record = json.loads(evidence.read_text())
        if record.get("incident") != session or record.get("project") != args.project:
            raise RuntimeError("Evidence is from another incident")
        if db_identity(node, args.db) != record.get("systemId"):
            raise RuntimeError("Cluster system identifier mismatch")
        if not re.fullmatch("[0-9A-F]+/[0-9A-F]+", record["lsn"]):
            raise RuntimeError("Invalid checkpoint LSN")
        if (
            psql(
                node,
                args.db,
                "SELECT pg_current_wal_flush_lsn()>='" + record["lsn"] + "'::pg_lsn",
            )
            != "t"
        ):
            raise RuntimeError("Candidate does not reach the final WAL checkpoint")
        actual = full_digest(node, args.db)
        if actual != record["tables"]:
            different = sorted(
                k
                for k in set(actual) | set(record["tables"])
                if actual.get(k) != record["tables"].get(k)
            )
            raise RuntimeError(
                "Candidate differs from final evidence in: " + ",".join(different)
            )
        members = psql(node, args.db, CENTER["membership"]).splitlines()
        mapping = dict(
            pair.split("=", 1)
            for pair in args.region_db
            or [r + "=regional-db-" + r.lower() for r in members]
        )
        if not members or set(mapping) != set(members):
            raise RuntimeError("Every recorded region must be reconciled")
        if len(set(mapping.values())) != len(mapping):
            raise RuntimeError("Each region must have its own database")
        if args.action == "repair-region":
            if args.region not in mapping:
                raise RuntimeError(
                    "Select an explicitly registered --region for repair"
                )
            regional = service(args.project, mapping[args.region])
            if (
                psql(regional, "regional", "SELECT region_id FROM region_gate")
                != args.region
            ):
                raise RuntimeError("Target database belongs to a different region")
            repair_projections(node, args.db, regional)
            print(
                "Rebuilt route and authorization projections for",
                args.region,
                "from the verified final catalog. HOLD.",
            )
            return
        expected = {name: digest(node, args.db, CENTER[name]) for name in REGION}
        for region, db_service in sorted(mapping.items()):
            regional = service(args.project, db_service)
            if (
                psql(regional, "regional", "SELECT region_id FROM region_gate")
                != region
            ):
                raise RuntimeError("Unexpected region identity in " + db_service)
            if not re.fullmatch("[A-Za-z0-9_-]+", region):
                raise RuntimeError("Unsupported region identifier for reconciliation")
            desired_gate = digest(
                node,
                args.db,
                "SELECT r.id,r.state,r.membership_revision,g.generation FROM region r "
                "LEFT JOIN region_recovery g ON g.region_id=r.id WHERE r.id='"
                + region
                + "'",
            )
            actual_gate = digest(
                regional,
                "regional",
                "SELECT region_id,state,membership_revision,generation FROM region_gate",
            )
            if actual_gate != desired_gate:
                raise RuntimeError(
                    "Region "
                    + region
                    + " differs in admission state or membership generation"
                )
            inconsistent = psql(
                regional,
                "regional",
                """SELECT count(*) FROM route_head WHERE
                (snapshot->>'bucketId')::uuid IS DISTINCT FROM bucket_id OR
                snapshot->>'key' IS DISTINCT FROM object_key OR
                (snapshot->>'catalogRevision')::bigint IS DISTINCT FROM catalog_revision OR
                (snapshot->>'deleted')::boolean IS DISTINCT FROM deleted""",
            )
            if inconsistent != "0":
                raise RuntimeError(
                    "Region " + region + " route payload contradicts its projection row"
                )
            different = [
                name
                for name, query in REGION.items()
                if digest(regional, "regional", query) != expected[name]
            ]
            if different:
                raise RuntimeError(
                    "Region " + region + " diverges in: " + ",".join(different)
                )
        ensure_offline(args.project)
        if args.action == "admit":
            if args.active_writer != args.catalog_service:
                raise RuntimeError(
                    "Specify --active-writer matching the service used by both control instances"
                )
            for container, name in containers(args.project):
                if (
                    name in {"catalog-primary", "catalog-standby"}
                    and container != node
                    and psql(container, args.db, "SELECT pg_is_in_recovery()") != "t"
                ):
                    raise RuntimeError(
                        "A previous catalog writer is still running: " + name
                    )
            synchronous = psql(
                node,
                args.db,
                """SELECT current_setting('synchronous_commit') IN ('on','remote_apply')
                AND current_setting('synchronous_standby_names')<>''
                AND EXISTS(SELECT 1 FROM pg_stat_replication WHERE state='streaming' AND sync_state IN ('sync','quorum')
                AND flush_lsn >= '"""
                + record["lsn"]
                + """'::pg_lsn)""",
            )
            if synchronous != "t":
                raise RuntimeError(
                    "Verified writer still lacks a synchronous standby containing the final checkpoint"
                )
            write(
                directory / "admitted-writer",
                json.dumps(
                    {"service": args.catalog_service, "node": node, "incident": session}
                ),
            )
            write(gate / "writer", args.catalog_service + "\n", 0o444)
            write(mode, "OPEN\n", 0o444)
            print(
                "OPEN. Start the verified writer and reconciled components with the incident overlay."
            )
        else:
            print(
                "All projections and catalog digests match. The incident remains on HOLD."
            )


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, subprocess.CalledProcessError) as failure:
        sys.exit(str(failure))
