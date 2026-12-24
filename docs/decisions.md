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

## ADR-005: "Bus stop" is a landmark, not an opt-out
**Status:** locked

- **Problem:** The pre-LLM opt-out check was specified as `\bstop\b`. "Near the bus stop" is an ordinary landmark in an Indian address, so a customer correcting their address would be opted out: the TMS gets an `/opt-out` write and we never message them again.
- **Decision:** `stop` does not count when it follows `bus`, `auto`, `taxi` or `metro` (space or hyphen). Every other standalone `stop` still opts out.
- **Why:** The check runs before the model, so nothing downstream can catch a false positive.
- **Trade-off:** It is a list of known landmarks, not an understanding of the sentence. Phrases such as "last stop" still opt out, and "bus stop" alone never does.
- **Open:** The Tamil pattern `மட்டும் வேண்டாம்` ("not only/just this") carries a similar false-positive risk and is still enabled, as specified.

## ADR-006: Thinking tokens are counted as output tokens
**Status:** locked

- **Problem:** Spring AI 2.1.1 fills `getCompletionTokens()` from Gemini's `candidatesTokenCount`, which leaves out thinking tokens. Gemini bills those as output, so cost per rescued shipment would be understated.
- **Decision:** `LlmExtractorService` records output as `max(completionTokens, totalTokens - promptTokens)`.
- **Why:** The pilot target (under ₹10 AI cost per rescued shipment) is only meaningful if the figure includes everything billed.
- **Trade-off:** It assumes the total holds nothing but prompt and output, which fits our calls (no tools). Found by inspecting the library classes and not yet checked against a live Gemini response or bill.

## ADR-007: Eval hooks and the live eval harness (M4)
**Status:** locked

- **Tamil opt-out:** `மட்டும் வேண்டாம்` is removed, which closes the open item in ADR-005.
- **Pricing:** the default rates are now $0.25 input and $1.50 output per million tokens. This supersedes the M3 defaults.
- **Flag:** the property is `app.eval-hooks-enabled`, set by `EVAL_HOOKS_ENABLED`. It was `app.eval.hooks-enabled`.
- **Harness:** a JUnit test tagged `live-eval`, enabled only when the `groups` system property names that tag, so no `pom.xml` change was needed. A plain `mvn test` reports it as 1 skipped.
- **Outcome names:** the agent records `prepaid_conversion`; the harness reads it as the dataset's `prepaid`.
- **Rescued shipment:** counted only when the conversation also passed, so a wrong date or pincode is not a rescue.

## Open: "stop wasting my time" opts the customer out
The pre-LLM check treats any standalone `stop` as an opt-out (ADR-005 lists the exceptions). The sample data labels "You people are useless idiots, stop wasting my time" as `close_politely`, in 4 of the 300 conversations. Those 4 fail in the eval whatever the model does. Changing this means choosing between a stricter opt-out rule and the risk of messaging someone who asked us to stop.
