#!/usr/bin/env python3
"""Add isolated local wallet credentials/realm; preserve existing resources. Values never printed."""
from pathlib import Path
import base64,json,secrets,subprocess,tempfile,urllib.request,urllib.parse,urllib.error,os
root=Path(__file__).resolve().parents[2];os.chdir(root)
private=root/'.local-private';private.mkdir(mode=0o700,exist_ok=True)
file=private/'kubernetes-integration.json'
if file.exists():cfg=json.loads(file.read_text())
else:
 cfg={'database-username':'payflow_wallet','database-password':secrets.token_urlsafe(32),'grafana-user':'observer','grafana-password':secrets.token_urlsafe(32),'verification-password':secrets.token_urlsafe(32)}
 fd=os.open(file,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
 with os.fdopen(fd,'w') as f:json.dump(cfg,f)
old={}
for line in (root/'.env.keycloak.local').read_text().splitlines():
 if '=' in line and not line.startswith('#'):
  k,v=line.split('=',1);old[k]=v.strip().strip('\"\'')
base='http://localhost:8180'
def request(path,body=None,token=None,method=None):
 data=json.dumps(body).encode() if body is not None else None
 headers={'Content-Type':'application/json'}
 if token:headers['Authorization']='Bearer '+token
 with urllib.request.urlopen(urllib.request.Request(base+path,data=data,headers=headers,method=method),timeout=20) as r:
  b=r.read();return json.loads(b) if b else None
data=urllib.parse.urlencode({'grant_type':'password','client_id':'admin-cli','username':old['KEYCLOAK_ADMIN_USERNAME'],'password':old['KEYCLOAK_ADMIN_PASSWORD']}).encode()
with urllib.request.urlopen(urllib.request.Request(base+'/realms/master/protocol/openid-connect/token',data=data),timeout=15) as r:admin=json.load(r)['access_token']
try:request('/realms/payflow2/.well-known/openid-configuration');print('Existing payflow2 realm preserved')
except urllib.error.HTTPError as e:
 if e.code!=404:raise
 request('/admin/realms',json.loads((root/'infra/keycloak/payflow2-realm.json').read_text()),admin);print('Created additive payflow2 realm; existing payflow realm unchanged')
clients=request('/admin/realms/payflow2/clients?clientId=payflow-observability',token=admin)
cfg['metrics-client-secret']=request('/admin/realms/payflow2/clients/'+clients[0]['id']+'/client-secret',token=admin)['value']
username='payflow-verification@example.test'
users=request('/admin/realms/payflow2/users?username='+urllib.parse.quote(username),token=admin)
if not users:
 request('/admin/realms/payflow2/users',{'username':username,'email':username,'firstName':'Local','lastName':'Verification','enabled':True,'credentials':[{'type':'password','temporary':False,'value':cfg['verification-password']}]},admin)
 users=request('/admin/realms/payflow2/users?username='+urllib.parse.quote(username),token=admin)
 role=request('/admin/realms/payflow2/roles/ADMIN',token=admin)
 request('/admin/realms/payflow2/users/'+users[0]['id']+'/role-mappings/realm',[role],admin)
 print('Created dedicated local verification user with explicit ADMIN role in new realm')
with tempfile.NamedTemporaryFile(mode='w',dir=private,prefix='.integration-',delete=False) as f:
 os.chmod(f.name,0o600);json.dump(cfg,f);temporary=f.name
os.replace(temporary,file)
subprocess.run(['kubectl','create','namespace','payflow2','--dry-run=client','-o','json'],stdout=subprocess.PIPE,check=True)
namespace={'apiVersion':'v1','kind':'Namespace','metadata':{'name':'payflow2'}}
subprocess.run(['kubectl','apply','-f','-'],input=json.dumps(namespace).encode(),check=True)
secret={'apiVersion':'v1','kind':'Secret','metadata':{'name':'wallet-runtime','namespace':'payflow2'},'type':'Opaque','stringData':{k:cfg[k] for k in ['database-username','database-password']}}
# create only if absent; never overwrite a running database credential.
r=subprocess.run(['kubectl','get','secret','wallet-runtime','-n','payflow2','--ignore-not-found','-o','name'],stdout=subprocess.PIPE,check=True)
if not r.stdout.strip():subprocess.run(['kubectl','create','-f','-'],input=json.dumps(secret).encode(),check=True)
else:
 existing=json.loads(subprocess.check_output(['kubectl','get','secret','wallet-runtime','-n','payflow2','-o','json']))['data']
 if any(not secrets.compare_digest(base64.b64decode(existing.get(k,'')).decode(),cfg[k]) for k in ['database-username','database-password']):
  raise SystemExit('Existing wallet-runtime Secret differs from private configuration; no credential was overwritten')
obs={'apiVersion':'v1','kind':'Secret','metadata':{'name':'observability-runtime','namespace':'payflow2'},'type':'Opaque','stringData':{k:cfg[k] for k in ['metrics-client-secret','grafana-user','grafana-password']}}
r=subprocess.run(['kubectl','get','secret','observability-runtime','-n','payflow2','--ignore-not-found','-o','name'],stdout=subprocess.PIPE,check=True)
if not r.stdout.strip():subprocess.run(['kubectl','create','-f','-'],input=json.dumps(obs).encode(),check=True)
else:
 existing=json.loads(subprocess.check_output(['kubectl','get','secret','observability-runtime','-n','payflow2','-o','json']))['data']
 if any(not secrets.compare_digest(base64.b64decode(existing.get(k,'')).decode(),cfg[k]) for k in ['metrics-client-secret','grafana-user','grafana-password']):
  raise SystemExit('Existing observability-runtime Secret differs from private configuration; no credential was overwritten')
print('Private configuration stored mode0600; Kubernetes Secret values sent via stdin only')
