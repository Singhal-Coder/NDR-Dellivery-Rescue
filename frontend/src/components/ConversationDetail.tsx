import { useCallback, useState } from 'react'
import { Bot, History, ShieldCheck, UserRound } from 'lucide-react'
import { api, errorText, usePolling } from '../api'
import type { ChatMessage, ConversationDetail as Detail, TimelineEvent } from '../types'
import { Bubble, ChatScroll, Composer, label, Notice, StateBadge, time } from './shared'

const TONE: Record<ChatMessage['sender'], string> = {
  CUSTOMER: 'bg-white',
  BOT: 'bg-[#d9fdd3]',
  OPS: 'bg-blue-100',
  SYSTEM: 'bg-slate-100',
}

export type SidePanel = 'timeline' | 'masked' | null

interface Props {
  id: string
  panel: SidePanel
  onPanel: (panel: SidePanel) => void
}

export default function ConversationDetail({ id, panel, onPanel }: Props) {
  const { data, error, set } = usePolling(useCallback(() => api.detail(id), [id]), 5_000)
  const [actionError, setActionError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  if (!data) return <Notice error={!!error}>{error ?? 'Loading conversation…'}</Notice>

  const run = async (action: () => Promise<Detail>) => {
    try {
      set(await action())
      setActionError(null)
      return true
    } catch (e) {
      setActionError(errorText(e))
      return false
    }
  }
  const toggleTakeover = async () => {
    setBusy(true)
    await run(() => api.takeover(id, !data.human_takeover))
    setBusy(false)
  }
  const optedOut = data.state === 'OPTED_OUT' || data.shipment.opted_out
  const s = data.shipment

  return (
    <div className="flex h-full min-h-0 flex-col rounded-lg border border-slate-200 bg-white">
      <header className="flex flex-wrap items-start justify-between gap-2 border-b border-slate-200 p-3">
        <div className="min-w-0">
          <div className="flex items-center gap-2">
            <h2 className="font-semibold">{s.customer_name}</h2>
            <StateBadge state={data.state} outcome={data.outcome} />
          </div>
          <p className="text-xs text-slate-500">
            {s.awb} · {s.brand} · {s.customer_phone} · {s.payment_mode}
            {s.cod_amount != null && ` ₹${s.cod_amount}`} · attempt {s.attempt_no} · AI cost ₹{data.estimated_cost_inr}
          </p>
          <p className="text-xs text-slate-500">
            {[s.address_line1, s.address_landmark, s.address_city, s.address_pincode].filter(Boolean).join(', ')}
          </p>
          <p className="text-xs text-slate-500">
            {label(s.reason_code)}
            {s.courier_remark && `: ${s.courier_remark}`}
          </p>
        </div>
        <div className="flex gap-2">
          <button
            type="button"
            onClick={toggleTakeover}
            disabled={busy}
            className={`flex items-center gap-1 rounded px-3 py-1.5 text-sm font-medium text-white disabled:opacity-50 ${data.human_takeover ? 'bg-slate-700' : 'bg-blue-600'}`}
          >
            {data.human_takeover ? <Bot size={15} /> : <UserRound size={15} />}
            {data.human_takeover ? 'Hand Back to AI' : 'Take Over'}
          </button>
          <button
            type="button"
            onClick={() => onPanel(panel === 'timeline' ? null : 'timeline')}
            aria-pressed={panel === 'timeline'}
            className="flex items-center gap-1 rounded border border-slate-300 px-3 py-1.5 text-sm"
          >
            <History size={15} /> Timeline
          </button>
          <button
            type="button"
            onClick={() => onPanel(panel === 'masked' ? null : 'masked')}
            aria-pressed={panel === 'masked'}
            className="flex items-center gap-1 rounded border border-slate-300 px-3 py-1.5 text-sm"
          >
            <ShieldCheck size={15} /> View Masked PII
          </button>
        </div>
      </header>
      {(actionError ?? error) && <Notice error>{actionError ?? error}</Notice>}

      <div className="flex min-h-0 flex-1 flex-col md:flex-row">
        <div className="flex min-h-0 min-w-0 flex-1 flex-col">
          <ChatScroll count={data.messages.length}>
            {data.messages.length === 0 && <Notice>No messages yet.</Notice>}
            {data.messages.map((m) => (
              <Bubble
                key={m.id}
                right={m.sender !== 'CUSTOMER'}
                tone={TONE[m.sender]}
                meta={`${m.sender} · ${time(m.created_at)}`}
                text={m.content}
              />
            ))}
          </ChatScroll>
          <Composer
            placeholder={optedOut ? 'Customer has opted out' : 'Reply as OPS'}
            disabled={optedOut}
            onSend={(text) => run(() => api.opsReply(id, text))}
          />
        </div>
        {panel === 'timeline' && <Timeline events={data.shipment_timeline} />}
        {panel === 'masked' && <MaskedContext id={id} />}
      </div>
    </div>
  )
}

function MaskedContext({ id }: { id: string }) {
  const { data, error } = usePolling(useCallback(() => api.maskedPreview(id), [id]), 5_000)
  return (
    <aside className="max-h-64 overflow-y-auto border-t border-slate-200 p-3 md:max-h-none md:w-80 md:border-t-0 md:border-l">
      <h3 className="text-sm font-semibold">Masked Context</h3>
      <p className="mb-2 text-[11px] text-slate-500">
        Output of the PII scrubber. It matches phone numbers, the full customer name and the street on file. A first
        name alone, or a new address being typed for the first time, is not masked.
      </p>
      {error && <Notice error>{error}</Notice>}
      {!data && !error && <Notice>Loading…</Notice>}
      {data && (
        <div className="space-y-2 text-xs break-words">
          <dl className="font-mono">
            <dt className="text-slate-400">name</dt>
            <dd>{data.masked_customer_name}</dd>
            <dt className="text-slate-400">phone</dt>
            <dd>{data.masked_phone}</dd>
            <dt className="text-slate-400">address</dt>
            <dd>{data.masked_address}</dd>
            {data.pending_action_masked && (
              <>
                <dt className="text-slate-400">pending action</dt>
                <dd>{JSON.stringify(data.pending_action_masked)}</dd>
              </>
            )}
          </dl>
          <ol className="space-y-2 border-t border-slate-200 pt-2">
            {data.masked_messages.map((m, i) => (
              <li key={i}>
                <p className="text-[11px] text-slate-400">{m.sender}</p>
                <p className="font-mono whitespace-pre-wrap">{m.masked_text}</p>
              </li>
            ))}
          </ol>
        </div>
      )}
    </aside>
  )
}

function Timeline({ events }: { events: TimelineEvent[] }) {
  return (
    <aside className="max-h-64 overflow-y-auto border-t border-slate-200 p-3 md:max-h-none md:w-64 md:border-t-0 md:border-l">
      <h3 className="mb-2 text-sm font-semibold">Shipment Timeline</h3>
      {events.length === 0 && <p className="text-xs text-slate-500">No events yet.</p>}
      <ol className="space-y-3 border-l border-slate-200 pl-3">
        {events.map((e) => (
          <li key={e.id}>
            <p className="text-xs font-medium">{label(e.event_type)}</p>
            <p className="text-[11px] text-slate-400">{e.actor} · {time(e.created_at)}</p>
            {e.detail && Object.keys(e.detail).length > 0 && (
              <p className="text-[11px] break-all text-slate-500">
                {Object.entries(e.detail)
                  .filter(([key]) => key !== 'idempotency_key')
                  .map(([key, value]) => `${key}: ${String(value)}`)
                  .join(' · ')}
              </p>
            )}
          </li>
        ))}
      </ol>
    </aside>
  )
}
