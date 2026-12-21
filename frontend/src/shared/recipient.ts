import type { Recipient } from '../api/customer'
import type { MovementAttempt } from './movementAttempt'

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

export function normalizeHandle(handle: string) {
  return handle.trim().toLowerCase()
}

export function isValidHandle(handle: string) {
  return /^[A-Za-z0-9][A-Za-z0-9_]{5,31}$/.test(handle.trim())
}

export function isCurrentRecipientLookup(responseSequence: number, currentSequence: number) {
  return responseSequence === currentSequence
}

export function recipientMatchesHandle(
  recipient: Recipient | null,
  handle: string,
  sourceWallet: string,
): recipient is Recipient {
  return Boolean(
    recipient
      && isValidHandle(handle)
      && normalizeHandle(recipient.handle) === normalizeHandle(handle)
      && recipient.display_name.trim()
      && uuid.test(recipient.destination_wallet)
      && recipient.destination_wallet.toLowerCase() !== sourceWallet.toLowerCase(),
  )
}

export function createTransferAttempt(
  recipient: Recipient | null,
  handle: string,
  sourceWallet: string,
  amount: string,
  reference: string,
  key: string,
): MovementAttempt | null {
  if (!recipientMatchesHandle(recipient, handle, sourceWallet)) return null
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
