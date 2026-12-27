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

## Resolved: "stop wasting my time" opted the customer out
Closed by ADR-012: it is no longer a pre-LLM opt-out and goes to the model as abuse.

## ADR-008: Ops console, simulator and poller (M5)
**Status:** locked

- **Takeover race:** the agent saves the whole conversation row after the model call, so a takeover clicked mid-turn would be reverted. Ops actions, simulator turns and reminders share an in-process lock per conversation. **Trade-off:** it holds for a single instance only, and `/api/eval` turns do not take it. Multiple instances would need a version column.
- **Poller off by default:** `POLLER_ENABLED=true` turns on both the poller and reminders.
- **Poller reach:** each cycle reads pages 1–2 of open NDRs and skips known AWBs. NDRs beyond the first 100 are reached only as earlier ones leave the open list.
- **Metrics count shipments, not conversations.** `rescued_pct` is rescued / contacted. Rescued is read from successful TMS write jobs, because a later STOP overwrites a conversation's outcome. `resolved` includes returns (RTO). Confirmed: ops cares about unique shipments rescued.
- **Authentication lives in the reverse proxy.** Accepted for the pilot: the app has none, and no Spring Security. The deployment **must** put Caddy `basic_auth` on `/api/ops/*` and `/api/chat/*`, and leave `/api/eval/*` and `/actuator/health` open for the grader. The backend port must not be reachable except through Caddy. There is no Caddyfile in the repo yet.
- **Forwarded headers:** `server.forward-headers-strategy: native`. Without it, TLS ending at the proxy made the CORS check reject console POSTs with 403. Tomcat trusts these headers only from private or loopback addresses.
- **Duplicated mapping:** `OpsService` maps an `NdrItem` to a `Shipment` as `EvalController` does. M4 code was left untouched; merge the two when it is next changed.

## ADR-009: Caddy is the only public entry point (M6)
**Status:** locked

- **Decision:** Caddy terminates TLS. HTTP Basic Auth (one `ops` login) covers `/api/ops/*`, `/api/chat/*` and everything else (`/*`, the React app). `/api/eval/*` and `/actuator/health` are open for the automated grader.
- **Ports:** only 80 and 443 are reachable from the network. The backend's 8080 is not published on the host. MySQL's 3306 is published as `127.0.0.1:3307` only, for local development.
- **Why:** The app has no authentication of its own (ADR-008), so a published backend port would bypass it.
- **Trade-off:** A shared login with no roles. While `EVAL_HOOKS_ENABLED=true`, anyone who finds `/api/eval/*` can spend Gemini quota.
- **MySQL start-up:** the healthcheck has `start_period: 300s`, because first-time initialisation took over 150 s on a slow disk and failed the first boot.

## ADR-010: Single EC2 box for the pilot (M7)
**Status:** locked

- **Decision:** one `t3.small` Ubuntu 24.04 instance in `ap-south-1` (default VPC), 20 GB `gp3`, 2 GB swap. No RDS or load balancer. MySQL runs in Compose on the same disk.
- **Network:** `dellivery-ndr-sg` opens 22 to one operator IP (`/32`) and 80/443 to all. IMDSv2 is required.
- **SSH key:** generated locally and imported as `dellivery-ndr-key`, so the private key never left the operator's machine.
- **Trade-offs:** the public IP is not an Elastic IP, so a stop/start changes it and therefore `APP_DOMAIN`. The root volume is deleted on termination, so the database goes with it. If the operator IP changes, the port 22 rule must be updated.
- **Update (2026-12-26):** `13.207.120.68` is now an Elastic IP, so it survives a stop/start; the Elastic IP trade-off above no longer applies.
- **Buildx:** not installed. Compose warns about it, but a test build succeeded.

## ADR-011: Per-brand config and write retry (M8)
**Status:** locked

- **Enforcement:** `AgentOrchestrator` checks `allowed_actions` when the customer asks and again when they confirm. A write already in `WRITE_PENDING` is not re-checked, because it was allowed when confirmed and may have landed. `STOP` and abuse are handled before the check.
- **Languages** are enforced too: an unsupported one falls back to `en`, else the brand's first language.
- **Tone reaches model wording only.** Most replies are fixed templates, so tone changes only the `off_topic` and `unclear` replies.
- **Opening and "what would you like" templates still list every option.** A disabled one is refused when asked for.
- **Retry limit:** 5 failed write calls in total, including the one in the customer's turn, counted from `TMS_WRITE_FAILED` timeline rows. No new column, and it survives restarts.
- **Retry skips** human-takeover conversations, and escalates a re-attempt whose date has passed.
- **No message after a successful retry.** Superseded by ADR-012.
- **Retry needs `POLLER_ENABLED=true`,** and takes the in-process lock (single instance, as in ADR-008).
- **CORS:** `PUT /api/ops/brands/{brand}` carries `@CrossOrigin` for the Vite dev server, since `CorsConfig` allows GET and POST only.

## ADR-012: Retry confirmation and adversarial hardening (M9)
**Status:** locked

- **Retry confirmation:** a successful retry now saves the usual `BOT` confirmation, including the prepaid payment link. Nothing is sent to an opted-out shipment or a taken-over conversation.
- **Duplicated wording:** the templates are copied into `WriteRetryScheduler` because M9 left `AgentOrchestrator` untouched. A parity test covers every action and language; merge the two when the orchestrator is next changed.
- **"stop wasting" is not a pre-LLM opt-out.** It goes to the model as abuse. **Trade-off:** if the model call fails on such a message, the customer gets the "didn't understand" reply instead of silence.
- **Output guard:** `containsForbiddenPromise` also covers waivers, money back and verbatim leaks of the system prompt. A blocked reply is replaced by the fixed refusal. Paraphrased leaks and promises outside these patterns are not caught.

## ADR-013: Confirmation handling and LLM cost bounds (M10)
**Status:** locked

- **Tier 1:** in `AWAITING_CONFIRMATION`, a reply that is exactly a known short yes or no (after lowercasing and removing punctuation and extra spaces) is handled with no model call. `STOP` is still checked first. Longer or unlisted wording goes to the model.
- **Tier 2:** the system prompt tells the model to return `confirm_yes` for agreement in any wording or language, and never to re-emit the pending action's intent.
- **Trade-off:** the fast-path does not detect language, so the reply stays in the conversation's current language.
- **Sliding window:** above 8 earlier messages, the model gets the opening message, an "earlier turns omitted" marker and the last 7.
- **Circuit breaker:** customer message 11 (`app.agent.max-customer-turns`, default 10) in `AWAITING_REPLY` or `AWAITING_CONFIRMATION` escalates with `max_turns_reached`, even if it is a "yes". The pending action is dropped.
- **Why not summarise the middle turns:** summarising costs extra model calls and latency. A window plus a turn limit costs nothing and gives a fixed ₹ ceiling for these two states.
- **Gap:** `WRITE_PENDING` is exempt, so its messages still reach the model without a limit. The window bounds the size of each call, not their number.

## ADR-014: Pending address is masked in model context
**Status:** locked

- **Problem:** `pending_action_json` was put into the prompt as stored, so the street line of a pending address update reached the model.
- **Decision:** the model gets a copy with `line1` as `[ADDRESS]`. The same street is also masked in the history and latest message, because a new address is not on file and the shipment-based mask misses it. The stored action and the TMS write are unchanged.
- **Token meaning:** while amending a pending address, `[ADDRESS]` or a missing `line1` from the model means the pending street. If the customer's message named the address on file, it means that one.
- **Trade-off:** masking matches the exact stored text, ignoring case. A differently worded copy in the history is not caught. A new address is still sent when the customer types it, and again in history once it is no longer pending.

## ADR-015: Decoupled voice adapter and no-action-taken guard
**Status:** locked

- **Decision:** voice is a thin adapter (`VoiceController`) over the existing agent. Speech-to-text and text-to-speech stay at the edge: the browser's Web Speech API, or Twilio `<Gather>` and `<Say>` returned as TwiML. No vendor SDK.
- **No action taken:** `no_answer`, `hung_up` or a blank transcript never reaches the model or the TMS, so silence cannot become an RTO. The conversation is unchanged, except that one whose reminder was already sent goes to ops.
- **Pending confirmation:** a new call repeats the pending question instead of the greeting, so a "yes" cannot confirm something the caller did not hear.
- **Webhook:** the first request (no `SpeechResult`) gets the greeting. `<Gather>` sets `actionOnEmptyResult` and marks its callback, so silence is recorded as no answer.
- **Auth:** all of `/api/voice/*` is behind Caddy Basic Auth; Twilio passes it in the webhook URL.
- **Trade-offs:** no Twilio signature check and no dialling, so live telephony is untested. Hinglish is spoken and recognised as `en-IN`. Replies are read out as written, including ISO dates and payment links, which a real call would need reworded or sent by SMS. Unlike the chat, the voice greeting is not stored as a message.

## Hotfix: opening-message dates capped at today + 3
**Status:** locked

- **Problem:** the opener always listed three non-Sunday dates, so a Sunday in the window pushed the third to today + 4, which `IstDateValidator.validate` rejects.
- **Decision:** `nextValidDeliveryDates` never goes past today + 3 (IST). With a Sunday in the window it offers two dates.

## Hotfix: no-op address updates
**Status:** locked

- **Problem:** a customer could send the address on file again, and it was proposed and written to the TMS as an update.
- **Decision:** if the pincode, normalised street and landmark match the shipment (or no landmark is given), nothing is proposed. The customer is asked for more detail or a re-attempt day.
- **Trade-off:** only spelling, punctuation and common abbreviations are normalised. Reordered or reworded addresses still count as changes, so that real corrections are not blocked.

## Hotfix: Sunday requests never offer a Monday beyond today + 3
**Status:** locked

- **Problem:** on a Thursday, a request for Sunday (today + 3) was answered with an offer of Monday (today + 4), which a "yes" booked.
- **Decision:** `IstDateValidator.validate` proposes Monday only when it is within today + 3 (IST). Otherwise the date is out of range and the customer is shown the valid dates. This narrows ADR-003.

## ADR-016: Pre-launch audit fixes
**Status:** locked

- **Eval hooks take the locks.** A start locks the AWB, and a message goes through `OpsService.customerMessage`. Before, two starts for a new AWB could return `500`, and a turn in flight could overwrite a `STOP` or a takeover. This supersedes the "`/api/eval` turns do not take it" note in ADR-008. **Trade-off:** requests for one conversation now queue, and a text over 4,000 characters gets `400` (it was accepted before).
- **A pending action is confirmed only by an answer to its own question.** While confirming, a discount request, an off-topic message or a model failure repeats the question. A takeover change or an ops reply drops the unconfirmed action. `WRITE_PENDING` is untouched, because the customer already confirmed it.
- **Negated "stop" is not a pre-LLM opt-out** ("don't stop", "do not stop", "non-stop"); the model classifies it. The separate `stop messaging` pattern is removed: the `stop` pattern covers it, and it would have matched "don't stop messaging".
- **"Cancel" is no longer a fast "no",** because the return question itself says "cancel delivery". It costs one model call.
- **Online payment is offered only for `COD` orders.** Others are told the order is already paid.
- **`Retry-After` is capped at 10 s.** **Trade-off:** a longer limit uses up the 4 attempts, and the write then goes to `WRITE_PENDING`.
