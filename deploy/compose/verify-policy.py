#!/usr/bin/env python3
"""Use a real publication in C and an isolated class fixture to verify model jobs and optional placement."""
import argparse
import gzip
import json
import runpy
import subprocess
import time
import uuid
import urllib.request
from pathlib import Path

access = runpy.run_path(str(Path(__file__).with_name('verify-access.py')))


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--project',required=True)
    parser.add_argument('--execute',action='store_true',help='wait until regional workers materialize the targets')
    args=parser.parse_args()
    base=Path(__file__).parent
    def sql(statement):
        cmd=['docker','compose','-p',args.project,'-f',str(base/'compose.yaml'),'-f',str(base/'compose.demo.yaml'),
             'exec','-T','catalog-primary','psql','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','catalog']
        return subprocess.check_output(cmd,input=statement,text=True).strip()
    def until(query,expected):
        for _ in range(160):
            if sql(query)==expected:
                return
            time.sleep(.5)
        raise RuntimeError('Timed out waiting for '+expected+'; last value '+sql(query))
    probe=access['Probe']()
    owner={'Authorization':'Bearer '+probe.login()}
    center,regions=access['CENTER'],access['REGIONS']
    _,_,raw=probe.request(center+'/v1/buckets',method='POST',payload={'requestId':str(uuid.uuid4()),'name':'policy-'+uuid.uuid4().hex},headers=owner)
    bucket=uuid.UUID(json.loads(raw)['id'])
    object_path=f'/v1/buckets/{bucket}/object?key=policy-fixture'
    for _ in range(120):
        if probe.request(regions[2]+f'/v1/buckets/{bucket}/access?action=WRITE',headers=owner,expect=(204,403,502,503))[0]==204:
            break
        time.sleep(.25)
    payload=b'policy-test\x00'*32768
    request=urllib.request.Request(regions[2]+object_path,method='PUT',headers={**owner,'X-Operation-Id':str(uuid.uuid4()),
                                  'Content-Type':'application/octet-stream'},data=payload)
    with probe.client.open(request,timeout=20) as response:
        revision=uuid.UUID(json.load(response)['revisionId'])
    until(f"select state from evaluation_job where revision_id='{revision}' and cause='FIRST_PUBLICATION'",'ACCEPTED')
    # Change the class through the same two API calls used by the console.
    _,_,klass=probe.request(center+'/v1/admin/storage-classes',method='POST',headers=owner,
        payload={'name':'fixture-'+str(uuid.uuid4()),'minReplicas':3,'maxReplicas':3,
                 'allowedRegions':['A','B','C'],'demandProfile':{}},expect=(201,))
    storage_class=uuid.UUID(json.loads(klass)['id'])
    probe.request(center+f'/v1/buckets/{bucket}/storage-class?key=policy-fixture',
        method='PUT',headers=owner,payload={'expectedRevision':str(revision),'classId':str(storage_class)},
        expect=(204,))
    criteria=f"revision_id='{revision}' AND class_id='{storage_class}'"
    until("SELECT count(*) FROM evaluation_job WHERE "+criteria,'1')
    job=uuid.UUID(sql("SELECT job_id FROM evaluation_job WHERE "+criteria))
    delivery = f"destination='model.jobs' AND partition_key='{job}'"
    until(f"SELECT count(*) FROM outbox WHERE {delivery} AND published_at IS NOT NULL", "1")
    sql(f"UPDATE outbox SET published_at=NULL,created_at=now() WHERE {delivery}")
    until(f"SELECT count(*) FROM outbox WHERE {delivery} AND published_at IS NOT NULL", "1")
    until(f"select count(*) from policy_plan where job_id='{job}'",'1')
    until(f"select string_agg(target_region,',' order by target_region) from policy_step where kind='COPY' and plan_id=(select id from policy_plan where job_id='{job}')","A,B")
    print("PASS: one immutable snapshot/plan after duplicate job, initial copy C, minimum three selects both A and B.")
    if args.execute:
        until(f"select count(distinct region_id) from object_representation where revision_id='{revision}' and state='READY'",'3')
        for region in regions:
            _,headers,data=probe.request(region+object_path+'&refresh=true',headers=owner)
            if headers['X-Profile']=='GZIP':
                data=gzip.decompress(data)
            assert headers['X-Revision-Id']==str(revision) and data==payload
        print("PASS: registered A, B and C each serve the same revision and original bytes.")

if __name__=='__main__':
    main()
