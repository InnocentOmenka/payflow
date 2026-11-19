CREATE TABLE payout_recipients (
 id uuid PRIMARY KEY, customer_id uuid NOT NULL REFERENCES customers(id),
 idempotency_key varchar(128) NOT NULL, fingerprint char(64) NOT NULL,
 bank_code varchar(6) NOT NULL, last4 char(4) NOT NULL,
 provider_code varchar(100) UNIQUE, status varchar(20) NOT NULL CHECK(status IN ('CREATING','READY','UNKNOWN')),
 created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(customer_id,idempotency_key), UNIQUE(customer_id,fingerprint)
);
CREATE TABLE payout_attempts (
 transaction_id uuid PRIMARY KEY REFERENCES wallet_transactions(id),
 provider_reference varchar(50) NOT NULL UNIQUE, transfer_code varchar(100),
 status varchar(20) NOT NULL CHECK(status IN ('PREPARED','UNKNOWN','PENDING','SUCCESSFUL','FAILED','REVIEW')),
 attempts integer NOT NULL DEFAULT 0, next_attempt_at timestamptz NOT NULL DEFAULT now(),
 created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX payout_reconciliation_due ON payout_attempts(next_attempt_at) WHERE status IN ('UNKNOWN','PENDING');
ALTER TABLE wallet_transactions DROP CONSTRAINT wallet_transactions_status_check;
ALTER TABLE wallet_transactions ADD CONSTRAINT wallet_transactions_status_check CHECK(status IN ('PENDING','REVIEW','SUCCESSFUL','FAILED','UNKNOWN','REVERSED'));
ALTER TABLE payout_attempts DROP CONSTRAINT payout_attempts_status_check;
ALTER TABLE payout_attempts ADD CONSTRAINT payout_attempts_status_check CHECK(status IN ('PREPARED','UNKNOWN','PENDING','SUCCESSFUL','FAILED','REVIEW','REVERSED'));
