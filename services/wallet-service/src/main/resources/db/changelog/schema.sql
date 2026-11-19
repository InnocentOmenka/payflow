CREATE TABLE customers (
 id uuid PRIMARY KEY, issuer varchar(512) NOT NULL, subject varchar(255) NOT NULL,
 display_name varchar(100) NOT NULL, email varchar(254) NOT NULL,
 status varchar(20) NOT NULL CHECK(status IN ('ACTIVE','SUSPENDED')), created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(issuer,subject)
);
CREATE TABLE wallets (
 id uuid PRIMARY KEY, customer_id uuid NOT NULL REFERENCES customers(id), currency char(3) NOT NULL CHECK(currency='NGN'),
 status varchar(20) NOT NULL CHECK(status IN ('ACTIVE','CLOSED')), UNIQUE(customer_id,currency)
);
CREATE TABLE accounts (
 id uuid PRIMARY KEY, wallet_id uuid REFERENCES wallets(id), bucket varchar(20) NOT NULL,
 normal_side varchar(6) NOT NULL CHECK(normal_side IN ('DEBIT','CREDIT')),
 balance bigint NOT NULL DEFAULT 0, allow_negative boolean NOT NULL DEFAULT false,
 CHECK(allow_negative OR balance>=0), UNIQUE(wallet_id,bucket)
);
INSERT INTO accounts(id,bucket,normal_side,allow_negative) VALUES ('00000000-0000-0000-0000-000000000001','CLEARING','DEBIT',true);
CREATE TABLE wallet_transactions (
 id uuid PRIMARY KEY, customer_id uuid NOT NULL REFERENCES customers(id), idempotency_key varchar(128) NOT NULL,
 request_hash char(64) NOT NULL, reference varchar(100) NOT NULL UNIQUE, kind varchar(30) NOT NULL,
 status varchar(20) NOT NULL CHECK(status IN ('PENDING','REVIEW','SUCCESSFUL','FAILED','UNKNOWN')),
 amount bigint NOT NULL CHECK(amount>0), currency char(3) NOT NULL CHECK(currency='NGN'),
 source_wallet uuid REFERENCES wallets(id), destination_wallet uuid REFERENCES wallets(id),
 original_id uuid REFERENCES wallet_transactions(id), provider_reference varchar(100) UNIQUE,
 provider_url text, simulated boolean NOT NULL, failure_code varchar(50), created_at timestamptz NOT NULL DEFAULT now(),
 updated_at timestamptz NOT NULL DEFAULT now(), UNIQUE(customer_id,idempotency_key)
);
CREATE UNIQUE INDEX one_reversal ON wallet_transactions(original_id) WHERE kind='REVERSAL';
CREATE INDEX transaction_history ON wallet_transactions(customer_id,created_at DESC,id);
CREATE INDEX wallet_history ON wallet_transactions(destination_wallet,created_at DESC);
CREATE TABLE journals (id uuid PRIMARY KEY, transaction_id uuid NOT NULL REFERENCES wallet_transactions(id), phase varchar(20) NOT NULL, created_at timestamptz NOT NULL DEFAULT now(), UNIQUE(transaction_id,phase));
CREATE TABLE postings (id uuid PRIMARY KEY, journal_id uuid NOT NULL REFERENCES journals(id), account_id uuid NOT NULL REFERENCES accounts(id), side varchar(6) NOT NULL CHECK(side IN ('DEBIT','CREDIT')), amount bigint NOT NULL CHECK(amount>0));
CREATE INDEX postings_account ON postings(account_id);
CREATE FUNCTION immutable_accounting() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'Accounting rows are immutable'; END $$;
CREATE TRIGGER immutable_journals BEFORE UPDATE OR DELETE ON journals FOR EACH ROW EXECUTE FUNCTION immutable_accounting();
CREATE TRIGGER immutable_postings BEFORE UPDATE OR DELETE ON postings FOR EACH ROW EXECUTE FUNCTION immutable_accounting();
CREATE FUNCTION balanced_journal() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE jid uuid; n bigint; diff numeric;
BEGIN
 IF TG_TABLE_NAME='journals' THEN jid := NEW.id; ELSE jid := NEW.journal_id; END IF;
 SELECT count(*),COALESCE(sum(CASE WHEN side='DEBIT' THEN amount ELSE -amount END),0) INTO n,diff FROM postings WHERE journal_id=jid;
 IF n<2 OR diff<>0 THEN RAISE EXCEPTION 'Unbalanced journal'; END IF;
 RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER check_journal AFTER INSERT ON journals DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION balanced_journal();
CREATE CONSTRAINT TRIGGER check_postings AFTER INSERT ON postings DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION balanced_journal();
CREATE TABLE risk_rules (version integer PRIMARY KEY, max_amount bigint NOT NULL CHECK(max_amount>0), review_amount bigint NOT NULL CHECK(review_amount>0 AND review_amount<=max_amount), max_per_minute integer NOT NULL CHECK(max_per_minute>0), enabled boolean NOT NULL, created_at timestamptz NOT NULL DEFAULT now());
INSERT INTO risk_rules VALUES(1,10000000,1000000,10,true,now());
CREATE TABLE risk_decisions (id uuid PRIMARY KEY, customer_id uuid NOT NULL, reference varchar(100) NOT NULL, rule_version integer NOT NULL REFERENCES risk_rules(version), decision varchar(10) NOT NULL, score integer NOT NULL, reasons text NOT NULL, created_at timestamptz NOT NULL DEFAULT now());
CREATE INDEX risk_history ON risk_decisions(customer_id,created_at DESC);
CREATE TABLE audit_events(id uuid PRIMARY KEY, actor varchar(512) NOT NULL, action varchar(80) NOT NULL, target varchar(200) NOT NULL, created_at timestamptz NOT NULL DEFAULT now());
CREATE TABLE wallet_outbox(id uuid PRIMARY KEY, aggregate_id uuid NOT NULL, event_type varchar(80) NOT NULL, payload text NOT NULL, created_at timestamptz NOT NULL DEFAULT now(), published_at timestamptz, attempts integer NOT NULL DEFAULT 0, next_attempt_at timestamptz NOT NULL DEFAULT now());
ALTER TABLE wallet_outbox ADD COLUMN sequence bigint GENERATED ALWAYS AS IDENTITY;
CREATE INDEX wallet_outbox_pending ON wallet_outbox(next_attempt_at,created_at) WHERE published_at IS NULL;
CREATE TABLE webhook_receipts(provider_event_id varchar(200) PRIMARY KEY, reference varchar(100) NOT NULL, body_hash char(64) NOT NULL, created_at timestamptz NOT NULL DEFAULT now());
CREATE TABLE merchant_wallets(merchant_id uuid PRIMARY KEY,customer_id uuid NOT NULL UNIQUE REFERENCES customers(id), wallet_id uuid NOT NULL UNIQUE REFERENCES wallets(id),status varchar(20) NOT NULL CHECK(status IN ('ACTIVE','SUSPENDED')));

CREATE TABLE customer_notifications(id uuid PRIMARY KEY,customer_id uuid NOT NULL REFERENCES customers(id),transaction_id uuid NOT NULL REFERENCES wallet_transactions(id),status varchar(20) NOT NULL,created_at timestamptz NOT NULL DEFAULT now(),UNIQUE(customer_id,transaction_id,status));
ALTER TABLE wallet_transactions ADD COLUMN reconcile_attempts integer NOT NULL DEFAULT 0;
ALTER TABLE wallet_transactions ADD COLUMN next_reconcile_at timestamptz NOT NULL DEFAULT now();
CREATE INDEX funding_reconcile_due ON wallet_transactions(next_reconcile_at) WHERE kind='FUNDING' AND status IN ('PENDING','UNKNOWN');

ALTER TABLE wallet_transactions ADD COLUMN payout_recipient varchar(100);

ALTER TABLE risk_rules ADD COLUMN customer_id uuid REFERENCES customers(id);
ALTER TABLE risk_rules ADD COLUMN window_seconds integer NOT NULL DEFAULT 60 CHECK(window_seconds BETWEEN 1 AND 3600);
CREATE INDEX risk_rules_customer ON risk_rules(customer_id,version DESC);

ALTER TABLE wallet_transactions ADD COLUMN funding_email varchar(254);

-- A committed journal cannot acquire new legs, even an additional balanced pair.
ALTER TABLE journals ADD COLUMN posting_xid bigint NOT NULL DEFAULT txid_current();
CREATE FUNCTION posting_in_journal_transaction() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF NOT EXISTS(SELECT 1 FROM journals WHERE id=NEW.journal_id AND posting_xid=txid_current()) THEN
  RAISE EXCEPTION 'Committed journal is closed to new postings';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER closed_journal BEFORE INSERT ON postings FOR EACH ROW EXECUTE FUNCTION posting_in_journal_transaction();

CREATE INDEX postings_journal ON postings(journal_id);
CREATE INDEX risk_retry_history ON risk_decisions(customer_id,reference,created_at DESC);
CREATE INDEX wallet_outbox_aggregate_pending ON wallet_outbox(aggregate_id,sequence) WHERE published_at IS NULL;
