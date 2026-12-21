import { test } from 'node:test'
import { strict as assert } from 'node:assert'
import { movementRequest, readMovementAttempt } from '../src/shared/movementAttempt.ts'

test('a recovered uncertain attempt preserves the request and idempotency key', () => {
  const original = { sourceWallet: 'source', destinationWallet: 'destination', amount: 100.25, reference: 'reference-123', key: 'same-key-123' }
  const recovered = readMovementAttempt(JSON.stringify(original))
  assert.ok(recovered)
  assert.equal(recovered.key, original.key)
  assert.deepEqual(movementRequest(recovered), { sourceWallet: original.sourceWallet, destinationWallet: original.destinationWallet, amount: original.amount, reference: original.reference, currency: 'NGN' })
})

test('an incomplete saved attempt is never recovered with a new idempotency key', () => {
  assert.equal(readMovementAttempt('{'), null)
  assert.equal(readMovementAttempt(JSON.stringify({ sourceWallet: 'source', destinationWallet: 'destination', amount: 100, reference: 'ref' })), null)
  assert.equal(readMovementAttempt(JSON.stringify({ sourceWallet: 'source', destinationWallet: 'destination', amount: 0, reference: 'ref', key: 'key' })), null)
})
