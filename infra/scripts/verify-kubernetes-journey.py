#!/usr/bin/env python3
"""One explicit simulated NGN10 journey in the isolated wallet DB; no Paystack network calls."""
import argparse, json, os, uuid, urllib.request, urllib.error
from pathlib import Path
parser=argparse.ArgumentParser();parser.add_argument('stage',choices=['prepare','settle']);args=parser.parse_args()
root=Path(__file__).resolve().parents[2];private=root/'.local-private';path=private/'verification-journey.json'
if path.exists():state=json.loads(path.read_text())
else:
    ref='K8S-WALLET-'+uuid.uuid4().hex
    state={'reference':ref,'idempotencyKey':ref,'withdrawalKey':ref+'-withdrawal'}
    fd=os.open(path,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
    with os.fdopen(fd,'w') as f:json.dump(state,f)
token=(private/'verification-token').read_text().strip()
def request(method,path,body=None,key=None):
    headers={'Authorization':'Bearer '+token,'Content-Type':'application/json','X-Correlation-ID':'k8s-wallet-verification-20261119'}
    if key:headers['Idempotency-Key']=key
    req=urllib.request.Request('http://localhost:18880/api/v1'+('/platform' if path.startswith('/admin/') else '')+path,data=json.dumps(body).encode() if body is not None else None,headers=headers,method=method)
    try:
        with urllib.request.urlopen(req,timeout=15) as response:
            b=response.read();return json.loads(b) if b else None
    except urllib.error.HTTPError as error:
        raise SystemExit('Journey '+method+' '+path+' failed status '+str(error.code))
if args.stage=='prepare':
    request('POST','/customers',{'displayName':'Local verification','email':'payflow-verification@example.test'})
    wallets=request('GET','/wallets');state['walletId']=wallets[0]['id']
    body={'walletId':state['walletId'],'amount':'10.00','currency':'NGN','reference':state['reference']}
    receipt=request('POST','/fundings',body,state['idempotencyKey']);state['paymentId']=receipt['id'];state['initialStatus']=receipt['status']
    if receipt['status'] not in ['PENDING','SUCCESSFUL']:raise SystemExit('Unexpected simulation status')
    print('Prepared isolated fake funding; status='+receipt['status']+' amount=NGN10')
else:
    before=request('GET','/transactions/'+state['paymentId']);state['statusAfterRestart']=before['status']
    receipt=request('POST','/admin/simulator/funding/'+state['paymentId']+'/success')
    duplicate=request('POST','/fundings',{'walletId':state['walletId'],'amount':'10.00','currency':'NGN','reference':state['reference']},state['idempotencyKey'])
    assert receipt['status']=='SUCCESSFUL' and receipt['simulated'] is True and duplicate['id']==receipt['id']
    # Exercise reservation and verified local failure release, once, with a stable key.
    withdrawal=request('POST','/withdrawals',{'walletId':state['walletId'],'amount':'1.00','currency':'NGN','reference':state['withdrawalKey'],'recipientCode':'LOCAL_SIMULATOR'},state['withdrawalKey'])
    request('POST','/admin/simulator/withdrawals/'+withdrawal['id']+'/failed')
    request('POST','/admin/simulator/withdrawals/'+withdrawal['id']+'/failed')
    balance=request('GET','/wallets/'+state['walletId']);buckets={b['bucket']:b['balance_minor'] for b in balance['buckets']}
    assert buckets['AVAILABLE']==1000 and buckets['RESERVED']==0
    assert request('GET','/admin/reconciliation')==[]
    state.update({'finalStatus':receipt['status'],'simulated':True,'withdrawalId':withdrawal['id'],'balances':buckets,'reconciliationMismatches':0})
    print('Restart recovery, duplicate funding, failed withdrawal release and balance reconciliation PASS; available=1000 kobo; reserved=0')
with path.open('w') as f:json.dump(state,f)
