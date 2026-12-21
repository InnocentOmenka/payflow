export function transactionHistoryPath(page: number, size: number, status: string, reference: string): string {
  const params = new URLSearchParams({ page: String(page), size: String(size) })
  if (status) params.set('status', status)
  if (reference) params.set('reference', reference)
  return `/api/v1/transactions?${params}`
}

export function transactionStatus(status: string): string {
  switch (status) {
    case 'SUCCESSFUL': return 'Completed'
    case 'FAILED': return 'Failed'
    case 'PENDING': return 'Processing'
    case 'REVIEW': return 'Under review'
    case 'UNKNOWN': return 'Awaiting confirmation'
    case 'REVERSED': return 'Reversed'
    default: return 'Status unavailable'
  }
}

export function transactionStatusClass(status: string): string {
  switch (status) {
    case 'SUCCESSFUL': return 'bg-emerald-50 text-emerald-800 ring-emerald-600/20'
    case 'FAILED':
    case 'REVERSED': return 'bg-red-50 text-red-800 ring-red-600/20'
    case 'PENDING':
    case 'UNKNOWN': return 'bg-amber-50 text-amber-900 ring-amber-600/20'
    case 'REVIEW': return 'bg-blue-50 text-blue-800 ring-blue-600/20'
    default: return 'bg-slate-100 text-slate-700 ring-slate-500/20'
  }
}

export function transactionType(kind: string): string {
  switch (kind) {
    case 'FUNDING': return 'Wallet funding'
    case 'TRANSFER': return 'Transfer'
    case 'MERCHANT_PAYMENT': return 'Merchant payment'
    case 'WITHDRAWAL': return 'Withdrawal'
    default: return 'Transaction'
  }
}
