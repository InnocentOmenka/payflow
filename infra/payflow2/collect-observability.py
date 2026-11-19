#!/usr/bin/env python3
"""Record only selected nonsecret metrics and trace topology; omit headers and trace tags."""
import base64,json,urllib.request,urllib.parse,subprocess,datetime,re,os
from pathlib import Path
root=Path(__file__).resolve().parents[2]
prom=os.getenv('PROMETHEUS_URL','http://localhost:19091');grafana=os.getenv('GRAFANA_URL','http://localhost:13001');jaeger=os.getenv('JAEGER_URL','http://localhost:16687')
cfg=json.loads((root/'.local-private/kubernetes-integration.json').read_text())
def get(url,headers=None):
    with urllib.request.urlopen(urllib.request.Request(url,headers=headers or {}),timeout=15) as r:return json.load(r)
queries=['up','count(up{job="gateway"}==1)','hikaricp_connections_active','hikaricp_connections_max','sum by(consumergroup)(kafka_consumergroup_lag)','payflow_wallet_outbox_pending','payflow_wallet_reconciliation_mismatches','payflow_wallet_funding_unresolved','payflow_risk_decisions_total','process_cpu_usage']
report={'time':datetime.datetime.now(datetime.timezone.utc).isoformat(),'metrics':{}}
for query in queries:
    report['metrics'][query]=get(prom+'/api/v1/query?'+urllib.parse.urlencode({'query':query}))['data']['result']
report['targets']=[{'job':x['labels'].get('job'),'pod':x['labels'].get('pod'),'health':x['health'],'hasError':bool(x.get('lastError'))} for x in get(prom+'/api/v1/targets')['data']['activeTargets']]
headers={'Authorization':'Basic '+base64.b64encode((cfg['grafana-user']+':'+cfg['grafana-password']).encode()).decode()}
report['grafanaHealth']=get(grafana+'/api/health')
dashboard=get(grafana+'/api/dashboards/uid/payflow2',headers)
report['dashboard']={'uid':dashboard['dashboard']['uid'],'title':dashboard['dashboard']['title'],'panels':len(dashboard['dashboard']['panels'])}
report['datasourceHealth']=get(grafana+'/api/datasources/uid/payflow-prometheus/health',headers)
report['traceServices']=get(jaeger+'/api/v3/services').get('services',[])
now=datetime.datetime.now(datetime.timezone.utc)
params={'query.service_name':'wallet-service','query.start_time_min':(now-datetime.timedelta(hours=4)).isoformat().replace('+00:00','Z'),'query.start_time_max':now.isoformat().replace('+00:00','Z'),'query.search_depth':'100'}
raw=urllib.request.urlopen(jaeger+'/api/v3/traces?'+urllib.parse.urlencode(params),timeout=15).read().decode()
decoder=json.JSONDecoder();chunks=[]
while raw.strip():
    raw=raw.lstrip();chunk,offset=decoder.raw_decode(raw);chunks.append(chunk);raw=raw[offset:]
by_trace={}
for chunk in chunks:
    for resource in chunk.get('result',{}).get('resourceSpans',[]):
        attrs=resource.get('resource',{}).get('attributes',[])
        service=next((x.get('value',{}).get('stringValue','') for x in attrs if x.get('key')=='service.name'),'unknown')
        for group in resource.get('scopeSpans',[]):
            for span in group.get('spans',[]):
                trace=span.get('traceId','');name=span.get('name','')
                # Do not persist arbitrary HTTP attributes, request headers, URLs or account identifiers.
                safe_name='GET /api/v1/platform/wallets' if name=='GET /api/v1/platform/wallets' else '<other>'
                by_trace.setdefault(trace,[]).append({'spanID':span.get('spanId'),'parentSpanID':span.get('parentSpanId'),'service':service,'operation':safe_name})
report['distributedTraces']=[{'traceID':trace,'spans':spans} for trace,spans in by_trace.items() if {'api-gateway','wallet-service'}.issubset({x['service'] for x in spans})][:3]
report['structuredLogSamples']={}
for namespace,app in [('payflow','api-gateway'),('payflow2','wallet-service')]:
    lines=subprocess.check_output(['kubectl','-n',namespace,'logs','deployment/'+app,'--tail=150'],text=True)
    samples=[]
    for line in lines.splitlines():
        try:entry=json.loads(line)
        except ValueError:continue
        if entry.get('message','').startswith(('Started ','Tomcat started','Completed initialization')):
            samples.append({k:v for k,v in entry.items() if k in ['@timestamp','message','logger_name','level','traceId','spanId','trace_id','span_id']})
    report['structuredLogSamples'][app]=samples[:4]
(root/'docs/testing/evidence/observability.json').write_text(json.dumps(report,indent=2)+'\n')
print('Prometheus target health:',[(x['job'],x['health']) for x in report['targets']])
print('Grafana database:',report['grafanaHealth'].get('database'),'dashboard panels:',report['dashboard']['panels'])
print('Trace services:',report['traceServices'],'cross-service trace count:',len(report['distributedTraces']))
