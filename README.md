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
| Live red-team audit (EC2) | **7/7 vectors passed** (auth, injection, race condition, brand config) |

The eval uses the provided sample set (not a held-out one), the real model and a mocked TMS. Details: [eval report](docs/eval_report.md).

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
| Bonus | Outbound voice | ❌ Out of scope |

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
- [Eval report](docs/eval_report.md): accuracy and cost of the 300-conversation run
- [Red-team report](docs/redteam_report.md): live destructive audit of the EC2 deployment
