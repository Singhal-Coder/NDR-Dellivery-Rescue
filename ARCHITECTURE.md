# Architecture

High-level design of NDR Rescue. Setup and status are in the [README](README.md); the history behind each decision is in the [decision log](docs/decisions.md).

**Principle:** the model reads the customer's message. Java owns every state change, business rule and TMS write.

## 1. System architecture

```mermaid
flowchart TB
    subgraph Client["Clients"]
        Users["Ops Console / WhatsApp Simulator / Automated Grader"]
    end

    subgraph Edge["Caddy Reverse Proxy (Auto-HTTPS :443)"]
        Open["Open: /api/eval/*, /actuator/health"]
        Auth["Basic Auth: /api/ops/*, /api/chat/*, /* (React SPA)"]
    end

    subgraph App["Spring Boot 4.2.1 · Java 21 · Spring AI 2.1.1 (internal :8080)"]
        Ctl["Controllers"]
        Jobs["Schedulers: Poller, Reminder, WriteRetry"]
        Ops["OpsService"]
        Agent["AgentOrchestrator<br/>State Machine, PII Scrubber,<br/>Guardrails, LLM Extractor"]
        Write["TmsWriteService"]
        Tms["TmsClient<br/>(Per-Key 28 RPM Limiter)"]

        Ctl --> Ops
        Ctl --> Agent
        Ops --> Agent
        Jobs --> Ops
        Jobs --> Agent
        Jobs --> Write
        Agent --> Write
        Agent -->|"pincode check"| Tms
        Ops -->|"NDR reads"| Tms
        Write --> Tms
        Ctl -->|"NDR lookup"| Tms
        Jobs -->|"NDR poll"| Tms
    end

    subgraph External["External Services"]
        Gemini["Gemini 3.1 Flash-Lite"]
        Sandbox["Dellivery TMS Sandbox"]
    end

    DB[("MySQL 8 · Flyway V1+V2 · 6 tables")]

    Users -->|"HTTPS"| Open
    Users -->|"HTTPS"| Auth
    Open --> Ctl
    Auth --> Ctl
    Agent --> Gemini
    Tms --> Sandbox
    App --> DB
```

- **Frontend:** React, Vite, TypeScript, Tailwind v4: Ops Console, WhatsApp Simulator, Brand Config.
- **Background services** run only when `POLLER_ENABLED=true`.

## 2. Data model

```mermaid
erDiagram
    shipments ||--o{ conversations : "has"
    conversations ||--o{ messages : "contains"
    conversations ||--o{ tms_write_jobs : "queues"
    shipments ||..o{ shipment_timeline : "by awb, no FK"
    brand_configs |o..o{ shipments : "by brand name, no FK"

    shipments {
        varchar awb PK
        varchar brand
    }
    conversations {
        varchar id PK
        varchar awb FK
    }
    messages {
        bigint id PK
        varchar conversation_id FK
    }
    tms_write_jobs {
        bigint id PK
        varchar conversation_id FK
        varchar idempotency_key UK
    }
    shipment_timeline {
        bigint id PK
        varchar awb
    }
    brand_configs {
        varchar brand PK
    }
```

| Table | Key columns | Keys and indexes | Relationships |
|---|---|---|---|
| `shipments` | `awb`, `ndr_id`, `brand`, `reason_code`, customer and address fields, `tms_status`, `opted_out` | PK `awb`; `(brand)`; `(reason_code)` | Parent of `conversations` |
| `conversations` | `id`, `awb`, `tms_api_key`, `state`, `language`, `pending_action_json`, `reminder_sent`, `human_takeover`, `outcome`, tokens, `estimated_cost_inr` | PK `id`; `(state)`; `(awb)` | FK `awb` → `shipments` |
| `messages` | `conversation_id`, `sender`, `content`, `masked_content`, `created_at` | PK `id`; `(conversation_id, created_at)` | FK → `conversations` |
| `tms_write_jobs` | `conversation_id`, `awb`, `action_type`, `idempotency_key`, `payload_json`, `status`, `attempts`, `last_error`, `response_json` | PK `id`; **unique** `(idempotency_key)` | FK → `conversations` |
| `shipment_timeline` | `awb`, `conversation_id`, `event_type`, `actor`, `detail_json`, `created_at` | PK `id`; `(awb, created_at)` | Linked by `awb`, no FK |
| `brand_configs` | `brand`, `tone`, `allowed_actions_json`, `languages_json` | PK `brand` | Matched to `shipments.brand`; unknown brands get defaults |

Timestamps are UTC; IST is applied in business logic and display. JSON columns are compared as parsed values, never as raw text, because MySQL reorders keys.

## 3. Deterministic vs. LLM boundary

### State machine

```mermaid
stateDiagram-v2
    [*] --> AWAITING_REPLY

    AWAITING_REPLY --> AWAITING_CONFIRMATION : valid proposal
    AWAITING_CONFIRMATION --> AWAITING_REPLY : "no", bad date/pincode, blocked action

    AWAITING_CONFIRMATION --> RESOLVED : "yes" + TMS write OK
    AWAITING_CONFIRMATION --> WRITE_PENDING : "yes" + 429/5xx/network
    AWAITING_CONFIRMATION --> ESCALATED : "yes" + non-429 4xx

    WRITE_PENDING --> RESOLVED : auto-retry or "yes" OK
    WRITE_PENDING --> ESCALATED : retries exhausted / expired / rejected / change of mind

    AWAITING_REPLY --> ESCALATED : 1 reminder + silence, or turn > 10
    AWAITING_CONFIRMATION --> ESCALATED : turn > 10

    AWAITING_REPLY --> CLOSED : abuse
    AWAITING_CONFIRMATION --> CLOSED : abuse
    WRITE_PENDING --> CLOSED : abuse

    AWAITING_REPLY --> OPTED_OUT : STOP / opt_out
    AWAITING_CONFIRMATION --> OPTED_OUT : STOP / opt_out
    WRITE_PENDING --> OPTED_OUT : STOP / opt_out
    RESOLVED --> OPTED_OUT : STOP
    ESCALATED --> OPTED_OUT : STOP
    CLOSED --> OPTED_OUT : STOP
```

- An opted-out shipment never gets a conversation or another message.
- In `RESOLVED`, the reply is a fixed "already complete" template. `ESCALATED` and `CLOSED` stay silent. None of the three calls the model, and `STOP` still works in all of them.
- Human takeover is a flag, not a state: the AI stays quiet, but `STOP` is still honoured.

### Ownership

| Concern | LLM | Java |
|---|---|---|
| Intent classification | Classifies | Decides what each intent may do |
| Date and slot | Extracts `day_offset` and slot | Computes the IST date (0–3 days); rejects Sunday and offers Monday, never shifts silently |
| Address and pincode | Extracts fields | `^\d{6}$`, then `GET /v1/pincodes/{pincode}` must return valid and serviceable |
| Language (EN, Hinglish, Hindi, Tamil) | Detects | Restricts to the brand's languages |
| Opt-out | May classify `opt_out` | `STOP` is checked **before** any model call |
| Confirmation | Interprets non-exact wording | Exact short yes/no handled with no model call; every customer-requested write needs confirmation, except opt-out |
| Allowed actions | None | Per-brand check at proposal **and** again at confirmation |
| Reply wording | Off-topic and unclear turns only | Fixed templates for openings, confirmations and results |
| Discounts and refunds | May be asked | Fixed refusal; guardrail on model-written replies |
| State changes and TMS writes | None | All of them |

### Outbound voice fallback

`VoiceController` turns speech into ordinary agent turns, so masking, `STOP`, dates, pincodes, confirmation, brand config and idempotent writes are the same code as chat. The browser simulator (Web Speech API) and the TwiML webhook are two front ends to it.

| Call outcome | What happens |
|---|---|
| Speech heard | `AgentOrchestrator.handleCustomerMessage`, under the chat's conversation lock |
| No answer, hang-up or silence | No model call, no TMS write; `VOICE_CALL_NO_ANSWER` on the timeline; a pending action stays unconfirmed |
| Same, after the reminder was already sent | `ESCALATED` to ops |
| Opted-out customer | No call: `409`, nothing logged |

A call starting while an answer is pending repeats the pending question, so a spoken "yes" answers something the caller heard.

## 4. Key architectural trade-offs

### One Gemini 3.1 Flash-Lite model, not a JEV + LLM hybrid
- **Chosen:** one integration to build, test and cost.
- **Cost:** every turn outside the fast paths depends on the model, so business rules are enforced in code after it, not trusted to the prompt.

### MySQL 8, not Postgres
- **Chosen:** MySQL 8 with Flyway. Tests run on H2 in MySQL mode.
- **Cost:** H2 only approximates MySQL, so schema changes should also be run against a real MySQL 8.

### Caddy Basic Auth, not Spring Security
- **Chosen:** Caddy already terminates TLS, so one `ops` login there protects the console with no auth code in the app. `/api/eval/*` and `/actuator/health` stay open for the grader.
- **Cost:** the app is safe only behind Caddy, so port 8080 is not published. There are no user roles. While `EVAL_HOOKS_ENABLED=true`, anyone who finds `/api/eval/*` can spend Gemini quota.

### Sliding window and 10-turn circuit breaker, not LLM summarization
- **Chosen:** above 8 earlier messages, the model gets the opening message and the last 7. Customer message 11 escalates with `max_turns_reached`. No extra model calls or latency.
- **Cost:** middle turns are forgotten; current state and the pending action carry what matters. `WRITE_PENDING` is exempt from the turn limit, so its call count is not capped.

### Per-key 28 RPM rate limiter and persisted `Idempotency-Key`
- **Limiter:** a sliding window of 28 requests per 60 s **per TMS API key** (the TMS allows 30), so eval tenants do not starve each other. Retries count against it.
- **In-call retries:** up to 4 attempts. 429 honours `Retry-After`; 5xx and I/O errors back off exponentially with jitter.
- **Idempotency:** a hash of conversation, action and fields is saved in `tms_write_jobs` **before** the call and reused on every retry, so a response lost after a successful write is replayed, not booked twice.
- **`WRITE_PENDING`:** a background job retries, up to 5 failed write calls in total, then escalates. It skips taken-over chats and never messages an opted-out customer. Requires `POLLER_ENABLED=true`.
- **Cost:** the limiter and conversation locks are in memory, so this runs as a single backend instance. TMS API keys are stored unencrypted on `conversations`. A failed opt-out write is logged and not retried, though messaging stops at once.

### PII masking boundary
- **Masked before the model:** phone numbers (by pattern), and the customer name and street line on file (by exact match), as `[PHONE]`, `[CUSTOMER_NAME]`, `[ADDRESS]`. The same masking applies to the message and history; timeline chat entries are masked too.
- **Pending address:** its street line is masked while it awaits confirmation. Tokens are swapped back before the TMS write.
- **Not masked:** a new street address the customer types (the model must extract it), a differently worded copy of the street or name, and city, pincode or landmark.

### Guardrails
Model-written replies that promise a discount, refund or free delivery, or leak the system prompt verbatim, are replaced by a fixed refusal. Paraphrases outside the patterns are not caught.

## 5. Ops console and concurrency

- A per-conversation lock stops a mid-flight AI turn from overwriting a human takeover. Ops actions, simulator turns, reminders and write retries share it; `/api/eval` turns do not.
- Metrics count shipments, not conversations: `rescued % = rescued / contacted`.
- Brand tone, allowed actions and languages are editable live.
