package com.dellivery.ndr.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "conversations")
public class Conversation {

    @Id
    @Column(name = "id", length = 36, nullable = false)
    private String id;

    @Column(name = "awb", length = 64, nullable = false)
    private String awb;

    @Column(name = "tms_api_key", length = 255, nullable = false)
    private String tmsApiKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", length = 32, nullable = false)
    private ConversationState state;

    @Column(name = "language", length = 16)
    private String language;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "pending_action_json", columnDefinition = "JSON")
    private String pendingActionJson;

    @Column(name = "reminder_sent", nullable = false)
    private boolean reminderSent;

    @Column(name = "human_takeover", nullable = false)
    private boolean humanTakeover;

    @Column(name = "outcome", length = 64)
    private String outcome;

    @Column(name = "input_tokens", nullable = false)
    private long inputTokens;

    @Column(name = "output_tokens", nullable = false)
    private long outputTokens;

    @Column(name = "estimated_cost_inr", nullable = false, precision = 10, scale = 4)
    private BigDecimal estimatedCostInr = BigDecimal.ZERO;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getAwb() {
        return awb;
    }

    public void setAwb(String awb) {
        this.awb = awb;
    }

    public String getTmsApiKey() {
        return tmsApiKey;
    }

    public void setTmsApiKey(String tmsApiKey) {
        this.tmsApiKey = tmsApiKey;
    }

    public ConversationState getState() {
        return state;
    }

    public void setState(ConversationState state) {
        this.state = state;
    }

    public String getLanguage() {
        return language;
    }

    public void setLanguage(String language) {
        this.language = language;
    }

    public String getPendingActionJson() {
        return pendingActionJson;
    }

    public void setPendingActionJson(String pendingActionJson) {
        this.pendingActionJson = pendingActionJson;
    }

    public boolean isReminderSent() {
        return reminderSent;
    }

    public void setReminderSent(boolean reminderSent) {
        this.reminderSent = reminderSent;
    }

    public boolean isHumanTakeover() {
        return humanTakeover;
    }

    public void setHumanTakeover(boolean humanTakeover) {
        this.humanTakeover = humanTakeover;
    }

    public String getOutcome() {
        return outcome;
    }

    public void setOutcome(String outcome) {
        this.outcome = outcome;
    }

    public long getInputTokens() {
        return inputTokens;
    }

    public void setInputTokens(long inputTokens) {
        this.inputTokens = inputTokens;
    }

    public long getOutputTokens() {
        return outputTokens;
    }

    public void setOutputTokens(long outputTokens) {
        this.outputTokens = outputTokens;
    }

    public BigDecimal getEstimatedCostInr() {
        return estimatedCostInr;
    }

    public void setEstimatedCostInr(BigDecimal estimatedCostInr) {
        this.estimatedCostInr = estimatedCostInr;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Instant getResolvedAt() {
        return resolvedAt;
    }

    public void setResolvedAt(Instant resolvedAt) {
        this.resolvedAt = resolvedAt;
    }
}
