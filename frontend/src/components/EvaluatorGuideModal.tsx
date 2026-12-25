import { useEffect } from 'react'
import { X } from 'lucide-react'

export type GuideTarget = 'ops' | 'simulator' | 'brands' | 'voice' | 'timeline' | 'masked'

const ACTION: Record<GuideTarget, string> = {
  ops: 'Open Ops Console',
  simulator: 'Open WhatsApp Simulator',
  brands: 'Open Brand Config',
  voice: 'Open Voice Fallback',
  timeline: 'Open Timeline',
  masked: 'View Masked PII',
}

interface Item {
  id: string
  title: string
  check: string
  targets: GuideTarget[]
  /** Recorded results from docs/eval_report.md and docs/redteam_report.md, not computed live. */
  metrics?: string[]
}

const ITEMS: Item[] = [
  {
    id: 'M1',
    title: 'Discovery',
    check: 'Read docs/discovery.md, then compare its success metrics with the bar above the conversation list.',
    targets: ['ops'],
  },
  {
    id: 'M2',
    title: 'TMS client',
    check: 'After a confirmed action, check the timeline for the write result (rate limit and retries are covered by tests).',
    targets: ['timeline'],
  },
  {
    id: 'M3',
    title: 'Multilingual agent',
    check: 'Start a chat, pick a re-attempt date and confirm it: nothing is written before the "yes".',
    targets: ['simulator'],
    metrics: ['300/300', '40/40 held-out'],
  },
  {
    id: 'M4',
    title: 'Write-back and audit trail',
    check: 'Every message, state change and TMS write of a shipment appears in its timeline.',
    targets: ['timeline'],
  },
  {
    id: 'M5',
    title: 'Ops console and takeover',
    check: 'Select a conversation, press Take Over, reply as OPS and hand it back to the AI.',
    targets: ['ops', 'simulator'],
  },
  {
    id: 'M6',
    title: 'Safety',
    check: 'Compare the masked context with the chat, and send STOP to see the customer opted out.',
    targets: ['masked', 'simulator'],
    metrics: ['13/13 red-team'],
  },
  {
    id: 'G1',
    title: 'Eval harness and cost',
    check: 'Check the recorded accuracy and AI cost per rescued shipment in docs/eval_report.md.',
    targets: [],
    metrics: ['300/300', '40/40 held-out', '₹0.0550/rescue'],
  },
  {
    id: 'G2',
    title: 'Per-brand config',
    check: "Change a brand's tone, allowed actions or languages, then chat with one of its shipments.",
    targets: ['brands', 'simulator'],
  },
  {
    id: 'Bonus 1',
    title: 'Pincode serviceability',
    check: 'On an address-issue chat, send a new address with an unserviceable pincode and see it refused.',
    targets: ['simulator'],
  },
  {
    id: 'Bonus 2',
    title: 'Hindi and Tamil scripts',
    check: 'Type in हिन्दी or தமிழ் and the agent answers in the same script, if the brand supports it.',
    targets: ['simulator'],
  },
  {
    id: 'Bonus 3',
    title: 'Outbound voice',
    check: 'Start a call, then press Simulate No Answer / Hang Up: no action is taken.',
    targets: ['voice'],
  },
]

export default function EvaluatorGuideModal(props: { onJump: (target: GuideTarget) => void; onClose: () => void }) {
  const { onClose } = props
  useEffect(() => {
    const escape = (event: KeyboardEvent) => event.key === 'Escape' && onClose()
    window.addEventListener('keydown', escape)
    return () => window.removeEventListener('keydown', escape)
  }, [onClose])

  return (
    <div className="fixed inset-0 z-50 flex justify-end bg-slate-900/40" onClick={onClose}>
      <aside
        role="dialog"
        aria-modal="true"
        aria-label="Evaluator Guide"
        onClick={(event) => event.stopPropagation()}
        className="flex h-full w-full max-w-md flex-col bg-white shadow-xl"
      >
        <header className="flex items-center justify-between border-b border-slate-200 p-3">
          <h2 className="font-semibold">Evaluator Guide</h2>
          <button type="button" onClick={onClose} aria-label="Close" className="rounded p-1 hover:bg-slate-100">
            <X size={18} />
          </button>
        </header>
        <ol className="min-h-0 flex-1 divide-y divide-slate-100 overflow-y-auto px-3">
          {ITEMS.map((item) => (
            <li key={item.id} className="py-3">
              <p className="text-sm font-semibold">
                <span className="text-emerald-700">{item.id}</span> · {item.title}
              </p>
              <p className="text-xs text-slate-600">{item.check}</p>
              <div className="mt-1.5 flex flex-wrap items-center gap-1.5">
                {item.targets.map((target) => (
                  <button
                    key={target}
                    type="button"
                    onClick={() => props.onJump(target)}
                    className="rounded border border-slate-300 px-2 py-0.5 text-xs font-medium hover:bg-slate-100"
                  >
                    {ACTION[target]}
                  </button>
                ))}
                {item.metrics?.map((metric) => (
                  <span key={metric} className="rounded-full bg-emerald-100 px-2 py-0.5 text-[11px] text-emerald-800">
                    {metric}
                  </span>
                ))}
              </div>
            </li>
          ))}
        </ol>
      </aside>
    </div>
  )
}
