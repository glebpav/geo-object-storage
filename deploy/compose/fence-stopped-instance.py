#!/usr/bin/env python3
"""Release the pins of one positively stopped Compose process (ADR 012/013)."""
import argparse
import io
import json
import re
import subprocess
import tarfile
import uuid


def docker(*arguments, body=None):
    return subprocess.check_output(["docker", *arguments], input=body)


def inspect(container, template):
    return docker("inspect", "--format", template, container).decode().strip()


def service_container(project, service):
    identifiers = docker("ps", "-q", "--no-trunc", "--filter", f"label=com.docker.compose.project={project}",
                         "--filter", f"label=com.docker.compose.service={service}").decode().splitlines()
    if len(identifiers) != 1:
        raise SystemExit(f"Expected one running {service} in {project}")
    return identifiers[0]


def verify_stopped(container, project, service):
    if not re.fullmatch("[a-f0-9]{64}", container):
        raise SystemExit("An exact 64-character container ID is required")
    if inspect(container, "{{.Id}}") != container:
        raise SystemExit("Container was replaced")
    labels = json.loads(inspect(container, "{{json .Config.Labels}}"))
    if labels.get("com.docker.compose.project") != project or labels.get("com.docker.compose.service") != service:
        raise SystemExit("Project or service does not match the container")
    if inspect(container, "{{.State.Status}}") not in ("exited", "dead"):
        raise SystemExit("That process still exists: stop that instance first")
    if inspect(container, "{{.HostConfig.RestartPolicy.Name}}") not in ("no", ""):
        raise SystemExit("An automatic restart policy is active")


def stopped_run(container):
    archive = docker("cp", container + ":/tmp/geo-process-run-id", "-")
    with tarfile.open(fileobj=io.BytesIO(archive)) as tar:
        file = next(entry for entry in tar if entry.isfile() and entry.name.endswith("geo-process-run-id"))
        if file.size > 64:
            raise SystemExit("Invalid run marker")
        return str(uuid.UUID(tar.extractfile(file).read().decode().strip()))


def sql(container, db, statement, **variables):
    opts = ["-v", "ON_ERROR_STOP=1"]
    for name, value in variables.items():
        opts += ["-v", f"{name}={value}"]
    return docker("exec", "-i", container, "psql", "-X", "-qAt", "-U", "postgres", "-d", db,
                  *opts, body=statement.encode()).decode().strip()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", required=True)
    parser.add_argument("--instance", choices=["A1", "B1", "B2", "C1"], required=True)
    parser.add_argument("--container-id", required=True)
    parser.add_argument("--primary", choices=["catalog-primary", "catalog-standby"], default="catalog-primary")
    args = parser.parse_args()
    instance = args.instance
    region = instance[0]
    service = "storage-" + instance.lower()
    container = args.container_id
    verify_stopped(container, args.project, service)
    run = stopped_run(container)
    # Read only public identifiers from the configured binding, never a client secret.
    template = '{{range .Config.Env}}{{if eq (index (split . "=") 0) "SERVICE_CLIENT_ID"}}{{println .}}{{end}}{{end}}'
    client = str(uuid.UUID(inspect(container, template).removeprefix("SERVICE_CLIENT_ID=")))
    control = service_container(args.project, "control-a")
    template = '{{range .Config.Env}}{{if eq (index (split . "=") 0) "REGION_CLIENTS"}}{{println .}}{{end}}{{end}}'
    bindings = inspect(control, template).removeprefix("REGION_CLIENTS=").split(",")
    subjects = [item.split(":")[2] for item in bindings if item.startswith(region + ":" + client + ":")]
    if len(subjects) != 1:
        raise SystemExit("Cannot prove this instance's central service identity")
    subject = str(uuid.UUID(subjects[0]))
    catalog = service_container(args.project, args.primary)
    regional = service_container(args.project, "regional-db-" + region.lower())
    if sql(catalog, "catalog", "SELECT pg_is_in_recovery();") != "f":
        raise SystemExit("The selected catalog database is not the writable primary")
    verify_stopped(container, args.project, service)
    # A delayed claim by this old run must lose even if it arrives after the operator has fenced it.
    sql(catalog, "catalog", """
        BEGIN;
        INSERT INTO placement_process(instance_id,run_id,fenced) VALUES(:'subject',:'run',true)
        ON CONFLICT(instance_id,run_id) DO UPDATE SET fenced=true;
        UPDATE placement_attempt SET source_open=false,lease_until=least(lease_until,clock_timestamp())
        WHERE instance_id=:'subject' AND process_run_id=:'run';
        COMMIT;
    """, subject=subject, run=run)
    sql(regional, "regional", """
        BEGIN;
        INSERT INTO stopped_upload_run (run_id) VALUES (:'run') ON CONFLICT DO NOTHING;
        DELETE FROM active_read WHERE instance_id=:'instance' AND process_run_id=:'run';
        UPDATE placement_result SET state='ABANDONED'
        WHERE instance_id=:'instance' AND run_id=:'run' AND state='WRITING';
        COMMIT;
    """, instance=instance, run=run)
    print(f"Fenced {instance} run {run}; both catalog transactions committed.")


if __name__ == "__main__":
    main()
