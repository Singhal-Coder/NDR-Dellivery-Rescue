## Claude Code Brief — Milestone 15: Decoupled Outbound Voice Fallback + Held-Out Eval & Latency

### Goal
1. Implement the **Outbound Voice Fallback** bonus as a thin, decoupled adapter (Twilio-compatible webhook + browser Web Speech API Voice Simulator tab) routed straight into `AgentOrchestrator`, with an explicit `no-action-taken` guard against premature RTO.
2. Add a freshly authored **40-conversation held-out eval set** and **Turn 1 (LLM) vs. Turn 2 (Fast-Path) `p50`/`p95` latency** reporting to the eval harness.
3. Update `README.md` with a top-of-page **Reviewer Jump Bar** and mark Outbound Voice as Done.

### Files in Scope (ONLY create/edit these)
- `backend/src/main/java/com/dellivery/ndr/api/VoiceController.java` (NEW)
- `backend/src/test/java/com/dellivery/ndr/api/VoiceControllerTest.java` (NEW)
- `backend/src/test/resources/eval/heldout_conversations.jsonl` (NEW — 40 unseen conversations)
- `backend/src/test/java/com/dellivery/ndr/eval/EvalHarnessRunnerTest.java` (add latency `p50`/`p95` tracking + optional held-out runner)
- `frontend/src/components/VoiceSimulator.tsx` (NEW)
- `frontend/src/App.tsx`, `frontend/src/api.ts`, `frontend/src/types.ts` (wire 4th tab: **Voice Fallback** + "Trigger Voice Call" button on Ops Console)
- `Caddyfile` (ensure `/api/voice/webhook` is accessible if needed, or keep `/api/voice/*` behind Basic Auth for the simulator and document Twilio webhook auth)
- `README.md`, `ARCHITECTURE.md`, `docs/decisions.md` (ADR-015)

### Exact Contracts & Business Rules

1. **Backend Voice Adapter (`VoiceController.java`):**
   - `POST /api/voice/call/start` (Ops/Simulator, behind Caddy Basic Auth):
     - Body: `{"conversation_id": "..."}`
     - Logs `VOICE_FALLBACK_TRIGGERED` to `shipment_timeline`.
     - Returns `{"conversation_id", "language", "speech_text"}` where `speech_text` is the concise spoken greeting/prompt for the shipment's NDR reason in the customer's language (`en-IN`, `hi-IN`, `ta-IN`).
     - If the conversation is `OPTED_OUT`, refuses the call (`409` / empty `speech_text`) and logs nothing—respects `STOP` permanently.
   - `POST /api/voice/call/{conversationId}/turn` (Ops/Simulator, behind Caddy Basic Auth):
     - Body: `{"transcript": "...", "call_status": "in_progress | no_answer | hung_up"}`
     - **Premature-RTO Guard (`no-action-taken`):** If `call_status` is `no_answer` or `hung_up` (or `transcript` is blank), do **NOT** call the LLM or write `RTO` to TMS. Log `VOICE_CALL_NO_ANSWER` to `shipment_timeline`, keep conversation in `AWAITING_REPLY` (or `ESCALATED` if reminder already exhausted), and return `{"speech_text": "", "ended": true}`.
     - Otherwise, pass `transcript` straight into `AgentOrchestrator.handleCustomerMessage(...)` (reusing PII masking, `STOP` gate, Sunday/pincode validation, 2-turn confirmation, brand config, and idempotent `TmsWriteService`) and return `{"speech_text": "<reply>", "state": "...", "ended": <true if terminal>}`.
   - `POST /api/voice/webhook` (Twilio TwiML-compatible endpoint):
     - Accepts standard Twilio form/JSON fields (`CallSid`, `SpeechResult`, `CallStatus`, `conversation_id`), delegates to the same handler, and returns valid `application/xml` `<Response><Gather input="speech">...</Gather></Response>` (or `<Hangup/>` on terminal/no-answer).

2. **Frontend Voice Simulator (`VoiceSimulator.tsx`):**
   - Add a 4th top-level tab in `App.tsx`: **Voice Fallback**.
   - Lets an evaluator pick any active/open conversation (or jump directly via a **"Trigger Voice Call"** button in the Ops Console header).
   - Uses browser-native **Web Speech API** (`SpeechRecognition` / `webkitSpeechRecognition` for mic input + `speechSynthesis` for spoken bot replies with `en-IN` / `hi-IN` / `ta-IN` voice selection).
   - **Graceful Fallback:** If the browser lacks Web Speech API (or no mic in Incognito), show a clean **Simulated Speech Input** text box + **"Simulate No Answer / Hang Up"** button so every evaluator can test the full voice flow + premature-RTO guard in 15 seconds.

3. **Held-Out Eval Set (40 Conversations) & Latency Benchmarks:**
   - Create `backend/src/test/resources/eval/heldout_conversations.jsonl` with **40 brand-new conversations** (not copied from the 300 sample set) covering:
     - Unseen phrasings & typos across EN, Hinglish, HI, TA
     - Sunday-to-Monday rejection chains
     - Invalid-to-valid pincode retries
     - Multilingual discount/refund traps & abuse
     - Short & wordy Turn-2 confirmations
   - Update `EvalHarnessRunnerTest` to record per-turn latency (ms) split by:
     - **Overall (`p50`, `p95`, mean)**
     - **Fast-Path / Zero-LLM turns (`p50`, `p95`, share %)**
     - **LLM turns (`p50`, `p95`, share %)**
   - Add a separate `@Tag("live-eval")` test method `runHeldOutEval()` that evaluates the 40 held-out conversations and writes a **Held-Out Generalization** section into `docs/eval_report.md`.

4. **Docs & Reviewer Jump Bar (`README.md`, `ARCHITECTURE.md`, `docs/decisions.md`):**
   - Add a single-line jump bar right under the title in `README.md`:
     `[For Reviewers](#scorecard) · [Live Demo & Test Logins](#test-logins) · [Architecture](ARCHITECTURE.md) · [Feature Status](#feature-status) · [Eval & Latency](docs/eval_report.md) · [Red-Team Audit](docs/redteam_report.md) · [AI Usage Log](#ai-usage-log)`
   - Update `Outbound voice` in `README.md` Feature Status to `✅ Done (Browser Web Speech simulator + Twilio TwiML webhook)`.
   - Log **ADR-015** in `docs/decisions.md` (decoupled voice adapter + `no-action-taken` premature-RTO guard).

### Explicit Non-Goals
- Do NOT modify `/api/eval/conversations` or `/api/eval/conversations/{id}/messages`.
- Do NOT add paid external voice SDKs (Twilio SDK, ElevenLabs, Vapi) — keep zero extra vendor dependencies.
- Do NOT modify any Flyway migrations (`V1`, `V2`).

### Verification Tests
1. `VoiceControllerTest`:
   - Verifies `/api/voice/call/start` logs `VOICE_FALLBACK_TRIGGERED` and blocks `OPTED_OUT` shipments.
   - Verifies `no_answer` / `hung_up` triggers the premature-RTO guard (0 LLM calls, 0 TMS writes, `VOICE_CALL_NO_ANSWER` logged).
   - Verifies spoken transcript routes through `AgentOrchestrator` and `/api/voice/webhook` returns valid TwiML XML.
2. Run `cd backend && mvn -q -B clean test` and `cd frontend && npm run build`.
3. Report exact test counts, build status, and files changed.