# Dellivery NDR Rescue

A chat agent that contacts customers after a failed delivery (NDR), agrees the next step (re-attempt, address fix, prepaid, return, opt-out) and writes it back to the TMS. Replies in English, Hinglish, Hindi and Tamil.

## Architecture

```
  Grader / Ops browser
          │ HTTPS :443 (:80 redirects)
          ▼
  ┌───────────────────────── Caddy ─────────────────────────┐
  │ open:        /api/eval/*   /actuator/health             │
  │ basic auth:  /api/ops/*    /api/chat/*    React SPA     │
  └───────────────────────────┬─────────────────────────────┘
                              ▼ :8080 (not published)
  ┌──────────────── Spring Boot backend ────────────────────┐
  │ PII mask → LLM extract → deterministic safety gates     │
  │ TMS writes: idempotency key + per-API-key rate limiter  │
  └──────┬──────────────────┬───────────────────┬───────────┘
         ▼                  ▼                   ▼
      MySQL 8          Gemini API          TMS sandbox
```

**Stack:** Java 21, Spring Boot 4.2, Spring AI 2.1 (`gemini-3.1-flash-lite`), JPA + Flyway, MySQL 8 · React, Vite, TypeScript, Tailwind v4 · Docker Compose, Caddy 2.

**Safety is enforced in code, not the prompt:** phone, name and address are masked before the model; `STOP` opts out before the model runs; re-attempts are 0–3 days out in IST with no Sundays; new pincodes are checked against the TMS; no discounts or refunds are promised.

## Run with Docker

```bash
cp .env.example .env          # set TMS_API_KEY, GEMINI_API_KEY, OPS_PASS_HASH
docker run --rm -it caddy:2-alpine caddy hash-password   # output goes in OPS_PASS_HASH='...'
docker compose up -d --build
docker compose ps             # wait for backend to be "healthy"
```

Open <https://localhost> (accept the self-signed certificate) and sign in as `ops`.

**On EC2:** open inbound ports 80 and 443, set `APP_DOMAIN=<ec2-ip>.nip.io` (or your domain) and a strong `DB_PASS` before the first start. Caddy obtains the certificate itself. The image build needs memory: use at least 4 GB RAM, or add swap.

**Live ops demo:** set `POLLER_ENABLED=true` and run `docker compose up -d`. The backend then pulls open NDRs for `TMS_API_KEY` every minute, starts conversations and sends reminders.

## Local development

```bash
docker compose up -d mysql
set -a; . ./.env; set +a
(cd backend && mvn spring-boot:run)                    # :8080, no auth
(cd frontend && npm install && npm run dev)            # :5173, proxies /api
```

Tests (no live network calls): `cd backend && mvn -q -B clean test` · `cd frontend && npm run build`

## Verify the eval hooks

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

## Evaluation results

From [docs/eval_report.md](docs/eval_report.md), run 2026-12-25 on **all 300** sample conversations (real model, mocked TMS):

| Measure | Result |
|---|---|
| Overall accuracy | **96.0%** (288/300) |
| By language | en 94.7% · Hinglish 100% · Hindi 92.8% · Tamil 95.9% |
| Total AI cost | ₹13.70 (479,368 tokens, 479 model calls, 0 failed) |
| **AI cost per rescued shipment** | **₹0.07** (183 rescued; pilot target under ₹10) |

11 of the 12 failures are `close_politely` cases (9/20 correct). Those listed in the report are abusive "stop bothering me" messages that opted the customer out. The other failure is a return (`rto`) request recorded as an opt-out. Every other action scored 100%.

Re-run (calls Gemini, costs money, overwrites the report):

```bash
cd backend && mvn test -Dgroups=live-eval -Deval.rpm=60
```

## Known limitations

- The ops app has no user accounts or roles: one shared basic-auth login at the proxy.
- `/api/eval/*` is public while `EVAL_HOOKS_ENABLED=true`, so anyone who finds it can spend Gemini quota. Turn it off after grading.
- Single backend instance only (per-conversation locks and rate limiter are in memory).
- TMS API keys are stored unencrypted on conversations.

## Docs

- [Discovery](docs/discovery.md): problem, users, success metrics, scope
- [Decision log](docs/decisions.md): trade-offs and bug fixes
