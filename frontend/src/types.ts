export type ConversationState =
  | 'AWAITING_REPLY'
  | 'AWAITING_CONFIRMATION'
  | 'WRITE_PENDING'
  | 'RESOLVED'
  | 'ESCALATED'
  | 'CLOSED'
  | 'OPTED_OUT'

export interface ConversationSummary {
  id: string
  awb: string
  brand: string
  reason_code: string
  customer_name: string
  language: string | null
  state: ConversationState
  outcome: string | null
  human_takeover: boolean
  estimated_cost_inr: number
  updated_at: string
}

export interface Shipment {
  awb: string
  brand: string
  reason_code: string
  courier_remark: string | null
  attempt_no: number
  attempted_at: string
  payment_mode: string
  cod_amount: number | null
  customer_name: string
  customer_phone: string
  address_line1: string
  address_landmark: string | null
  address_city: string
  address_pincode: string
  tms_status: string
  opted_out: boolean
}

export interface ChatMessage {
  id: number
  sender: 'CUSTOMER' | 'BOT' | 'OPS' | 'SYSTEM'
  content: string
  created_at: string
}

export interface TimelineEvent {
  id: number
  event_type: string
  actor: 'CUSTOMER' | 'BOT' | 'OPS' | 'SYSTEM'
  detail: Record<string, unknown> | null
  conversation_id: string | null
  created_at: string
}

export interface ConversationDetail {
  id: string
  awb: string
  state: ConversationState
  outcome: string | null
  language: string | null
  human_takeover: boolean
  estimated_cost_inr: number
  created_at: string
  updated_at: string
  resolved_at: string | null
  shipment: Shipment
  messages: ChatMessage[]
  shipment_timeline: TimelineEvent[]
}

export interface Metrics {
  contacted: number
  resolved: number
  rescued_count: number
  rescued_pct: number | null
  median_resolve_seconds: number | null
  total_cost_inr: number
  cost_per_rescue_inr: number | null
}

export interface Filters {
  state: string
  reason: string
  brand: string
  language: string
  takeover: string
  q: string
}

export type VoiceCallStatus = 'in_progress' | 'no_answer' | 'hung_up'

export interface VoiceCall {
  conversation_id: string
  language: string
  speech_text: string
}

export interface VoiceTurn {
  speech_text: string
  state: ConversationState
  ended: boolean
  language: string
}

export const TONES = ['friendly', 'formal', 'concise'] as const
export const ACTIONS = ['reattempt', 'address_update', 'prepaid', 'rto'] as const
export const LANGUAGES = ['en', 'hi', 'hinglish', 'ta'] as const

export type Tone = (typeof TONES)[number]

export interface BrandConfig {
  brand: string
  tone: Tone
  allowed_actions: (typeof ACTIONS)[number][]
  languages: (typeof LANGUAGES)[number][]
  updated_at: string | null
}
