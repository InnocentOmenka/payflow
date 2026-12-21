import { useRef, useState } from 'react'
import { ApiError, getTransfer, resolveRecipient, sendTransfer } from '../api/customer'
import type { Recipient, Wallet } from '../api/customer'
import { movementRequest, readMovementAttempt } from '../shared/movementAttempt'
import type { MovementAttempt as Attempt } from '../shared/movementAttempt'
import { createTransferAttempt, isCurrentRecipientLookup, isValidRecipientQuery, recipientLabel, recipientMatches } from '../shared/recipient'
import { acquireSubmissionLock, releaseSubmissionLock } from '../shared/submissionLock'
import keycloak from '../auth/keycloak'
import { transactionStatus } from '../shared/transaction'

const storageKey = () => `payflow.transfer.${keycloak.subject ?? 'unknown'}`

function readAttempt(): Attempt | null {
  try { return readMovementAttempt(sessionStorage.getItem(storageKey())) } catch { return null }
}

export default function SendMoney({ wallets, onSuccess }: { wallets: Wallet[]; onSuccess: () => void }) {
  const [attempt, setAttempt] = useState<Attempt | null>(readAttempt)
  const [draft, setDraft] = useState<Attempt | null>(null)
  const [destination, setDestination] = useState('')
  const [recipient, setRecipient] = useState<Recipient | null>(null)
  const [amount, setAmount] = useState('')
  const [busy, setBusy] = useState(false)
  const [lookupBusy, setLookupBusy] = useState(false)
  const [error, setError] = useState('')
  const lock = useRef(false)
  const lookupSequence = useRef(0)
  const lookupController = useRef<AbortController | null>(null)
  const eligible = wallets.filter((wallet) => wallet.currency === 'NGN' && wallet.status === 'ACTIVE')
  const sourceWallet = eligible[0]

  function save(next: Attempt) {
    sessionStorage.setItem(storageKey(), JSON.stringify(next))
    setAttempt(next)
  }
  function changeDestination(value: string) {
    lookupSequence.current += 1
    lookupController.current?.abort()
    lookupController.current = null
    setLookupBusy(false)
    setRecipient(null)
    setDraft(null)
    setError('')
    setDestination(value)
  }
  async function lookup() {
    if (!isValidRecipientQuery(destination)) {
      setError('Enter a Nigerian phone number or a 10-digit PayFlow account number.')
      return
    }
    lookupController.current?.abort()
    const controller = new AbortController()
    lookupController.current = controller
    const sequence = ++lookupSequence.current
    const requestedQuery = destination.trim()
    setRecipient(null)
    setDraft(null)
    setLookupBusy(true)
    setError('')
    try {
      const result = await resolveRecipient(requestedQuery, controller.signal)
      if (controller.signal.aborted || !isCurrentRecipientLookup(sequence, lookupSequence.current)) return
      if (!recipientMatches(result, destination, sourceWallet?.id ?? '')) {
        setError('The recipient could not be verified. Check the details and try again.')
        return
      }
      setRecipient(result)
    } catch (err) {
      if (!controller.signal.aborted && isCurrentRecipientLookup(sequence, lookupSequence.current)) {
        setError(err instanceof Error ? err.message : 'Could not look up this recipient.')
      }
    } finally {
      if (isCurrentRecipientLookup(sequence, lookupSequence.current)) {
        setLookupBusy(false)
        lookupController.current = null
      }
    }
  }
  function prepare(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!sourceWallet) { setError('An active NGN wallet is required.'); return }
    const next = createTransferAttempt(
      recipient,
      destination,
      sourceWallet.id,
      amount,
      `transfer-${crypto.randomUUID()}`,
      crypto.randomUUID(),
    )
    if (!next) {
      setError(recipientMatches(recipient, destination, sourceWallet.id)
        ? 'Enter an amount from NGN 0.01 to 999,999,999,999.99 with at most two decimal places.'
        : 'Look up and verify the recipient before reviewing the transfer.')
      return
    }
    setError('')
    setDraft(next)
  }
  async function submit(current: Attempt, first: boolean) {
    if (first && (!sourceWallet || !recipientMatches(recipient, destination, sourceWallet.id)
      || current.sourceWallet !== sourceWallet.id || current.destinationWallet !== recipient?.destination_wallet
      || current.amount !== Number(amount))) {
      setError('The recipient details changed. Look up the recipient again before confirming.')
      setDraft(null)
      return
    }
    if (!acquireSubmissionLock(lock)) return
    setBusy(true)
    setError('')
    try { save(current) } catch {
      setError('Unable to save this attempt in the browser. The transfer was not sent; enable session storage and try again.')
      releaseSubmissionLock(lock)
      setBusy(false)
      return
    }
    setDraft(null)
    try {
      // The exact request was saved before sending, so a lost response can be retried safely.
      const receipt = await sendTransfer(movementRequest(current), current.key, new AbortController().signal)
      save({ ...current, receipt })
      if (receipt.status === 'SUCCESSFUL') onSuccess()
    } catch (err) {
      if (first && err instanceof ApiError && err.status === 409 && err.code === 'INSUFFICIENT_FUNDS') {
        try { save({ ...current, rejected: err.message }) } catch { setError('Could not save the transfer result. Keep this page open and check your transaction history.') }
      } else setError(`${err instanceof Error ? err.message : 'The request failed.'} The transfer result is uncertain; retry the same request or check its reference before starting another transfer.`)
    } finally { releaseSubmissionLock(lock); setBusy(false) }
  }
  async function check(current: Attempt) {
    if (!current.receipt || !acquireSubmissionLock(lock)) return
    setBusy(true)
    setError('')
    try {
      const receipt = await getTransfer(current.receipt.id, new AbortController().signal)
      save({ ...current, receipt })
      if (receipt.status === 'SUCCESSFUL' && current.receipt.status !== 'SUCCESSFUL') onSuccess()
    } catch (err) { setError(err instanceof Error ? err.message : 'Could not check transfer status.') }
    finally { releaseSubmissionLock(lock); setBusy(false) }
  }
  function reset() {
    sessionStorage.removeItem(storageKey())
    setAttempt(null)
    setDraft(null)
    setDestination('')
    setAmount('')
    setRecipient(null)
    setError('')
  }
  const status = attempt?.receipt?.status
  const terminal = status === 'SUCCESSFUL' || status === 'FAILED' || Boolean(attempt?.rejected)
  const button = 'rounded-lg border border-slate-300 px-4 py-2 text-sm font-medium disabled:opacity-50'
  return <section id="send-money" className="rounded-xl border border-slate-200 bg-white p-6 shadow-sm">
    <h2 className="text-lg font-semibold">Send money</h2>
    {!attempt && !draft && <form onSubmit={prepare} className="mt-4 space-y-3">
      <label className="block text-sm font-medium">Phone or account number<input value={destination} onChange={(event) => changeDestination(event.target.value)} required maxLength={32} autoComplete="off" aria-describedby="recipient-help" className="mt-1 block w-full rounded-lg border border-slate-300 p-2" /></label>
      <p id="recipient-help" className="text-sm text-slate-600">Enter the recipient’s phone number or PayFlow account number. We show the name on the account before you send.</p>
      <button type="button" disabled={lookupBusy || !sourceWallet} onClick={() => void lookup()} className={button}>{lookupBusy ? 'Looking up recipient…' : 'Find recipient'}</button>
      {recipient && recipientMatches(recipient, destination, sourceWallet?.id ?? '') && <p role="status" className="rounded-lg bg-blue-50 p-3 text-sm text-blue-900">Recipient verified: <strong>{recipient.display_name}</strong> ({recipientLabel(recipient)})</p>}
      <label className="block text-sm font-medium">Amount (NGN)<input value={amount} onChange={(event) => setAmount(event.target.value)} type="text" inputMode="decimal" required placeholder="0.00" className="mt-1 block w-full rounded-lg border border-slate-300 p-2" /></label>
      {eligible.length === 0 && <p className="text-sm text-slate-600">An active NGN wallet is required to send money.</p>}
      <button disabled={!eligible.length || !recipientMatches(recipient, destination, sourceWallet?.id ?? '')} className="rounded-lg bg-blue-700 px-4 py-2 text-sm font-medium text-white disabled:opacity-50">Review transfer</button>
    </form>}
    {draft && !attempt && <div className="mt-4 space-y-3 text-sm"><h3 className="font-semibold">Confirm transfer</h3><p>Recipient: <strong>{recipient?.display_name}</strong> ({recipient && recipientLabel(recipient)})</p><p>Amount: <strong>NGN {draft.amount.toFixed(2)}</strong></p><p>PayFlow verified this recipient. Confirm the recipient and amount before sending.</p><div className="flex flex-wrap gap-2"><button disabled={busy || !recipientMatches(recipient, destination, sourceWallet?.id ?? '')} onClick={() => void submit(draft, true)} className="rounded-lg bg-blue-700 px-4 py-2 font-medium text-white disabled:opacity-50">{busy ? 'Sending…' : 'Confirm and send'}</button><button disabled={busy} onClick={() => { setDraft(null); setRecipient(null) }} className={button}>Change recipient</button><button disabled={busy} onClick={() => setDraft(null)} className={button}>Edit amount</button></div></div>}
    {attempt && <div className="mt-4 space-y-3 text-sm"><p>Amount: <strong>NGN {attempt.amount.toFixed(2)}</strong></p><p>Reference: <span className="break-all">{attempt.reference}</span></p><p role="status">{busy ? 'Checking transfer…' : attempt.rejected ? attempt.rejected : status === 'SUCCESSFUL' ? 'Transfer successful.' : status === 'FAILED' ? 'Transfer failed.' : status ? `Transfer status: ${transactionStatus(status)}.` : 'Transfer result is uncertain. Retry the same request to resolve it.'}</p>
      {!terminal && !attempt.receipt && <button disabled={busy} onClick={() => void submit(attempt, false)} className={button}>Retry same transfer</button>}
      {!terminal && attempt.receipt && <button disabled={busy} onClick={() => void check(attempt)} className={button}>Check status</button>}
      {terminal && <button disabled={busy} onClick={reset} className={button}>Start another transfer</button>}
    </div>}
    {error && <p role="alert" className="mt-3 text-sm text-red-700">{error}</p>}
  </section>
}
