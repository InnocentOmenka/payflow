import type { Merchant } from '../api/customer'
import type { MovementAttempt } from './movementAttempt'

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

// Mirrors MerchantController.CODE; the backend stores codes in upper case.
export function isValidMerchantCode(code: string) {
  return /^[A-Za-z0-9][A-Za-z0-9-]{2,31}$/.test(code.trim())
}

export function normalizeMerchantCode(code: string) {
  return code.trim().toUpperCase()
}

/** True only when the lookup result belongs to the code currently entered and is payable. */
export function merchantMatchesCode(merchant: Merchant | null, code: string, sourceWallet: string): merchant is Merchant {
  return Boolean(
    merchant
      && isValidMerchantCode(code)
      && merchant.code === normalizeMerchantCode(code)
      && merchant.display_name.trim()
      && uuid.test(merchant.destination_wallet)
      && merchant.destination_wallet.toLowerCase() !== sourceWallet.toLowerCase(),
  )
}

export function createMerchantAttempt(
  merchant: Merchant | null,
  code: string,
  sourceWallet: string,
  amount: string,
  reference: string,
  key: string,
): MovementAttempt | null {
  if (!merchantMatchesCode(merchant, code, sourceWallet)) return null
  if (!/^(?:0|[1-9]\d{0,11})(?:\.\d{1,2})?$/.test(amount) || Number(amount) < 0.01) return null
  if (!reference || !key) return null
  return { sourceWallet, destinationWallet: merchant.destination_wallet, amount: Number(amount), reference, key }
}
