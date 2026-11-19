# Redis use and failure policy

Redis supplies token buckets and Guardian velocity counters; PostgreSQL remains
the authority for accounts, journals, idempotency and risk decisions. Keys use
service/boundary and hashed identity or internal customer ID and rule version;
raw tokens are never keys. Atomic Lua operations coordinate replicas and set bounded
expiry. No wallet balance is cached in Redis.

The local Kubernetes Redis is intentionally ephemeral and uses `noeviction` so
memory exhaustion fails controls rather than silently evicting counters. The local
Gateway and wallet use 1-second command/connect timeouts; the application default
is 500 ms. Redis outage makes request limiting return 503 and Guardian record REVIEW.
Lettuce uses its shared connection rather than an unbounded application pool.

The optional shared recovery marker quarantines traffic for at least 3600 seconds
following lost state, covering the maximum configurable Guardian velocity window.
The first request starts the timer atomically; traffic remains unavailable until it
expires. It is enabled in the running local Kubernetes Gateway and wallet; tests and a
post-rollout rate-limit check passed. Do not seed the marker after a restart or flush to
avoid the delay. This protects full state loss, not selective deletion or tampering.
Local Redis is a single isolated instance and does not provide production HA,
authentication, TLS, protection from privileged writers, or Redis Cluster hash-slot
support for this multi-key script. Production must address those constraints explicitly.
