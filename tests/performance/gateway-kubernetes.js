import http from 'k6/http';
import {check} from 'k6';
import {Counter} from 'k6/metrics';
const base='http://api-gateway.payflow.svc.cluster.local:8080';
const mode=__ENV.MODE || 'health';
const instances=new Counter('payflow_instance_requests');
const limited=new Counter('payflow_rate_limited');
const accepted=new Counter('payflow_read_accepted');
const token=mode==='rate-limit' ? open('/auth/token').trim() : '';
if(mode==='rate-limit') http.setResponseCallback(http.expectedStatuses(200,429));
const thresholds={http_req_failed:['rate<0.01'],checks:['rate>0.99']};
if(mode==='rate-limit') {
  thresholds.payflow_rate_limited=['count>0'];thresholds.payflow_read_accepted=['count>0','count<=110'];
  for(const pod of (__ENV.EXPECTED_PODS||'').split(',').filter(Boolean)) thresholds[`payflow_instance_requests{instance:${pod}}`]=['count>0'];
}
export const options={
  noConnectionReuse:true,discardResponseBodies:true,
  summaryTrendStats:['avg','min','med','max','p(95)','p(99)'],thresholds,
  scenarios:mode==='rate-limit'
    ? {read:{executor:'shared-iterations',vus:10,iterations:200,maxDuration:'15s'}}
    : {health:{executor:'ramping-arrival-rate',startRate:100,timeUnit:'1s',preAllocatedVUs:10,maxVUs:40,stages:[{target:300,duration:'30s'},{target:600,duration:'90s'},{target:0,duration:'10s'}],gracefulStop:'5s'}}
};
export default function() {
  const path=mode==='rate-limit'?'/api/v1/platform/wallets':'/actuator/health/liveness';
  const response=http.get(base+path,{headers:token?{Authorization:`Bearer ${token}`}:{},timeout:'3s'});
  const pod=response.headers['X-Payflow-Instance'] || response.headers['X-PayFlow-Instance'] || 'unknown';
  instances.add(1,{instance:pod});
  if(response.status===429) limited.add(1);
  if(mode==='rate-limit' && response.status===200) accepted.add(1);
  check(response,{'expected response':r=>mode==='rate-limit'?[200,429].includes(r.status):r.status===200});
}
export function handleSummary(data) {
  return {stdout:'PAYFLOW_K6_SUMMARY '+JSON.stringify({mode,metrics:data.metrics,state:data.state})+'\n'};
}
