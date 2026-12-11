#!/usr/bin/env python3
"""Continue a real multipart upload across B1/B2 and move its single verified revision to C."""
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

access=runpy.run_path(str(Path(__file__).with_name('verify-access.py')))


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--project',required=True)
    args=parser.parse_args()
    probe=access['Probe']()
    owner={'Authorization':'Bearer '+probe.login()}
    center=access['CENTER']
    a,b,c=access['REGIONS']
    def container(service):
        ids=subprocess.check_output(['docker','ps','-aq','--filter','label=com.docker.compose.project='+args.project,
                                     '--filter','label=com.docker.compose.service='+service],text=True).split()
        if len(ids)!=1:
            raise RuntimeError("Invalid instance selection for "+service)
        return ids[0]
    one,two,catalog=map(container,['storage-b1','storage-b2','catalog-primary'])
    def state(command,instance):
        subprocess.run(['docker',command,instance],check=True,stdout=subprocess.DEVNULL)
    def sql(statement):
        return subprocess.check_output(['docker','exec','-i',catalog,'psql','-qAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','catalog'],
                                       input=statement,text=True).strip()
    def wait(call,desired):
        for _ in range(240):
            if call()==desired:
                return
            time.sleep(.25)
        raise RuntimeError('Timed out waiting for '+repr(desired))
    def fields(url,method='GET',body=None,extended=None,accepted=(200,)):
        code,_,raw=probe.request(url,method=method,payload=body,headers={**owner,**(extended or {})},expect=accepted)
        return json.loads(raw) if raw else code
    raw=fields(center+'/v1/buckets','POST',{'requestId':str(uuid.uuid4()),'name':'large-'+uuid.uuid4().hex})
    bucket=uuid.UUID(raw['id'])
    root=f'/v1/buckets/{bucket}'
    for region in [a,b,c]:
        wait(lambda:probe.request(region+root+'/access?action=WRITE',headers=owner,expect=(204,403,502,503))[0],204)
    chunks=[os.urandom(5*1024*1024),os.urandom(5*1024*1024),os.urandom(128*1024)]
    original=b''.join(chunks)
    sha=hashlib.sha256(original).hexdigest()
    key='resume'
    operation=str(uuid.uuid4())
    priority={'X-Operation-Id':operation}
    manifest=dict(attemptId=str(uuid.uuid4()),sourceBytes=len(original),partBytes=len(chunks[0]),
                  sourceChecksum=sha,contentType='application/octet-stream')
    def upload_part(session,n):
        chunk=chunks[n-1]
        req=urllib.request.Request(b+root+'/uploads/'+session+'/parts/'+str(n),method='PUT',
                                   headers={**owner,'X-Part-SHA256':hashlib.sha256(chunk).hexdigest(),'Content-Type':'application/octet-stream'},data=chunk)
        with probe.client.open(req,timeout=45) as response:
            assert response.status==204
    def public_b_ready():
        # Allow Docker DNS to expire the departed upstream before a non-idempotent HTTP method.
        time.sleep(6)
        wait(lambda:probe.request(b+root+'/access?action=WRITE',headers=owner,expect=(204,502,503))[0],204)
    try:
        state('stop',two)
        public_b_ready()
        session=fields(b+root+'/uploads?key='+key,'POST',manifest,priority)['sessionId']
        for part in (1,2):
            upload_part(session,part)
        state('start',two)
        wait(lambda:subprocess.check_output(['docker','inspect','-f','{{.State.Running}}',two],text=True).strip(),'true')
        state('stop',one)
        public_b_ready()
        saved=fields(b+root+'/uploads/'+session)
        assert [p['number'] for p in saved['parts']]==[1,2]
        upload_part(session,3)
        receipt=fields(b+root+'/uploads/'+session+'/complete','POST')
        revision=uuid.UUID(receipt['revisionId'])
        assert receipt['operationId']==operation and receipt['status']=='SUCCEEDED'
    finally:
        state('start',one)
        state('start',two)
    assert sql(f"SELECT count(*) FROM object_revision WHERE bucket_id='{bucket}'")=='1'
    storage_class=uuid.uuid4()
    sql(f"""BEGIN;
        INSERT INTO storage_class VALUES ('{storage_class}','only-c-{storage_class}');
        INSERT INTO storage_class_version VALUES ('{storage_class}',1,1,1,'C',true);
        COMMIT;""")
    fields(center+root+'/storage-class?key='+key,'PUT',dict(expectedRevision=str(revision),classId=str(storage_class)),accepted=(200,202,204))
    wait(lambda:sql(f"SELECT string_agg(region_id,',') FROM object_representation WHERE revision_id='{revision}' AND state='READY'"),'C')
    code,headers,data=probe.request(c+root+'/object?key='+key+'&refresh=true',headers=owner)
    if headers['X-Profile']=='GZIP':
        import gzip
        data=gzip.decompress(data)
    assert headers['X-Revision-Id']==str(revision) and hashlib.sha256(data).hexdigest()==sha
    repo=Path(__file__).resolve().parents[2]
    fixture=repo/'apps/admin-console/e2e'
    cp=subprocess.check_output([str(repo/'gradlew'),'-q','-I',str(fixture/'sdk.gradle'),
            ':libraries:storage-client-sdk:consoleSmokeClasspath'],cwd=repo,text=True).strip().splitlines()[-1]
    with tempfile.TemporaryDirectory() as temporary:
        target=Path(temporary)/'download.bin'
        target.write_bytes(b'previous destination')
        result=subprocess.check_output(['java','--class-path',cp,str(fixture/'ConsoleSdkObject.java'),'download',
            str(Path(__file__).parent/'.local/tls.pem'),str(bucket),key,str(target)],
            cwd=repo,env={**os.environ,'CONSOLE_E2E_ACCESS':owner['Authorization'][7:]},text=True)
        assert result.strip()==str(revision) and hashlib.sha256(target.read_bytes()).hexdigest()==sha
    print(f'PASS: B1 acknowledged two parts; B2 sent only {len(chunks[2])} remaining bytes; one revision moved B -> C; SHA-256 verified.')

if __name__=='__main__':
    main()
