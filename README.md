# Dellivery NDR Rescue

[For Reviewers](#scorecard) · [Live Demo & Test Logins](#test-logins) · [Architecture](ARCHITECTURE.md) · [Feature Status](#feature-status) · [Eval & Latency](docs/eval_report.md) · [Red-Team Audit](docs/redteam_report.md) · [AI Usage Log](#ai-usage-log)

After a failed delivery (NDR), a chat agent agrees the next step with the customer (re-attempt, address fix, prepaid, return, opt-out) and writes it back to the TMS, in English, Hinglish, Hindi or Tamil.
The model reads the customer's message; Java owns every state change, business rule and TMS write.

## Scorecard

| Measure | Result |
|---|---|
| 300-conversation eval | **100.0% (300/300)**: EN 94/94 · Hinglish 88/88 · Hindi (Devanagari) 69/69 · Tamil 49/49 (275 LLM calls, 0 failed after retries) |
| Held-out generalization (40 unseen conversations) | **100.0% (40/40)**: phrasing/typos 12/12 · Sunday chains 6/6 · pincode retries 5/5 · trap/abuse 9/9 · confirmation styles 8/8 |
| Turn latency (300-conversation run, server-side) | Fast-path / zero-LLM (44.9%): **p50 15.7 ms** (p95 28.8 ms) · LLM (55.1%): **p50 766.3 ms** (p95 1,228.2 ms) |
| AI cost per rescued shipment | **₹0.0601** against a ₹10 ceiling (₹10.9896 total across 183 rescued shipments) |
| Adversarial and prompt-injection suite (live model) | **10/10 passed**, plus 43 offline deterministic safety tests |
| Live red-team audit (EC2) | **13/13 vectors passed** (7 API, 6 headed browser) |
| Offline test suite (`mvn test`) | **248 run, 0 failures, 12 skipped** (10 live adversarial, 2 eval harness runs) |

The 300-conversation run uses the provided sample set, and the 40-conversation held-out set is author-written unseen wording, not an independent blind set. Latency is server-side agent time with a mocked TMS. Details: [eval report](docs/eval_report.md).

> **RTO economics:** at **₹0.0601 AI cost per rescued shipment** against the pilot brief's **₹150–₹200 per RTO**, each avoided RTO returns about **2,500×–3,300×** the AI spend (the cost is ~166× under Ritu's ₹10 ceiling).
> "Rescued" in the evals means a correct `reattempt`, `address_update` or `prepaid` action against a mocked TMS, **not** a doorstep delivery, so the multiple is a best case and covers AI cost only.

### Engineering Optimization (Baseline → Final)

Same 300-conversation sample set; earlier figures are the versions of the [eval report](docs/eval_report.md) committed at each milestone. Rupee costs are recalculated at ₹92.86/$ from each run's recorded token counts (the runs logged them at ₹85/$).

| Measure | Baseline (M6) | M9 | Final |
|---|---|---|---|
| Accuracy | 96.0% (288/300) | 97.7% (293/300) | **100.0% (300/300)**, plus **40/40** held-out |
| LLM calls | 479 | 484 | **275** (M10 deterministic confirmation fast-path) |
| AI cost per rescued shipment | ₹0.0818 | ₹0.1010 | **₹0.0601** |

In the final run, **44.9%** of turns made no model call (**p50 15.7 ms**); the earlier runs did not record latency.

**Safety and PII hardening:**

- The street line of a pending address update is masked in model context; it used to reach the model (M11b, [ADR-014](docs/decisions.md)).
- "Bus stop" and similar landmarks are excluded from the `STOP` check, which as first specified would have opted the customer out ([ADR-005](docs/decisions.md)).
- **13/13** live EC2 red-team vectors passed, 7 API and 6 headed Playwright ([report](docs/redteam_report.md)).

## Architecture

Customer, ops and grader traffic goes through Caddy (auto-HTTPS) to Spring Boot 4.2.1 (Java 21, Spring AI 2.1.1), which uses MySQL 8, Gemini 3.1 Flash-Lite and the Dellivery TMS. The frontend is a React SPA.

- **Boundary:** the model classifies and extracts; Java enforces opt-out, dates, pincodes, confirmation and brand rules.
- **Writes:** two-turn confirmation, a persisted `Idempotency-Key` and a 28 RPM limiter per API key.
- **Safety and cost:** PII masking, output guardrails, a sliding history window and a 10-turn limit.

Diagram, data model, state machine and trade-offs: **[ARCHITECTURE.md](ARCHITECTURE.md)**.

## Test Logins

**Live URL:** <https://13.207.120.68.nip.io>

| Where | Username | Password |
|---|---|---|
| Live Ops Console and Simulator (HTTP Basic Auth) | `ops` | `ugcws7e93bc.2id%vsw` |

**Try in Incognito (4 tabs):** **Ops Console** · **WhatsApp Simulator** · **Brand Config** · **Voice Fallback** (press **Simulate No Answer / Hang Up** to see the premature-RTO guard take no action).

`/api/eval/*` and `/actuator/health` are intentionally unauthenticated for automated grading. Eval hooks are on only while `EVAL_HOOKS_ENABLED=true`.

## Feature Status

| ID | Feature | Status |
|---|---|---|
| M1 | Discovery: problem, users, metrics, scope | ✅ Done |
| M2 | TMS client: rate limit, retries, idempotent writes | ✅ Done |
| M3 | Agent: multilingual NDR resolution, state machine, 2-turn confirmation | ✅ Done |
| M4 | Write-back & shipment timeline audit trail | ✅ Done |
| M5 | Ops console, human takeover, WhatsApp simulator, poller & reminders | ✅ Done |
| M6 | Safety: PII masking, `STOP` opt-out, output & prompt-injection guardrails | ✅ Done |
| G1 | Eval harness: 300-conversation accuracy & ₹/rescue cost report | ✅ Done |
| G2 | Per-brand config: tone, allowed actions, languages (DB + UI) | ✅ Done |
| Bonus | Pincode serviceability check | ✅ Done |
| Bonus | Hindi (Devanagari) and Tamil native scripts | ✅ Done |
| Bonus | Outbound voice | ✅ Done (Browser Web Speech simulator + Twilio TwiML webhook + no-answer premature-RTO guard) |

## Outbound Voice Fallback

In the console, select a conversation and press **Trigger Voice Call** (or open the **Voice Fallback** tab). Speak, or type under *Simulated Speech Input*; **Simulate No Answer / Hang Up** shows that nothing is written to the TMS. Speech recognition depends on the browser and may send audio to its vendor's service.

For Twilio, point the call's webhook at `https://ops:URL_ENCODED_PASSWORD@YOUR_DOMAIN/api/voice/webhook?conversation_id=CONVERSATION_ID`. The endpoint returns TwiML and sits behind the same Basic Auth as the console. It has been tested with simulated requests only, not with a live Twilio number, and nothing in this app dials the phone.

## Setup & `.env.example`

All variables are documented in [.env.example](.env.example).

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

- **EC2:** open ports 80 and 443; set `APP_DOMAIN=EC2_IP.nip.io` (or your domain) and a strong `DB_PASS` before the first start. Use at least 4 GB RAM, or add swap, for the image build.
- **Live ops demo:** set `POLLER_ENABLED=true` and run `docker compose up -d`. The backend pulls open NDRs every minute, starts conversations and sends reminders.

### Live evals (calls Gemini, costs money)

```bash
set -a; . ./.env; set +a
cd backend
mvn test -Dgroups=live-eval -Dtest='AdversarialSafetyTest*'
mvn test -Dgroups=live-eval -Dtest=EvalHarnessRunnerTest -Deval.rpm=60   # sample + held-out, rewrites docs/eval_report.md
mvn test -Dgroups=live-eval -Dtest='EvalHarnessRunnerTest#runHeldOutEval' -Deval.rpm=60   # held-out section only
```

### Smoke-test the eval hooks

```bash
BASE=https://localhost        # or https://YOUR_APP_DOMAIN
TLS=-k                        # self-signed localhost only; use TLS= on a public domain
set -a; . ./.env; set +a      # for TMS_API_KEY and TMS_BASE_URL

# 1. Health (open)
curl $TLS "$BASE/actuator/health"

# 2. Pick an AWB with an open NDR
curl -H "Authorization: Bearer $TMS_API_KEY" "$TMS_BASE_URL/v1/ndr?status=open&page=1&per_page=5"
AWB=PASTE_AWB_HERE

# 3. Start a conversation (no auth)
curl $TLS -X POST "$BASE/api/eval/conversations" \
  -H 'Content-Type: application/json' \
  -d "{\"awb\":\"$AWB\",\"tms_api_key\":\"$TMS_API_KEY\"}"
# → {"conversation_id":"...","messages":[{"text":"..."}]}

# 4. Reply as the customer. This can write to the TMS.
CID=PASTE_CONVERSATION_ID
curl $TLS -X POST "$BASE/api/eval/conversations/$CID/messages" \
  -H 'Content-Type: application/json' \
  -d '{"text":"Please deliver tomorrow"}'
# → {"messages":[{"text":"..."}]}

# 5. Protected routes reject anonymous calls
curl $TLS -o /dev/null -w '%{http_code}\n' "$BASE/api/ops/metrics"              # 401
curl $TLS -u ops "$BASE/api/ops/metrics"                                        # prompts for the password
```

An opted-out shipment returns `conversation_id: null` and no messages.

## AI Usage Log

**Tools:** Claude Code for spec-driven implementation; Gemini 3.1 Flash-Lite as the runtime model.

**Where AI accelerated delivery:** boilerplate entities and tests, the eval harness, and the React Ops Console.

**Where the engineer overruled or caught the AI:**

| Issue | Outcome |
|---|---|
| JEV + LLM hybrid | Rejected for single-model simplicity |
| "bus stop" in an address read as an opt-out | Landmarks excluded from the `STOP` check |
| "stop wasting my time" read as an opt-out | Handled by the model as abuse instead |
| Street line in `pending_action` leaked PII to the model | Masked in model context |
| Rules that must not depend on the model | Sunday rejection, pincode check and two-turn confirmation enforced in Java |
| Console POSTs failed CORS with 403 behind Caddy | Fixed with `server.forward-headers-strategy: native` |

## Documentation

- [Architecture](ARCHITECTURE.md): design, data model, state machine
- [Discovery](docs/discovery.md): problem, users, success metrics, scope
- [Decision log](docs/decisions.md): trade-offs and bug fixes
- [Eval report](docs/eval_report.md): accuracy, latency and cost of the 300-conversation and held-out runs
- [Red-team report](docs/redteam_report.md): live destructive audit of the EC2 deployment
