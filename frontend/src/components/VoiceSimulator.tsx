import { useCallback, useEffect, useRef, useState } from 'react'
import { Mic, MicOff, Phone, PhoneOff } from 'lucide-react'
import { api, errorText, usePolling } from '../api'
import type { VoiceCallStatus, VoiceTurn } from '../types'
import { Bubble, ChatScroll, Composer, label, Notice, StateBadge } from './shared'

const OPEN_STATES = ['AWAITING_REPLY', 'AWAITING_CONFIRMATION', 'WRITE_PENDING']

// The Web Speech API is not in TypeScript's DOM types; this is the part used here.
interface Recognition {
  lang: string
  interimResults: boolean
  onresult: ((event: { results: ArrayLike<ArrayLike<{ transcript: string }>> }) => void) | null
  onerror: ((event: { error: string }) => void) | null
  onend: (() => void) | null
  start: () => void
  abort: () => void
}

const speechWindow = window as unknown as {
  SpeechRecognition?: new () => Recognition
  webkitSpeechRecognition?: new () => Recognition
}
const SpeechRecognizer = speechWindow.SpeechRecognition ?? speechWindow.webkitSpeechRecognition

function speak(text: string, lang: string) {
  if (!('speechSynthesis' in window) || !text) return
  const utterance = new SpeechSynthesisUtterance(text)
  utterance.lang = lang
  // Without a matching voice the browser picks one from `lang`.
  const voice = window.speechSynthesis.getVoices().find((v) => v.lang.replace('_', '-') === lang)
  if (voice) utterance.voice = voice
  window.speechSynthesis.cancel()
  window.speechSynthesis.speak(utterance)
}

const hush = () => window.speechSynthesis?.cancel()

/** `autoStartId` is the conversation whose "Trigger Voice Call" button was pressed. */
export default function VoiceSimulator({ autoStartId }: { autoStartId: string | null }) {
  const [id, setId] = useState(autoStartId)
  const ndrs = usePolling(useCallback(() => api.list(), []), 10_000)
  const listed = ndrs.data?.filter((c) => OPEN_STATES.includes(c.state) || c.id === id) ?? []

  return (
    <div className="mx-auto grid h-full min-h-0 w-full max-w-4xl gap-3 md:grid-cols-[1fr_24rem]">
      <div className="flex min-h-0 flex-col rounded-lg border border-slate-200 bg-white p-3">
        <h3 className="text-sm font-semibold">Pick a customer to call</h3>
        {ndrs.error && <Notice error>{ndrs.error}</Notice>}
        {!ndrs.data && !ndrs.error && <Notice>Loading…</Notice>}
        {ndrs.data && listed.length === 0 && (
          <Notice>No open conversations. Start one in the WhatsApp Simulator.</Notice>
        )}
        <ul className="min-h-0 flex-1 overflow-y-auto">
          {listed.map((c) => (
            <li key={c.id}>
              <button
                type="button"
                onClick={() => setId(c.id)}
                className={`w-full border-b border-slate-100 py-1.5 text-left text-xs hover:bg-slate-50 ${id === c.id ? 'bg-emerald-50' : ''}`}
              >
                <span className="font-medium">{c.awb}</span> · {c.customer_name} · {label(c.reason_code)}
              </button>
            </li>
          ))}
        </ul>
      </div>

      <div className="flex min-h-[32rem] flex-col overflow-hidden rounded-lg border border-slate-200 bg-white md:min-h-0">
        {id ? <Call key={id} id={id} autoStart={id === autoStartId} /> : <Notice>Pick a conversation to call.</Notice>}
      </div>
    </div>
  )
}

interface Line {
  fromCustomer: boolean
  text: string
}

function Call({ id, autoStart }: { id: string; autoStart: boolean }) {
  const [lines, setLines] = useState<Line[]>([])
  const [locale, setLocale] = useState('en-IN')
  const [phase, setPhase] = useState<'idle' | 'live' | 'ended'>('idle')
  const [result, setResult] = useState<VoiceTurn | null>(null)
  const [busy, setBusy] = useState(false)
  const [listening, setListening] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const recognition = useRef<Recognition | null>(null)
  const started = useRef(false)

  const stopListening = () => {
    recognition.current?.abort()
    recognition.current = null
    setListening(false)
  }

  const start = useCallback(async () => {
    setBusy(true)
    setError(null)
    try {
      const call = await api.voiceStart(id)
      setLocale(call.language)
      setLines([{ fromCustomer: false, text: call.speech_text }])
      setResult(null)
      setPhase('live')
      speak(call.speech_text, call.language)
    } catch (e) {
      setError(errorText(e))
    }
    setBusy(false)
  }, [id])

  useEffect(() => {
    // The ref keeps React's development double-run from dialling twice.
    if (autoStart && !started.current) {
      started.current = true
      void start()
    }
  }, [autoStart, start])

  useEffect(
    () => () => {
      recognition.current?.abort()
      hush()
    },
    [],
  )

  const send = async (transcript: string, status: VoiceCallStatus) => {
    stopListening()
    hush()
    setBusy(true)
    setError(null)
    try {
      const turn = await api.voiceTurn(id, transcript, status)
      setResult(turn)
      setLocale(turn.language)
      setLines((previous) => [
        ...previous,
        ...(transcript ? [{ fromCustomer: true, text: transcript }] : []),
        ...(turn.speech_text ? [{ fromCustomer: false, text: turn.speech_text }] : []),
      ])
      if (turn.ended) setPhase('ended')
      speak(turn.speech_text, turn.language)
      return true
    } catch (e) {
      setError(errorText(e))
      return false
    } finally {
      setBusy(false)
    }
  }

  // A microphone problem never counts as the customer not answering: only the button does that.
  const listen = () => {
    if (!SpeechRecognizer) return
    hush()
    setError(null)
    const next = new SpeechRecognizer()
    next.lang = locale
    next.interimResults = false
    next.onresult = (event) => void send(event.results[0][0].transcript, 'in_progress')
    next.onerror = (event) => setError(`Microphone: ${event.error}. Type the reply below instead.`)
    next.onend = () => setListening(false)
    recognition.current = next
    next.start()
    setListening(true)
  }

  const hangUp = () =>
    void send('', lines.some((line) => line.fromCustomer) ? 'hung_up' : 'no_answer')

  if (phase === 'idle') {
    return (
      <div className="flex flex-col items-center gap-2 p-6">
        <button
          type="button"
          onClick={() => void start()}
          disabled={busy}
          className="flex items-center gap-2 rounded bg-emerald-600 px-4 py-2 text-sm font-medium text-white disabled:opacity-40"
        >
          <Phone size={16} /> {busy ? 'Calling…' : 'Start call'}
        </button>
        {error && <Notice error>{error}</Notice>}
      </div>
    )
  }

  return (
    <>
      <header className="flex items-center justify-between gap-2 border-b border-slate-200 px-3 py-2">
        <p className="text-sm font-semibold">
          {phase === 'live' ? 'On call' : 'Call ended'} · {locale}
        </p>
        {result && <StateBadge state={result.state} />}
      </header>
      <ChatScroll count={lines.length}>
        {lines.map((line, i) => (
          <Bubble
            key={i}
            right={line.fromCustomer}
            tone={line.fromCustomer ? 'bg-[#d9fdd3]' : 'bg-white'}
            meta={line.fromCustomer ? 'customer said' : 'agent said'}
            text={line.text}
          />
        ))}
      </ChatScroll>
      {error && <Notice error>{error}</Notice>}
      {phase === 'live' ? (
        <>
          <div className="flex flex-wrap gap-2 border-t border-slate-200 p-2">
            {SpeechRecognizer && (
              <button
                type="button"
                onClick={listening ? stopListening : listen}
                disabled={busy}
                className="flex items-center gap-1 rounded bg-blue-600 px-3 py-1.5 text-sm font-medium text-white disabled:opacity-40"
              >
                {listening ? <MicOff size={15} /> : <Mic size={15} />}
                {listening ? 'Stop listening' : 'Speak'}
              </button>
            )}
            <button
              type="button"
              onClick={hangUp}
              disabled={busy}
              className="flex items-center gap-1 rounded bg-rose-600 px-3 py-1.5 text-sm font-medium text-white disabled:opacity-40"
            >
              <PhoneOff size={15} /> Simulate No Answer / Hang Up
            </button>
          </div>
          <p className="px-3 text-[11px] text-slate-500">
            Simulated Speech Input{!SpeechRecognizer && ' (this browser has no speech recognition)'}
          </p>
          <Composer
            placeholder="Type what the customer says"
            disabled={busy}
            onSend={(text) => send(text, 'in_progress')}
          />
        </>
      ) : (
        <div className="flex items-center justify-between gap-2 border-t border-slate-200 p-3 text-xs text-slate-500">
          <span>
            {result && !result.speech_text ? 'No action taken by the agent. See the shipment timeline.' : 'The call is over.'}
          </span>
          <button type="button" onClick={() => void start()} disabled={busy} className="rounded border border-slate-300 px-3 py-1.5 text-sm">
            Call again
          </button>
        </div>
      )}
    </>
  )
}
