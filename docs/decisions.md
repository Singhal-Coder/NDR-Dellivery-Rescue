# Decision log

A living record of trade-offs and bug fixes. Add new entries; if a decision changes, supersede the old entry rather than rewriting it.

## ADR-001: One model (Gemini 3.1 Flash-Lite via Spring AI 2.1.1), not a JEV + LLM hybrid
**Status:** locked

- **Decision:** A single Gemini 3.1 Flash-Lite model, called through Spring AI 2.1.1, handles conversation understanding and replies.
- **Alternative:** A JEV + LLM hybrid.
- **Why:** One integration to build, test and cost. A low-cost model suits the target of under ₹10 AI cost per rescued shipment.
- **Trade-off:** Every turn depends on the model. Business rules are therefore enforced in code after the LLM, not trusted to the prompt.

## ADR-002: MySQL 8, not Postgres
**Status:** locked

- **Decision:** MySQL 8 with Flyway migrations. Tests use H2 in MySQL mode.
- **Trade-off:** H2 only approximates MySQL (see the JSON notes below), so schema changes should also be run against a real MySQL 8.

## ADR-003: Deterministic `day_offset` and Sunday rejection
**Status:** locked

- **Decision:** Dates are computed in code from `day_offset`, in IST. A Sunday is rejected and the customer is asked about Monday. The date is **never shifted automatically**.
- **Also:** The opening message suggests 2–3 valid IST dates.
- **Why:** The customer must agree to the date that gets written to the TMS.
- **Trade-off:** A Sunday request costs one extra turn.

## ADR-004: Rate limiter per API key; `tms_api_key` stored on `conversations`
**Status:** locked

- **Decision:** The 30 RPM limiter is keyed by TMS API key, and each conversation records the key it was created with.
- **Why:** Evaluation hooks can run as separate tenants, and background retries use the same key as the original conversation.
- **Trade-off:** The key is stored in the database in plain text. It must never be logged or returned by an API; encrypt it before any production use.

## Implementation notes and bug fixes (M1)

**JSON columns were double-encoded.** A plain `String` field bound to an H2 `JSON` column is stored as a quoted JSON string. Fix: `@JdbcTypeCode(SqlTypes.JSON)` on every `*_json` field; the Java type stays `String`.

**MySQL rewrites JSON text.** It reorders object keys and changes spacing. Never compare or hash JSON read back from the database as raw text; compare parsed values. If an exact request body must be replayed on retry, build it deterministically from the parsed value.

**Timestamps** are `DATETIME(6)` in UTC (`preferred_instant_jdbc_type: TIMESTAMP`, `jdbc.time_zone: UTC`). IST is applied only in business logic and display.

**Base package** moved from `com.dellivery.ndr_rescue` to `com.dellivery.ndr`, so that entities and repositories are component-scanned.

**Spring AI properties** moved from the deprecated `spring.ai.google.genai.chat.options.*` to `spring.ai.google.genai.chat.*`.
