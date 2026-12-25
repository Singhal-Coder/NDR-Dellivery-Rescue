## Claude Code Brief — Milestone 12: Submission Checklist Compliance

### Goal
Close the two remaining submission-checklist gaps: create `ARCHITECTURE.md` at repo root and add the missing `Test Logins`, `Feature Status`, and `AI Usage Log` sections to `README.md`.

### Files in Scope (ONLY create/edit these)
- `ARCHITECTURE.md` (NEW, at repo root)
- `README.md`

### Exact Rules
1. **`ARCHITECTURE.md`** (root-level, crisp HLD format):
   - **System Architecture Diagram** (ASCII: Caddy → Spring Boot → MySQL 8 / Gemini 3.1 Flash-Lite / Dellivery TMS + React SPA).
   - **Data Model** (all 6 tables: `shipments`, `conversations`, `messages`, `tms_write_jobs`, `shipment_timeline`, `brand_configs` with key columns, indexes, and relationships).
   - **Deterministic vs. LLM Boundary & State Machine** (ASCII state transitions + exact ownership table).
   - **Key Architectural Trade-Offs** (single Gemini 3.1 Flash-Lite vs. JEV hybrid; MySQL vs. Postgres; Caddy Basic Auth vs. Spring Security; sliding window + 10-turn circuit breaker vs. LLM summarization; per-key 28 RPM rate limiter + persisted `Idempotency-Key`; PII masking boundary).

2. **`README.md`** (keep concise, link to `ARCHITECTURE.md`, and ensure all 5 checklist items are explicit top-level sections):
   - **Setup & `.env.example`** (already present—keep crisp).
   - **Test Logins:** Add a clear `## Test Logins` section with a placeholder for the live Ops Console Basic Auth username (`ops`) and demo password (`<SET_DEMO_OPS_PASSWORD_BEFORE_PUSH>`), noting that `/api/eval/*` and `/actuator/health` are intentionally unauthenticated for automated grading.
   - **Feature Status:** Add a clean checklist table covering **M1–M6**, **G1–G2**, and **Bonus** (Pincode serviceability check, Hindi/Tamil native scripts = Done; Outbound voice = Out of scope).
   - **AI Usage Log:** Add a concise `## AI Usage Log` section summarizing:
     - Tools used (Claude Code for spec-driven implementation, Gemini 3.1 Flash-Lite as runtime model).
     - Where AI accelerated delivery (boilerplate entities/tests, eval harness, React Ops Console).
     - Where the engineer overruled or caught AI (rejected JEV hybrid for single-model simplicity; caught `"bus stop"` / `"stop wasting"` opt-out edge cases; fixed `pending_action` PII leak; enforced deterministic Sunday/pincode/2-turn confirmation gates; fixed Caddy `forward-headers-strategy` CORS 403).

### Explicit Non-Goals
- Do NOT touch any Java, SQL, Docker, Caddy, or React code.
- Do NOT put any real API keys, DB passwords, or private keys in any file.

### Verification
- Run `git log --all -S "AIza" --oneline` and `git log --all --full-history -- "**/.env" "**/*.pem"` to verify zero secrets exist in git history.
- Report files created/edited and git-history check output.