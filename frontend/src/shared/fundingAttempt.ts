export type FundingAttempt = {
  walletId: string
  amount: number
  reference: string
  key: string
  id?: string
}

export function readFundingAttempt(raw: string | null): FundingAttempt | null {
  try {
    const value: unknown = JSON.parse(raw ?? 'null')
    if (typeof value !== 'object' || value === null || Array.isArray(value)) return null
    const attempt = value as Record<string, unknown>
    if (
      typeof attempt.walletId !== 'string'
      || !attempt.walletId
      || typeof attempt.amount !== 'number'
      || !Number.isFinite(attempt.amount)
      || attempt.amount <= 0
      || typeof attempt.reference !== 'string'
      || !attempt.reference
      || typeof attempt.key !== 'string'
      || !attempt.key
      || (attempt.id !== undefined && (typeof attempt.id !== 'string' || !attempt.id))
    ) return null
    return {
      walletId: attempt.walletId,
      amount: attempt.amount,
      reference: attempt.reference,
      key: attempt.key,
      ...(typeof attempt.id === 'string' ? { id: attempt.id } : {}),
    }
  } catch {
    return null
  }
}

export function fundingRequest(attempt: FundingAttempt) {
  return {
    walletId: attempt.walletId,
    amount: attempt.amount,
    currency: 'NGN' as const,
    reference: attempt.reference,
  }
}
