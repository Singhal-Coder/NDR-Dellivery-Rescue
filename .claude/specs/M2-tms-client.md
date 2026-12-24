## Claude Code Brief — Milestone 2: Resilient TMS Client & Idempotent Write-Back

### Goal
1. Patch the 2 missing enum values from M1 (`OPT_OUT`, `OPTED_OUT`).
2. Build a production-grade, multi-tenant TMS HTTP client (`TmsClient`) with per-API-key 30 RPM rate limiting, 429 `Retry-After` handling, 5xx exponential backoff, pagination, pincode serviceability lookup, and DB-backed idempotent write-backs (`TmsWriteService`).

### Files in Scope (ONLY create/edit these)
- `backend/src/main/java/com/dellivery/ndr/domain/WriteActionType.java` (add `OPT_OUT`)
- `backend/src/main/java/com/dellivery/ndr/domain/ConversationState.java` (add `OPTED_OUT`)
- `backend/src/main/java/com/dellivery/ndr/tms/` (DTO records, `PerKeyRateLimiter`, `TmsClient`, `TmsWriteService`, `TmsException`)
- `backend/src/test/java/com/dellivery/ndr/tms/TmsClientTest.java`
- `backend/src/test/java/com/dellivery/ndr/tms/TmsWriteServiceTest.java`

### Exact Contracts & Business Rules
1. **Per-Key Rate Limiter (`PerKeyRateLimiter`):**
   - Limit: **30 requests per minute per `tms_api_key`** (use a thread-safe `ConcurrentHashMap<String, ...>` sliding window or token bucket; e.g., cap at 28–30 req/60s per key).
   - Never share a single global bucket across different `tms_api_key` values (eval hooks pass separate tenant keys).
   - Must support injectable `Clock` / sleeper for fast unit tests without real 60s waits.

2. **TMS Endpoints & Exact DTO Records (Java 21 `record`):**
   - Auth header on every call: `Authorization: Bearer <tmsApiKey>`
   - Base URL from `tms.base-url` config.
   - `GET /v1/ndr?status=open&page={page}&per_page=50` → `NdrPageResponse(List<NdrItem> data, int page, int per_page, int total, Integer next_page)`
     - Helper `fetchAllOpenNdrs(String apiKey)` loops until `next_page == null`.
   - `GET /v1/ndr?awb={awb}` → returns single `Optional<NdrItem>` from `data`.
   - `GET /v1/shipments/{awb}` → `ShipmentResponse` (matches live TMS response).
   - `GET /v1/pincodes/{pincode}` → `PincodeResponse(String pincode, boolean valid, boolean serviceable)`.
   - Writes (ALL require `Idempotency-Key` header):
     - `POST /v1/shipments/{awb}/reattempt` → `{"date":"YYYY-MM-DD","slot":"morning|afternoon|evening","note":"..."}`
     - `POST /v1/shipments/{awb}/address` → `{"line1":"...","landmark":"...","city":"...","pincode":"..."}`
     - `POST /v1/shipments/{awb}/payment-mode` → `{"mode":"prepaid"}` (capture `payment_link` from response!)
     - `POST /v1/shipments/{awb}/rto` → `{"reason":"..."}`
     - `POST /v1/shipments/{awb}/opt-out` → `{}`
   - Write response record `TmsWriteResponse`: `awb`, `status`, `next_attempt`, `address`, `payment_mode`, `payment_link`, `opted_out`.

3. **Retries, Backoff & Timeouts (`TmsClient`):**
   - Use Spring `RestClient` with explicit connect timeout (5s) and read timeout (10s).
   - **429 Too Many Requests:** Parse `Retry-After` header (seconds; default 2s if missing), sleep, and retry (up to 4 attempts).
   - **5xx or network timeout / I/O error:** Exponential backoff with jitter (e.g., 300ms, 600ms, 1200ms, 2400ms; max 4 attempts).
   - **4xx (except 429):** Do NOT retry; fail fast and surface the error.

4. **Idempotent Write-Back (`TmsWriteService`):**
   - Deterministic key: `sha256(conversationId + ":" + actionType + ":" + canonicalKeyFields)` (do NOT hash raw JSON string from MySQL).
   - Flow:
     1. Check `tms_write_jobs` by `idempotency_key`. If `SUCCEEDED`, return cached `response_json` immediately (zero TMS call).
     2. Otherwise, insert/update `tms_write_jobs` row with `status = IN_PROGRESS` BEFORE calling TMS.
     3. Call `TmsClient` passing that exact `idempotency_key` header.
     4. On timeout/5xx retry, reuse the **exact same `idempotency_key`** so if the first write succeeded on TMS but dropped the response, TMS replays `200` (`idempotent-replay: true`) without double-booking.
     5. Persist `SUCCEEDED` + `response_json` + `attempts`, and write a `TMS_WRITE_OK` (or `TMS_WRITE_FAILED`) entry to `shipment_timeline`.

### Explicit Non-Goals
- Do NOT build controllers, background pollers, Spring AI/LLM services, or frontend code yet.
- Do NOT make live network calls in unit tests.

### Verification Tests
Use Spring's `MockRestServiceServer` (or WireMock/MockWebServer) — NO live TMS calls:
1. **Pagination test:** `fetchAllOpenNdrs` follows `next_page: 2` → `next_page: null` and aggregates all items.
2. **5xx retry test:** Mock returns `500`, `502`, then `200`; assert client succeeds on attempt 3 with the exact same `Idempotency-Key`.
3. **429 Retry-After test:** Mock returns `429` with `Retry-After: 1`, then `200`; assert client honors retry and succeeds.
4. **Lost response / idempotent replay test:** First `TmsWriteService.executeWrite(...)` times out (simulated I/O exception), retry succeeds with `200` (`idempotent-replay: true`). Calling `executeWrite` a second time with the same inputs returns cached result with **0** additional HTTP calls.
5. **Per-key rate limit isolation test:** Exhausting key A's bucket does not block key B.
6. **Pincode check test:** Verifies `valid && serviceable` parsing for `560038` (`true/true`) and `41102` (`false/false`).

Run `cd backend && mvn -q -B clean test` and report exact test counts and files changed.