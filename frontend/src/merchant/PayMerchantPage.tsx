import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { getWallets } from '../api/customer'
import type { Wallet } from '../api/customer'
import MerchantPayment from './MerchantPayment'

type WalletState = { status: 'loading' } | { status: 'error'; message: string } | { status: 'ready'; wallets: Wallet[] }

export default function PayMerchantPage() {
  const [wallets, setWallets] = useState<WalletState>({ status: 'loading' })
  const [refresh, setRefresh] = useState(0)
  useEffect(() => {
    const controller = new AbortController()
    getWallets(controller.signal).then((data) => setWallets({ status: 'ready', wallets: data })).catch((error: unknown) => {
      if (!controller.signal.aborted) setWallets({ status: 'error', message: error instanceof Error ? error.message : 'Could not load wallets.' })
    })
    return () => controller.abort()
  }, [refresh])
  const reload = () => { setWallets({ status: 'loading' }); setRefresh((value) => value + 1) }
  return <div className="min-h-screen bg-slate-50 text-slate-900"><header className="border-b border-slate-200 bg-white"><div className="mx-auto flex max-w-6xl items-center justify-between gap-4 px-5 py-4"><Link to="/" className="text-xl font-bold text-blue-700">PayFlow</Link><Link to="/" className="text-sm font-medium text-blue-700">Back to dashboard</Link></div></header><main className="mx-auto max-w-6xl space-y-6 px-5 py-8"><h1 className="text-2xl font-bold">Pay merchant</h1>
    {wallets.status === 'loading' && <p role="status" className="text-sm text-slate-500">Loading wallets…</p>}
    {wallets.status === 'error' && <div><p role="alert" className="text-sm text-red-700">{wallets.message}</p><button onClick={reload} className="mt-3 rounded-lg border border-slate-300 px-4 py-2 text-sm">Retry loading wallets</button></div>}
    <MerchantPayment wallets={wallets.status === 'ready' ? wallets.wallets : []} onSuccess={reload} />
    <Link to="/transactions" className="inline-block text-sm font-medium text-blue-700 underline">View transaction history</Link>
  </main></div>
}
