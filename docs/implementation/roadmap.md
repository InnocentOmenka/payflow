# PayFlow 2.0 execution roadmap

The user authorized the final backend integration, local deployment and verified
non-force push. Preserve earlier uncommitted changes and all live infrastructure/data.

M0 audit/baseline -> M1 customer identity/profile -> M2 wallet accounting -> M3 Paystack
funding -> M4 transfers/merchant obligations/withdrawals -> M5 deterministic Guardian
-> M6 outbox/Redis reliability -> M7 authorization/rate limits/Gateway -> M8 observability,
local infra/CI -> M9 isolated integration/concurrency/failure tests -> M10 evidence/docs.

Use one additional wallet-service with customer, wallet, accounting, funding, transfer,
risk modules. Its PostgreSQL transaction owns balances and postings together. Reuse
Gateway, merchant catalog, legacy payments/ledger and notification contracts without
reassigning existing data. Redis is non-authoritative. New database migrations are
additive; never apply to existing databases automatically. Default provider simulator
cannot masquerade as real Paystack. Real test-mode calls require external credentials;
these do not block deterministic fake-provider tests.

Each milestone compiles/tests, records evidence and continues. Failed tests are fixed
or explicitly classified external with reproduction; no feature marked verified from
code inspection alone. No production deployment, force push or real-money calls. Preserve the pre-existing
user-owned Git index and exclude unrelated work from any authorized commit.
