package com.dellivery.ndr.agent;

import java.math.BigDecimal;
import java.math.RoundingMode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Estimated model cost in INR. Rates are USD per million tokens. */
@Component
public class CostCalculator {

    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000);

    private final BigDecimal inputRate;
    private final BigDecimal outputRate;
    private final BigDecimal inrPerUsd;

    public CostCalculator(
            @Value("${app.llm.input-usd-per-million:0.25}") BigDecimal inputRate,
            @Value("${app.llm.output-usd-per-million:1.50}") BigDecimal outputRate,
            @Value("${app.llm.inr-per-usd:92.86}") BigDecimal inrPerUsd) {
        this.inputRate = inputRate;
        this.outputRate = outputRate;
        this.inrPerUsd = inrPerUsd;
    }

    /** Scale 4, matching {@code conversations.estimated_cost_inr}. */
    public BigDecimal costInr(long inputTokens, long outputTokens) {
        return inputRate.multiply(BigDecimal.valueOf(inputTokens))
                .add(outputRate.multiply(BigDecimal.valueOf(outputTokens)))
                .multiply(inrPerUsd)
                .divide(MILLION, 4, RoundingMode.HALF_UP);
    }
}
