import type { Transaction } from '../api/customer'

export type MovementAttempt = { sourceWallet: string; destinationWallet: string; amount: number; reference: string; key: string; receipt?: Transaction; rejected?: string }

// Recovery must retain the original request and idempotency key, never create a replacement.
export function readMovementAttempt(raw: string | null): MovementAttempt | null {
  try {
    const value: unknown = JSON.parse(raw ?? 'null')
    if (!value || typeof value !== 'object') return null
    const v = value as Record<string, unknown>
    if (typeof v.sourceWallet !== 'string' || !v.sourceWallet || typeof v.destinationWallet !== 'string' || !v.destinationWallet || typeof v.amount !== 'number' || !Number.isFinite(v.amount) || v.amount <= 0 || typeof v.reference !== 'string' || !v.reference || typeof v.key !== 'string' || !v.key) return null
    return value as MovementAttempt
  } catch { return null }
}

export function movementRequest(attempt: MovementAttempt) {
  return { sourceWallet: attempt.sourceWallet, destinationWallet: attempt.destinationWallet, amount: attempt.amount, reference: attempt.reference, currency: 'NGN' as const }
}
