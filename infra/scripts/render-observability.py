#!/usr/bin/env python3
"""Render reviewable Kubernetes JSON (also valid YAML), with no embedded credentials."""
import json
from pathlib import Path
root=Path(__file__).resolve().parents[2]
ns='payflow2'
items=[]
def resource(kind,name,spec=None,**extra):
    obj={'apiVersion':'apps/v1' if kind=='Deployment' else 'v1','kind':kind,'metadata':{'name':name,'namespace':ns},**extra}
    if spec is not None:obj['spec']=spec
    items.append(obj);return obj
resource('ServiceAccount','metrics-discovery')
items.append({'apiVersion':'rbac.authorization.k8s.io/v1','kind':'ClusterRole','metadata':{'name':'payflow2-metrics-discovery'},'rules':[{'apiGroups':[''],'resources':['pods'],'verbs':['get','list','watch']}]})
for namespace in ['payflow','payflow2']:
    items.append({'apiVersion':'rbac.authorization.k8s.io/v1','kind':'RoleBinding','metadata':{'name':'payflow2-metrics-discovery','namespace':namespace},'subjects':[{'kind':'ServiceAccount','name':'metrics-discovery','namespace':ns}],'roleRef':{'kind':'ClusterRole','name':'payflow2-metrics-discovery','apiGroup':'rbac.authorization.k8s.io'}})
def config(name,files):resource('ConfigMap',name,data={key:(root/path).read_text() for key,path in files.items()})
config('metrics-config',{'prometheus.yml':'infra/observability/kubernetes-prometheus.yml','refresh.py':'infra/observability/kubernetes-token-refresh.py'})
config('grafana-config',{'datasources.yml':'infra/observability/kubernetes-datasources.yml','dashboards.yml':'infra/observability/grafana-dashboards.yml','payflow.json':'infra/observability/payflow-dashboard.json'})
config('jaeger-config',{'config.yml':'infra/observability/jaeger.yml'})
secure={'allowPrivilegeEscalation':False,'readOnlyRootFilesystem':True,'capabilities':{'drop':['ALL']}}
def container(name,image,ports,mem='256Mi'):
    return {'name':name,'image':image,'ports':[{'name':label,'containerPort':port} for label,port in ports.items()], 'resources':{'requests':{'cpu':'25m','memory':'48Mi'},'limits':{'cpu':'500m','memory':mem}},'securityContext':secure}
def deploy(name,containers,volumes,sa=None):
    pod={'securityContext':{'runAsUser':10001,'runAsGroup':10001,'runAsNonRoot':True,'fsGroup':10001,'seccompProfile':{'type':'RuntimeDefault'}},'automountServiceAccountToken':bool(sa),'containers':containers,'volumes':volumes}
    if sa:pod['serviceAccountName']=sa
    resource('Deployment',name,{'replicas':1,'selector':{'matchLabels':{'app':name}},'template':{'metadata':{'labels':{'app':name}},'spec':pod}})
def service(name,ports):resource('Service',name,{'selector':{'app':name},'ports':[{'name':label,'port':port,'targetPort':port} for label,port in ports.items()]})
prom=container('prometheus','prom/prometheus:v3.16.0',{'http':9090})
prom['args']=['--config.file=/config/prometheus.yml','--storage.tsdb.path=/data','--storage.tsdb.retention.time=3h']
prom['volumeMounts']=[{'name':'config','mountPath':'/config','readOnly':True},{'name':'data','mountPath':'/data'},{'name':'tokens','mountPath':'/tokens','readOnly':True}]
prom['readinessProbe']={'httpGet':{'path':'/-/ready','port':9090},'periodSeconds':5,'timeoutSeconds':3}
refresh=container('token-refresh','python:3.13-alpine',{},'48Mi');refresh['command']=['python','/config/refresh.py'];refresh['env']=[{'name':'METRICS_CLIENT_SECRET','valueFrom':{'secretKeyRef':{'name':'observability-runtime','key':'metrics-client-secret'}}}];refresh['volumeMounts']=[{'name':'config','mountPath':'/config','readOnly':True},{'name':'tokens','mountPath':'/tokens'}]
deploy('prometheus',[prom,refresh],[{'name':'config','configMap':{'name':'metrics-config'}},{'name':'data','emptyDir':{'sizeLimit':'256Mi'}},{'name':'tokens','emptyDir':{'medium':'Memory','sizeLimit':'1Mi'}}],'metrics-discovery');service('prometheus',{'http':9090})
grafana=container('grafana','grafana/grafana:13.3.1',{'http':3000},'768Mi')
grafana['env']=[{'name':'GF_SECURITY_ADMIN_USER','valueFrom':{'secretKeyRef':{'name':'observability-runtime','key':'grafana-user'}}},{'name':'GF_SECURITY_ADMIN_PASSWORD','valueFrom':{'secretKeyRef':{'name':'observability-runtime','key':'grafana-password'}}},{'name':'GF_USERS_ALLOW_SIGN_UP','value':'false'},{'name':'GF_PLUGINS_PREINSTALL_DISABLED','value':'true'},{'name':'GF_PLUGINS_PREINSTALL_AUTO_UPDATE','value':'false'}]
grafana['volumeMounts']=[{'name':'config','mountPath':'/etc/grafana/provisioning/datasources/payflow.yml','subPath':'datasources.yml','readOnly':True},{'name':'config','mountPath':'/etc/grafana/provisioning/dashboards/payflow.yml','subPath':'dashboards.yml','readOnly':True},{'name':'config','mountPath':'/var/lib/grafana/dashboards/payflow.json','subPath':'payflow.json','readOnly':True},{'name':'data','mountPath':'/var/lib/grafana'}]
grafana['volumeMounts'].append({'name':'tmp','mountPath':'/tmp'})
grafana['readinessProbe']={'httpGet':{'path':'/api/health','port':3000},'periodSeconds':5,'timeoutSeconds':3}
deploy('grafana',[grafana],[{'name':'config','configMap':{'name':'grafana-config'}},{'name':'data','emptyDir':{'sizeLimit':'256Mi'}},{'name':'tmp','emptyDir':{'sizeLimit':'32Mi'}}]);service('grafana',{'http':3000})
jaeger=container('jaeger','jaegertracing/jaeger:2.23.0',{'query':16686,'otlp':4318},'256Mi');jaeger['args']=['--config','/config/config.yml'];jaeger['volumeMounts']=[{'name':'config','mountPath':'/config','readOnly':True}];jaeger['readinessProbe']={'tcpSocket':{'port':16686},'periodSeconds':5}
deploy('jaeger',[jaeger],[{'name':'config','configMap':{'name':'jaeger-config'}}]);service('jaeger',{'query':16686,'otlp':4318})
kafka=container('kafka-exporter','danielqsj/kafka-exporter:v1.11.0',{'http':9308},'96Mi');kafka['args']=['--kafka.server=kafka.payflow.svc.cluster.local:29092','--kafka.version=4.0.0'];kafka['readinessProbe']={'httpGet':{'path':'/metrics','port':9308},'periodSeconds':15,'timeoutSeconds':8}
deploy('kafka-exporter',[kafka],[]);service('kafka-exporter',{'http':9308})
(root/'infra/kubernetes/observability/observability.yaml').write_text(json.dumps({'apiVersion':'v1','kind':'List','items':items},indent=2)+'\n')
print('Rendered',len(items),'non-secret observability resources')
