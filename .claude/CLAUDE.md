# Dellivery NDR Rescue — Project Context

## Tech Stack
- **Backend (`backend/`):** Java 21, Spring Boot 4.2.1, Spring AI 2.1.1 (`google-genai`, model `gemini-3.1-flash-lite`), Spring Data JPA, Flyway, MySQL 8 (H2 MySQL-mode for tests).
- **Frontend (`frontend/`):** React, Vite, TypeScript, Tailwind CSS v4, `lucide-react`.

## Backend Package Map (`com.dellivery.ndr`)
- `domain/` — 5 JPA entities (`Shipment`, `Conversation`, `Message`, `TmsWriteJob`, `ShipmentTimeline`) & 5 String-backed enums (`ConversationState`, `MessageSender`, `WriteActionType`, `WriteJobStatus`, `TimelineActor`).
- `repository/` — Spring Data JPA repositories for all 5 entities.
- `tms/` — `TmsClient`, `TmsWriteService`, `PerKeyRateLimiter` (28 req/60s per API key), `WriteCommand`, TMS DTO records.
- `agent/` — `AgentOrchestrator`, `LlmExtractorService`, `PiiScrubberService`, `SafetyGuardrails`, `IstDateValidator`, `CostCalculator`.
- `api/` — Controllers (`/api/eval/*` gated by `EVAL_HOOKS_ENABLED`, `/api/ops/*`, `/api/chat/*`).

## Hard Engineering Rules
1. **No Lombok:** Use Java 21 `record` for DTOs and plain JPA entities.
2. **JSON Columns:** Always annotate with `@JdbcTypeCode(SqlTypes.JSON)` for H2/MySQL parity. Never hash raw DB JSON text (MySQL reorders keys).
3. **Spring AI 2.1.1:** Inspect resolved classes before importing. Use `.call().responseEntity(Record.class)` to capture both structured output and `Usage` token counts. Never enable `SimpleLoggerAdvisor` on unmasked prompts.
4. **TMS Idempotency:** All TMS writes go through `TmsWriteService` with a persisted `Idempotency-Key` in `tms_write_jobs`. Never share a global rate limiter across different `tms_api_key` values.
5. **Safety & Business Gates (Deterministic, Never LLM-Only):**
   - Mask phone, customer name, and existing address before LLM prompts and logs.
   - `STOP` opt-out runs pre-LLM → calls TMS `/opt-out` → sets `OPTED_OUT` (zero future outbound messages).
   - Never promise discounts/refunds.
   - Re-attempt dates: `0..3` days in `Asia/Kolkata` (IST); reject Sunday and propose Monday for confirmation.
   - Address updates: require `^\d{6}$` AND `GET /v1/pincodes/{pin}` returning `valid && serviceable`.

## Verification Commands
- Backend tests (must pass with zero live network calls): `cd backend && mvn -q -B clean test`
- Frontend build: `cd frontend && npm run build`
- Always log major trade-offs or bug fixes in `docs/decisions.md`.