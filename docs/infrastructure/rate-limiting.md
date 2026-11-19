# Distributed rate limiting

Shared traffic-support provides two Redis token-bucket boundaries: pre-security
socket remote IP and post-security authenticated JWT subject. The bucket is scoped
by service, so Gateway and wallet do not accidentally charge the same shared bucket
twice. Identity material is hashed. Forwarded headers are ignored; a trusted-proxy
allowlist must be explicitly designed before using external client forwarding.

Read and mutation budgets differ (defaults 100 and 10 requests/minute). Redis TIME
and Lua ensure multiple replicas cannot independently grant the full limit.
Rejection is HTTP429 with Retry-After. Redis failure is HTTP503, fail closed.
Health probes bypass limits; error metrics use bounded boundary labels. Login
belongs to Keycloak, whose imported realm enables brute-force protection; Gateway
does not expose a custom password/login endpoint or claim Redis-limited Keycloak login.

Wallet enables limiting by default. Existing Gateway defaults off for compatibility;
new local env template enables it with Redis6380. The local Kubernetes Gateway
uses the independent `payflow2` Redis instance. Tests use real Redis and
concurrent callers, including independent filters and forged forwarding headers.
The bounded k6 rate-limit mode expects 200/429; 503 remains an error. An initial
local run recorded seven 503 responses; the repeat after timeout/resource changes
had no failed requests. See the test report for actual latency and limitations.
