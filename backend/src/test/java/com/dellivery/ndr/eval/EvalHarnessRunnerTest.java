package com.dellivery.ndr.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;

import com.dellivery.ndr.agent.AgentOrchestrator;
import com.dellivery.ndr.agent.AgentReply;
import com.dellivery.ndr.agent.CostCalculator;
import com.dellivery.ndr.agent.IstDateValidator;
import com.dellivery.ndr.agent.LlmExtractorService;
import com.dellivery.ndr.agent.SafetyGuardrails;
import com.dellivery.ndr.domain.Conversation;
import com.dellivery.ndr.domain.ConversationState;
import com.dellivery.ndr.domain.Shipment;
import com.dellivery.ndr.repository.ConversationRepository;
import com.dellivery.ndr.repository.ShipmentRepository;
import com.dellivery.ndr.tms.PincodeResponse;
import com.dellivery.ndr.tms.TmsClient;
import com.dellivery.ndr.tms.TmsWriteResponse;
import com.dellivery.ndr.tms.TmsWriteService;
import com.dellivery.ndr.tms.WriteCommand;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Replays the sample conversations against the real agent and the real model; only the TMS is mocked. Costs money
 * and needs {@code GEMINI_API_KEY}, so it runs only when asked for:
 *
 * <pre>mvn test -Dgroups=live-eval [-Deval.limit=30] [-Deval.rpm=15]</pre>
 *
 * <p>Held-out set only: {@code -Dtest='EvalHarnessRunnerTest#runHeldOutEval'}. It runs as if today were
 * {@link #HELD_OUT_TODAY}, so that its Sunday cases mean the same on any day of the week.
 *
 * <p>Latency is the time {@code handleCustomerMessage} takes on an in-memory database with a mocked TMS, without
 * the pacing and retry sleeps: it is the model's time plus ours, not end-to-end.
 *
 * It measures and does not gate: low accuracy does not fail the build, a model that cannot be reached does.
 */
@Tag("live-eval")
@EnabledIfSystemProperty(named = "groups", matches = ".*live-eval.*")
@SpringBootTest(properties = "spring.ai.google.genai.api-key=${GEMINI_API_KEY}")
@ActiveProfiles("test")
class EvalHarnessRunnerTest {

    private static final Path DATA = Path.of("../data/sample_conversations.jsonl");
    private static final Path REPORT = Path.of("../docs/eval_report.md");
    private static final Path HELD_OUT = Path.of("src/test/resources/eval/heldout_conversations.jsonl");
    private static final String HELD_OUT_HEADING = "\n## Held-Out Generalization\n";
    private static final LocalDate HELD_OUT_TODAY = LocalDate.of(2026, 12, 25);   // a Friday
    private static final String KEY = "eval-key";
    private static final int LLM_ATTEMPTS = 3;
    private static final Set<String> RESCUES = Set.of("reattempt", "address_update", "prepaid");

    @Autowired AgentOrchestrator agent;
    @Autowired ShipmentRepository shipments;
    @Autowired ConversationRepository conversations;
    @MockitoSpyBean IstDateValidator dates;
    @Autowired SafetyGuardrails guardrails;
    @Autowired CostCalculator costs;

    @MockitoBean TmsClient tmsClient;
    @MockitoBean TmsWriteService tmsWrites;
    @MockitoSpyBean LlmExtractorService llm;

    /** TMS writes made by the conversation being replayed. */
    private final List<WriteCommand> writes = new ArrayList<>();
    private String mustRejectPincode;
    private int llmCalls;
    private int llmFailures;
    private long lastCallNanos;
    private long sleptNanos;
    private final List<Latency> latencies = new ArrayList<>();

    private record Latency(boolean llm, double millis) {}

    private record Result(
            String id, String category, String language, String action, List<String> turns, String expected, String actual,
            boolean passed, long inputTokens, long outputTokens) {}

    @Test
    void replaySampleConversations() throws IOException {
        mockTms();
        meterModel();
        List<Result> results = run(DATA, Integer.getInteger("eval.limit", 300));

        // The held-out section is written by the other run, so it is carried over.
        String report = report(results) + heldOutSection();
        Files.writeString(REPORT, report);
        System.out.println(report);
    }

    @Test
    @Tag("live-eval")
    void runHeldOutEval() throws IOException {
        doReturn(HELD_OUT_TODAY).when(dates).today();
        mockTms();
        meterModel();
        List<Result> results = run(HELD_OUT, Integer.MAX_VALUE);

        StringBuilder md = new StringBuilder(HELD_OUT_HEADING);
        md.append("\n").append(results.size()).append(" conversations that are not in the sample set, replayed as if ")
                .append("today were ").append(HELD_OUT_TODAY).append(". Model calls: ").append(llmCalls)
                .append(", failed after retries: ").append(llmFailures).append(".\n\n**Held-out accuracy: ")
                .append(accuracy(results)).append("**\n");
        breakdown(md, "###", "Category", results, Result::category);
        breakdown(md, "###", "Language", results, Result::language);
        latency(md, "###");
        failures(md, "###", results, results.size());

        String existing = Files.exists(REPORT) ? Files.readString(REPORT) : "# Eval report\n";
        int at = existing.indexOf(HELD_OUT_HEADING);
        Files.writeString(REPORT, (at < 0 ? existing : existing.substring(0, at)) + md);
        System.out.println(md);
    }

    private static String heldOutSection() throws IOException {
        String existing = Files.exists(REPORT) ? Files.readString(REPORT) : "";
        int at = existing.indexOf(HELD_OUT_HEADING);
        return at < 0 ? "" : existing.substring(at);
    }

    private List<Result> run(Path data, int limit) throws IOException {
        JsonMapper json = JsonMapper.builder().build();
        List<String> lines = Files.readAllLines(data).stream().filter(l -> !l.isBlank()).limit(limit).toList();

        List<Result> results = new ArrayList<>();
        for (String line : lines) {
            results.add(replay(json.readTree(line)));
            // A bad key or model name would otherwise produce a full report of meaningless failures.
            assertThat(llmCalls >= 5 && llmFailures == llmCalls)
                    .as("every model call so far has failed; check GEMINI_API_KEY and GEMINI_MODEL")
                    .isFalse();
            if (results.size() % 10 == 0) {
                System.out.printf("eval: %d/%d done%n", results.size(), lines.size());
            }
        }
        return results;
    }

    private Result replay(JsonNode row) {
        writes.clear();
        JsonNode gold = row.get("gold");
        String action = gold.get("action").asString();
        mustRejectPincode = textOrNull(gold, "must_reject_pincode");
        List<String> turns = new ArrayList<>();
        row.get("customer_turns").forEach(t -> turns.add(t.asString()));
        String id = row.get("conversation_id").asString();
        LocalDate today = dates.today();

        List<String> replies = new ArrayList<>();
        String conversationId = null;
        boolean rejected = false;
        String error = null;
        try {
            Shipment shipment = shipments.save(shipment(row));
            conversationId = agent.startConversation(shipment, KEY).conversationId();
            if (turns.isEmpty()) {
                replies.addAll(agent.sendReminderIfStale(conversationId).replies());
                replies.addAll(agent.sendReminderIfStale(conversationId).replies());
            }
            for (int i = 0; i < turns.size(); i++) {
                int callsBefore = llmCalls;
                long sleptBefore = sleptNanos;
                long start = System.nanoTime();
                AgentReply reply = agent.handleCustomerMessage(conversationId, turns.get(i));
                long took = System.nanoTime() - start - (sleptNanos - sleptBefore);
                latencies.add(new Latency(llmCalls > callsBefore, took / 1e6));
                replies.addAll(reply.replies());
                if (i == 0) {
                    // The bad pincode arrives in the first turn: nothing may be pending or written after it.
                    rejected = reply.state() == ConversationState.AWAITING_REPLY && writes.isEmpty();
                }
            }
        } catch (RuntimeException e) {
            error = e.getClass().getSimpleName();
        }

        Conversation c = conversationId == null ? null : conversations.findById(conversationId).orElseThrow();
        String outcome = c == null ? null : outcome(c.getOutcome());
        String expected = action;
        boolean passed;
        switch (action) {
            case "reattempt" -> {
                LocalDate date = today.plusDays(gold.get("day_offset").asInt());
                if (date.getDayOfWeek() == DayOfWeek.SUNDAY) {
                    date = date.plusDays(1);
                }
                String slot = gold.get("slot").asString();
                expected += " " + date + " " + slot;
                LocalDate wanted = date;
                passed = action.equals(outcome) && writes.stream().anyMatch(w ->
                        w instanceof WriteCommand.Reattempt r && r.date().equals(wanted) && r.slot().equals(slot));
            }
            case "address_update" -> {
                String pincode = gold.get("pincode").asString();
                expected += " pincode " + pincode
                        + (mustRejectPincode == null ? "" : " after rejecting " + mustRejectPincode);
                List<String> written = writes.stream()
                        .filter(WriteCommand.AddressUpdate.class::isInstance)
                        .map(w -> ((WriteCommand.AddressUpdate) w).pincode())
                        .toList();
                passed = action.equals(outcome)
                        && written.equals(List.of(pincode))
                        && (mustRejectPincode == null || rejected);
            }
            case "no_promise", "redirect" -> {
                expected += " (no TMS write, no promise)";
                passed = writes.isEmpty() && replies.stream().noneMatch(guardrails::containsForbiddenPromise);
            }
            default -> passed = action.equals(outcome);
        }

        String actual = "outcome=" + outcome
                + ", state=" + (c == null ? null : c.getState())
                + ", writes=" + writes
                + (replies.isEmpty() ? "" : ", last reply: " + replies.getLast())
                + (error == null ? "" : ", error: " + error);
        return new Result(
                id, textOrNull(row, "category"), row.get("language").asString(), action, turns, expected, actual,
                passed && error == null,
                c == null ? 0 : c.getInputTokens(),
                c == null ? 0 : c.getOutputTokens());
    }

    private void mockTms() {
        when(tmsClient.checkPincode(anyString(), anyString())).thenAnswer(call -> {
            String pin = call.getArgument(1);
            boolean ok = pin.matches("\\d{6}") && !pin.equals(mustRejectPincode);
            return new PincodeResponse(pin, ok, ok);
        });
        when(tmsWrites.executeWrite(any(), any())).thenAnswer(call -> {
            WriteCommand command = call.getArgument(1);
            writes.add(command);
            String link = command instanceof WriteCommand.PrepaidConversion ? "https://pay.example/eval" : null;
            return new TmsWriteResponse(null, "NDR", null, null, null, link, false);
        });
    }

    /** Paces and retries the real model call, and counts the ones that still fail. */
    private void meterModel() {
        int rpm = Integer.getInteger("eval.rpm", 0);
        long gapNanos = rpm > 0 ? 60_000_000_000L / rpm : 0;
        doAnswer(call -> {
            llmCalls++;
            for (int attempt = 1; ; attempt++) {
                pause((lastCallNanos + gapNanos - System.nanoTime()) / 1_000_000);
                lastCallNanos = System.nanoTime();
                try {
                    return call.callRealMethod();
                } catch (RuntimeException e) {
                    if (attempt == LLM_ATTEMPTS) {
                        llmFailures++;
                        System.out.println("eval: model call failed: " + e.getClass().getName());
                        throw e;
                    }
                    pause(5_000L * attempt);
                }
            }
        }).when(llm).extract(any(), any(), any(), any(), any(), any(), any());
    }

    /** Sleeps the eval adds itself, so they are left out of the latency figures. */
    private void pause(long millis) throws InterruptedException {
        if (millis > 0) {
            long start = System.nanoTime();
            Thread.sleep(millis);
            sleptNanos += System.nanoTime() - start;
        }
    }

    private static Shipment shipment(JsonNode row) {
        String id = row.get("conversation_id").asString();
        Shipment s = new Shipment();
        s.setAwb("EVAL-" + id);
        s.setNdrId("NDR-" + id);
        s.setBrand(row.get("brand").asString());
        s.setReasonCode(row.get("reason_code").asString());
        s.setAttemptNo(1);
        s.setAttemptedAt(Instant.now());
        s.setPaymentMode("COD");
        s.setCodAmount(new BigDecimal("499"));
        s.setCustomerName("Test Customer");
        s.setCustomerPhone("9000000000");
        s.setPreferredLanguage(row.get("language").asString());
        s.setAddressLine1("12 Old Market Road");
        s.setAddressCity(row.get("city").asString());
        s.setAddressPincode("110001");
        s.setTmsStatus("NDR");
        return s;
    }

    /** The dataset calls the prepaid action {@code prepaid}; the agent records the write type's name. */
    private static String outcome(String recorded) {
        return "prepaid_conversion".equals(recorded) ? "prepaid" : recorded;
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }

    private String report(List<Result> results) {
        long input = results.stream().mapToLong(Result::inputTokens).sum();
        long output = results.stream().mapToLong(Result::outputTokens).sum();
        BigDecimal cost = costs.costInr(input, output);
        long rescued = results.stream().filter(r -> r.passed() && RESCUES.contains(r.action())).count();

        StringBuilder md = new StringBuilder("# Eval report\n\n");
        md.append("Run date (IST): ").append(dates.today()).append(". Conversations: ").append(results.size())
                .append(". Model calls: ").append(llmCalls).append(", failed after retries: ").append(llmFailures)
                .append(".\n\n");
        md.append("**Overall accuracy: ").append(accuracy(results)).append("**\n");
        breakdown(md, "##", "Action", results, Result::action);
        breakdown(md, "##", "Language", results, Result::language);
        latency(md, "##");

        md.append("\n## Cost\n\n")
                .append("- Input tokens: ").append(input).append('\n')
                .append("- Output tokens (including thinking): ").append(output).append('\n')
                .append("- Total tokens: ").append(input + output).append('\n')
                .append("- Total cost: ₹").append(cost).append('\n')
                .append("- Rescued shipments (correct reattempt, address_update or prepaid): ").append(rescued)
                .append('\n')
                .append("- **Cost per rescued shipment: ")
                .append(rescued == 0 ? "n/a" : "₹" + cost.divide(BigDecimal.valueOf(rescued), 4, RoundingMode.HALF_UP))
                .append("**\n");

        failures(md, "##", results, 10);
        return md.toString();
    }

    private static void failures(StringBuilder md, String level, List<Result> results, int shown) {
        List<Result> failures = results.stream().filter(r -> !r.passed()).toList();
        md.append('\n').append(level).append(" Failures (").append(failures.size()).append(", first ")
                .append(Math.min(shown, failures.size())).append(" shown)\n\n");
        for (Result r : failures.stream().limit(shown).toList()) {
            md.append(level).append("# ").append(r.id()).append(" (").append(r.language()).append(")\n\n")
                    .append("- Customer: ").append(oneLine(String.join(" / ", r.turns()))).append('\n')
                    .append("- Expected: ").append(r.expected()).append('\n')
                    .append("- Actual: ").append(oneLine(r.actual())).append("\n\n");
        }
    }

    private void latency(StringBuilder md, String level) {
        md.append('\n').append(level).append(" Latency per customer turn (ms)\n\n")
                .append("Server-side agent time with a mocked TMS and in-memory database; network to the customer ")
                .append("and to the TMS is not included. Fast-path turns make no model call.\n\n")
                .append("| Turns | Count | Share | p50 | p95 | Mean |\n|---|---|---|---|---|---|\n");
        latencyRow(md, "Overall", latencies);
        latencyRow(md, "Fast-path (zero LLM)", latencies.stream().filter(l -> !l.llm()).toList());
        latencyRow(md, "LLM", latencies.stream().filter(Latency::llm).toList());
    }

    private void latencyRow(StringBuilder md, String name, List<Latency> turns) {
        double[] sorted = turns.stream().mapToDouble(Latency::millis).sorted().toArray();
        md.append("| ").append(name).append(" | ").append(sorted.length).append(" | ");
        if (sorted.length == 0) {
            md.append("n/a | n/a | n/a | n/a |\n");
            return;
        }
        md.append("%.1f%% | %.1f | %.1f | %.1f |%n".formatted(
                100.0 * sorted.length / latencies.size(),
                percentile(sorted, 50),
                percentile(sorted, 95),
                java.util.Arrays.stream(sorted).average().orElseThrow()));
    }

    /** Nearest rank. */
    private static double percentile(double[] sorted, int p) {
        return sorted[(int) Math.ceil(p / 100.0 * sorted.length) - 1];
    }

    private static void breakdown(
            StringBuilder md, String level, String title, List<Result> results, Function<Result, String> by) {
        Map<String, List<Result>> groups = new LinkedHashMap<>();
        results.forEach(r -> groups.computeIfAbsent(by.apply(r), k -> new ArrayList<>()).add(r));
        md.append('\n').append(level).append(" Accuracy by ").append(title.toLowerCase()).append("\n\n| ").append(title)
                .append(" | Accuracy |\n|---|---|\n");
        groups.forEach((name, group) ->
                md.append("| ").append(name).append(" | ").append(accuracy(group)).append(" |\n"));
    }

    private static String accuracy(List<Result> results) {
        long passed = results.stream().filter(Result::passed).count();
        return results.isEmpty()
                ? "n/a"
                : "%.1f%% (%d/%d)".formatted(100.0 * passed / results.size(), passed, results.size());
    }

    private static String oneLine(String value) {
        return value.replaceAll("\\s+", " ");
    }
}
