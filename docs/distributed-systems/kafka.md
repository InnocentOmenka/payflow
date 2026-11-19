# Kafka delivery and recovery

Existing contracts/topics are retained: payment-events (initiation), payment-processed
(result), merchant-webhook-config, and their existing bounded retry/DLT policies.
Payment, Ledger and Notification consume in independent groups, acknowledge only
after durable processing, and deduplicate business event IDs. See existing service
consumer configuration and integration tests for exact group/DLT names.

Payment and Processor outbox publishers now claim pending rows using transactional
`FOR UPDATE SKIP LOCKED`, keeping the lock through broker acknowledgement and
published marking. Their existing live deployments remain singleton; no rollout
or scale change was performed. Merchant's existing publisher policy is unchanged;
retain its single-publisher operational restriction until separately reviewed.

Wallet uses `payflow.wallet.events.v1` with schemaVersion=1, UUID eventId,
aggregate/transaction identifiers, status, amountMinor/currency, time and correlation/
trace fields. RiskDecision events carry decisionId, ruleVersion, reasonCodes,
decision, occurredAt and correlation/trace fields instead of financial amounts.
Additive optional fields are v1-compatible; incompatible changes require a new
schema/topic version. Kafka partition key is aggregate UUID. Earlier unpublished sequence
blocks later events of that aggregate; failed aggregates do not stop unrelated ones.
No topic is created in the existing broker. Provision a reviewed topic explicitly
before enabling WALLET_OUTBOX_ENABLED; publisher is OFF by default.

All publication is at least once. Crash after Kafka acknowledgement and before
DB commit can duplicate an event; producer idempotence does not make end-to-end
financial effects exactly once. Consumers must deduplicate durable eventId and
validate schemaVersion/required fields. New wallet events are notifications of
already-committed accounting, never commands to re-post money. No new authoritative
wallet consumer or fabricated exactly-once claim is introduced.

Outbox attempts and next-attempt times are durable. A poison aggregate stays blocked
rather than being silently discarded; alert on age/attempts and repair via approved
operations. Existing consumer tests cover poison records, failed DLT publication,
duplicates and commit/ack recovery. Wallet's real Kafka fixture verifies sequence,
publication and no normal resend; process-kill-after-ack remains a documented window.

Read-only operational checks: `kafka-consumer-groups --bootstrap-server kafka:29092
--all-groups --describe`; inspect state/members without consuming or resetting offsets.
Never replay production financial events without understanding consumer deduplication.
The Docker Desktop Kafka bridge is additive and must not recreate the broker.
The pre-existing active `/tmp/kafka-logs` persistence limitation remains unresolved.
