#!/usr/bin/env python3
"""Bounded read-only HPA/CPU observations; never scale workloads directly."""
import json,subprocess,time,datetime,argparse
from pathlib import Path
root=Path(__file__).resolve().parents[2];out=root/'docs/testing/evidence/kubernetes-hpa.json';out.parent.mkdir(parents=True,exist_ok=True)
parser=argparse.ArgumentParser();parser.add_argument("--samples",type=int,default=44);args=parser.parse_args()
observed=json.loads(out.read_text()) if out.exists() else []
for _ in range(args.samples):
    hpa=json.loads(subprocess.check_output(['kubectl','-n','payflow','get','hpa','api-gateway','-o','json']))
    deploy=json.loads(subprocess.check_output(['kubectl','-n','payflow','get','deployment','api-gateway','-o','json']))
    pods=json.loads(subprocess.check_output(['kubectl','-n','payflow','get','pods','-l','app.kubernetes.io/name=api-gateway','-o','json']))['items']
    cpu=subprocess.run(['kubectl','-n','payflow','top','pods','-l','app.kubernetes.io/name=api-gateway','--no-headers'],capture_output=True,text=True)
    observed.append({'time':datetime.datetime.now(datetime.timezone.utc).isoformat(),'currentReplicas':hpa.get('status',{}).get('currentReplicas'),'desiredReplicas':hpa.get('status',{}).get('desiredReplicas'),'metrics':hpa.get('status',{}).get('currentMetrics',[]),'readyReplicas':deploy.get('status',{}).get('readyReplicas',0),'pods':[x['metadata']['name'] for x in pods],'podCpuAndMemory':cpu.stdout.strip().splitlines()})
    out.write_text(json.dumps(observed,indent=2)+'\n')
    print('HPA sample',len(observed),'replicas',observed[-1]['currentReplicas'],'desired',observed[-1]['desiredReplicas'],flush=True)
    time.sleep(15)
