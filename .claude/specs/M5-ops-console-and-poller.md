## Claude Code Brief — Milestone 5: Background Poller, Ops API & React Ops Console

### Goal
1. Build a quota-safe background NDR poller (`NdrPollerService`) and reminder scheduler (`ReminderSchedulerService`).
2. Build the Ops Console & WhatsApp Simulator REST APIs (`OpsController`, `ChatController`).
3. Build a clean, usable React (Vite + TS + Tailwind) frontend with:
   - **Metrics strip** (contacted, resolved, rescued %, median time to resolve, ₹ cost per rescue)
   - **Live Conversation List** with filters (state, reason, language, brand, takeover toggle, search by AWB/name)
   - **Conversation Detail View** showing chat transcript, **per-shipment timeline**, **Human Takeover** toggle + OPS reply box
   - **WhatsApp-style Customer Simulator** tab (pick an open NDR or paste an AWB, chat live with the AI agent in EN/HI/Hinglish/TA)

### Files in Scope
- `backend/src/main/java/com/dellivery/ndr/ops/` (`NdrPollerService`, `ReminderSchedulerService`, `OpsService`, DTO records)
- `backend/src/main/java/com/dellivery/ndr/api/OpsController.java`
- `backend/src/main/java/com/dellivery/ndr/api/ChatController.java`
- `backend/src/main/resources/application.yml` (add `app.poller.enabled`, `app.poller.max-pages: 2`, `app.poller.interval-ms: 60000`, `app.reminder.timeout-minutes: 30`)
- `backend/src/test/java/com/dellivery/ndr/api/OpsControllerTest.java`
- `frontend/src/` (clean modular components: `App.tsx`, `api.ts`, `types.ts`, `components/MetricsBar.tsx`, `components/ConversationList.tsx`, `components/ConversationDetail.tsx`, `components/WhatsAppSimulator.tsx`)

### Exact Backend Contracts

1. **Background NDR Poller (`NdrPollerService`):**
   - Gated with `@ConditionalOnProperty(name = "app.poller.enabled", havingValue = "true")` (default `false` in `test` profile so tests stay offline).
   - Each cycle: calls `tmsClient.fetchOpenNdrsPage(apiKey, page)` up to `app.poller.max-pages` (default `2` pages = 100 NDRs/cycle so it never starves the 30 RPM quota for eval hooks).
   - Upserts new `shipments` (skips already-known `awb`) and calls `agentOrchestrator.startConversation(shipment, apiKey)` for new NDRs.

2. **Reminder Scheduler (`ReminderSchedulerService`):**
   - Every 60s (when `app.poller.enabled=true`), finds conversations in `AWAITING_REPLY` with `updated_at < now - timeoutMinutes`, `!human_takeover`, and `!opted_out`.
   - Calls `agentOrchestrator.sendReminderIfStale(conversationId)`.

3. **Ops Console API (`OpsController` — `/api/ops`):**
   - `GET /api/ops/conversations?state=&reason=&brand=&language=&takeover=&q=`
     - Returns list of conversation summaries (id, awb, brand, reason_code, customer_name, language, state, outcome, human_takeover, estimated_cost_inr, updated_at).
   - `GET /api/ops/conversations/{id}`
     - Returns full detail: shipment metadata (with masked phone display `XXXXXX1521`), conversation state, messages array, and `shipment_timeline` array ordered chronologically.
   - `POST /api/ops/conversations/{id}/takeover`
     - Request: `{"takeover": true|false}` → updates `human_takeover`, logs `HUMAN_TAKEOVER` to `shipment_timeline`, returns updated detail.
   - `POST /api/ops/conversations/{id}/reply`
     - Request: `{"text": "..."}` → persists `OPS` message (does NOT trigger LLM, respects `OPTED_OUT` block with `409 Conflict` if opted out!), logs `OPS_MSG` to `shipment_timeline`.
   - `GET /api/ops/metrics`
     - Returns: `contacted`, `resolved`, `rescued_count` (`reattempt` + `address_update` + `prepaid`), `rescued_pct`, `median_resolve_seconds`, `total_cost_inr`, `cost_per_rescue_inr`.

4. **Customer Simulator API (`ChatController` — `/api/chat`):**
   - `POST /api/chat/start` → `{"awb": "...", "tms_api_key": "..."}` (defaults to server `TMS_API_KEY` if omitted) → starts or resumes conversation.
   - `POST /api/chat/{id}/messages` → `{"text": "..."}` → calls `agentOrchestrator.handleCustomerMessage(id, text)`.

5. **CORS:** Allow `http://localhost:5173` in dev via Spring MVC CORS config.

### Frontend UX Rules (Keep It Crisp & Fast — No Over-Engineering)
- Two top-level tabs: **Ops Console** (default) and **WhatsApp Simulator**.
- **Ops Console:**
  - Top `MetricsBar` with 5 compact cards (Contacted, Resolved, Rescued %, Median Resolve Time, ₹/Rescue).
  - Left pane: filterable `ConversationList` (auto-refreshes every 10s via `setInterval` — no WebSocket complexity).
  - Right pane: `ConversationDetail` with WhatsApp-style bubbles (`CUSTOMER` left, `BOT` right green, `OPS` right blue), **Take Over / Hand Back to AI** button, OPS reply input, and a collapsible/side **Shipment Timeline** panel.
- **WhatsApp Simulator:**
  - Enter an AWB (or pick from existing NDRs) → starts live chat styled like WhatsApp mobile view, showing live messages & current shipment state/outcome badge.
- Handle empty/loading/error states cleanly.

### Verification Tests
1. `OpsControllerTest` (MockMvc, offline):
   - Verifies `/api/ops/conversations` filtering, `/api/ops/conversations/{id}` returns messages + timeline, `/takeover` pauses AI, `/reply` saves `OPS` message (and returns `409` on `OPTED_OUT`), and `/metrics` computes exact `rescued_pct` and `cost_per_rescue_inr`.
2. Run `cd backend && mvn -q -B clean test` (all offline tests must pass).
3. Run `cd frontend && npm run build` (must compile with zero TypeScript or Vite errors).

Report exact test counts, build result, and files changed.
