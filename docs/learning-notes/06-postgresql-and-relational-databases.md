# 06 — PostgreSQL, service ownership, constraints, and Liquibase

## What and why

Payment/accounting records need exact decimal amounts, relational constraints, and transactions. PostgreSQL supplies them. Liquibase records ordered schema changes so tests and deployments reproduce the same schema; Hibernate `ddl-auto: validate` checks mappings instead of inventing production schema. This is the engineering rationale supported by the design, not a recovered transcript of a database-selection meeting.

## Database-per-service in one local server

Local PostgreSQL is one Compose server with separate service databases. This is logical ownership, not physical isolation or independently restricted production database roles. Do not use cross-database joins or foreign keys between microservices. Kafka carries cross-service facts.

| Database | Tables | Migration source |
| --- | --- | --- |
| `payflow_payment` | `payments`, `idempotency_records`, `outbox_events`, `processed_payment_events` | Payment changes 001–004 |
| `payflow_processor` | `processed_payments`, `outbox_events` | Processor 001 |
| `payflow_ledger` | `ledger_accounts`, `journals`, `journal_lines`, `processed_payment_events` | Ledger changes 001–005 |
| `payflow_merchant` | `merchants`, `merchant_webhooks`, `merchant_webhook_secrets`, `merchant_config_outbox`, `merchant_memberships`, `merchant_membership_audit` | Merchant changes 001–005 |
| `payflow_notification` | `notifications`, `notification_attempts`, `merchant_webhook_projection`, `merchant_configuration_receipts` | Notification changes 001–002; local 002 previously unapplied |

Each `db.changelog-master.yaml` under the service's `src/main/resources/db/changelog/` includes its own migration files. Liquibase's `databasechangelog` records applied changesets; it does not prove background application processing.

## Constraints are the last concurrency boundary


Source: [services/payment-service/src/main/resources/db/changelog/changes/001-create-payments-table.yaml](../../services/payment-service/src/main/resources/db/changelog/changes/001-create-payments-table.yaml) (lines 57–61; excerpt).

<!-- excerpt: services/payment-service/src/main/resources/db/changelog/changes/001-create-payments-table.yaml:57:61 -->
```yaml
        - addUniqueConstraint:
            tableName: payments
            columnNames: merchant_id, reference
            constraintName: uk_payments_merchant_reference

```


The merchant/reference pair is unique. Idempotency separately constrains merchant/key and links the existing payment. A SELECT-before-INSERT check improves errors but cannot prevent racing inserts; the database unique constraint is authoritative. Payment's `merchant_id` is a readable business ID. Membership's `merchant_uuid` is a local FK to Merchant's UUID, not the Payment column.


Source: [services/merchant-service/src/main/resources/db/changelog/changes/004-create-merchant-memberships.yaml](../../services/merchant-service/src/main/resources/db/changelog/changes/004-create-merchant-memberships.yaml) (lines 22–26; excerpt).

<!-- excerpt: services/merchant-service/src/main/resources/db/changelog/changes/004-create-merchant-memberships.yaml:22:26 -->
```sql
                CONSTRAINT fk_memberships_merchant FOREIGN KEY (merchant_uuid) REFERENCES merchants(id),
                CONSTRAINT uk_memberships_principal UNIQUE (issuer, subject),
                CONSTRAINT chk_memberships_issuer CHECK (issuer ~ '[^[:space:]]'),
                CONSTRAINT chk_memberships_subject CHECK (subject ~ '[^[:space:]]'),
                CONSTRAINT chk_memberships_role CHECK (role IN ('MERCHANT_ADMIN', 'MERCHANT_OPERATOR')),
```


Opaque issuer/subject identity uses exact comparison and C collation. Global principal uniqueness means one bound merchant per issuer/subject under the current schema, including revoked bindings. This is not a many-merchant user model.

`NUMERIC(19,2)` is used for Payment/Ledger money; Processor stores amount with four decimal places. JPA `BigDecimal` does not automatically enforce all range/scale rules at the HTTP boundary. `TIMESTAMP WITH TIME ZONE` and Java Instant represent time consistently, with application/database microsecond handling where required.

## Transactions and isolation

Atomicity means payment/idempotency/outbox commit together or not at all. Consistency includes unique/FK/check constraints. Isolation governs competing transactions; durability concerns committed records and underlying storage. Row locks serialize protected updates; optimistic versions reject stale requests. Neither creates a transaction spanning Kafka and PostgreSQL or all service databases.

Indexes accelerate known predicates but cost write/storage work. Existing constraints/indexes support merchant-reference lookup, merchant-key replay, pending outbox polling, journal identity, and membership lookup. Use `EXPLAIN` to assess queries; avoid `EXPLAIN ANALYZE` on modifying statements during an audit.

## Reproduce a safe read

```sh
docker exec -i payflow-postgres psql -X -U payflow_user -d payflow_payment \
  -v ON_ERROR_STOP=1 <<'SQL'
BEGIN READ ONLY;
SELECT id, merchant_id, reference, amount, currency, status
FROM payments WHERE id='bd1ac6cb-f0c1-479e-a861-e72a0413c5ef';
SELECT id FROM databasechangelog ORDER BY orderexecuted;
COMMIT;
SQL
```

This uses the previously verified local container/role and an existing development payment; it was not executed in this recovery. No password is embedded. Never reset tables to reproduce learning tests; Testcontainers creates separate disposable databases.

## Lessons and limits

Liquibase migrations may execute on application startup. Before a future Kubernetes handover, compare applied history and obtain approval for any migration, rather than assuming startup is read-only. Membership audit triggers reject ordinary UPDATE/DELETE/TRUNCATE but are not tamper-proof against privileged owners. Runtime/migration privilege separation and retention/backups remain production work. See [JPA](07-jpa-hibernate-and-spring-data.md) and [payments](08-payments-transactions-and-idempotency.md).

## Exact migration source index

### payment-service

- [services/payment-service/src/main/resources/db/changelog/changes/001-create-payments-table.yaml](../../services/payment-service/src/main/resources/db/changelog/changes/001-create-payments-table.yaml)
- [services/payment-service/src/main/resources/db/changelog/changes/002-create-idempotency-records-table.yaml](../../services/payment-service/src/main/resources/db/changelog/changes/002-create-idempotency-records-table.yaml)
- [services/payment-service/src/main/resources/db/changelog/changes/003-create-outbox-events-table.yaml](../../services/payment-service/src/main/resources/db/changelog/changes/003-create-outbox-events-table.yaml)
- [services/payment-service/src/main/resources/db/changelog/changes/004-create-processed-payment-events-table.yaml](../../services/payment-service/src/main/resources/db/changelog/changes/004-create-processed-payment-events-table.yaml)
- [services/payment-service/src/main/resources/db/changelog/db.changelog-master.yaml](../../services/payment-service/src/main/resources/db/changelog/db.changelog-master.yaml)

### transaction-processor

- [services/transaction-processor/src/main/resources/db/changelog/001-create-processor-tables.yaml](../../services/transaction-processor/src/main/resources/db/changelog/001-create-processor-tables.yaml)
- [services/transaction-processor/src/main/resources/db/changelog/db.changelog-master.yaml](../../services/transaction-processor/src/main/resources/db/changelog/db.changelog-master.yaml)

### ledger-service

- [services/ledger-service/src/main/resources/db/changelog/changes/001-create-ledger-accounts-table.yaml](../../services/ledger-service/src/main/resources/db/changelog/changes/001-create-ledger-accounts-table.yaml)
- [services/ledger-service/src/main/resources/db/changelog/changes/002-seed-chart-of-accounts.yaml](../../services/ledger-service/src/main/resources/db/changelog/changes/002-seed-chart-of-accounts.yaml)
- [services/ledger-service/src/main/resources/db/changelog/changes/003-create-journals-table.yaml](../../services/ledger-service/src/main/resources/db/changelog/changes/003-create-journals-table.yaml)
- [services/ledger-service/src/main/resources/db/changelog/changes/004-create-journal-lines-table.yaml](../../services/ledger-service/src/main/resources/db/changelog/changes/004-create-journal-lines-table.yaml)
- [services/ledger-service/src/main/resources/db/changelog/changes/005-create-processed-payment-events-table.yaml](../../services/ledger-service/src/main/resources/db/changelog/changes/005-create-processed-payment-events-table.yaml)
- [services/ledger-service/src/main/resources/db/changelog/db.changelog-master.yaml](../../services/ledger-service/src/main/resources/db/changelog/db.changelog-master.yaml)

### merchant-service

- [services/merchant-service/src/main/resources/db/changelog/changes/001-create-merchants.yaml](../../services/merchant-service/src/main/resources/db/changelog/changes/001-create-merchants.yaml)
- [services/merchant-service/src/main/resources/db/changelog/changes/002-create-webhook-configuration.yaml](../../services/merchant-service/src/main/resources/db/changelog/changes/002-create-webhook-configuration.yaml)
- [services/merchant-service/src/main/resources/db/changelog/changes/003-create-webhook-secrets-outbox.yaml](../../services/merchant-service/src/main/resources/db/changelog/changes/003-create-webhook-secrets-outbox.yaml)
- [services/merchant-service/src/main/resources/db/changelog/changes/004-create-merchant-memberships.yaml](../../services/merchant-service/src/main/resources/db/changelog/changes/004-create-merchant-memberships.yaml)
- [services/merchant-service/src/main/resources/db/changelog/changes/005-create-membership-audit.yaml](../../services/merchant-service/src/main/resources/db/changelog/changes/005-create-membership-audit.yaml)
- [services/merchant-service/src/main/resources/db/changelog/db.changelog-master.yaml](../../services/merchant-service/src/main/resources/db/changelog/db.changelog-master.yaml)

### notification-service

- [services/notification-service/src/main/resources/db/changelog/changes/001-create-notifications.yaml](../../services/notification-service/src/main/resources/db/changelog/changes/001-create-notifications.yaml)
- [services/notification-service/src/main/resources/db/changelog/changes/002-create-merchant-projection.yaml](../../services/notification-service/src/main/resources/db/changelog/changes/002-create-merchant-projection.yaml)
- [services/notification-service/src/main/resources/db/changelog/db.changelog-master.yaml](../../services/notification-service/src/main/resources/db/changelog/db.changelog-master.yaml)
