#!/usr/bin/env python3
"""Create only the local TEST provider Secret using a private file and stdin."""
import argparse,json,os,re,stat,subprocess
from pathlib import Path
p=argparse.ArgumentParser(description=__doc__);p.add_argument('--env-file',required=True);args=p.parse_args()
file=Path(args.env_file).resolve()
if not file.is_file() or stat.S_IMODE(file.stat().st_mode)&0o077:raise SystemExit('A private mode-0600 TEST credential file is required')
values={}
for line in file.read_text().splitlines():
 if not line.strip() or line.lstrip().startswith('#'):continue
 key,sep,value=line.partition('=')
 if not sep or not re.fullmatch('[A-Z][A-Z0-9_]*',key.strip()):raise SystemExit('Invalid private configuration line')
 value=value.strip()
 if len(value)>1 and value[0]==value[-1] and value[0] in ('\"',"'"):value=value[1:-1]
 values[key.strip()]=value
key=values.get('PAYSTACK_TEST_SECRET_KEY','');signing=values.get('PAYSTACK_WEBHOOK_SIGNING_SECRET','');integration=values.get('PAYSTACK_INTEGRATION_ID','')
legacy=values.get('PAYSTACK_LEGACY_WEBHOOK_ENABLED','false').lower()
if not re.fullmatch(r'sk_test_[A-Za-z0-9]{16,}',key):raise SystemExit('A valid-format Paystack TEST key is required; live keys are refused')
if legacy not in ('true','false'):raise SystemExit('Legacy webhook setting must be true or false')
if (signing and not re.fullmatch(r'whsec_[!-~]{16,}',signing)) or (not signing and legacy!='true'):raise SystemExit('A webhook signing secret is required unless test legacy verification is explicitly enabled')
if not re.fullmatch(r'[0-9]{1,20}',integration):raise SystemExit('A numeric Paystack test integration ID is required')
result=subprocess.run(['kubectl','-n','payflow2','get','secret','wallet-provider-test','--ignore-not-found','-o','name'],capture_output=True,check=True)
if result.stdout.strip():raise SystemExit('Secret already exists; do not overwrite existing provider credentials')
secret={'apiVersion':'v1','kind':'Secret','metadata':{'name':'wallet-provider-test','namespace':'payflow2'},'type':'Opaque','stringData':{'secret-key':key,'signing-secret':signing,'integration-id':integration,'legacy-webhook-enabled':legacy}}
result=subprocess.run(['kubectl','create','-f','-'],input=json.dumps(secret).encode(),capture_output=True)
if result.returncode:raise SystemExit('Secret creation failed; no credential values were printed')
print('Created wallet-provider-test Secret; credential values were not printed')
