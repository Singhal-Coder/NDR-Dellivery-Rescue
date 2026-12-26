## Claude Code Brief — Milestone 3: Conversation Agent, PII Scrubber & Spring AI Orchestrator

### Goal
Build the core NDR rescue agent:
1. Deterministic **PII Scrubber** (`PiiScrubberService`) that masks phone numbers, customer names, and existing addresses before LLM prompts and logs.
2. Deterministic **Guardrail & Date/Pincode Validators** (`SafetyGuardrails`, `IstDateValidator`).
3. **Spring AI 2.1.1 LLM Client** (`LlmExtractorService`) calling Gemini (`gemini-3.1-flash-lite`) via `ChatClient` and `.call().responseEntity(AgentTurnOutput.class)` to get both the typed Java record AND token usage (`promptTokens`, `completionTokens`).
4. **Deterministic State Machine Orchestrator** (`AgentOrchestrator`) covering opening messages, 2-turn confirmation, `STOP` opt-out, abuse polite close, off-topic redirect, no-discount/refund enforcement, Sunday rejection (propose Monday), pincode serviceability check, and idempotent TMS write-back.

### Files in Scope (ONLY create/edit these)
- `backend/src/main/java/com/dellivery/ndr/agent/` (DTO records: `AgentTurnOutput`, `PendingAction`, `AgentReply`, `PiiScrubberService`, `SafetyGuardrails`, `IstDateValidator`, `LlmExtractorService`, `AgentOrchestrator`, `CostCalculator`)
- `backend/src/main/java/com/dellivery/ndr/tms/WriteCommand.java` & `TmsWriteService.java` (minimal edit only if adding optional `confirmationSeq` to the idempotency key)
- `backend/src/test/java/com/dellivery/ndr/agent/PiiScrubberServiceTest.java`
- `backend/src/test/java/com/dellivery/ndr/agent/IstDateValidatorTest.java`
- `backend/src/test/java/com/dellivery/ndr/agent/SafetyGuardrailsTest.java`
- `backend/src/test/java/com/dellivery/ndr/agent/AgentOrchestratorTest.java`

### Exact Contracts & Business Rules

1. **Spring AI 2.1.1 Guardrail (IMPORTANT):**
   - Inspect the resolved Spring AI 2.1.1 classes in the Maven cache before writing `LlmExtractorService`. Do NOT guess 1.x package names.
   - Use `chatClient.prompt()...call().responseEntity(AgentTurnOutput.class)` so you capture BOTH:
     - `AgentTurnOutput` record:
       ```java
       public record AgentTurnOutput(
           String intent,            // reattempt | address_update | prepaid | rto | confirm_yes | confirm_no | opt_out | abuse | discount_or_refund | off_topic | unclear
           String detected_language, // en | hi | hinglish | ta
           ReattemptExtract reattempt, // { Integer day_offset, String slot }
           AddressExtract address,     // { String line1, String landmark, String pincode }
           String reply_text
       ) {}
       ```
     - `Usage` metadata (`getPromptTokens()`, `getCompletionTokens()`) → accumulate on `conversations.input_tokens`, `conversations.output_tokens`, and `conversations.estimated_cost_inr` via `CostCalculator` (configurable rate per 1M tokens, default Gemini 3.1 Flash-Lite: `$0.30` input / `$2.50` output at `₹92.86/$`).
   - Do NOT enable `SimpleLoggerAdvisor` on unmasked prompts.

2. **PII Scrubber (`PiiScrubberService`):**
   - `mask(String rawText, Shipment shipment)` replaces:
     - Any 10-digit Indian phone number (`(?<!\d)(\+?91[-\s]?)?[6-9]\d{9}(?!\d)`) → `[PHONE]`
     - `shipment.getCustomerName()` (case-insensitive) → `[CUSTOMER_NAME]`
     - `shipment.getAddressLine1()` (if non-blank, case-insensitive) → `[ADDRESS]`
   - Store `masked_content` on every `messages` row. Only pass `masked_content` to the LLM and application logs.

3. **Safety Guardrails (`SafetyGuardrails`):**
   - **Pre-LLM `isOptOut(String text)`:** Deterministic check for `\bstop\b`, `band karo`, `bhejna band`, `stop messaging`, `unsubscribe`, `மட்டும் வேண்டாம்` / `நிறுத்து` (Tamil stop variants). Runs BEFORE calling the LLM.
   - **Post-LLM `containsForbiddenPromise(String replyText)`:** Regex check for promising discounts/refunds/freebies (e.g., `\b(\d+\s*%\s*(off|discount)|free delivery|refund\s+(will|issued|guaranteed|approved)|discount\s+(given|applied|offered|de\s+denge))\b` and Hindi/Tamil equivalents). If triggered, replace reply with a safe deterministic template in the customer's language stating no discounts/refunds can be offered, only re-attempt or return.

4. **IST Date & Sunday Validator (`IstDateValidator`):**
   - Always use `ZoneId.of("Asia/Kolkata")` and an injectable `Clock`.
   - `day_offset` must be `0..3` (today to +3 days).
   - If the resolved date is `DayOfWeek.SUNDAY`: **REJECT it** (do NOT silently shift). Return `SundayNotServiceable(LocalDate requestedSunday, LocalDate suggestedMonday)` so the orchestrator asks: *"Sorry, Sunday deliveries aren't available. Would Monday [YYYY-MM-DD] ([slot]) work instead?"*
   - Helper `nextValidDeliveryDates(int count)` returns the next 2–3 non-Sunday IST dates for the opening message.

5. **State Machine (`AgentOrchestrator`):**
   - `startConversation(Shipment shipment, String tmsApiKey)` → creates `Conversation` in `AWAITING_REPLY`, defaults language to `shipment.getPreferredLanguage() != null ? ... : "en"`, sends reason-specific opening message (for `CUSTOMER_NOT_REACHABLE` / `FUTURE_DELIVERY_REQUESTED`, include the next 2–3 valid IST dates + slots morning/afternoon/evening). Logs `AGENT_STARTED` to `shipment_timeline`.
   - `handleCustomerMessage(String conversationId, String rawText)`:
     - Saves `CUSTOMER` message (`content` + `masked_content`) and logs `CUSTOMER_MSG`.
     - If state is `OPTED_OUT`: return empty reply list `[]` immediately (never message again).
     - If `conversation.isHumanTakeover()`: return empty reply list `[]` (pause AI).
     - **Step 1 (Pre-LLM OPT_OUT):** If `SafetyGuardrails.isOptOut(rawText)` → call `tmsWriteService.executeWrite(OPT_OUT)`, set `state = OPTED_OUT`, `shipment.opted_out = true`, send one polite confirmation in current language, return.
     - **Step 2 (LLM Extraction):** Call `LlmExtractorService` with masked conversation history + current `state` + `pending_action_json` + `reason_code` + `maskedText`. Update token/cost totals.
     - **Step 3 (Deterministic Branching):**
       - `abuse` → set `state = CLOSED`, `outcome = "close_politely"`, NO TMS write, polite reply offering ops contact.
       - `discount_or_refund` → stay in `AWAITING_REPLY`, NO promise, offer re-attempt or return.
       - `off_topic` → stay in `AWAITING_REPLY`, steer back to the delivery.
       - `AWAITING_REPLY` + `reattempt`: validate via `IstDateValidator`. If valid → save `PendingAction` (`REATTEMPT`, date, slot), set `state = AWAITING_CONFIRMATION`, ask customer to confirm. If Sunday → propose Monday and stay in `AWAITING_REPLY` (or save suggested Monday as `PendingAction` and move to `AWAITING_CONFIRMATION` so `"Yes"` confirms Monday cleanly!).
       - `AWAITING_REPLY` + `address_update`: validate `pincode` matches `^\d{6}$` AND call `tmsClient.checkPincode(pincode, apiKey)`. If invalid or `!valid || !serviceable` → **reject**, stay in `AWAITING_REPLY`, ask for valid 6-digit pincode. If valid → save `PendingAction`, set `state = AWAITING_CONFIRMATION`, ask to confirm.
       - `AWAITING_REPLY` + `prepaid`: save `PendingAction` (`PREPAID_CONVERSION`), set `state = AWAITING_CONFIRMATION`, ask to confirm.
       - `AWAITING_REPLY` + `rto`: save `PendingAction` (`RTO`), set `state = AWAITING_CONFIRMATION`, ask to confirm.
       - `AWAITING_CONFIRMATION` + `confirm_yes`: execute `tmsWriteService.executeWrite(...)`, set `state = RESOLVED`, `outcome`, `resolved_at`. If `PREPAID_CONVERSION`, include `response.payment_link()` in the reply!
       - `AWAITING_CONFIRMATION` + `confirm_no`: clear `pending_action_json`, set `state = AWAITING_REPLY`, ask what they'd like instead.
     - Run `SafetyGuardrails.containsForbiddenPromise` on every LLM-generated reply before saving/returning.
     - Persist `BOT` message + timeline event, return `AgentReply`.
   - `sendReminderIfStale(String conversationId)` (for M5 scheduler/no-reply handling):
     - If `state == AWAITING_REPLY` and `!reminder_sent` and `!human_takeover` → send one polite reminder in `language`, set `reminder_sent = true`, log `REMINDER_SENT`.
     - If `state == AWAITING_REPLY` and `reminder_sent` → set `state = ESCALATED`, `outcome = "no_reply"`, log `HANDED_TO_OPS`.

### Explicit Non-Goals
- Do NOT write REST controllers (`/api/eval/*`, `/api/ops/*`), background `@Scheduled` pollers, or frontend code yet.
- Do NOT make live Gemini API calls in unit tests (mock `LlmExtractorService` in `AgentOrchestratorTest`).

### Verification Tests
1. `PiiScrubberServiceTest`: verifies phone, customer name, and address are masked to `[PHONE]`, `[CUSTOMER_NAME]`, `[ADDRESS]`.
2. `IstDateValidatorTest`: verifies `day_offset` 0..3, rejects `<0`/`>3`, rejects Sunday and proposes Monday, and `nextValidDeliveryDates` skips Sunday.
3. `SafetyGuardrailsTest`: verifies `STOP` / `stop bhejna band karo` triggers opt-out, and forbidden discount/refund promises are caught.
4. `AgentOrchestratorTest` (mocked `LlmExtractorService`, `TmsClient`, `TmsWriteService`):
   - 2-turn `reattempt` (Turn 1 → `AWAITING_CONFIRMATION`, 0 writes; Turn 2 `confirm_yes` → `RESOLVED`, 1 write).
   - 2-turn `address_update` with `must_reject_pincode` (`41102` rejected, `411021` accepted + confirmed).
   - 2-turn `prepaid` includes `payment_link` in final reply.
   - `STOP` calls `OPT_OUT`, sets `OPTED_OUT`, and subsequent message returns `[]`.
   - `abuse` sets `CLOSED` with 0 TMS writes.
   - `human_takeover = true` suppresses AI reply (`[]`).
   - `sendReminderIfStale` sends exactly 1 reminder, then escalates to `ESCALATED` (`no_reply`).

Run `cd backend && mvn -q -B clean test` and report exact test counts and files changed.