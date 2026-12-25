import { useCallback, useEffect, useRef, useState } from 'react'
import type { BrandConfig, ConversationDetail, ConversationSummary, Filters, Metrics, VoiceCall, VoiceCallStatus, VoiceTurn } from './types'

export interface MaskedPreview {
  masked_customer_name: string
  masked_phone: string
  masked_address: string
  masked_messages: { sender: string; masked_text: string }[]
  pending_action_masked: Record<string, string> | null
}

const ERRORS: Record<number, string> = {
  400: 'The request was not valid.',
  404: 'Not found. Check the AWB.',
  409: 'The customer has opted out.',
  502: 'The TMS could not be reached.',
}

async function request<T>(path: string, body?: unknown, method = 'POST'): Promise<T> {
  const response = await fetch(
    path,
    body === undefined
      ? undefined
      : { method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) },
  )
  if (!response.ok) {
    throw new Error(ERRORS[response.status] ?? `Request failed (${response.status}). Is the backend running?`)
  }
  return response.json() as Promise<T>
}

const conversation = (id: string) => `/api/ops/conversations/${encodeURIComponent(id)}`

export const api = {
  list: (filters: Partial<Filters> = {}) => {
    const query = new URLSearchParams(Object.entries(filters).filter(([, value]) => value))
    return request<ConversationSummary[]>(`/api/ops/conversations?${query}`)
  },
  detail: (id: string) => request<ConversationDetail>(conversation(id)),
  maskedPreview: (id: string) => request<MaskedPreview>(`${conversation(id)}/masked-preview`),
  takeover: (id: string, takeover: boolean) =>
    request<ConversationDetail>(`${conversation(id)}/takeover`, { takeover }),
  opsReply: (id: string, text: string) => request<ConversationDetail>(`${conversation(id)}/reply`, { text }),
  metrics: () => request<Metrics>('/api/ops/metrics'),
  brands: () => request<BrandConfig[]>('/api/ops/brands'),
  saveBrand: ({ brand, tone, allowed_actions, languages }: BrandConfig) =>
    request<BrandConfig>(`/api/ops/brands/${encodeURIComponent(brand)}`, { tone, allowed_actions, languages }, 'PUT'),
  startChat: (awb: string) => request<ConversationDetail>('/api/chat/start', { awb }),
  customerMessage: (id: string, text: string) =>
    request<ConversationDetail>(`/api/chat/${encodeURIComponent(id)}/messages`, { text }),
  voiceStart: (id: string) => request<VoiceCall>('/api/voice/call/start', { conversation_id: id }),
  voiceTurn: (id: string, transcript: string, status: VoiceCallStatus) =>
    request<VoiceTurn>(`/api/voice/call/${encodeURIComponent(id)}/turn`, { transcript, call_status: status }),
}

export const errorText = (error: unknown) => (error instanceof Error ? error.message : 'Something went wrong.')

/**
 * Loads now and then every `intervalMs`. `set` replaces the data with a newer copy (a mutation's response);
 * any load still in flight is then discarded, so it cannot put the old state back.
 */
export function usePolling<T>(load: () => Promise<T>, intervalMs: number) {
  const [data, setData] = useState<T | null>(null)
  const [error, setError] = useState<string | null>(null)
  const version = useRef(0)

  useEffect(() => {
    const refresh = async () => {
      const started = ++version.current
      try {
        const next = await load()
        if (started === version.current) {
          setData(next)
          setError(null)
        }
      } catch (e) {
        if (started === version.current) setError(errorText(e))
      }
    }
    void refresh()
    const timer = setInterval(refresh, intervalMs)
    return () => {
      clearInterval(timer)
      version.current++
    }
  }, [load, intervalMs])

  const set = useCallback((next: T) => {
    version.current++
    setData(next)
    setError(null)
  }, [])

  return { data, error, set }
}
