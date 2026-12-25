import { useCallback, useState } from 'react'
import { Search, UserRound } from 'lucide-react'
import { api, usePolling } from '../api'
import type { Filters } from '../types'
import { label, Notice, StateBadge, time } from './shared'

const NO_FILTERS: Filters = { state: '', reason: '', brand: '', language: '', takeover: '', q: '' }

const STATES = ['AWAITING_REPLY', 'AWAITING_CONFIRMATION', 'WRITE_PENDING', 'RESOLVED', 'ESCALATED', 'CLOSED', 'OPTED_OUT']
const LANGUAGES = ['en', 'hi', 'hinglish', 'ta']

const unique = (values: string[]) => [...new Set(values)].sort()

export default function ConversationList({ selected, onSelect }: { selected: string | null; onSelect: (id: string) => void }) {
  const [filters, setFilters] = useState(NO_FILTERS)
  const { data, error } = usePolling(useCallback(() => api.list(filters), [filters]), 10_000)
  // Brand and reason choices come from the unfiltered list, so picking one does not hide the others.
  const all = usePolling(useCallback(() => api.list(), []), 60_000).data ?? []

  const select = (key: keyof Filters, title: string, options: [string, string][]) => (
    <select
      aria-label={title}
      value={filters[key]}
      onChange={(e) => setFilters({ ...filters, [key]: e.target.value })}
      className="min-w-0 rounded border border-slate-300 bg-white px-1.5 py-1 text-xs"
    >
      <option value="">{title}: all</option>
      {options.map(([value, text]) => (
        <option key={value} value={value}>{text}</option>
      ))}
    </select>
  )
  const labelled = (values: string[]) => values.map((v): [string, string] => [v, label(v)])

  return (
    <div className="flex h-full min-h-0 flex-col rounded-lg border border-slate-200 bg-white">
      <div className="space-y-2 border-b border-slate-200 p-2">
        <label className="flex items-center gap-2 rounded border border-slate-300 px-2 py-1">
          <Search size={14} className="text-slate-400" />
          <input
            value={filters.q}
            onChange={(e) => setFilters({ ...filters, q: e.target.value })}
            placeholder="Search AWB or name"
            aria-label="Search AWB or name"
            className="min-w-0 flex-1 text-sm outline-none"
          />
        </label>
        <div className="grid grid-cols-2 gap-1">
          {select('state', 'State', labelled(STATES))}
          {select('reason', 'Reason', labelled(unique(all.map((c) => c.reason_code))))}
          {select('brand', 'Brand', unique(all.map((c) => c.brand)).map((b) => [b, b]))}
          {select('language', 'Language', LANGUAGES.map((l) => [l, l]))}
          {select('takeover', 'Takeover', [['true', 'human'], ['false', 'AI']])}
        </div>
      </div>
      {error && <Notice error>{error}</Notice>}
      {!data && !error && <Notice>Loading conversations…</Notice>}
      {data?.length === 0 && <Notice>No conversations match.</Notice>}
      <ul className="min-h-0 flex-1 overflow-y-auto">
        {data?.map((c) => (
          <li key={c.id}>
            <button
              type="button"
              onClick={() => onSelect(c.id)}
              aria-current={c.id === selected}
              className={`w-full border-b border-slate-100 px-3 py-2 text-left hover:bg-slate-50 ${c.id === selected ? 'bg-emerald-50' : ''}`}
            >
              <div className="flex items-center justify-between gap-2">
                <span className="truncate text-sm font-medium">{c.customer_name}</span>
                <span className="text-[11px] text-slate-400">{time(c.updated_at)}</span>
              </div>
              <p className="truncate text-xs text-slate-500">
                {c.awb} · {c.brand} · {label(c.reason_code)} · {c.language}
              </p>
              <div className="mt-1 flex items-center gap-1">
                <StateBadge state={c.state} outcome={c.outcome} />
                {c.human_takeover && <UserRound size={13} className="text-blue-600" aria-label="Human takeover" />}
              </div>
            </button>
          </li>
        ))}
      </ul>
    </div>
  )
}
