#!/usr/bin/env python3
"""Kill C1 after 64 KiB and lose a committed publication reply in an exclusive three-region demo."""
import argparse
import hashlib
import json
import os
import runpy
import subprocess
import tempfile
import time
import urllib.request
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parent
ACCESS = runpy.run_path(str(ROOT/"verify-access.py"))


def wait(test, detail, seconds=135):
    deadline = time.monotonic()+seconds
    while time.monotonic()<deadline:
        if test():
            return
        time.sleep(.25)
    raise RuntimeError("Timed out waiting for " + detail)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", required=True)
    args = parser.parse_args()
    compose = ["docker","compose","-p",args.project,"-f",str(ROOT/"compose.yaml"),"-f",str(ROOT/"compose.demo.yaml")]
    def cmd(*parts, text=None, env=None):
        return subprocess.check_output(parts,input=text,text=True,env=env).strip()
    def sql(statement, database="catalog"):
        node = "catalog-primary" if database=="catalog" else "regional-db-c"
        return cmd(*compose,"exec","-T",node,"psql","-XqAt","-U","postgres","-d",database,
                   "-v","ON_ERROR_STOP=1",text=statement)
    probe=ACCESS["Probe"]()
    owner={"Authorization":"Bearer "+probe.login()}
    root=ACCESS["CENTER"]
    regions=ACCESS["REGIONS"]
    _,_,value=probe.request(root+"/v1/buckets",method="POST",headers=owner,
                            payload={"requestId":str(uuid.uuid4()),"name":"placement-failure-"+uuid.uuid4().hex})
    bucket=uuid.UUID(json.loads(value)["id"])
    base="/v1/buckets/"+str(bucket)
    wait(lambda:probe.request(regions[1]+base+"/access?action=WRITE",headers=owner,expect=(204,403))[0]==204,
         "permission in B",30)
    endpoint=base+"/object?key=transfer.bin"
    data=bytes(range(251))*32768
    req=urllib.request.Request(regions[1]+endpoint,method="PUT",data=data,headers={
        **owner,"X-Operation-Id":str(uuid.uuid4()),"Content-Type":"application/octet-stream"})
    with probe.client.open(req,timeout=60) as response:
        revision=uuid.UUID(json.load(response)["revisionId"])
    wait(lambda:sql(f"SELECT state FROM evaluation_job WHERE revision_id='{revision}' AND cause='FIRST_PUBLICATION'")
         =="ACCEPTED","first policy")
    source=sql(f"SELECT physical_key FROM object_representation WHERE region_id='B' AND state='READY' AND revision_id='{revision}'")
    if not source.startswith("representations/"):
        raise RuntimeError("Test requires an initial confirmed copy in B")
    old_id=cmd(*compose,"ps","-q","storage-c1")
    if not old_id:
        raise RuntimeError("C1 must be serving before starting this test")
    image=cmd("docker","inspect","--format","{{.Config.Image}}",old_id)
    subprocess.run([str(ROOT.parent.parent/"gradlew"),":apps:regional-storage-service:stageProbeClasspath"],
                   cwd=ROOT.parent.parent,check=True)
    # A test copy of the trusted peer configuration changes only the B source address.
    with tempfile.TemporaryDirectory(dir=ROOT/".local",prefix="fault-") as directory:
        path=Path(directory)
        sources=(ROOT/".local/sources.tsv").read_text().splitlines()
        (path/"sources.tsv").write_text("\n".join(line.replace("http://s3-b:8333","http://placement-fault:8333")
                                                   for line in sources)+"\n")
        (path/"sources.tsv").chmod(0o444)
        (path/"stall-source").write_text(source)
        env={**os.environ,"GEO_FAULT_DIR":directory,"GEO_C1_IMAGE":image}
        overlay=compose+["-f",str(ROOT/"compose.placement-test.yaml")]
        restore=path/"restore.yaml"
        restore.write_text("services:\n  storage-c1:\n    image: "+json.dumps(image)+"\n")
        stopped_id=None
        try:
            cmd(*overlay,"up","-d","--no-deps","placement-fault",env=env)
            cmd(*overlay,"up","-d","--no-deps","--force-recreate","storage-c1",env=env)
            def serving():
                try: return probe.request(regions[2]+"/actuator/health",expect=(200,502,503))[0]==200
                except OSError: return False
            wait(serving,"C1 through fault transport",60)
            job,storage_class=uuid.uuid4(),uuid.uuid4()
            # Keep this placement exercise independent of the policy UI and all other classes.
            sql(f"""BEGIN;
                INSERT INTO storage_class(class_id,name) VALUES('{storage_class}','transfer-{storage_class}');
                INSERT INTO storage_class_version(class_id,version,min_replicas,max_replicas,allowed_regions,is_current)
                  VALUES('{storage_class}',1,1,1,'C',true);
                UPDATE object_head SET storage_class_id='{storage_class}' WHERE current_revision_id='{revision}';
                INSERT INTO evaluation_job(job_id,revision_id,class_id,class_version,config_version,cause,state,requested_at)
                  SELECT '{job}','{revision}','{storage_class}',1,config_version,'CLASS_CHANGED','QUEUED',now()
                  FROM evaluation_job WHERE revision_id='{revision}' AND cause='FIRST_PUBLICATION';
                INSERT INTO outbox(id,destination,partition_key,payload,created_at) VALUES
                  (gen_random_uuid(),'model.jobs','{job}','{{"jobId":"{job}"}}',now());
                COMMIT;""")
            wait(lambda:(path/"source-open").is_file(),"first block in C")
            assert (path/"source-open").read_text()=="65536"
            step=uuid.UUID(sql(f"""SELECT s.id FROM policy_step s JOIN policy_plan p ON s.plan_id=p.id
                                  WHERE p.job_id='{job}' AND s.kind='COPY' AND s.target_region='C'"""))
            (path/"drop-result").write_text(str(step))
            assert sql(f"SELECT source_open FROM placement_attempt WHERE step_id='{step}' AND attempt_no=1")=="t"
            assert probe.request(regions[1]+endpoint,headers=owner)[2]==data
            current_id=cmd(*compose,"ps","-q","storage-c1")
            current_id=cmd("docker","inspect","--format","{{.Id}}",current_id)
            cmd("docker","kill","--signal","KILL",current_id)
            stopped_id=current_id
            (path/"stall-source").unlink()
            # Removing a container network endpoint can leave a TCP peer waiting for retransmission.
            # Positively stop the test transport too: its old S3 read socket can no longer be open.
            gateway=cmd(*overlay,"ps","-q","placement-fault",env=env)
            cmd("docker","stop","--timeout","1",gateway)
            assert cmd("docker","inspect","--format","{{.State.Status}}",gateway)=="exited"
            cmd("docker","start",gateway)
            wait(lambda:sql(f"""SELECT source_open AND lease_until<now() FROM placement_attempt
                               WHERE step_id='{step}' AND attempt_no=1""")=="t",
                 "expired lease with continuing source protection",60)
            assert sql(f"SELECT count(*) FROM object_representation WHERE revision_id='{revision}' AND region_id='C' AND state='READY'")=="0"
            cmd("python3",str(ROOT/"fence-stopped-instance.py"),"--project",args.project,"--instance","C1",
                "--container-id",current_id)
            assert sql(f"SELECT source_open FROM placement_attempt WHERE step_id='{step}' AND attempt_no=1")=="f"
            stopped_id=None
            cmd("docker","start",current_id)
            wait(lambda:(path/"reply-lost").is_file(),"lost result reply after central commit",180)
            wait(lambda:sql(f"""SELECT count(*) FROM policy_step s JOIN policy_plan p ON s.plan_id=p.id
                               WHERE p.job_id='{job}' AND s.state<>'DONE'""")=="0","safe retirement of B")
            wait(lambda:sql(f"""SELECT count(*) FROM placement_result WHERE attempt->>'stepId'='{step}'""","regional")=="0",
                 "idempotent recovery of result")
            assert sql(f"SELECT count(*) FROM placement_attempt WHERE step_id='{step}'")=="2"
            assert sql(f"SELECT count(*) FROM placement_attempt WHERE step_id='{step}' AND completed")=="1"
            assert sql(f"SELECT region_id FROM object_representation WHERE revision_id='{revision}' AND state='READY'")=="C"
            _,_,raw=probe.request(regions[1]+endpoint+"&refresh=true",headers=owner)
            assert json.loads(raw)["replicas"][0]["regionId"]=="C"
            _,headers,received=probe.request(regions[2]+endpoint+"&refresh=true",headers=owner)
            assert headers["X-Revision-Id"]==str(revision)
            if headers["X-Profile"]=="GZIP":
                import gzip
                received=gzip.decompress(received)
            assert hashlib.sha256(received).digest()==hashlib.sha256(data).digest()
            print(f"PASS: {len(data)} bytes, cut at 65536, two attempts, one accepted C copy, B safely retired.")
        finally:
            (path/"stall-source").unlink(missing_ok=True)
            if stopped_id:
                cmd(*overlay,"stop","placement-fault",env=env)
                cmd("python3",str(ROOT/"fence-stopped-instance.py"),"--project",args.project,
                    "--instance","C1","--container-id",stopped_id)
            cmd(*compose,"-f",str(restore),"up","-d","--no-deps","--force-recreate","storage-c1")
            cmd(*overlay,"rm","-sf","placement-fault",env=env)


if __name__=="__main__":
    main()
