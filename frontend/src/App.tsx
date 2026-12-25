import { useState } from 'react'
import { PhoneCall } from 'lucide-react'
import BrandConfigPanel from './components/BrandConfigPanel'
import ConversationDetail from './components/ConversationDetail'
import ConversationList from './components/ConversationList'
import MetricsBar from './components/MetricsBar'
import { Notice } from './components/shared'
import VoiceSimulator from './components/VoiceSimulator'
import WhatsAppSimulator from './components/WhatsAppSimulator'

const TABS = [
  ['ops', 'Ops Console'],
  ['simulator', 'WhatsApp Simulator'],
  ['brands', 'Brand Config'],
  ['voice', 'Voice Fallback'],
] as const

export default function App() {
  const [tab, setTab] = useState<(typeof TABS)[number][0]>('ops')
  const [selected, setSelected] = useState<string | null>(null)
  const [called, setCalled] = useState<string | null>(null)

  return (
    <div className="flex min-h-screen flex-col gap-3 bg-slate-100 p-3 text-slate-900 lg:h-screen">
      <header className="flex flex-wrap items-center gap-4">
        <h1 className="text-lg font-semibold">Dellivery NDR Rescue</h1>
        <nav className="flex gap-1">
          {TABS.map(([value, title]) => (
            <button
              key={value}
              type="button"
              onClick={() => {
                setCalled(null) // only the Trigger Voice Call button dials by itself
                setTab(value)
              }}
              aria-current={tab === value}
              className={`rounded px-3 py-1 text-sm ${tab === value ? 'bg-emerald-600 text-white' : 'hover:bg-slate-200'}`}
            >
              {title}
            </button>
          ))}
        </nav>
        {tab === 'ops' && (
          <button
            type="button"
            disabled={!selected}
            title={selected ? undefined : 'Select a conversation first'}
            onClick={() => {
              setCalled(selected)
              setTab('voice')
            }}
            className="ml-auto flex items-center gap-1 rounded bg-blue-600 px-3 py-1 text-sm font-medium text-white disabled:opacity-40"
          >
            <PhoneCall size={14} /> Trigger Voice Call
          </button>
        )}
      </header>

      {tab === 'ops' ? (
        <>
          <MetricsBar />
          <main className="grid min-h-0 flex-1 gap-3 lg:grid-cols-[22rem_1fr] lg:grid-rows-1">
            <div className="h-96 min-h-0 lg:h-auto">
              <ConversationList selected={selected} onSelect={setSelected} />
            </div>
            <div className="h-[40rem] min-h-0 lg:h-auto">
              {selected ? <ConversationDetail key={selected} id={selected} /> : <Notice>Select a conversation.</Notice>}
            </div>
          </main>
        </>
      ) : (
        <main className="min-h-0 flex-1 overflow-y-auto">
          {tab === 'simulator' && <WhatsAppSimulator />}
          {tab === 'brands' && <BrandConfigPanel />}
          {tab === 'voice' && <VoiceSimulator autoStartId={called} />}
        </main>
      )}
    </div>
  )
}
