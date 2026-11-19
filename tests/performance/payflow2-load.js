import http from 'k6/http';
import { check, sleep } from 'k6';
const base = __ENV.PAYFLOW_BASE_URL || 'http://127.0.0.1:8087';
if (!/^http:\/\/(localhost|127\.0\.0\.1)(:\d+)?$/.test(base)) throw new Error('This fixture script permits loopback test services only');
const token = __ENV.PAYFLOW_TOKEN_FILE ? open(__ENV.PAYFLOW_TOKEN_FILE).trim() : '';
const mode = __ENV.PAYFLOW_MODE || 'health';
if (mode === 'rate-limit') http.setResponseCallback(http.expectedStatuses(200, 429));
const vus = Number(__ENV.PAYFLOW_VUS || 2);
if (!Number.isInteger(vus) || vus < 1 || vus > 10) throw new Error('VUs must be 1..10');
const duration = __ENV.PAYFLOW_DURATION || '10s';
if (!['5s', '10s', '30s'].includes(duration)) throw new Error('Bounded durations only');
if (mode !== 'health' && !token) throw new Error('Private fixture token file required');
if (mode === 'transfers' && (__ENV.ALLOW_FINANCIAL_TESTS !== 'true' || __ENV.PAYFLOW_DATASET !== 'ephemeral')) throw new Error('Transfers require explicit isolated-fixture opt-in');
export const options = { vus, duration, summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)'], thresholds: { http_req_failed: ['rate<0.01'], checks: ['rate>0.99'] }, discardResponseBodies: true };
export default function () {
  const params = { headers: token ? { Authorization: `Bearer ${token}` } : {}, timeout: '3s', redirects: 0 };
  let response;
  if (mode === 'health') response = http.get(`${base}/actuator/health`, params);
  else if (mode === 'read') {
    response = http.get(`${base}/api/v1/platform/wallets/${__ENV.PAYFLOW_WALLET_ID}`, params);
    check(response, { 'wallet read 200': r => r.status === 200 });
    response = http.get(`${base}/api/v1/platform/transactions?page=0&size=20`, params);
  } else if (mode === 'risk') response = http.get(`${base}/api/v1/platform/admin/risk-decisions`, params);
  else if (mode === 'rate-limit') {
    response = http.get(`${base}/api/v1/platform/wallets`, params);
    check(response, { 'bounded response': r => [200,429].includes(r.status) }); sleep(0.2); return;
  } else if (mode === 'transfers') {
    const reference = `fixture-${__VU}-${__ITER}-${Date.now()}`;
    params.headers['Content-Type'] = 'application/json'; params.headers['Idempotency-Key'] = reference;
    response = http.post(`${base}/api/v1/platform/transfers`, JSON.stringify({ sourceWallet: __ENV.PAYFLOW_SOURCE_WALLET, destinationWallet: __ENV.PAYFLOW_DESTINATION_WALLET, amount: '0.01', currency: 'NGN', reference }), params);
  } else throw new Error('Unknown fixture scenario');
  check(response, { 'expected 200': r => r.status === 200 }); sleep(0.2);
}
