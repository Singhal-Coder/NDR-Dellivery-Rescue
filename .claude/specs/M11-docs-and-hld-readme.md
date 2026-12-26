## Claude Code Brief — Milestone 11: HLD-Grade README & Doc Sync

### Goal
Sync `README.md` (and check `docs/discovery.md` / `docs/decisions.md` for drift) so an evaluator or senior engineer can read `README.md` like a crisp **High-Level Design (HLD) walkthrough** and immediately verify every requirement (M1–M6, G1–G2, Bonus).

### Files in Scope (ONLY edit these)
- `README.md`
- `docs/discovery.md` (minor sync ONLY if out of date—MUST stay under 2 pages)
- `docs/decisions.md` (sync ONLY if any M8–M10 decision is missing)

### Exact Structure for `README.md` (HLD Interview Style)
Keep it sharp, concrete, and scannable—no marketing fluff:

1. **Header & Scorecard Snapshot**
   - 2-line summary of the problem & solution.
   - Compact **Results Table**:
     - 300-Conversation Eval: **100.0% (300/300)** across EN, Hinglish, Hindi (Devanagari), and Tamil
     - Live Adversarial & Prompt-Injection Suite: **10/10 passed** (plus 43 offline deterministic safety tests)
     - Cost per Rescued Shipment: **₹0.0601** (vs. ₹10 ceiling; 275 LLM calls for 300 conversations)
     - Offline Test Suite: exact current `mvn test` count

2. **High-Level Architecture (ASCII Diagram)**
   - Show the full request & data flow:
     - **Edge / Ingress:** Caddy (auto-HTTPS, Basic Auth on `/api/ops/*`, `/api/chat/*`, `/*`; open `/api/eval/*` & `/actuator/health`; backend/DB ports unexposed externally)
     - **Application:** Spring Boot 4.2.1 (Java 21) + Spring AI 2.1.1 (`gemini-3.1-flash-lite`)
     - **Core Modules:** `EvalController` / `OpsController` / `ChatController` → `AgentOrchestrator` (Deterministic State Machine + PII Scrubber + Guardrails) → `TmsClient` / `TmsWriteService` (Per-Key Rate Limiter + Idempotent Jobs) + `NdrPollerService` / `ReminderSchedulerService` / `WriteRetryScheduler`
     - **Storage:** MySQL 8 (Flyway `V1` + `V2`, 6 tables)
     - **Frontend:** React + TypeScript + Tailwind (Ops Console, WhatsApp Simulator, Brand Config)

3. **Core HLD Design Decisions (4 Crisp Subsections)**
   - **Deterministic vs. LLM Responsibility Boundary:** Explain what the LLM does (intent, slot/address extraction, multilingual replies) vs. what Java enforces deterministically (`STOP` opt-out, PII scrubbing, IST date + Sunday rejection, `GET /v1/pincodes/{pincode}` serviceability, 2-turn confirmation, Tier 1 exact-confirmation fast-path + Tier 2 prompt rule, per-brand `allowed_actions` double-check).
   - **Fault Tolerance & Idempotency (Flaky TMS):** Per-API-key 28 req/60s rate limiter (multi-tenant eval isolation), 429 `Retry-After`, 5xx exponential backoff, pre-call persisted `Idempotency-Key` in `tms_write_jobs` (handles dropped responses after successful writes without double-booking), and `WRITE_PENDING` background auto-retry (up to 5 attempts, skips opted-out/taken-over chats).
   - **Security, Safety & Cost Bounds:** Pre-LLM/log PII masking (`[PHONE]`, `[CUSTOMER_NAME]`, `[ADDRESS]` with safe restoration on new address writes), no-discount/refund/prompt-leak output guardrails, deterministic sliding window (first 1 + last 7 messages) + 10-turn hard circuit breaker (`max_turns_reached` → `ESCALATED`).
   - **Ops Console & Concurrency:** Per-conversation takeover lock preventing AI mid-flight race conditions, shipment-level metrics (`rescued % = rescued / contacted`), live per-brand config (G2).

4. **Data Model Summary**
   - Compact 6-row table (`shipments`, `conversations`, `messages`, `tms_write_jobs`, `shipment_timeline`, `brand_configs`) with each table's role.

5. **Verification & Quickstart**
   - Local dev (`mvn test`, `npm run dev`), Docker Compose production deploy (`docker compose up -d --build`), live eval commands (`AdversarialSafetyTest*`, `EvalHarnessRunnerTest`), and exact `/api/eval/*` `curl` smoke-test commands.

6. **Documentation Index**
   - Links to `docs/discovery.md`, `docs/decisions.md`, and `docs/eval_report.md`.

### Explicit Non-Goals
- Do NOT modify any Java, SQL, Docker, Caddy, or React source files.
- Do NOT include any real API keys, passwords, or `.env` values.

### Verification
- Confirm all numbers in `README.md` match `docs/eval_report.md` and `mvn -q -B clean test` output exactly.
- Confirm `docs/discovery.md` remains concise (≤ 2 pages).
- Report files edited.
