#!/usr/bin/env python3
"""Wait for cleanup of a closed revision and HEAD every old physical representation."""
import argparse
import subprocess
import time
import urllib.parse
import uuid
from pathlib import Path

BASE=Path(__file__).resolve().parent


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project",required=True)
    parser.add_argument("--revision",type=uuid.UUID,required=True)
    args=parser.parse_args()
    compose=["docker","compose","-p",args.project,"-f",str(BASE/"compose.yaml"),"-f",str(BASE/"compose.demo.yaml")]
    def query(service,db,sql):
        return subprocess.check_output(compose+["exec","-T",service,"psql","-XqAt","-v","ON_ERROR_STOP=1",
                                               "-U","postgres","-d",db,"-c",sql],text=True).strip()
    still_current=query("catalog-primary","catalog",f"SELECT EXISTS(SELECT 1 FROM object_head WHERE current_revision_id='{args.revision}')")
    if still_current!="f": raise RuntimeError("Revision remains current")
    deadline=time.monotonic()+120
    while True:
        rows=query("catalog-primary","catalog",f"""SELECT id,region_id,physical_key,state FROM object_representation
            WHERE revision_id='{args.revision}' ORDER BY region_id,id""")
        reps=[row.split("|") for row in rows.splitlines()]
        if reps and all(row[3]=="REMOVED" for row in reps): break
        if time.monotonic()>deadline: raise RuntimeError("Not all old copies reached REMOVED")
        time.sleep(.5)
    for rep,region,key,_ in reps:
        if region not in ('A','B','C') or not key.startswith("representations/"):
            raise RuntimeError("Unsupported physical source")
        node=region.lower()
        state=query("regional-db-"+node,"regional",
                    f"SELECT state FROM local_representation WHERE id='{uuid.UUID(rep)}'")
        assert state=="REMOVED"
        credential=(BASE/".local"/(node+"-reader-secret")).read_text().strip()
        path=urllib.parse.quote(key,safe="/")
        # Read-only credentials reach curl via stdin. They are never printed or placed in its argv.
        config=('url = "http://127.0.0.1:8333/physical-objects/'+path+'"\n'
                +'user = "reader-'+node+':'+credential+'"\n'
                +'aws-sigv4 = "aws:amz:us-east-1:s3"\nhead\nsilent\noutput = "/dev/null"\nwrite-out = "%{http_code}"\n')
        status=subprocess.check_output(compose+["exec","-T","s3-"+node,"curl","-K","-"],input=config,text=True)
        assert status=="404", "Closed representation still exists in S3 or the store is unavailable"
        print(f"{region}: central REMOVED, regional REMOVED, signed S3 HEAD 404")


if __name__=="__main__":
    main()
