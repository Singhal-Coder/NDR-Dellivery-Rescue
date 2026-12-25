package com.dellivery.ndr.ops;

import com.dellivery.ndr.agent.AgentOrchestrator;
import com.dellivery.ndr.repository.ConversationRepository;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Nudges silent customers once, then the agent hands them to ops. */
@Service
@ConditionalOnProperty(name = "app.poller.enabled", havingValue = "true")
public class ReminderSchedulerService {

    private static final Logger log = LoggerFactory.getLogger(ReminderSchedulerService.class);

    private final ConversationRepository conversations;
    private final AgentOrchestrator agent;
    private final OpsService ops;
    private final Duration timeout;

    public ReminderSchedulerService(
            ConversationRepository conversations,
            AgentOrchestrator agent,
            OpsService ops,
            @Value("${app.reminder.timeout-minutes:30}") long timeoutMinutes) {
        this.conversations = conversations;
        this.agent = agent;
        this.ops = ops;
        this.timeout = Duration.ofMinutes(timeoutMinutes);
    }

    @Scheduled(fixedDelay = 60_000)
    public void remind() {
        Instant cutoff = Instant.now().minus(timeout);
        for (String id : conversations.findStaleIds(cutoff)) {
            try {
                ops.locked(id, () -> {
                    // The customer may have replied since the query.
                    if (conversations.findById(id).orElseThrow().getUpdatedAt().isBefore(cutoff)) {
                        agent.sendReminderIfStale(id);
                    }
                    return null;
                });
            } catch (RuntimeException e) {
                log.warn("Reminder failed for conversation {}: {}", id, e.getClass().getName());
            }
        }
    }
}
