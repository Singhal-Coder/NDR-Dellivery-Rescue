## Claude Code Brief — Milestone 8: G2 Per-Brand Config & WRITE_PENDING Auto-Retry

### Goal
1. Implement **G2 (Config per brand: tone, allowed actions, languages)** backed by MySQL, enforced deterministically in `AgentOrchestrator`, and editable live from the Ops Console.
2. Add a background **WRITE_PENDING auto-retry** sweep so transient TMS write failures self-heal automatically using the persisted `Idempotency-Key`.

### Files in Scope (ONLY create/edit these)
- `backend/src/main/resources/db/migration/V2__brand_configs.sql`
- `backend/src/main/java/com/dellivery/ndr/domain/BrandConfig.java`
- `backend/src/main/java/com/dellivery/ndr/repository/BrandConfigRepository.java`
- `backend/src/main/java/com/dellivery/ndr/ops/BrandConfigService.java`
- `backend/src/main/java/com/dellivery/ndr/ops/WriteRetryScheduler.java`
- `backend/src/main/java/com/dellivery/ndr/agent/AgentOrchestrator.java` (enforce `allowed_actions` + pass `tone` to LLM)
- `backend/src/main/java/com/dellivery/ndr/agent/LlmExtractorService.java` (accept brand `tone` & allowed languages in prompt)
- `backend/src/main/java/com/dellivery/ndr/api/OpsController.java` (add `GET /api/ops/brands` and `PUT /api/ops/brands/{brand}`)
- `backend/src/test/java/com/dellivery/ndr/ops/BrandConfigServiceTest.java`
- `backend/src/test/java/com/dellivery/ndr/ops/WriteRetrySchedulerTest.java`
- `backend/src/test/java/com/dellivery/ndr/agent/AgentOrchestratorTest.java` (add disallowed-action test)
- `backend/src/test/java/com/dellivery/ndr/api/OpsControllerTest.java` (add brand config GET/PUT tests)
- `frontend/src/api.ts`, `frontend/src/types.ts`, `frontend/src/App.tsx`, `frontend/src/components/BrandConfigPanel.tsx`

### Exact Contracts & Business Rules

1. **Database Schema (`V2__brand_configs.sql`):**
   - Table `brand_configs`:
     - `brand VARCHAR(100) PRIMARY KEY`
     - `tone VARCHAR(32) NOT NULL DEFAULT 'friendly'` (`formal | friendly | concise`)
     - `allowed_actions_json JSON NOT NULL` (subset of `["reattempt", "address_update", "prepaid", "rto"]`)
     - `languages_json JSON NOT NULL` (subset of `["en", "hi", "hinglish", "ta"]`)
     - `updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP`
   - **Seed rows** for `Wakefit`, `boAt`, `Mamaearth`, `Bewakoof`, `Plum`, `Snitch` — all seeded with **all 4 actions** and **all 4 languages** enabled (varying `tone` across brands, e.g., `friendly`, `concise`, `formal`) so existing 300-conversation evals have **zero** regression.
   - `BrandConfigService.getForBrand(String brand)` returns a safe in-memory default (`friendly`, all 4 actions, all 4 languages) for any unseeded brand.

2. **Deterministic Brand Enforcement (`AgentOrchestrator`):**
   - Before moving to `AWAITING_CONFIRMATION` (and before any TMS write), check `brandConfig.allowedActions().contains(action)`.
   - If the customer requests an action disabled for that brand (e.g., `prepaid` disabled for a brand):
     - Do **NOT** create `PendingAction` or call TMS.
     - Stay in `AWAITING_REPLY`, reply politely in the customer's language that this option isn't available for `{brand}`, and offer the brand's enabled alternatives (or ops contact).
     - Log `ACTION_BLOCKED_BY_BRAND_CONFIG` to `shipment_timeline`.
   - Pass `brandConfig.tone()` into `LlmExtractorService` system instructions so replies match the brand's tone.
   - **Safety override:** `STOP` (`opt_out`) and `abuse` (`close_politely`) can NEVER be disabled by brand config.

3. **`WRITE_PENDING` Auto-Retry (`WriteRetryScheduler`):**
   - Gated by `@ConditionalOnProperty(name = "app.poller.enabled", havingValue = "true")`.
   - Runs every 60s: queries conversations in `WRITE_PENDING`, loads their `pending_action_json`, and retries `tmsWriteService.executeWrite(...)` (which reuses the exact same `Idempotency-Key`).
   - On success: transitions conversation to `RESOLVED`, sets `outcome` and `resolved_at`, logs `TMS_WRITE_RETRY_OK` to `shipment_timeline`.
   - On 4xx (non-429) or after `5` failed attempts: transitions conversation to `ESCALATED`, logs `TMS_WRITE_RETRY_EXHAUSTED` to `shipment_timeline`.

4. **Ops API (`OpsController`):**
   - `GET /api/ops/brands` → returns list of all `BrandConfigDto(brand, tone, allowed_actions, languages, updated_at)`.
   - `PUT /api/ops/brands/{brand}` → accepts `{"tone": "formal|friendly|concise", "allowed_actions": [...], "languages": [...]}` (validated non-empty), upserts into `brand_configs`, returns `200` with updated DTO.

5. **Frontend (`BrandConfigPanel.tsx`):**
   - Add a 3rd top-level tab in `App.tsx`: **Brand Config**.
   - Renders a clean table/card list of brands with:
     - Tone dropdown (`friendly`, `formal`, `concise`)
     - Checkboxes for `reattempt`, `address_update`, `prepaid`, `rto`
     - Checkboxes for `en`, `hi`, `hinglish`, `ta`
     - **Save** button with inline saved/error feedback.

### Explicit Non-Goals
- Do NOT touch `SafetyGuardrails` or prompt-injection tests yet (that is Milestone 9).
- Do NOT change `/api/eval/*` contracts.

### Verification Tests
1. `BrandConfigServiceTest`: verifies seeded brands load, unknown brand returns default, and `PUT` persists updates.
2. `AgentOrchestratorTest`: verifies that when `prepaid` is disabled for a brand, requesting prepaid is blocked (0 TMS writes, `ACTION_BLOCKED_BY_BRAND_CONFIG` logged) and `STOP` still works regardless of brand config.
3. `WriteRetrySchedulerTest`: verifies `WRITE_PENDING` succeeds on retry → `RESOLVED`, and escalates to `ESCALATED` after max attempts.
4. `OpsControllerTest`: verifies `GET /api/ops/brands` and `PUT /api/ops/brands/{brand}` (including `400` on invalid tone/empty actions).
5. Run `cd backend && mvn -q -B clean test` and `cd frontend && npm run build`.

Report exact test counts, build status, and files changed.