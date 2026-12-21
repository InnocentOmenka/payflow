import { useContext, useEffect, useRef, useState } from 'react'
import type { FormEvent } from 'react'
import { Link } from 'react-router-dom'
import { AuthContext } from '../auth/AuthContext'
import { ApiError, askAssistant } from '../api/customer'
import { historyForRequest, withoutCitationMarkers } from './assistant'
import type { ChatTurn } from './assistant'

const suggestions = ['What is my balance?', 'Why is a transaction under review?', 'How do I pay a merchant?']

function errorMessage(error: unknown) {
  if (error instanceof ApiError && error.status === 429) return 'You are sending questions quickly. Please wait a minute and try again.'
  if (error instanceof ApiError && error.status === 503) return 'The assistant is unavailable right now. Please try again later.'
  return error instanceof Error ? error.message : 'The assistant could not answer. Please try again.'
}

export default function AssistantPage() {
  const auth = useContext(AuthContext)
  // The chat lives only in this component: nothing is stored, and a refresh starts fresh.
  const [turns, setTurns] = useState<ChatTurn[]>([])
  const [draft, setDraft] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const controller = useRef<AbortController | null>(null)
  const bottom = useRef<HTMLDivElement>(null)

  useEffect(() => () => controller.current?.abort(), [])
  useEffect(() => {
    bottom.current?.scrollIntoView?.({ behavior: 'smooth' })
  }, [turns, busy])

  async function send(question: string) {
    const message = question.trim()
    if (!message || busy) return
    const history = historyForRequest(turns)
    controller.current = new AbortController()
    setTurns((current) => [...current, { role: 'user', content: message }])
    setDraft('')
    setError('')
    setBusy(true)
    try {
      const reply = await askAssistant(message, history, controller.current.signal)
      setTurns((current) => [...current, { role: 'assistant', content: reply.answer, citations: reply.citations }])
    } catch (err) {
      if (!controller.current.signal.aborted) setError(errorMessage(err))
    } finally {
      setBusy(false)
    }
  }
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    void send(draft)
  }

  return <div className="flex min-h-screen flex-col bg-slate-50 text-slate-900">
    <header className="border-b border-slate-200 bg-white"><div className="mx-auto flex max-w-4xl items-center justify-between gap-4 px-5 py-4"><Link to="/" className="text-xl font-bold text-blue-700">PayFlow</Link><div className="flex items-center gap-4"><Link to="/" className="text-sm font-medium text-blue-700">Back to dashboard</Link><button onClick={() => void auth?.logout()} className="text-sm font-medium text-slate-600">Sign out</button></div></div></header>
    <main className="mx-auto flex w-full max-w-4xl flex-1 flex-col px-5 py-6">
      <p className="text-sm font-semibold text-blue-700">PAYFLOW AI</p>
      <h1 className="mt-1 text-2xl font-bold">Ask about your wallet</h1>
      <p className="mt-2 text-sm text-slate-600">The assistant explains how PayFlow works and can look up your own balance and transactions. It cannot move money. Never share your password, OTP or PIN.</p>

      <section aria-label="Conversation" aria-live="polite" className="mt-6 flex-1 space-y-4">
        {turns.length === 0 && <div className="flex flex-wrap gap-2">{suggestions.map((s) => <button key={s} onClick={() => void send(s)} className="rounded-full border border-slate-300 bg-white px-3 py-1.5 text-sm hover:bg-slate-100">{s}</button>)}</div>}
        {turns.map((turn, index) => turn.role === 'user'
          ? <div key={index} className="ml-auto max-w-[80%] rounded-2xl bg-blue-700 px-4 py-2 text-sm text-white">{turn.content}</div>
          : <div key={index} className="max-w-[85%] rounded-2xl border border-slate-200 bg-white px-4 py-3 text-sm shadow-sm">
              {/* Plain text only: answers are never rendered as HTML. */}
              <p className="whitespace-pre-wrap">{withoutCitationMarkers(turn.content)}</p>
              {turn.citations.length > 0 && <div className="mt-2 flex flex-wrap gap-1.5">{turn.citations.map((c) => <span key={c.id} className="rounded-full bg-slate-100 px-2 py-0.5 text-xs text-slate-600">Source: {c.title}</span>)}</div>}
            </div>)}
        {busy && <p role="status" className="text-sm text-slate-500">Thinking…</p>}
        {error && <p role="alert" className="text-sm text-red-700">{error}</p>}
        <div ref={bottom} />
      </section>

      <form onSubmit={submit} className="sticky bottom-0 mt-4 flex gap-2 bg-slate-50 py-3">
        <label htmlFor="assistant-input" className="sr-only">Your question</label>
        <input id="assistant-input" value={draft} onChange={(e) => setDraft(e.target.value)} maxLength={2000} autoComplete="off" placeholder="Ask a question" className="flex-1 rounded-lg border border-slate-300 bg-white p-2.5 text-sm" />
        <button disabled={busy || !draft.trim()} className="rounded-lg bg-blue-700 px-4 py-2 text-sm font-medium text-white disabled:opacity-50">Send</button>
      </form>
    </main>
  </div>
}
