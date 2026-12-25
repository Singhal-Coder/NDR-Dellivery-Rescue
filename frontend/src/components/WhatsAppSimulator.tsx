import { useCallback, useState } from 'react'
import type { FormEvent } from 'react'
import { api, errorText, usePolling } from '../api'
import type { ConversationDetail } from '../types'
import { Bubble, ChatScroll, Composer, label, Notice, StateBadge, time } from './shared'

const OPEN_STATES = ['AWAITING_REPLY', 'AWAITING_CONFIRMATION', 'WRITE_PENDING']

export default function WhatsAppSimulator() {
  const [awb, setAwb] = useState('')
  const [chat, setChat] = useState<ConversationDetail | null>(null)
  const [starting, setStarting] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const ndrs = usePolling(useCallback(() => api.list(), []), 10_000)
  const open = ndrs.data?.filter((c) => OPEN_STATES.includes(c.state)) ?? []

  const start = async (load: () => Promise<ConversationDetail>) => {
    setStarting(true)
    setError(null)
    try {
      setChat(await load())
    } catch (e) {
      setError(errorText(e))
    }
    setStarting(false)
  }
  const submit = (event: FormEvent) => {
    event.preventDefault()
    if (awb.trim()) void start(() => api.startChat(awb.trim()))
  }

  return (
    <div className="mx-auto grid h-full min-h-0 w-full max-w-4xl gap-3 md:grid-cols-[1fr_24rem]">
      <div className="flex min-h-0 flex-col rounded-lg border border-slate-200 bg-white p-3">
        <form onSubmit={submit} className="flex gap-2">
          <input
            value={awb}
            onChange={(e) => setAwb(e.target.value)}
            placeholder="Paste an AWB"
            aria-label="AWB"
            className="min-w-0 flex-1 rounded border border-slate-300 px-3 py-1.5 text-sm"
          />
          <button
            type="submit"
            disabled={starting || !awb.trim()}
            className="rounded bg-emerald-600 px-3 py-1.5 text-sm font-medium text-white disabled:opacity-40"
          >
            {starting ? 'Starting…' : 'Start chat'}
          </button>
        </form>
        {error && <Notice error>{error}</Notice>}
        <h3 className="mt-3 text-sm font-semibold">Open NDRs</h3>
        {ndrs.error && <Notice error>{ndrs.error}</Notice>}
        {!ndrs.data && !ndrs.error && <Notice>Loading…</Notice>}
        {ndrs.data && open.length === 0 && <Notice>No open NDRs. Paste an AWB to start one.</Notice>}
        <ul className="min-h-0 flex-1 overflow-y-auto">
          {open.map((c) => (
            <li key={c.id}>
              <button
                type="button"
                disabled={starting}
                onClick={() => void start(() => api.detail(c.id))}
                className={`w-full border-b border-slate-100 py-1.5 text-left text-xs hover:bg-slate-50 ${chat?.id === c.id ? 'bg-emerald-50' : ''}`}
              >
                <span className="font-medium">{c.awb}</span> · {c.customer_name} · {label(c.reason_code)}
              </button>
            </li>
          ))}
        </ul>
      </div>

      <div className="flex min-h-[32rem] flex-col overflow-hidden rounded-3xl border-8 border-slate-800 bg-white md:min-h-0">
        {chat ? <Phone key={chat.id} initial={chat} /> : <Notice>Pick an NDR or paste an AWB to start chatting.</Notice>}
      </div>
    </div>
  )
}

/** The chat as the customer sees it: their messages on the right. */
function Phone({ initial }: { initial: ConversationDetail }) {
  const { data, error, set } = usePolling(useCallback(() => api.detail(initial.id), [initial.id]), 5_000)
  const [pending, setPending] = useState<string | null>(null)
  const [sendError, setSendError] = useState<string | null>(null)
  const chat = data ?? initial

  const send = async (text: string) => {
    setPending(text)
    setSendError(null)
    try {
      set(await api.customerMessage(chat.id, text))
      return true
    } catch (e) {
      setSendError(errorText(e))
      return false
    } finally {
      setPending(null)
    }
  }

  return (
    <>
      <header className="flex items-center justify-between gap-2 bg-[#075e54] px-3 py-2 text-white">
        <div className="min-w-0">
          <p className="truncate text-sm font-semibold">{chat.shipment.brand}</p>
          <p className="truncate text-[11px] opacity-80">{chat.awb}{chat.human_takeover && ' · with our team'}</p>
        </div>
        <StateBadge state={chat.state} outcome={chat.outcome} />
      </header>
      <ChatScroll count={chat.messages.length + (pending ? 1 : 0)}>
        {chat.messages.map((m) => (
          <Bubble
            key={m.id}
            right={m.sender === 'CUSTOMER'}
            tone={m.sender === 'CUSTOMER' ? 'bg-[#d9fdd3]' : 'bg-white'}
            meta={time(m.created_at)}
            text={m.content}
          />
        ))}
        {pending && <Bubble right tone="bg-[#d9fdd3] opacity-60" meta="sending…" text={pending} />}
      </ChatScroll>
      {(sendError ?? error) && <Notice error>{sendError ?? error}</Notice>}
      <Composer placeholder="Type in English, हिन्दी, Hinglish or தமிழ்" onSend={send} />
    </>
  )
}
