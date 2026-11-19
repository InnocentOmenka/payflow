#!/usr/bin/env python3
"""Read-only accounting verification for the local simulated journey, no credentials printed."""
import json,subprocess,uuid
from pathlib import Path
root=Path(__file__).resolve().parents[2]
state=json.loads((root/'.local-private/verification-journey.json').read_text())
funding=str(uuid.UUID(state['paymentId']));withdrawal=str(uuid.UUID(state['withdrawalId']));wallet=str(uuid.UUID(state['walletId']))
query=f'''SELECT json_build_object(
 'transactions',(SELECT json_agg(json_build_object('kind',kind,'status',status,'simulated',simulated) ORDER BY kind) FROM wallet_transactions WHERE id IN ('{funding}','{withdrawal}')),
 'balances',(SELECT json_object_agg(bucket,balance) FROM accounts WHERE wallet_id='{wallet}'),
 'journals',(SELECT count(*) FROM journals WHERE transaction_id IN ('{funding}','{withdrawal}')),
 'debits',(SELECT COALESCE(sum(p.amount),0) FROM postings p JOIN journals j ON j.id=p.journal_id WHERE j.transaction_id IN ('{funding}','{withdrawal}') AND p.side='DEBIT'),
 'credits',(SELECT COALESCE(sum(p.amount),0) FROM postings p JOIN journals j ON j.id=p.journal_id WHERE j.transaction_id IN ('{funding}','{withdrawal}') AND p.side='CREDIT'),
 'funding_journals',(SELECT count(*) FROM journals WHERE transaction_id='{funding}' AND phase='FUNDING'),
 'outbox_published',(SELECT count(*) FROM wallet_outbox WHERE published_at IS NOT NULL),
 'outbox_pending',(SELECT count(*) FROM wallet_outbox WHERE published_at IS NULL)
);'''
cmd=['kubectl','-n','payflow2','exec','-i','wallet-db-0','--','sh','-c','export PGPASSWORD="$POSTGRES_PASSWORD"; exec psql -U "$POSTGRES_USER" -d payflow_wallet -At -v ON_ERROR_STOP=1']
report=json.loads(subprocess.check_output(cmd,input=query.encode()).decode())
assert report['debits']==report['credits']==1200 and report['funding_journals']==1
assert report['balances']['AVAILABLE']==1000 and report['balances']['RESERVED']==0
assert report['journals']==3
out=root/'docs/testing/evidence/wallet-recovery.json';out.parent.mkdir(parents=True,exist_ok=True);out.write_text(json.dumps(report,indent=2)+'\n')
print('Read-only SQL: balanced debit/credit',report['debits'],'kobo; journals',report['journals'],'funding journals',report['funding_journals'],'outbox published',report['outbox_published'],'pending',report['outbox_pending'])
