import { test } from 'node:test'
import { strict as assert } from 'node:assert'
import { transactionHistoryPath, transactionStatus, transactionStatusClass, transactionType } from '../src/shared/transaction.ts'

test('transaction history uses the backend pagination and exact-filter parameters', () => {
  const path = transactionHistoryPath(2, 20, 'FAILED', 'transfer/a+b')
  const query = new URL(path, 'https://payflow.example').searchParams
  assert.equal(query.get('page'), '2')
  assert.equal(query.get('size'), '20')
  assert.equal(query.get('status'), 'FAILED')
  assert.equal(query.get('reference'), 'transfer/a+b')
})

test('only a confirmed successful status is displayed as completed', () => {
  assert.equal(transactionStatus('SUCCESSFUL'), 'Completed')
  assert.equal(transactionStatus('REVERSED'), 'Reversed')
  for (const status of ['PENDING', 'REVIEW', 'UNKNOWN', 'FAILED', '', 'unexpected']) {
    assert.notEqual(transactionStatus(status), 'Completed')
  }
  assert.match(transactionStatusClass('PENDING'), /amber/)
  assert.match(transactionStatusClass('SUCCESSFUL'), /emerald/)
})

test('unknown transaction types are displayed without internal identifiers', () => {
  assert.equal(transactionType('MERCHANT_PAYMENT'), 'Merchant payment')
  assert.equal(transactionType('unrecognized'), 'Transaction')
})
