#!/usr/bin/env python3
"""Run bounded read-only k6 inside the cluster, so traffic actually crosses its Service."""
import argparse,json,subprocess,re
from pathlib import Path
p=argparse.ArgumentParser();p.add_argument('mode',choices=['health','rate-limit']);p.add_argument('--suffix',default='');args=p.parse_args()
if not re.fullmatch(r'(?:-[a-z0-9]{1,12})?',args.suffix):raise SystemExit('Invalid job suffix')
root=Path(__file__).resolve().parents[2]
def apply(obj):subprocess.run(['kubectl','apply','-f','-'],input=json.dumps(obj).encode(),check=True)
cm={'apiVersion':'v1','kind':'ConfigMap','metadata':{'name':'gateway-verification-load','namespace':'payflow2'},'data':{'load.js':(root/'tests/performance/gateway-kubernetes.js').read_text()}}
apply(cm)
volumes=[{'name':'script','configMap':{'name':'gateway-verification-load'}}];mounts=[{'name':'script','mountPath':'/script','readOnly':True}];env=[{'name':'MODE','value':args.mode}]
if args.mode=='rate-limit':
    token=(root/'.local-private/verification-token').read_text().strip()
    # Secret only through stdin; not embedded in command arguments, source or logs.
    secret_name='verification-load-token'+args.suffix
    secret={'apiVersion':'v1','kind':'Secret','metadata':{'name':secret_name,'namespace':'payflow2'},'type':'Opaque','stringData':{'token':token}}
    subprocess.run(['kubectl','create','-f','-'],input=json.dumps(secret).encode(),check=True)
    volumes.append({'name':'auth','secret':{'secretName':secret_name,'defaultMode':0o440}});mounts.append({'name':'auth','mountPath':'/auth','readOnly':True})
    pods=json.loads(subprocess.check_output(['kubectl','-n','payflow','get','pods','-l','app.kubernetes.io/name=api-gateway','-o','json']))['items']
    ready=[x['metadata']['name'] for x in pods if any(c['type']=='Ready' and c['status']=='True' for c in x['status'].get('conditions',[]))]
    env.append({'name':'EXPECTED_PODS','value':','.join(ready)})
container={'name':'k6','image':'grafana/k6:2.4.0','args':['run','/script/load.js'],'env':env,'volumeMounts':mounts,'resources':{'requests':{'cpu':'100m','memory':'64Mi'},'limits':{'cpu':'1','memory':'256Mi'}},'securityContext':{'allowPrivilegeEscalation':False,'readOnlyRootFilesystem':True,'capabilities':{'drop':['ALL']}}}
job={'apiVersion':'batch/v1','kind':'Job','metadata':{'name':'gateway-'+args.mode+'-verification'+args.suffix,'namespace':'payflow2'},'spec':{'backoffLimit':0,'activeDeadlineSeconds':240,'template':{'spec':{'restartPolicy':'Never','automountServiceAccountToken':False,'securityContext':{'runAsNonRoot':True,'runAsUser':12345,'runAsGroup':12345,'fsGroup':12345},'containers':[container],'volumes':volumes}}}}
subprocess.run(['kubectl','create','-f','-'],input=json.dumps(job).encode(),check=True)
