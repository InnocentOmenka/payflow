import { test } from 'node:test'
import { strict as assert } from 'node:assert'
import type { Merchant } from '../src/api/customer.ts'
import { createMerchantAttempt, isValidMerchantCode, merchantMatchesCode } from '../src/shared/merchant.ts'

const merchant: Merchant = { code: 'SHOP-001', display_name: 'Bob Shop', destination_wallet: '22222222-2222-4222-8222-222222222222' }
const sourceWallet = '11111111-1111-4111-8111-111111111111'

test('merchant code validation follows the backend constraint', () => {
  assert.equal(isValidMerchantCode('shop-001'), true)
  assert.equal(isValidMerchantCode('AB'), false)
  assert.equal(isValidMerchantCode('-SHOP'), false)
  assert.equal(isValidMerchantCode('A'.repeat(33)), false)
})

test('a lookup only verifies the code it was made for, case-insensitively', () => {
  assert.equal(merchantMatchesCode(merchant, ' shop-001 ', sourceWallet), true)
  assert.equal(merchantMatchesCode(merchant, 'SHOP-002', sourceWallet), false)
  assert.equal(merchantMatchesCode(merchant, 'SHOP-001', merchant.destination_wallet), false)
  assert.equal(merchantMatchesCode(null, 'SHOP-001', sourceWallet), false)
})

test('payment attempt uses the verified destination and a valid amount', () => {
  const attempt = createMerchantAttempt(merchant, 'shop-001', sourceWallet, '12.50', 'merchant-ref-1', 'key-1')
  assert.deepEqual(attempt, { sourceWallet, destinationWallet: merchant.destination_wallet, amount: 12.5, reference: 'merchant-ref-1', key: 'key-1' })
  assert.equal(createMerchantAttempt(merchant, 'shop-001', sourceWallet, '0.001', 'r', 'k'), null)
  assert.equal(createMerchantAttempt(merchant, 'other-01', sourceWallet, '10', 'r', 'k'), null)
})
