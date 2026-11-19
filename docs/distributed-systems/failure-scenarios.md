# Failure scenarios

| Failure | Behavior / recovery |
|---|---|
| PostgreSQL unavailable | Financial transaction fails, no partial posting; readiness excludes service; restore database, inspect durable intent before retry |
| Kafka unavailable | Already committed wallet effects remain durable; outbox retries, do not manually repeat transfer |
| Redis unavailable | Gateway/wallet limiter 503; Guardian REVIEW, never bypass required controls |
| Provider timeout | UNKNOWN/pending intent; verify existing reference, no blind initialization POST retry |
| Duplicate webhook | Signature plus provider verification; terminal row lock / unique journal prevents double credit |
| Consumer crash after commit | Redelivery handled by durable business-event deduplication in existing consumers |
| Wallet crash during transfer | Single database transaction rolls back or commits balanced effect; retry original key |
| Publisher crash after ack | Event may duplicate; consumer deduplication required |
| Opposite concurrent transfers | Sorted account locks; real PostgreSQL test checks bounded completion |
| Competing withdrawals | Locked available balance cannot go negative; only affordable reservations succeed |
| Reversal after recipient spends | Fails without inventing funds; requires explicit dispute workflow |
| Fake provider restart | Simulated pending state is durable in the isolated wallet DB; Pod restart recovery and one credit were verified |
| Lost Kafka broker container | Existing tmp logdir is unsafe; do not recreate, plan approved backup/migration separately |

No fault experiment was performed against the user's live dependency containers.
Fault/recovery tests use isolated disposable databases/brokers/Redis/mock HTTP.
Cross-service production bank settlement, multi-region partitions and process-kill
campaigns remain operational verification work; do not interpret mocked provider
responses as settlement evidence.
