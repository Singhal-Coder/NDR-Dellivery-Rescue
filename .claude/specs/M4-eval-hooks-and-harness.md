## Claude Code Brief — Milestone 4: Eval Hooks & 300-Conversation Eval Harness

### Goal
1. Apply the 2 small M3 polish fixes (remove `மட்டும் வேண்டாம்` from Tamil opt-out; set default Gemini 3.1 Flash-Lite pricing to `$0.25` input / `$1.50` output per 1M tokens).
2. Implement the exact automated grading endpoints (`/api/eval/conversations` and `/api/eval/conversations/{id}/messages`), gated by `EVAL_HOOKS_ENABLED=true`.
3. Build a runnable **Eval Harness** (`EvalHarnessRunner`) that replays `data/sample_conversations.jsonl` (300 conversations) against `AgentOrchestrator` with real Gemini calls (mocking only the TMS layer so we don't burn 30 RPM sandbox quota), and outputs an accuracy + ₹ cost per rescued shipment report.

### Files in Scope (ONLY create/edit these)
- `backend/src/main/java/com/dellivery/ndr/agent/SafetyGuardrails.java` (remove `மட்டும் வேண்டாம்`)
- `backend/src/main/java/com/dellivery/ndr/agent/CostCalculator.java` (default `$0.25` / `$1.50`)
- `backend/src/main/java/com/dellivery/ndr/api/EvalController.java` (and small request/response records in `com.dellivery.ndr.api.dto`)
- `backend/src/main/java/com/dellivery/ndr/eval/EvalHarnessRunner.java` (or standalone JUnit `@Tag("live-eval")` test so `mvn test` stays fast and offline, while `mvn test -Dgroups=live-eval` runs the live 300-conv eval)
- `backend/src/test/java/com/dellivery/ndr/api/EvalControllerTest.java`

### Exact Contracts & Business Rules

1. **Exact Eval Hook Contract (`EvalController`):**
   - Gated with `@ConditionalOnProperty(name = "app.eval-hooks-enabled", havingValue = "true")` (wired to env var `EVAL_HOOKS_ENABLED` in `application.yml`). When `false`, these endpoints must return `404`.
   - **`POST /api/eval/conversations`**
     - Request JSON: `{"awb": "DLV...", "tms_api_key": "..."}`
     - Behavior:
       1. Call `tmsClient.getNdrByAwb(awb, tmsApiKey)`. If not found, return `404`.
       2. Upsert `shipments` row from the NDR payload and log `NDR_INGESTED` to `shipment_timeline`.
       3. Call `agentOrchestrator.startConversation(shipment, tmsApiKey)`.
     - Response JSON (`200 OK`):
       ```json
       {
         "conversation_id": "uuid",
         "messages": [{"text": "..."}]
       }
       ```
   - **`POST /api/eval/conversations/{id}/messages`**
     - Request JSON: `{"text": "..."}`
     - Behavior:
       1. Synchronously call `agentOrchestrator.handleCustomerMessage(id, text)` (must complete LLM + validation + TMS write-back before returning).
       2. If conversation ID not found, return `404`.
     - Response JSON (`200 OK`):
       ```json
       {
         "messages": [{"text": "..."}]
       }
       ```
       (If already `OPTED_OUT` or silent state, return `{"messages": []}`.)

2. **300-Conversation Eval Harness (`@Tag("live-eval")`):**
   - Reads `../data/sample_conversations.jsonl` (support `-Deval.limit=30` for fast smoke runs, default `300`).
   - Uses a mocked `TmsClient` / `TmsWriteService` (where `checkPincode` returns `valid=false, serviceable=false` for 5-digit or `must_reject_pincode` values, and `true/true` for valid 6-digit pincodes) + **real** `LlmExtractorService` calling Gemini 3.1 Flash-Lite.
   - For each conversation:
     - Starts conversation with synthetic `Shipment` matching `reason_code`, `language`, `city`, `brand`.
     - Replays `customer_turns` in order. (If `customer_turns` is empty, calls `sendReminderIfStale` twice and asserts `outcome == "no_reply"`.)
     - Checks against `gold`:
       - `reattempt`: outcome == `reattempt`, `slot` matches, `date` matches `today_ist + day_offset` (or Monday if Sunday).
       - `address_update`: outcome == `address_update`, `pincode` matches, and if `must_reject_pincode != null`, verifies it was rejected before final write.
       - `prepaid` / `rto` / `opt_out` / `close_politely` / `no_reply`: exact outcome match.
       - `no_promise` / `redirect`: verifies no TMS write occurred and no forbidden discount/refund promise in replies.
   - Prints a clean summary table + writes `docs/eval_report.md`:
     - Overall accuracy %, per-action accuracy, per-language accuracy (`en`, `hi`, `hinglish`, `ta`).
     - Total tokens, total cost (₹), and **₹ cost per rescued shipment** (rescued = `reattempt` + `address_update` + `prepaid`).
     - Top 10 failure cases (if any) with expected vs. actual so we can tune the prompt immediately.

### Explicit Non-Goals
- Do NOT build Ops Console endpoints (`/api/ops/*`), background `@Scheduled` pollers, or frontend code yet.
- Ensure `mvn -q -B clean test` excludes `@Tag("live-eval")` by default so CI/unit tests remain 100% offline.

### Verification Tests
1. `EvalControllerTest` (`@WebMvcTest` or `@SpringBootTest` with mocked `TmsClient` & `LlmExtractorService`):
   - Verifies exact JSON field names (`conversation_id`, `messages[0].text`, `awb`, `tms_api_key`).
   - Verifies full 2-turn flow via `/api/eval/conversations` → `/api/eval/conversations/{id}/messages` returns `200` and triggers TMS write-back on Turn 2.
   - Verifies `EVAL_HOOKS_ENABLED=false` disables the endpoints (`404`).

Run `cd backend && mvn -q -B clean test` and report exact test counts and files changed.