import { useEffect, useRef, useState } from 'react'
import type { FormEvent, ReactNode } from 'react'
import { Loader2, Send } from 'lucide-react'
import type { ConversationState } from '../types'

const STATE_STYLE: Record<ConversationState, string> = {
  AWAITING_REPLY: 'bg-amber-100 text-amber-800',
  AWAITING_CONFIRMATION: 'bg-sky-100 text-sky-800',
  WRITE_PENDING: 'bg-violet-100 text-violet-800',
  RESOLVED: 'bg-emerald-100 text-emerald-800',
  ESCALATED: 'bg-rose-100 text-rose-800',
  CLOSED: 'bg-slate-200 text-slate-700',
  OPTED_OUT: 'bg-slate-800 text-white',
}

export const label = (value: string) => value.replaceAll('_', ' ').toLowerCase()

export const time = (iso: string) =>
  new Date(iso).toLocaleString('en-IN', {
    timeZone: 'Asia/Kolkata',
    day: '2-digit',
    month: 'short',
    hour: '2-digit',
    minute: '2-digit',
  })

export function StateBadge({ state, outcome }: { state: ConversationState; outcome?: string | null }) {
  return (
    <span className={`rounded-full px-2 py-0.5 text-[11px] font-medium whitespace-nowrap ${STATE_STYLE[state]}`}>
      {label(state)}
      {outcome && state === 'RESOLVED' && `: ${label(outcome)}`}
    </span>
  )
}

export function Notice({ children, error }: { children: ReactNode; error?: boolean }) {
  return (
    <p role={error ? 'alert' : undefined} className={`p-4 text-center text-sm ${error ? 'text-rose-600' : 'text-slate-500'}`}>
      {children}
    </p>
  )
}

export function Bubble({ right, tone, meta, text }: { right: boolean; tone: string; meta: string; text: string }) {
  return (
    <div className={`flex ${right ? 'justify-end' : 'justify-start'}`}>
      <div className={`max-w-[80%] rounded-lg px-3 py-1.5 shadow-sm ${tone}`}>
        <p className="text-sm break-words whitespace-pre-wrap">{text}</p>
        <p className="mt-0.5 text-right text-[10px] text-slate-500">{meta}</p>
      </div>
    </div>
  )
}

/** Scrolls to the newest message whenever `count` changes, and only then, so reading back is not interrupted. */
export function ChatScroll({ count, children }: { count: number; children: ReactNode }) {
  const box = useRef<HTMLDivElement>(null)
  useEffect(() => {
    box.current?.scrollTo({ top: box.current.scrollHeight })
  }, [count])
  return (
    <div ref={box} className="min-h-0 flex-1 space-y-2 overflow-y-auto bg-[#efeae2] p-3">
      {children}
    </div>
  )
}

/** The text is kept if sending fails. */
export function Composer(props: { placeholder: string; disabled?: boolean; onSend: (text: string) => Promise<boolean> }) {
  const [text, setText] = useState('')
  const [sending, setSending] = useState(false)

  const submit = async (event: FormEvent) => {
    event.preventDefault()
    if (!text.trim() || sending) return
    setSending(true)
    if (await props.onSend(text.trim())) setText('')
    setSending(false)
  }

  return (
    <form onSubmit={submit} className="flex gap-2 border-t border-slate-200 bg-slate-50 p-2">
      <input
        value={text}
        onChange={(e) => setText(e.target.value)}
        placeholder={props.placeholder}
        aria-label={props.placeholder}
        maxLength={4000}
        disabled={props.disabled || sending}
        className="min-w-0 flex-1 rounded-full border border-slate-300 bg-white px-4 py-2 text-sm disabled:bg-slate-100"
      />
      <button
        type="submit"
        aria-label="Send"
        disabled={props.disabled || sending || !text.trim()}
        className="rounded-full bg-emerald-600 p-2.5 text-white disabled:opacity-40"
      >
        {sending ? <Loader2 size={16} className="animate-spin" /> : <Send size={16} />}
      </button>
    </form>
  )
}
