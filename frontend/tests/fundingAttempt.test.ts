import { test } from 'node:test'
import { strict as assert } from 'node:assert'
import { fundingRequest, readFundingAttempt } from '../src/shared/fundingAttempt.ts'

test('a funding recovery retains its original wallet, amount, reference and idempotency key', () => {
  const original = {
    walletId: 'wallet-123',
    amount: 125.5,
    reference: 'fund-reference-123',
    key: 'original-key-123',
    id: 'funding-123',
  }
  const recovered = readFundingAttempt(JSON.stringify(original))
  assert.ok(recovered)
  assert.deepEqual(recovered, original)
  assert.deepEqual(fundingRequest(recovered), {
    walletId: original.walletId,
    amount: original.amount,
    currency: 'NGN',
    reference: original.reference,
  })
})

test('invalid or incomplete funding data cannot start a replacement request', () => {
  assert.equal(readFundingAttempt('{'), null)
  assert.equal(readFundingAttempt(JSON.stringify({ walletId: 'wallet', amount: 1, reference: 'ref' })), null)
  assert.equal(readFundingAttempt(JSON.stringify({ walletId: 'wallet', amount: 0, reference: 'ref', key: 'key' })), null)
})
