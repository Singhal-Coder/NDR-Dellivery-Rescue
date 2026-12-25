import { useEffect, useState } from 'react'
import { api, errorText } from '../api'
import { ACTIONS, LANGUAGES, TONES } from '../types'
import type { BrandConfig, Tone } from '../types'
import { label, Notice, time } from './shared'

/** Loaded once, not polled, so unsaved edits are never overwritten. */
export default function BrandConfigPanel() {
  const [brands, setBrands] = useState<BrandConfig[] | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    api.brands().then(setBrands, (e) => setError(errorText(e)))
  }, [])

  if (error) return <Notice error>{error}</Notice>
  if (!brands) return <Notice>Loading brands…</Notice>
  if (brands.length === 0) return <Notice>No brands configured.</Notice>
  return (
    <div className="grid gap-3 md:grid-cols-2 xl:grid-cols-3">
      {brands.map((brand) => (
        <BrandCard key={brand.brand} initial={brand} />
      ))}
    </div>
  )
}

type Status = { kind: 'idle' | 'saving' | 'saved' } | { kind: 'error'; message: string }

function BrandCard({ initial }: { initial: BrandConfig }) {
  const [config, setConfig] = useState(initial)
  const [status, setStatus] = useState<Status>({ kind: 'idle' })
  const saving = status.kind === 'saving'
  const empty = config.allowed_actions.length === 0 || config.languages.length === 0

  const edit = (change: Partial<BrandConfig>) => {
    setConfig({ ...config, ...change })
    setStatus({ kind: 'idle' })
  }

  const save = async () => {
    setStatus({ kind: 'saving' })
    try {
      setConfig(await api.saveBrand(config))
      setStatus({ kind: 'saved' })
    } catch (e) {
      setStatus({ kind: 'error', message: errorText(e) })
    }
  }

  return (
    <section aria-label={config.brand} className="space-y-3 rounded-lg border border-slate-200 bg-white p-3">
      <header className="flex items-baseline justify-between gap-2">
        <h2 className="font-semibold">{config.brand}</h2>
        {config.updated_at && <span className="text-[11px] text-slate-400">updated {time(config.updated_at)}</span>}
      </header>

      <fieldset disabled={saving} className="space-y-3">
        <label className="flex items-center gap-2 text-sm">
          Tone
          <select
            value={config.tone}
            onChange={(e) => edit({ tone: e.target.value as Tone })}
            className="rounded border border-slate-300 bg-white px-2 py-1 text-sm"
          >
            {TONES.map((tone) => (
              <option key={tone}>{tone}</option>
            ))}
          </select>
        </label>
        <Checks
          title="Allowed actions"
          options={ACTIONS}
          selected={config.allowed_actions}
          onChange={(allowed_actions) => edit({ allowed_actions })}
        />
        <Checks
          title="Languages"
          options={LANGUAGES}
          selected={config.languages}
          onChange={(languages) => edit({ languages })}
        />
      </fieldset>

      <div className="flex items-center gap-3">
        <button
          type="button"
          onClick={save}
          disabled={saving || empty}
          className="rounded bg-emerald-600 px-3 py-1 text-sm text-white disabled:opacity-40"
        >
          {saving ? 'Saving…' : 'Save'}
        </button>
        {empty && <span className="text-xs text-rose-600">Pick at least one action and one language.</span>}
        {status.kind === 'saved' && <span role="status" className="text-xs text-emerald-700">Saved.</span>}
        {status.kind === 'error' && <span role="alert" className="text-xs text-rose-600">{status.message}</span>}
      </div>
    </section>
  )
}

function Checks<T extends string>(props: {
  title: string
  options: readonly T[]
  selected: T[]
  onChange: (next: T[]) => void
}) {
  return (
    <div>
      <p className="mb-1 text-xs text-slate-500">{props.title}</p>
      <div className="flex flex-wrap gap-x-3 gap-y-1">
        {props.options.map((option) => (
          <label key={option} className="flex items-center gap-1 text-sm">
            <input
              type="checkbox"
              checked={props.selected.includes(option)}
              onChange={(e) =>
                props.onChange(props.options.filter((o) => (o === option ? e.target.checked : props.selected.includes(o))))
              }
            />
            {label(option)}
          </label>
        ))}
      </div>
    </div>
  )
}
