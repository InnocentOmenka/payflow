# Reconciliation and recovery

`GET /api/v1/platform/admin/reconciliation` requires ADMIN and compares cached
account balances to the signed immutable postings. Empty results mean no detected
account/posting mismatch; that is not independent proof of real bank settlement.
Never fix a mismatch by editing postings or manually updating a balance. Suspend
writes, preserve evidence, inspect transaction/journal IDs, and use an approved
compensating journal only after root cause analysis.

Funding reconciliation selects at most 50 due pending/unknown references, calls
server verification and reuses the same row-locked finalization path as callbacks.
Retry due times are persisted, preventing the oldest failing batch from starving
newer due work. Missing or unavailable provider results leave uncertainty durable;
they do not release a credit. Provider mismatches require investigation.

Read-only SQL (wallet database only):
```sql
SELECT transaction_id,phase,count(*) FROM journals GROUP BY 1,2 HAVING count(*)>1;
SELECT journal_id,sum(CASE WHEN side='DEBIT' THEN amount ELSE -amount END)
FROM postings GROUP BY journal_id
HAVING sum(CASE WHEN side='DEBIT' THEN amount ELSE -amount END)<>0;
SELECT status,count(*) FROM wallet_transactions GROUP BY status;
SELECT count(*),min(created_at) FROM wallet_outbox WHERE published_at IS NULL;
```
Check actual schema column names before ad hoc queries. The automated balance
reconciliation is `WalletAccounting.reconcile`, and migration tests exercise it.
Real bank/Paystack settlement statement reconciliation remains an external integration.
