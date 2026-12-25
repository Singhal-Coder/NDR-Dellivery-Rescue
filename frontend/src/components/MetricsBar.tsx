import { api, usePolling } from '../api'

const duration = (seconds: number) => {
  if (seconds < 60) return `${seconds}s`
  if (seconds < 3600) return `${Math.floor(seconds / 60)}m ${seconds % 60}s`
  return `${Math.floor(seconds / 3600)}h ${Math.floor((seconds % 3600) / 60)}m`
}

export default function MetricsBar() {
  const { data, error } = usePolling(api.metrics, 10_000)
  const cards = [
    { title: 'Contacted', value: data?.contacted, hint: 'shipments' },
    { title: 'Resolved', value: data?.resolved, hint: 'shipments' },
    {
      title: 'Rescued %',
      value: data?.rescued_pct == null ? null : `${data.rescued_pct}%`,
      hint: data ? `${data.rescued_count} rescued` : '',
    },
    {
      title: 'Median resolve time',
      value: data?.median_resolve_seconds == null ? null : duration(data.median_resolve_seconds),
      hint: 'first message to resolved',
    },
    {
      title: '₹ / rescue',
      value: data?.cost_per_rescue_inr == null ? null : `₹${data.cost_per_rescue_inr.toFixed(2)}`,
      hint: data ? `₹${data.total_cost_inr.toFixed(2)} AI cost in total` : '',
    },
  ]
  return (
    <section aria-label="Metrics">
      {error && <p role="alert" className="mb-1 text-xs text-rose-600">Metrics: {error}</p>}
      <div className="grid grid-cols-2 gap-2 sm:grid-cols-5">
        {cards.map((card) => (
          <div key={card.title} className="rounded-lg border border-slate-200 bg-white px-3 py-2">
            <p className="text-xs text-slate-500">{card.title}</p>
            <p className="text-xl font-semibold">{card.value ?? '—'}</p>
            <p className="truncate text-[11px] text-slate-400">{card.hint}</p>
          </div>
        ))}
      </div>
    </section>
  )
}
