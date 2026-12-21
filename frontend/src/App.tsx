import { useContext, useEffect, useState } from 'react'
import type { ReactNode } from 'react'
import { AuthContext } from './auth/AuthContext'
import AuthPage from './auth/AuthPage'
import { ApiError, getCustomer, getWallets, getWalletDetail, getTransactions, registerCustomer, registerPhone } from './api/customer'
import type { Customer, Transaction, Wallet, WalletDetail } from './api/customer'
import Funding from './funding/Funding'
import SendMoney from './transfers/SendMoney'
import BankLookup from './transfers/BankLookup'
import PayMerchantPage from './merchant/PayMerchantPage'
import TransactionHistory from './transactions/TransactionHistory'
import AssistantPage from './assistant/AssistantPage'
import { accountNumberOf } from './shared/recipient'
import { transactionStatus, transactionStatusClass, transactionType } from './shared/transaction'
import { Link, Route, Routes } from 'react-router-dom'

type State<T> = { status: 'loading' } | { status: 'error'; message: string; code?: string } | { status: 'ready'; data: T }
type WalletWithDetail = { wallet: Wallet; detail: WalletDetail }

function Panel<T>({ title, state, children }: { title: string; state: State<T>; children: (data: T) => ReactNode }) {
  return <section className="rounded-2xl border border-slate-200/80 bg-white p-5 shadow-sm sm:p-6"><h2 className="mb-4 text-lg font-semibold text-slate-900">{title}</h2>{state.status === 'loading' ? <div role="status" className="animate-pulse space-y-3" aria-label={`Loading ${title.toLowerCase()}`}><div className="h-3 w-2/5 rounded bg-slate-200" /><div className="h-5 w-3/5 rounded bg-slate-100" /></div> : state.status === 'error' ? <p role="alert" className="text-sm text-red-700">{state.message}</p> : children(state.data)}</section>
}

function money(minor: number, currency: string) {
  // The wallet service stores NGN in kobo. Avoid guessing conversion rules for other currencies.
  if (currency !== 'NGN') return `${minor.toLocaleString()} minor units (${currency})`
  return `NGN ${(minor / 100).toLocaleString('en-NG', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`
}

function AccountSetup({ onComplete }: { onComplete: () => void }) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  async function submit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (busy) return
    const form = new FormData(event.currentTarget)
    const displayName = String(form.get('displayName') ?? '').trim()
    const email = String(form.get('email') ?? '').trim()
    if (!displayName || !email) { setError('Enter your name and email address.'); return }
    setBusy(true)
    setError('')
    try {
      await registerCustomer({ displayName, email }, new AbortController().signal)
      onComplete()
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Account setup failed. Please try again.')
    } finally { setBusy(false) }
  }
  return <form onSubmit={(event) => void submit(event)} className="mt-5 grid gap-4"><label className="text-sm font-medium">Full name<input name="displayName" required maxLength={100} autoComplete="name" className="mt-1 block w-full rounded-lg border border-slate-300 p-3" /></label><label className="text-sm font-medium">Email address<input name="email" type="email" required maxLength={254} autoComplete="email" className="mt-1 block w-full rounded-lg border border-slate-300 p-3" /></label>{error && <p role="alert" className="text-sm text-red-700">{error}</p>}<button disabled={busy} className="rounded-lg bg-blue-700 px-4 py-3 text-sm font-semibold text-white disabled:opacity-50">{busy ? 'Setting up your account…' : 'Complete account setup'}</button></form>
}

/** The phone number is the account number, as in Nigerian wallets: 0803 123 4567 -> 8031234567. */
function CustomerPhone({ accountNumber, onRegistered }: { accountNumber: string | null; onRegistered: () => void }) {
  const [value, setValue] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')

  async function submit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (busy) return
    if (!accountNumberOf(value)) { setError('Enter a Nigerian mobile number, for example 0803 123 4567.'); return }
    setBusy(true)
    setError('')
    try {
      await registerPhone(value.trim(), new AbortController().signal)
      onRegistered()
    } catch (err) {
      setError(err instanceof ApiError && err.status === 409 ? 'This phone number is already linked to an account.' : err instanceof Error ? err.message : 'Could not save your phone number.')
    } finally {
      setBusy(false)
    }
  }

  const [copied, setCopied] = useState(false)
  async function copy() {
    if (!accountNumber) return
    try { await navigator.clipboard.writeText(accountNumber); setCopied(true) } catch { setError('Could not copy. Check your browser clipboard permissions.') }
  }

  return <>
    {accountNumber
      ? <p className="mt-1 flex flex-wrap items-center gap-2"><span className="text-base font-semibold tracking-wider">{accountNumber}</span><button type="button" onClick={() => void copy()} className="rounded-md border border-slate-300 px-2 py-0.5 text-xs font-medium hover:bg-slate-50">{copied ? 'Copied' : 'Copy'}</button></p>
      : <form onSubmit={(event) => void submit(event)} className="mt-2 space-y-2"><input value={value} onChange={(event) => setValue(event.target.value)} required inputMode="tel" maxLength={20} placeholder="Phone number, e.g. 0803 123 4567" aria-label="Phone number" className="block w-full rounded-lg border border-slate-300 p-2" /><button disabled={busy} className="rounded-lg bg-blue-700 px-3 py-1.5 text-sm font-medium text-white disabled:opacity-50">{busy ? 'Saving…' : 'Get account number'}</button><p className="text-xs text-slate-500">Your account number is your phone number without the first 0. Not yet verified by SMS.</p></form>}
    {error && <p role="alert" className="mt-2 text-sm text-red-700">{error}</p>}
  </>
}

/** Avatar menu: personal details such as email stay out of the dashboard until asked for. */
function ProfileMenu({ profile, logout }: { profile: State<Customer>; logout: () => Promise<void> }) {
  const name = profile.status === 'ready' ? profile.data.display_name : ''
  const initials = name.split(/\s+/).filter(Boolean).slice(0, 2).map((part) => part[0]?.toUpperCase()).join('') || '?'
  return <details className="relative">
    <summary aria-label="Open profile menu" className="flex h-9 w-9 cursor-pointer list-none items-center justify-center rounded-full bg-blue-700 text-sm font-semibold text-white hover:bg-blue-800">{initials}</summary>
    <div className="absolute right-0 z-20 mt-2 w-64 rounded-xl border border-slate-200 bg-white p-4 text-sm shadow-lg">
      {profile.status === 'ready' && <><p className="font-semibold">{profile.data.display_name}</p><p className="mt-1 break-all text-slate-600">{profile.data.email}</p>{profile.data.account_number && <p className="mt-1 text-slate-600">Account {profile.data.account_number}</p>}</>}
      <button onClick={() => void logout()} className="mt-4 w-full rounded-lg border border-slate-300 px-3 py-2 font-medium hover:bg-slate-50">Sign out</button>
    </div>
  </details>
}

function Dashboard({ logout }: { logout: () => Promise<void> }) {
  const [profile, setProfile] = useState<State<Customer>>({ status: 'loading' })
  const [wallets, setWallets] = useState<State<WalletWithDetail[]>>({ status: 'loading' })
  const [transactions, setTransactions] = useState<State<Transaction[]>>({ status: 'loading' })
  const [attempt, setAttempt] = useState(0)
  useEffect(() => {
    const controller = new AbortController()
    const load = <T,>(request: Promise<T>, set: (value: State<T>) => void) => {
      request.then((data) => set({ status: 'ready', data })).catch((error: unknown) => {
        if (!controller.signal.aborted) set({ status: 'error', message: error instanceof Error ? error.message : 'Something went wrong. Please try again.', code: error instanceof ApiError ? error.code : undefined })
      })
    }
    load(getCustomer(controller.signal), setProfile)
    load(getWallets(controller.signal).then((items) => Promise.all(items.map(async (wallet) => ({ wallet, detail: await getWalletDetail(wallet.id, controller.signal) })))), setWallets)
    load(getTransactions(controller.signal), setTransactions)
    return () => controller.abort()
  }, [attempt])
  const retry = () => { setProfile({ status: 'loading' }); setWallets({ status: 'loading' }); setTransactions({ status: 'loading' }); setAttempt((value) => value + 1) }
  if (profile.status === 'error' && profile.code === 'CUSTOMER_NOT_REGISTERED') return <main className="flex min-h-screen items-center justify-center bg-slate-50 px-5 py-10"><section className="w-full max-w-md rounded-2xl border border-slate-200 bg-white p-6 shadow-sm sm:p-9"><p className="text-xl font-bold text-blue-700">PayFlow</p><h1 className="mt-5 text-2xl font-semibold">Complete your account</h1><p className="mt-3 text-sm leading-6 text-slate-600">Enter your details to finish setting up your account and wallet.</p><AccountSetup onComplete={retry} /><div className="mt-5 flex flex-wrap gap-4 text-sm"><button onClick={retry} className="font-medium text-blue-700 underline">Try again</button><button onClick={() => void logout()} className="font-medium text-slate-600 underline">Sign out</button></div></section></main>
  return <div className="min-h-screen bg-slate-50 text-slate-900">
    <header className="sticky top-0 z-10 border-b border-slate-200/80 bg-white/95 backdrop-blur"><div className="mx-auto flex max-w-7xl flex-wrap items-center justify-between gap-3 px-4 py-3 sm:px-6"><Link to="/" className="text-xl font-bold tracking-tight text-blue-800">PayFlow</Link><nav aria-label="Main navigation" className="order-3 flex w-full items-center gap-5 overflow-x-auto whitespace-nowrap text-sm font-medium text-slate-600 sm:order-none sm:w-auto"><a href="#profile" className="hover:text-blue-700">Profile</a><a href="#wallets" className="hover:text-blue-700">Wallets</a><Link to="/transactions" className="hover:text-blue-700">Transactions</Link><Link to="/pay-merchant" className="hover:text-blue-700">Pay merchant</Link><Link to="/assistant" className="hover:text-blue-700">AI assistant</Link></nav><ProfileMenu profile={profile} logout={logout} /></div></header>
    <main id="dashboard" className="mx-auto max-w-7xl space-y-6 px-4 py-7 sm:px-6 sm:py-9"><div className="flex flex-wrap items-end justify-between gap-4"><div><p className="text-sm font-semibold text-blue-700">YOUR ACCOUNT</p><h1 className="mt-1 text-3xl font-bold tracking-tight">Dashboard</h1><p className="mt-1 text-sm text-slate-500">Your PayFlow account at a glance.</p></div><div className="flex flex-wrap gap-2"><a href="#funding" className="rounded-lg bg-blue-700 px-4 py-2.5 text-sm font-semibold text-white shadow-sm hover:bg-blue-800">Fund wallet</a><a href="#send-money" className="rounded-lg border border-slate-300 bg-white px-4 py-2.5 text-sm font-semibold hover:bg-slate-50">Send money</a><button onClick={retry} className="rounded-lg border border-slate-300 bg-white px-4 py-2.5 text-sm font-medium hover:bg-slate-50">Refresh</button></div></div>
      <div className="grid items-stretch gap-5 lg:grid-cols-[minmax(0,1.5fr)_minmax(280px,1fr)]"><div id="wallets"><Panel title="Wallet balances" state={wallets}>{(data) => data.length === 0 ? <div className="rounded-2xl border border-dashed border-slate-300 p-7 text-center"><p className="font-medium">No wallets found</p><p className="mt-1 text-sm text-slate-500">Your wallet will appear here after account setup.</p></div> : <div className="space-y-3">{data.map(({ wallet, detail }) => <div key={wallet.id} className="rounded-2xl bg-gradient-to-br from-blue-950 via-blue-900 to-indigo-950 p-5 text-white shadow-lg sm:p-6"><div className="flex flex-wrap items-start justify-between gap-3"><div><p className="text-sm font-medium text-blue-100">{wallet.currency} wallet</p><p className="mt-1 text-xs text-blue-200">{wallet.status === 'ACTIVE' ? 'Active wallet' : 'Wallet status: ' + wallet.status}</p></div><span className="rounded-full bg-white/10 px-3 py-1 text-xs font-semibold">{wallet.currency}</span></div>{detail.buckets.length === 0 ? <p className="mt-6 text-sm text-blue-100">No balance buckets found.</p> : <div className="mt-5 grid gap-4 sm:grid-cols-3">{detail.buckets.map((bucket) => <div key={bucket.bucket} className="min-w-0"><p className="text-xs text-blue-200">{({ AVAILABLE: 'Available', RESERVED: 'Reserved', PENDING: 'Pending' } as Record<string, string>)[bucket.bucket] ?? 'Balance'}</p><p className="mt-1 break-words text-xl font-bold tracking-tight sm:text-2xl">{money(bucket.balance_minor, bucket.currency)}</p></div>)}</div>}</div>)}</div>}</Panel></div>
      <div id="profile"><Panel title="Customer profile" state={profile}>{(data) => <><dl className="space-y-4 text-sm"><div><dt className="text-slate-500">Name</dt><dd className="mt-1 font-semibold">{data.display_name}</dd></div><div><dt className="text-slate-500">Account number</dt><dd><CustomerPhone accountNumber={data.account_number ?? null} onRegistered={retry} /></dd></div><div><dt className="text-slate-500">Account status</dt><dd className="mt-2"><span className={`inline-flex rounded-full px-2.5 py-1 text-xs font-semibold ${data.status === 'ACTIVE' ? 'bg-emerald-50 text-emerald-800' : 'bg-amber-50 text-amber-900'}`}>{data.status === 'ACTIVE' ? 'Active' : 'Please contact support'}</span></dd></div></dl><Link to="/assistant" className="mt-6 inline-flex text-sm font-semibold text-blue-700 hover:underline">Ask PayFlow AI <span aria-hidden="true" className="ml-1">→</span></Link></>}</Panel></div></div>
            <div className="grid gap-5 lg:grid-cols-2"><Funding wallets={wallets.status === 'ready' ? wallets.data.map(({ wallet }) => wallet) : []} onSuccess={retry} /><SendMoney wallets={wallets.status === 'ready' ? wallets.data.map(({ wallet }) => wallet) : []} onSuccess={retry} /></div>
      <BankLookup />
      <div id="transactions"><Panel title="Recent transactions" state={transactions}>{(data) => data.length === 0 ? <div className="rounded-xl border border-dashed border-slate-300 p-7 text-center"><p className="font-medium">No transactions yet</p><p className="mt-1 text-sm text-slate-500">Completed and pending activity will appear here.</p></div> : <div className="overflow-x-auto"><table className="w-full min-w-[680px] text-left text-sm"><thead className="text-xs uppercase tracking-wide text-slate-500"><tr><th className="p-3">Reference</th><th className="p-3">Type</th><th className="p-3">Amount</th><th className="p-3">Status</th><th className="p-3">Date</th></tr></thead><tbody>{data.map((tx) => <tr key={tx.id} className="border-t border-slate-100"><td className="max-w-52 truncate p-3 font-medium">{tx.reference}</td><td className="p-3">{transactionType(tx.kind)}</td><td className="whitespace-nowrap p-3 font-medium">{money(tx.amount_minor, tx.currency)}</td><td className="p-3"><span className={`inline-flex whitespace-nowrap rounded-full px-2.5 py-1 text-xs font-semibold ring-1 ring-inset ${transactionStatusClass(tx.status)}`}>{transactionStatus(tx.status)}</span></td><td className="whitespace-nowrap p-3 text-slate-600">{new Date(tx.created_at).toLocaleString()}</td></tr>)}</tbody></table></div>}</Panel><Link to="/transactions" className="mt-3 inline-flex text-sm font-semibold text-blue-700 hover:underline">View transaction history <span aria-hidden="true" className="ml-1">→</span></Link></div>
    </main></div>
}

export default function App() {
  const auth = useContext(AuthContext)
  if (!auth) throw new Error('App must be used inside AuthProvider')
  return auth.authenticated ? <Routes><Route path="/transactions" element={<TransactionHistory />} /><Route path="/assistant" element={<AssistantPage />} /><Route path="/pay-merchant" element={<PayMerchantPage />} /><Route path="*" element={<Dashboard logout={auth.logout} />} /></Routes> : <AuthPage />
}
