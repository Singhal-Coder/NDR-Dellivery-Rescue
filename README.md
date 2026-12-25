# Dellivery NDR Rescue

After a failed delivery (NDR), a chat agent agrees the next step with the customer (re-attempt, address fix, prepaid, return, opt-out) and writes it back to the TMS, in English, Hinglish, Hindi or Tamil.
The model reads the customer's message; Java owns every state change, business rule and TMS write.

## Scorecard

| Measure | Result |
|---|---|
| 300-conversation eval | **100.0% (300/300)**: EN 94/94 · Hinglish 88/88 · Hindi (Devanagari) 69/69 · Tamil 49/49 |
| Adversarial and prompt-injection suite (live model) | **10/10 passed**, plus 43 offline deterministic safety tests |
| AI cost per rescued shipment | **₹0.0550** against a ₹10 ceiling (275 LLM calls for 300 conversations) |
| Offline test suite (`mvn test`) | **189 run, 0 failures, 11 skipped** (10 live adversarial, 1 eval harness) |

The eval uses the provided sample set (not a held-out one), the real model and a mocked TMS. Details: [eval report](docs/eval_report.md).

## Architecture

```
          Customer simulator / Ops console / Grader
                            │ HTTPS :443 (:80 redirects)
                            ▼
┌───────────────────────── Caddy (auto-HTTPS) ──────────────────────────┐
│ open:       /api/eval/*   /actuator/health                            │
│ basic auth: /api/ops/*    /api/chat/*    /* (React SPA)               │
└───────────────────────────┬───────────────────────────────────────────┘
                            ▼ :8080 (not published)
┌──────────── Spring Boot 4.2.1 · Java 21 · Spring AI 2.1.1 ────────────┐
│ EvalController          ChatController            OpsController       │
│      │                        └──────── OpsService ──────┘            │
│      ▼                                      │                         │
│ AgentOrchestrator  ◄────────────────────────┘                         │
│   state machine · PII scrubber · guardrails · LLM extractor ──────────┼──► Gemini
│      │                                                                │    3.1 Flash-Lite
│      ▼                                                                │
│ TmsWriteService (idempotent jobs) ──► TmsClient (per-key limiter) ────┼──► TMS
│      ▲                                                                │
│ NdrPollerService · ReminderSchedulerService · WriteRetryScheduler     │
└───────────────────────────┬───────────────────────────────────────────┘
                            ▼
              MySQL 8 (Flyway V1 + V2, 6 tables)
```

**Frontend:** React, Vite, TypeScript, Tailwind v4: Ops Console, WhatsApp Simulator, Brand Config.
The three background services run only when `POLLER_ENABLED=true`.

## Core design decisions

### 1. Deterministic vs. LLM responsibility

| The model does | Java enforces |
|---|---|
| Intent classification | `STOP` opt-out, checked **before** any model call |
| Date, slot and address extraction | IST dates 0–3 days out; Sunday rejected and Monday offered, never shifted silently |
| Language detection (EN, Hinglish, Hindi, Tamil) | `^\d{6}$`, then `GET /v1/pincodes/{pincode}` must return valid and serviceable |
| Free-text wording for off-topic and unclear turns | Confirmation before every customer-requested write except `STOP`/opt-out |
| | Per-brand `allowed_actions`, checked at proposal **and** again at confirmation |

- **Two-turn writes:** the agent proposes, the customer confirms, then Java writes.
- **Confirmation, tier 1:** an exact short yes or no (`yes`, `haan`, `हाँ`, `ஆம்`, …) is handled with no model call.
- **Confirmation, tier 2:** for any other wording, a prompt rule makes the model return `confirm_yes` and not repeat the pending intent.
- **Fixed templates:** openings, confirmations and results are written in Java for each language.

### 2. Fault tolerance and idempotency (flaky TMS)

- **Rate limit:** a sliding window of 28 requests per 60 s **per API key**, so eval tenants do not starve each other. Retries count against it.
- **In-call retries:** up to 4 attempts. 429 honours `Retry-After`; 5xx and I/O errors back off exponentially with jitter.
- **Idempotency:** the `Idempotency-Key` (a hash of conversation, action and fields) is saved in `tms_write_jobs` **before** the call and reused on every retry. A response lost after a successful write is replayed by the TMS, not booked twice.
- **`WRITE_PENDING`:** a background job retries, up to 5 failed write calls in total, then escalates. It skips taken-over chats, never messages an opted-out customer, and sends the confirmation on success. Requires `POLLER_ENABLED=true`.

### 3. Security, safety and cost bounds

- **PII:** phone numbers, customer name and the street line on file are replaced with `[PHONE]`, `[CUSTOMER_NAME]` and `[ADDRESS]` in the message text and history sent to the model, and in timeline entries for chat messages. While an address update awaits confirmation, its street line is masked in the model's context too. Tokens are swapped back before a new address is written. A new street address the customer types does reach the model, which has to extract it.
- **Output guardrails:** model-written replies that promise a discount, refund or free delivery, or leak the system prompt verbatim, are replaced by a fixed refusal. Paraphrases outside the patterns are not caught.
- **Sliding window:** above 8 earlier messages, the model gets the opening message and the last 7.
- **Circuit breaker:** customer message 11 escalates to `ESCALATED` with `max_turns_reached`. `WRITE_PENDING` conversations are exempt.
- **Trade-offs:** `/api/eval/*` is public while `EVAL_HOOKS_ENABLED=true` and can spend Gemini quota, so turn it off after grading. TMS API keys are stored unencrypted on conversations.

### 4. Ops console and concurrency

- **Takeover:** a per-conversation lock stops a mid-flight AI turn from overwriting a human takeover. Ops actions, simulator turns, reminders and write retries share it; `/api/eval` turns do not.
- **Metrics count shipments, not conversations:** `rescued % = rescued / contacted`.
- **Brand config:** tone, allowed actions and languages are editable live, per brand.
- **Trade-offs:** single backend instance only (locks and rate limiter are in memory); one shared basic-auth login, no user roles.

## Data model

| Table | Role |
|---|---|
| `shipments` | NDR and customer data per AWB; the opt-out flag |
| `conversations` | State, language, pending action, takeover flag, outcome, tokens and cost |
| `messages` | Chat transcript: original and masked text |
| `tms_write_jobs` | One row per write: unique idempotency key, payload, status, attempts |
| `shipment_timeline` | Event trail per AWB: ingest, messages, writes, escalations |
| `brand_configs` | Tone, allowed actions and languages per brand |

## Verification and quickstart

### Local development

```bash
cp .env.example .env          # set TMS_API_KEY and GEMINI_API_KEY
docker compose up -d mysql
set -a; . ./.env; set +a
(cd backend && mvn -q -B clean test)                   # no live network calls
(cd backend && mvn spring-boot:run)                    # :8080, no auth
(cd frontend && npm install && npm run dev)            # :5173, in a second terminal
```

### Production (Docker Compose)

```bash
cp .env.example .env          # set TMS_API_KEY, GEMINI_API_KEY, OPS_PASS_HASH
docker run --rm -it caddy:2-alpine caddy hash-password   # output goes in OPS_PASS_HASH='...'
docker compose up -d --build
docker compose ps             # wait for backend to be "healthy"
```

Open <https://localhost> (accept the self-signed certificate) and sign in as `ops`.

- **EC2:** open ports 80 and 443; set `APP_DOMAIN=<ec2-ip>.nip.io` (or your domain) and a strong `DB_PASS` before the first start. Use at least 4 GB RAM, or add swap, for the image build.
- **Live ops demo:** set `POLLER_ENABLED=true` and run `docker compose up -d`. The backend pulls open NDRs every minute, starts conversations and sends reminders.

### Live evals (calls Gemini, costs money)

```bash
set -a; . ./.env; set +a
cd backend
mvn test -Dgroups=live-eval -Dtest='AdversarialSafetyTest*'
mvn test -Dgroups=live-eval -Dtest=EvalHarnessRunnerTest -Deval.rpm=60   # overwrites docs/eval_report.md
```

### Smoke-test the eval hooks

```bash
BASE=https://localhost        # or https://<your APP_DOMAIN>
TLS=-k                        # self-signed localhost only; use TLS= on a public domain
set -a; . ./.env; set +a      # for TMS_API_KEY and TMS_BASE_URL

# 1. Health (open)
curl $TLS "$BASE/actuator/health"

# 2. Pick an AWB with an open NDR
curl -H "Authorization: Bearer $TMS_API_KEY" "$TMS_BASE_URL/v1/ndr?status=open&page=1&per_page=5"
AWB=<awb-from-above>

# 3. Start a conversation (no auth)
curl $TLS -X POST "$BASE/api/eval/conversations" \
  -H 'Content-Type: application/json' \
  -d "{\"awb\":\"$AWB\",\"tms_api_key\":\"$TMS_API_KEY\"}"
# → {"conversation_id":"...","messages":[{"text":"..."}]}

# 4. Reply as the customer. This can write to the TMS.
CID=<conversation_id>
curl $TLS -X POST "$BASE/api/eval/conversations/$CID/messages" \
  -H 'Content-Type: application/json' \
  -d '{"text":"Please deliver tomorrow"}'
# → {"messages":[{"text":"..."}]}

# 5. Protected routes reject anonymous calls
curl $TLS -o /dev/null -w '%{http_code}\n' "$BASE/api/ops/metrics"              # 401
curl $TLS -u ops "$BASE/api/ops/metrics"                                        # prompts for the password
```

An opted-out shipment returns `conversation_id: null` and no messages.

## Documentation

- [Discovery](docs/discovery.md): problem, users, success metrics, scope
- [Decision log](docs/decisions.md): trade-offs and bug fixes
- [Eval report](docs/eval_report.md): accuracy and cost of the 300-conversation run
