import { test } from 'node:test'
import { strict as assert } from 'node:assert'
import type { Recipient } from '../src/api/customer.ts'
import { createTransferAttempt, isCurrentRecipientLookup, isValidHandle, recipientMatchesHandle } from '../src/shared/recipient.ts'

const recipient: Recipient = {
  handle: 'amina_123',
  display_name: 'Amina Okafor',
  destination_wallet: '22222222-2222-4222-8222-222222222222',
}
const sourceWallet = '11111111-1111-4111-8111-111111111111'

test('handle validation follows the backend registration constraints', () => {
  assert.equal(isValidHandle('Amina_123'), true)
  assert.equal(isValidHandle('a'.repeat(32)), true)
  assert.equal(isValidHandle('a'.repeat(33)), false)
  assert.equal(isValidHandle('_amina1'), false)
  assert.equal(isValidHandle('amina'), false)
})

test('recipient verification requires the looked-up handle and a distinct wallet', () => {
  assert.equal(recipientMatchesHandle(recipient, ' AMINA_123 ', sourceWallet), true)
  assert.equal(recipientMatchesHandle(recipient, 'another1', sourceWallet), false)
  assert.equal(recipientMatchesHandle(recipient, 'amina_123', recipient.destination_wallet), false)
  assert.equal(recipientMatchesHandle(null, 'amina_123', sourceWallet), false)
})

test('a late recipient lookup cannot win after a newer request begins', () => {
  assert.equal(isCurrentRecipientLookup(2, 3), false)
  assert.equal(isCurrentRecipientLookup(3, 3), true)
})

test('transfer confirmation refuses missing, stale, self, and invalid-amount recipients', () => {
  assert.equal(createTransferAttempt(null, 'amina_123', sourceWallet, '12.50', 'transfer-ref', 'key'), null)
  assert.equal(createTransferAttempt(recipient, 'other_123', sourceWallet, '12.50', 'transfer-ref', 'key'), null)
  assert.equal(createTransferAttempt(recipient, 'amina_123', recipient.destination_wallet, '12.50', 'transfer-ref', 'key'), null)
  assert.equal(createTransferAttempt(recipient, 'amina_123', sourceWallet, '0', 'transfer-ref', 'key'), null)
  assert.equal(createTransferAttempt(recipient, 'amina_123', sourceWallet, '1.001', 'transfer-ref', 'key'), null)
})

test('verified transfer draft retains the destination only in the internal request state', () => {
  const attempt = createTransferAttempt(recipient, 'AMINA_123', sourceWallet, '12.50', 'transfer-ref', 'same-key')
  assert.deepEqual(attempt, {
    sourceWallet,
    destinationWallet: recipient.destination_wallet,
    amount: 12.5,
    reference: 'transfer-ref',
    key: 'same-key',
  })
})
