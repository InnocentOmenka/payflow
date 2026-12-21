import type { Recipient } from '../api/customer'
import type { MovementAttempt } from './movementAttempt'

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

export function normalizeHandle(handle: string) {
  return handle.trim().toLowerCase()
}

/** A handle needs at least one letter, so it can never look like a phone or account number. */
export function isValidHandle(handle: string) {
  return /^(?=.*[A-Za-z])[A-Za-z0-9][A-Za-z0-9_]{5,31}$/.test(handle.trim())
}

/** PayFlow account number for a Nigerian mobile number: 0803 123 4567 -> 8031234567. */
export function accountNumberOf(input: string): string | null {
  const match = /^(?:\+?234|0)?([789][01]\d{8})$/.exec(input.replace(/[\s()-]/g, ''))
  return match ? match[1] : null
}

export function isValidRecipientQuery(input: string) {
  return accountNumberOf(input) !== null || isValidHandle(input)
}

export function recipientLabel(recipient: Recipient) {
  return recipient.account_number ? `account ${recipient.account_number}` : `@${recipient.handle}`
}

export function isCurrentRecipientLookup(responseSequence: number, currentSequence: number) {
  return responseSequence === currentSequence
}

/** The looked-up recipient still matches what is typed, and is not the sender's own wallet. */
export function recipientMatches(
  recipient: Recipient | null,
  query: string,
  sourceWallet: string,
): recipient is Recipient {
  if (!recipient || !recipient.display_name.trim() || !uuid.test(recipient.destination_wallet)) return false
  if (recipient.destination_wallet.toLowerCase() === sourceWallet.toLowerCase()) return false
  const account = accountNumberOf(query)
  if (account) return recipient.account_number === account
  return isValidHandle(query) && Boolean(recipient.handle) && normalizeHandle(recipient.handle ?? '') === normalizeHandle(query)
}

export function createTransferAttempt(
  recipient: Recipient | null,
  query: string,
  sourceWallet: string,
  amount: string,
  reference: string,
  key: string,
): MovementAttempt | null {
  if (!recipientMatches(recipient, query, sourceWallet)) return null
  if (!/^(?:0|[1-9]\d{0,11})(?:\.\d{1,2})?$/.test(amount) || Number(amount) < 0.01) return null
  if (!reference || !key) return null

  return {
    sourceWallet,
    destinationWallet: recipient.destination_wallet,
    amount: Number(amount),
    reference,
    key,
  }
}
