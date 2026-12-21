import { useContext, useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { AuthContext } from '../auth/AuthContext'
import { getTransactionDetail, getTransactionHistory } from '../api/customer'
import type { Transaction, TransactionDetail } from '../api/customer'
import { transactionStatus, transactionStatusClass, transactionType } from '../shared/transaction'

const pageSize = 20
type Result<T> = { status: 'loading' } | { status: 'error'; message: string } | { status: 'ready'; data: T }
const message = (error: unknown) => error instanceof Error ? error.message : 'Something went wrong. Please try again.'
function money(minor: number, currency: string) {
  return currency === 'NGN' ? `NGN ${(minor / 100).toLocaleString('en-NG', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}` : `${minor.toLocaleString()} minor units (${currency})`
}
function date(value: string | null) {
  if (!value) return '—'
  const parsed = new Date(value)
  return Number.isNaN(parsed.getTime()) ? value : parsed.toLocaleString()
}

function printReceipt() {
  document.body.classList.add('print-receipt')
  window.addEventListener('afterprint', () => document.body.classList.remove('print-receipt'), { once: true })
  window.print()
}

function Details({ id, onClose }: { id: string; onClose: () => void }) {
  const [result, setResult] = useState<Result<TransactionDetail>>({ status: 'loading' })
  useEffect(() => {
    const controller = new AbortController()
    getTransactionDetail(id, controller.signal).then((data) => setResult({ status: 'ready', data })).catch((error: unknown) => { if (!controller.signal.aborted) setResult({ status: 'error', message: message(error) }) })
    return () => controller.abort()
  }, [id])
  return <section aria-labelledby="details-heading" className="receipt rounded-2xl border border-slate-200 bg-white p-5 shadow-sm sm:p-6">
    <div className="flex flex-wrap items-center justify-between gap-3"><h2 id="details-heading" className="text-lg font-semibold">Transaction receipt</h2><div className="flex gap-2 print:hidden"><button onClick={printReceipt} className="rounded-lg border border-slate-300 px-3 py-2 text-sm font-medium hover:bg-slate-50">Print receipt</button><button onClick={onClose} className="rounded-lg border border-slate-300 px-3 py-2 text-sm">Close details</button></div></div>
    {result.status === 'loading' ? <p role="status" className="mt-4 text-sm text-slate-500">Loading transaction…</p> : result.status === 'error' ? <p role="alert" className="mt-4 text-sm text-red-700">{result.message}</p> : <dl className="mt-4 grid gap-4 text-sm sm:grid-cols-2">{[
      ['Reference', result.data.reference], ['Type', transactionType(result.data.kind)], ['Status', transactionStatus(result.data.status)], ['Amount', money(result.data.amount_minor, result.data.currency)], ['Created', date(result.data.created_at)], ['Updated', date(result.data.updated_at)], ...(result.data.provider_reference ? [['Provider reference', result.data.provider_reference] as [string, string]] : []),
    ].map(([label, value]) => <div key={label}><dt className="text-slate-500">{label}</dt><dd className={`mt-1 break-all font-medium ${label === 'Status' ? `inline-flex rounded-full px-2.5 py-1 text-xs ring-1 ring-inset ${transactionStatusClass(result.data.status)}` : ''}`}>{value}</dd></div>)}</dl>}
  </section>
}

export default function TransactionHistory() {
  const auth = useContext(AuthContext)
  if (!auth) throw new Error('TransactionHistory must be used inside AuthProvider')
  const [statusInput, setStatusInput] = useState('')
  const [referenceInput, setReferenceInput] = useState('')
  const [filters, setFilters] = useState({ status: '', reference: '' })
  const [page, setPage] = useState(0)
  const [result, setResult] = useState<Result<Transaction[]>>({ status: 'loading' })
  const [selected, setSelected] = useState<string | null>(null)
  const [reload, setReload] = useState(0)
  useEffect(() => {
    const controller = new AbortController()
    getTransactionHistory(page, pageSize, filters.status, filters.reference, controller.signal).then((data) => setResult({ status: 'ready', data })).catch((error: unknown) => { if (!controller.signal.aborted) setResult({ status: 'error', message: message(error) }) })
    return () => controller.abort()
  }, [page, filters, reload])
  function apply(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setResult({ status: 'loading' })
    setSelected(null)
    setPage(0)
    setFilters({ status: statusInput, reference: referenceInput.trim() })
  }
  function changePage(next: number) {
    setSelected(null)
    setResult({ status: 'loading' })
    setPage(next)
  }
  const button = 'rounded-lg border border-slate-300 px-4 py-2 text-sm font-medium hover:bg-slate-50 disabled:opacity-50'
  return <div className="min-h-screen bg-slate-50 text-slate-900"><header className="border-b border-slate-200 bg-white print:hidden"><div className="mx-auto flex max-w-6xl items-center justify-between gap-4 px-5 py-4"><Link to="/" className="text-xl font-bold text-blue-700">PayFlow</Link><div className="flex items-center gap-4"><Link to="/" className="text-sm font-medium text-blue-700">Back to dashboard</Link><button onClick={() => void auth.logout()} className="text-sm font-medium text-slate-600">Sign out</button></div></div></header>
    <main className="mx-auto max-w-6xl space-y-6 px-5 py-8"><div><h1 className="text-2xl font-bold">Transaction history</h1><p className="mt-1 text-sm text-slate-500">Browse your transactions and view their details.</p></div>
      <section className="rounded-2xl border border-slate-200/80 bg-white p-5 shadow-sm sm:p-6"><form onSubmit={apply} className="print:hidden flex flex-wrap items-end gap-3"><label className="text-sm font-medium">Status<select value={statusInput} onChange={(event) => setStatusInput(event.target.value)} className="mt-1 block w-full rounded-lg border border-slate-300 bg-white p-2"><option value="">All statuses</option>{['PENDING', 'REVIEW', 'SUCCESSFUL', 'FAILED', 'UNKNOWN', 'REVERSED'].map((value) => <option key={value} value={value}>{transactionStatus(value)}</option>)}</select></label><label className="min-w-0 flex-1 text-sm font-medium">Exact reference<input value={referenceInput} onChange={(event) => setReferenceInput(event.target.value)} maxLength={100} className="mt-1 block w-full rounded-lg border border-slate-300 p-2" /></label><button className="rounded-lg bg-blue-700 px-4 py-2 text-sm font-medium text-white">Apply filters</button></form>
        {result.status === 'loading' ? <p role="status" className="mt-6 text-sm text-slate-500">Loading transactions…</p> : result.status === 'error' ? <div className="mt-6"><p role="alert" className="text-sm text-red-700">{result.message}</p><button className={`${button} mt-3`} onClick={() => { setResult({ status: 'loading' }); setReload((value) => value + 1) }}>Retry</button></div> : <><div className="mt-6 overflow-x-auto">{result.data.length === 0 ? <p className="rounded-xl border border-dashed border-slate-300 p-6 text-center text-sm text-slate-500">{page > 0 ? 'You’ve reached the end of the available transactions.' : 'No transactions found for this filter.'}</p> : <table className="w-full min-w-[740px] text-left text-sm"><thead className="text-xs uppercase tracking-wide text-slate-500"><tr><th className="p-3">Reference</th><th className="p-3">Type</th><th className="p-3">Amount</th><th className="p-3">Status</th><th className="p-3">Date</th><th className="p-3"><span className="sr-only">Details</span></th></tr></thead><tbody>{result.data.map((tx) => <tr key={tx.id} className="border-t border-slate-100"><td className="max-w-56 truncate p-3 font-medium">{tx.reference}</td><td className="p-3">{transactionType(tx.kind)}</td><td className="whitespace-nowrap p-3 font-medium">{money(tx.amount_minor, tx.currency)}</td><td className="p-3"><span className={`inline-flex whitespace-nowrap rounded-full px-2.5 py-1 text-xs font-semibold ring-1 ring-inset ${transactionStatusClass(tx.status)}`}>{transactionStatus(tx.status)}</span></td><td className="whitespace-nowrap p-3 text-slate-600">{date(tx.created_at)}</td><td className="p-3"><button onClick={() => setSelected(tx.id)} className="font-medium text-blue-700 underline" aria-label={`View details for ${tx.reference}`}>View</button></td></tr>)}</tbody></table>}</div><div className="mt-5 flex flex-wrap items-center gap-3 print:hidden"><button className={button} disabled={page === 0} onClick={() => changePage(page - 1)}>Previous</button><span className="text-sm">Page {page + 1}</span><button className={button} disabled={result.data.length < pageSize || page >= 10000} onClick={() => changePage(page + 1)}>Next</button></div></>}
      </section>{selected && <Details key={selected} id={selected} onClose={() => setSelected(null)} />}
    </main></div>
}
