# 24 — Milestone 5C: the one approved payment audited

Audited 2026-11-16 using read-only SQL, Kubernetes logs/health and Kafka group describe.
The user submitted exactly one approved NGN 10 payment through Postman and reported
its initial PENDING status. Codex sent no payment POST, replay, Kafka produce/fetch,
financial write or credential/token request during this audit.

**Observed final outcome: SUCCESSFUL, one Processor result, one POSTED capture journal,
two lines, NGN 10 debit = NGN 10 credit. No duplicate persisted outcome found.**

## Payment identity and observed transition

| Field | Value |
| --- | --- |
| Payment ID | 8810ac87-1143-4c9d-a100-8b42f319c577 |
| Merchant | MER-DEV-MEMBERSHIP-001 |
| Reference | K8S-E2E-20261116-001 |
| Amount/currency | 10.00 NGN |
| Initial state | PENDING, reported by user from Postman |
| Final state | SUCCESSFUL, directly observed in payments and Processor/Ledger records |

No live intermediate poll or status-history row was captured. Initial PENDING is
supported by the user response and PaymentCreationService source; final SUCCESSFUL
is SQL evidence. PaymentResultService atomically applies a matching result with its
receipt; the receipt timestamp is not a separate payment status-history timestamp.
The audited request contains no DECLINE keyword; AuthorizationSimulator source
therefore selects SUCCESSFUL for this reference without an external payment provider.

## Observed timeline — UTC on 2026-11-16

| Stage | Persisted timestamp | Evidence |
| --- | --- | --- |
| Payment + idempotency + initiated outbox created | 15:05:49.418172 | Same timestamp, same payment identity |
| Payment outbox marked PUBLISHED | 15:05:50.841485 | Initiated event acknowledged before publisher saves status |
| Processor result + result outbox created | 15:05:51.482734 | SUCCESSFUL, failure_reason null |
| Processor outbox marked PUBLISHED | 15:05:52.628904 | Processed event published |
| Payment result receipt recorded | 15:05:53.119274 | Matching processed payload event ID |
| Ledger receipt recorded | 15:05:55.406071 | Matching processed payload event ID |
| Capture journal/lines posted | 15:05:55.484466 | One POSTED journal, both lines same timestamp |

Elapsed from payment created_at to Payment receipt: about 3.701102s; to Ledger
posted_at: about 6.066294s. These are database/application timestamps, not measured
HTTP latency or exact Kafka arrival/transaction commit times. Nanosecond payload
instants are rounded/truncated to PostgreSQL microseconds according to each existing
implementation. Per-database REPEATABLE READ READ ONLY snapshots were taken separately;
there is no cross-database global snapshot.

## Event and record correlation

| Artifact | Observed ID/status |
| --- | --- |
| Idempotency record | 9bb4295e-780c-43b4-aa58-ae06e90b2736 |
| Payment initiated outbox row AND payload eventId | a58227bc-d2bc-425b-b5fa-0ca750500c80 / PUBLISHED |
| Processor result row | 5ac93fc1-cbc2-4510-b6a2-0b20dc65f814 / SUCCESSFUL |
| Processor input event_id | a58227bc-d2bc-425b-b5fa-0ca750500c80 |
| Processor result outbox ROW ID | 448f7345-1082-49fd-b932-1e2328e46ae7 / PUBLISHED |
| Processed PAYLOAD eventId | 7487738d-12d5-4b82-83fc-c5a67d5a0d9d |
| Payment result receipt event_id | 7487738d-12d5-4b82-83fc-c5a67d5a0d9d |
| Ledger receipt event_id | 7487738d-12d5-4b82-83fc-c5a67d5a0d9d |
| Journal ID | b2260744-e76c-44aa-b808-61a110f12bff |
| Journal source_event_id | 7487738d-12d5-4b82-83fc-c5a67d5a0d9d |

The Processor outbox row/header ID differs from its payload business event ID by
existing design. It is the payload ID that must match Payment/Ledger receipts and
journal source_event_id. The audit explicitly checked that distinction.

All selected artifacts agree on payment ID, merchant, reference, amount and currency.
One idempotency record has a nonempty key and 64-character request-hash shape; the
merchant/key pair count is one. Actual key/hash values were not exported. Hash
shape is not a recomputation of the original request hash. User-reported unique
reference is backed by merchant/reference count one. No HTTP idempotency replay
was sent merely to test uniqueness.

## Accounting and duplicate checks

| Account | Name | Entry | Amount |
| --- | --- | --- | --- |
| 1001 | Payment Provider Clearing | DEBIT | NGN 10.00 |
| 2001 | Merchant Payable | CREDIT | NGN 10.00 |

One PAYMENT_CAPTURE journal with status POSTED and currency NGN; exactly two
journal_lines. Debit total 10.00, credit total 10.00, signed difference 0.00.
This matches Ledger PaymentProcessedService's SUCCESSFUL rule and JournalPostingService.
No FAILED result or missing stage was observed.

Read-only cardinality assertions passed: one payment, one idempotency record (and
one merchant/key identity), one initiated outbox, one Processor result, one result
outbox, one Payment receipt, one Ledger receipt, one journal by payment ID and one
by merchant/reference. Exactly one correct debit and credit line. This proves no
duplicate persisted processing/journals for this payment at inspection time; it
does not prove Kafka never delivered a duplicate. No replay/failure injection was
performed, and no global exactly-once guarantee is inferred.

## Kubernetes execution, health and preservation

All five Deployments desired/ready 1/1; all five Pods Running/Ready, zero restarts.
ps -axo pid,comm matched zero executable /java processes. The Pods and assignment
logs below show Kubernetes workers were active before payment creation; no host
publisher was available in the audit snapshot. Host absence was also confirmed
before original activation. Historical absence at every instant is not a separate
host process trace, but all observed execution evidence points to Kubernetes.

| Workload | Pod | IP | Created UTC |
| --- | --- | --- | --- |
| Gateway | api-gateway-cbf754474-65884 | 10.244.0.16 | 13:23:32 |
| Merchant | merchant-service-c8d796cf4-lqj7r | 10.244.0.9 | 13:19:39 |
| Ledger | ledger-service-846bb4d958-lxcxx | 10.244.0.11 | 13:20:45 |
| Processor | transaction-processor-5f9bf988c5-b6b4s | 10.244.0.13 | 13:21:21 |
| Payment | payment-service-c7ff68c68-jqt88 | 10.244.0.15 | 13:21:55 |

HTTP health from Gateway Pod: Gateway, Merchant, Payment and Ledger each 200;
Keycloak JWKS 200. Processor has no HTTP endpoint; partition assignment/lag and
successful persisted result prove worker activity instead. No probes/Service added.

Application PostgreSQL e2bae529b2cf remains healthy, StartedAt 11:53:07.143156594Z;
Kafka 63bd41febbf5 running, StartedAt 11:53:07.141993844Z;
identity DB 40cdca77a409 healthy, StartedAt 12:59:52.194171919Z;
Keycloak 9d85be22cb43 running, StartedAt 13:00:07.808862384Z.
These match the previous milestone. No dependencies restarted/recreated.

No suitable private human bearer token was loaded by Codex, and no authenticated
GET was attempted here. The user can read this exact payment using existing private
Postman authentication at http://localhost:18080/api/v1/payments/8810ac87-1143-4c9d-a100-8b42f319c577.
SQL SUCCESSFUL is not presented as an authenticated API response.

## Kafka groups and log evidence

Read-only describe commands show all three groups have one live consumer identity,
three assigned partitions, lag zero on all nine rows. Consumer addresses are bridge/
Docker-facing addresses, not Pod IPs, so do not infer host-Java execution from them.

| Group/topic | Partition 0 current/end | Partition 1 current/end | Partition 2 current/end |
| --- | --- | --- | --- |
| transaction-processor-group / payment-events | 7/7 | 3/3 | 5/5 |
| payment-service-group / payment-processed | 6/6 | 3/3 | 4/4 |
| ledger-service-group / payment-processed | 6/6 | 3/3 | 4/4 |

Compared with chapter 23, partition 1 advanced once on initiated topic and once
on processed topic for both result consumers. This is consistent with the one new
event at each stage; group snapshots alone do not identify a specific Kafka record.
No Kafka record was fetched or consumed by this audit to map offsets to payment ID.
Normal running consumers may commit offsets; no manual offset mutation occurred.

Inspected Kubernetes logs for all five applications since 15:05:40Z. Safe filtered
inspection found zero payment/reference/event-ID matching lines and zero warning/
error/exception lines in that window. The success path does not log each payment;
therefore there is no per-payment success log to quote. Durable IDs/timestamps
above supply correlation. No log entries were invented to fill that observability gap.
Full startup/assignment log inspection additionally found existing reassignments
at about 14:36:43 and 14:55:27, before the payment, with zero Pod restarts; current
assignments and lag are healthy. No cause for historical rebalances is asserted.

Actual selected Kubernetes startup/assignment lines:

```text
2026-11-16T13:22:15.604438305Z 2026-11-16T13:22:15.604Z  INFO 1 --- [payment-service] [           main] c.i.p.payment.PaymentServiceApplication  : Started PaymentServiceApplication in 17.483 seconds (process running for 19.204)
2026-11-16T13:22:17.207381430Z 2026-11-16T13:22:17.206Z  INFO 1 --- [payment-service] [ntainer#0-0-C-1] o.s.k.l.KafkaMessageListenerContainer    : payment-service-group: partitions assigned: [payment-processed-0, payment-processed-1, payment-processed-2]
2026-11-16T13:21:37.844406176Z 2026-11-16T13:21:37.843Z  INFO 1 --- [transaction-processor] [           main] c.i.p.p.TransactionProcessorApplication  : Started TransactionProcessorApplication in 14.656 seconds (process running for 15.683)
2026-11-16T13:21:39.578941427Z 2026-11-16T13:21:39.578Z  INFO 1 --- [transaction-processor] [ntainer#0-0-C-1] o.s.k.l.KafkaMessageListenerContainer    : transaction-processor-group: partitions assigned: [payment-events-0, payment-events-1, payment-events-2]
2026-11-16T14:36:42.887856916Z 2026-11-16T14:36:42.887Z  INFO 1 --- [transaction-processor] [ntainer#0-0-C-1] o.s.k.l.KafkaMessageListenerContainer    : transaction-processor-group: partitions assigned: [payment-events-0, payment-events-1, payment-events-2]
2026-11-16T14:55:26.703124083Z 2026-11-16T14:55:26.702Z  INFO 1 --- [transaction-processor] [ntainer#0-0-C-1] o.s.k.l.KafkaMessageListenerContainer    : transaction-processor-group: partitions assigned: [payment-events-0, payment-events-1, payment-events-2]
2026-11-16T13:21:02.699695215Z 2026-11-16T13:21:02.699Z  INFO 1 --- [ledger-service] [           main] c.i.p.ledger.LedgerServiceApplication    : Started LedgerServiceApplication in 15.597 seconds (process running for 16.664)
2026-11-16T13:21:03.302130840Z 2026-11-16T13:21:03.301Z  INFO 1 --- [ledger-service] [processed-0-C-1] o.s.k.l.KafkaMessageListenerContainer    : ledger-service-group: partitions assigned: [payment-processed-0, payment-processed-1, payment-processed-2]
2026-11-16T14:36:43.020917500Z 2026-11-16T14:36:43.020Z  INFO 1 --- [ledger-service] [processed-0-C-1] o.s.k.l.KafkaMessageListenerContainer    : ledger-service-group: partitions assigned: [payment-processed-0, payment-processed-1, payment-processed-2]
2026-11-16T14:55:26.837841000Z 2026-11-16T14:55:26.837Z  INFO 1 --- [ledger-service] [processed-0-C-1] o.s.k.l.KafkaMessageListenerContainer    : ledger-service-group: partitions assigned: [payment-processed-0, payment-processed-1, payment-processed-2]
```

## Executed queries and commands

Each DB session used existing container-local libpq identity (from POSTGRES_USER
inside the running container) and psql -X -qAt -v ON_ERROR_STOP=1. No password was
printed or put into command arguments. Query execution was restricted by:

```sql
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;
-- SELECT queries below, results converted to json_agg(row_to_json(q))
COMMIT;
```

These are the exact inner SELECT queries actually executed (not hypothetical).
Descriptions and actual idempotency key/hash are intentionally excluded from output.

### payflow_payment

```sql
-- payment
SELECT id,merchant_id,reference,amount,currency,status,created_at FROM payments WHERE id='8810ac87-1143-4c9d-a100-8b42f319c577'::uuid;

-- idempotency
SELECT id,payment_id,merchant_id,created_at,length(idempotency_key)>0 AS key_present,length(request_hash)=64 AS hash_shape_valid,
(SELECT count(*) FROM idempotency_records x WHERE x.merchant_id=i.merchant_id AND x.idempotency_key=i.idempotency_key) AS same_key_count
FROM idempotency_records i WHERE payment_id='8810ac87-1143-4c9d-a100-8b42f319c577'::uuid;

-- outbox
SELECT id,aggregate_id,event_type,status,created_at,published_at,payload::jsonb - 'description' AS payload FROM outbox_events WHERE aggregate_id='8810ac87-1143-4c9d-a100-8b42f319c577'::uuid;

-- receipt
SELECT event_id,payment_id,processed_at FROM processed_payment_events WHERE payment_id='8810ac87-1143-4c9d-a100-8b42f319c577'::uuid;

-- reference_count
SELECT count(*) AS count FROM payments WHERE (merchant_id,reference)=(SELECT merchant_id,reference FROM payments WHERE id='8810ac87-1143-4c9d-a100-8b42f319c577'::uuid);

```

### payflow_processor

```sql
-- result
SELECT id,event_id,payment_id,merchant_id,reference,amount,currency,status,failure_reason,processed_at FROM processed_payments WHERE payment_id='8810ac87-1143-4c9d-a100-8b42f319c577'::uuid;

-- outbox
SELECT id,aggregate_id,event_type,status,created_at,published_at,payload::jsonb AS payload FROM outbox_events WHERE aggregate_id='8810ac87-1143-4c9d-a100-8b42f319c577'::uuid;

```

### payflow_ledger

```sql
-- receipt
SELECT event_id,payment_id,merchant_id,reference,amount,currency,status,failure_reason,processed_at,recorded_at FROM processed_payment_events WHERE payment_id='8810ac87-1143-4c9d-a100-8b42f319c577'::uuid;

-- journals
SELECT id,payment_id,source_event_id,merchant_id,transaction_reference,journal_type,status,currency,created_at,posted_at FROM journals WHERE payment_id='8810ac87-1143-4c9d-a100-8b42f319c577'::uuid;

-- lines
SELECT l.id,l.journal_id,a.account_code,a.name,l.entry_type,l.amount,a.currency,l.created_at FROM journal_lines l JOIN journals j ON j.id=l.journal_id JOIN ledger_accounts a ON a.id=l.ledger_account_id WHERE j.payment_id='8810ac87-1143-4c9d-a100-8b42f319c577'::uuid ORDER BY a.account_code;

-- balance
SELECT j.id,j.currency,count(l.id) AS lines,sum(CASE WHEN l.entry_type='DEBIT' THEN l.amount ELSE 0 END) AS debits,sum(CASE WHEN l.entry_type='CREDIT' THEN l.amount ELSE 0 END) AS credits,sum(CASE WHEN l.entry_type='DEBIT' THEN l.amount ELSE -l.amount END) AS difference FROM journals j JOIN journal_lines l ON l.journal_id=j.id WHERE j.payment_id='8810ac87-1143-4c9d-a100-8b42f319c577'::uuid GROUP BY j.id,j.currency;

-- reference_count
SELECT count(*) AS count FROM journals WHERE merchant_id='MER-DEV-MEMBERSHIP-001' AND transaction_reference='K8S-E2E-20261116-001';

```

Other actual command forms:

```sh
ps -axo pid,comm
kubectl --context docker-desktop -n payflow get deployments -o json
kubectl --context docker-desktop -n payflow get pods -o json
kubectl --context docker-desktop -n payflow logs deployment/<service> --since-time=2026-11-16T15:05:40Z --timestamps=true
kubectl --context docker-desktop -n payflow logs deployment/<service> --timestamps=true
docker exec payflow-kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka:29092 --describe --group <group>
kubectl --context docker-desktop -n payflow exec deployment/api-gateway -- curl -fsS --max-time 5 -o /dev/null -w '%{http_code}' <health-or-JWKS-URL>
```

Raw logs were captured privately, filtered for credential-bearing patterns, and only
safe selected lines/counts displayed. Temporary sanitized evidence/query files live
under /tmp; no credential/token export or populated Secret dump was created.
No Java tests were rerun for this read-only live audit. Assertions on record identity,
amounts, event IDs, cardinalities, publication states and accounting totals all passed.

## End-to-end flow and troubleshooting notes

User Postman reports PENDING -> Gateway forwards to Kubernetes Payment -> Payment
persists payment/idempotency/initiated outbox atomically -> publisher sends
PaymentInitiated to payment-events -> Kubernetes Processor deduplicates initiated
payload ID, simulates success and atomically stores result/result outbox -> publisher
sends PaymentProcessed to payment-processed -> independent Kubernetes Payment result
consumer marks SUCCESSFUL with receipt, while Ledger records same payload event ID
and posts the balanced capture journal. Journal appears about 6.07s after creation.

If a future payment stalls, inspect its exact outbox status and broker/group lag;
if result is published but Payment remains PENDING, inspect result consumer receipt
and errors; if Ledger missing, inspect its receipt/validation and accounting accounts.
Compare payload event IDs rather than assuming Processor outbox row ID is business
identity. Do not replay/create another payment, delete outboxes, reset offsets or edit
financial rows as a diagnostic shortcut. Those troubleshooting steps were not needed
for this payment. No stage was missing or failed in the observed durable chain.

## Files changed, meaningful diff and review boundary

Modified only this chapter and docs/learning-notes/README.md. Replaced the prior
preflight/pending-ID text with actual SUCCESSFUL audit results, exact IDs/timeline,
executed queries, accounting/duplicate assertions, Kafka/log evidence and limitations.
Index now identifies this as audited rather than awaiting payment ID. Operational
YAML, Java, database records, Kafka topics/offsets and private credentials were not
edited by the audit. No HTTP payment POST, Kafka produce/fetch, new Pod, restart,
commit or push. Existing uncommitted work preserved. git diff --check passed.
Stop for milestone review; no HPA or next milestone started.

## Complete selected SQL results

```json
{
  "payflow_payment": {
    "payment": [
      {
        "id": "8810ac87-1143-4c9d-a100-8b42f319c577",
        "merchant_id": "MER-DEV-MEMBERSHIP-001",
        "reference": "K8S-E2E-20261116-001",
        "amount": 10.0,
        "currency": "NGN",
        "status": "SUCCESSFUL",
        "created_at": "2026-11-16T15:05:49.418172+00:00"
      }
    ],
    "idempotency": [
      {
        "id": "9bb4295e-780c-43b4-aa58-ae06e90b2736",
        "payment_id": "8810ac87-1143-4c9d-a100-8b42f319c577",
        "merchant_id": "MER-DEV-MEMBERSHIP-001",
        "created_at": "2026-11-16T15:05:49.418172+00:00",
        "key_present": true,
        "hash_shape_valid": true,
        "same_key_count": 1
      }
    ],
    "outbox": [
      {
        "id": "a58227bc-d2bc-425b-b5fa-0ca750500c80",
        "aggregate_id": "8810ac87-1143-4c9d-a100-8b42f319c577",
        "event_type": "PaymentInitiated",
        "status": "PUBLISHED",
        "created_at": "2026-11-16T15:05:49.418172+00:00",
        "published_at": "2026-11-16T15:05:50.841485+00:00",
        "payload": {
          "amount": 10,
          "eventId": "a58227bc-d2bc-425b-b5fa-0ca750500c80",
          "currency": "NGN",
          "paymentId": "8810ac87-1143-4c9d-a100-8b42f319c577",
          "reference": "K8S-E2E-20261116-001",
          "merchantId": "MER-DEV-MEMBERSHIP-001",
          "occurredAt": "2026-11-16T15:05:49.418171638Z"
        }
      }
    ],
    "receipt": [
      {
        "event_id": "7487738d-12d5-4b82-83fc-c5a67d5a0d9d",
        "payment_id": "8810ac87-1143-4c9d-a100-8b42f319c577",
        "processed_at": "2026-11-16T15:05:53.119274+00:00"
      }
    ],
    "reference_count": [
      {
        "count": 1
      }
    ]
  },
  "payflow_processor": {
    "result": [
      {
        "id": "5ac93fc1-cbc2-4510-b6a2-0b20dc65f814",
        "event_id": "a58227bc-d2bc-425b-b5fa-0ca750500c80",
        "payment_id": "8810ac87-1143-4c9d-a100-8b42f319c577",
        "merchant_id": "MER-DEV-MEMBERSHIP-001",
        "reference": "K8S-E2E-20261116-001",
        "amount": 10.0,
        "currency": "NGN",
        "status": "SUCCESSFUL",
        "failure_reason": null,
        "processed_at": "2026-11-16T15:05:51.482734+00:00"
      }
    ],
    "outbox": [
      {
        "id": "448f7345-1082-49fd-b932-1e2328e46ae7",
        "aggregate_id": "8810ac87-1143-4c9d-a100-8b42f319c577",
        "event_type": "PaymentProcessed",
        "status": "PUBLISHED",
        "created_at": "2026-11-16T15:05:51.482734+00:00",
        "published_at": "2026-11-16T15:05:52.628904+00:00",
        "payload": {
          "amount": 10,
          "status": "SUCCESSFUL",
          "eventId": "7487738d-12d5-4b82-83fc-c5a67d5a0d9d",
          "currency": "NGN",
          "paymentId": "8810ac87-1143-4c9d-a100-8b42f319c577",
          "reference": "K8S-E2E-20261116-001",
          "merchantId": "MER-DEV-MEMBERSHIP-001",
          "processedAt": "2026-11-16T15:05:51.482734083Z",
          "failureReason": null
        }
      }
    ]
  },
  "payflow_ledger": {
    "receipt": [
      {
        "event_id": "7487738d-12d5-4b82-83fc-c5a67d5a0d9d",
        "payment_id": "8810ac87-1143-4c9d-a100-8b42f319c577",
        "merchant_id": "MER-DEV-MEMBERSHIP-001",
        "reference": "K8S-E2E-20261116-001",
        "amount": 10.0,
        "currency": "NGN",
        "status": "SUCCESSFUL",
        "failure_reason": null,
        "processed_at": "2026-11-16T15:05:51.482734+00:00",
        "recorded_at": "2026-11-16T15:05:55.406071+00:00"
      }
    ],
    "journals": [
      {
        "id": "b2260744-e76c-44aa-b808-61a110f12bff",
        "payment_id": "8810ac87-1143-4c9d-a100-8b42f319c577",
        "source_event_id": "7487738d-12d5-4b82-83fc-c5a67d5a0d9d",
        "merchant_id": "MER-DEV-MEMBERSHIP-001",
        "transaction_reference": "K8S-E2E-20261116-001",
        "journal_type": "PAYMENT_CAPTURE",
        "status": "POSTED",
        "currency": "NGN",
        "created_at": "2026-11-16T15:05:55.484466+00:00",
        "posted_at": "2026-11-16T15:05:55.484466+00:00"
      }
    ],
    "lines": [
      {
        "id": "0d751be2-52b1-4cce-a8ac-8345ba461e10",
        "journal_id": "b2260744-e76c-44aa-b808-61a110f12bff",
        "account_code": "1001",
        "name": "Payment Provider Clearing",
        "entry_type": "DEBIT",
        "amount": 10.0,
        "currency": "NGN",
        "created_at": "2026-11-16T15:05:55.484466+00:00"
      },
      {
        "id": "e6906b82-d93d-40b9-a80e-63817cd18140",
        "journal_id": "b2260744-e76c-44aa-b808-61a110f12bff",
        "account_code": "2001",
        "name": "Merchant Payable",
        "entry_type": "CREDIT",
        "amount": 10.0,
        "currency": "NGN",
        "created_at": "2026-11-16T15:05:55.484466+00:00"
      }
    ],
    "balance": [
      {
        "id": "b2260744-e76c-44aa-b808-61a110f12bff",
        "currency": "NGN",
        "lines": 2,
        "debits": 10.0,
        "credits": 10.0,
        "difference": 0.0
      }
    ],
    "reference_count": [
      {
        "count": 1
      }
    ]
  }
}
```
