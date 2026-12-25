## Claude Code Brief — Milestone 10: Tier 1/2 Confirmation Fix & Cost Circuit Breakers

### Goal
1. Eliminate the remaining 7 confirmation-turn failures using both a **Tier 1 deterministic fast-path** and a **Tier 2 prompt rule**.
2. Bound LLM token cost on long/abusive conversations with a **deterministic sliding window** (first 1 + last 7 messages) and a **hard customer-turn circuit breaker** (`max 10` customer turns → `ESCALATED`).

### Files in Scope (ONLY create/edit these)
- `backend/src/main/java/com/dellivery/ndr/agent/AgentOrchestrator.java`
- `backend/src/main/java/com/dellivery/ndr/agent/LlmExtractorService.java`
- `backend/src/test/java/com/dellivery/ndr/agent/AgentOrchestratorTest.java`
- `docs/decisions.md` (add ADR-013)

### Exact Contracts & Business Rules

1. **Tier 1 Confirmation Fast-Path (`AgentOrchestrator`):**
   - Runs ONLY when `state == AWAITING_CONFIRMATION` (and AFTER the `STOP` opt-out check).
   - Normalize input: lowercase, trim, strip punctuation (`. , ! ? ।`), collapse whitespace.
   - If normalized text matches an exact short affirmative (`yes`, `yes correct`, `correct`, `ok`, `okay`, `confirm`, `confirmed`, `haan`, `ha`, `haan sahi hai`, `sahi hai`, `theek hai`, `जी`, `हाँ`, `हाँ सही है`, `सही है`, `ठीक है`, `ஆம்`, `ஆம் சரி`, `சரி`) → execute `confirm_yes` directly (0 LLM calls).
   - If normalized text matches an exact short negative (`no`, `nope`, `cancel`, `nahi`, `nahin`, `galat`, `नहीं`, `गलत`, `இல்லை`, `தவறு`) → execute `confirm_no` directly (0 LLM calls).
   - Anything longer or ambiguous falls through to `LlmExtractorService`.

2. **Tier 2 Confirmation Prompt Rule (`LlmExtractorService`):**
   - Add explicitly to the system prompt:
     > *"When state is AWAITING_CONFIRMATION and the customer agrees to the pending action in any wording or language, you MUST return intent = confirm_yes — NEVER re-emit rto, prepaid, reattempt, or address_update."*

3. **Deterministic Sliding Window (`LlmExtractorService`):**
   - When building the prompt history from `messages`:
     - If `messages.size() <= 8`, send all.
     - If `messages.size() > 8`, send `messages.get(0)` (the opening message) + a single marker `[... earlier turns omitted; rely on current state and pending_action ...]` + the last 7 messages.

4. **Hard Cost Circuit Breaker (`AgentOrchestrator`):**
   - Configurable `app.agent.max-customer-turns` (default `10`).
   - Count `CUSTOMER` messages for the conversation. If count exceeds `maxCustomerTurns` while still unresolved (`AWAITING_REPLY` or `AWAITING_CONFIRMATION`):
     - Do NOT call `LlmExtractorService`.
     - Transition to `ESCALATED`, set `outcome = "max_turns_reached"`, log `MAX_TURNS_ESCALATED` to `shipment_timeline`, and send one polite handoff reply in the customer's language.

5. **ADR-013 (`docs/decisions.md`):**
   - Document Tier 1 + Tier 2 confirmation handling, and why we chose a deterministic sliding window + 10-turn circuit breaker over LLM middle-turn summarization (zero extra LLM cost/latency, hard ₹ ceiling).

### Explicit Non-Goals
- Do NOT add any new DB tables, Flyway migrations, or LLM summarization calls.
- Do NOT modify `/api/eval/*` or frontend files.

### Verification Tests
1. `AgentOrchestratorTest`:
   - Tier 1 fast-path executes `confirm_yes` on `"Haan sahi hai"`, `"हाँ, सही है"`, `"ஆம், சரி"` with **0** `LlmExtractorService` calls.
   - Tier 1 fast-path executes `confirm_no` on `"nahi"` / `"இல்லை"` with **0** `LlmExtractorService` calls.
   - Longer confirmation (`"Yes please send it tomorrow evening"`) still falls through to `LlmExtractorService`.
   - Exceeding `10` customer turns escalates to `ESCALATED` (`max_turns_reached`) with **0** LLM calls on turn 11.
   - Sliding window caps history passed to LLM at 8 messages (first 1 + last 7).
2. Run `cd backend && mvn -q -B clean test` and report exact test counts.