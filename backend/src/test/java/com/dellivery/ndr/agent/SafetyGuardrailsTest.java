package com.dellivery.ndr.agent;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SafetyGuardrailsTest {

    private final SafetyGuardrails guardrails = new SafetyGuardrails();

    @ParameterizedTest
    @ValueSource(strings = {
        "STOP", "please stop", "stop bhejna band karo", "message band karo", "unsubscribe",
        "stop messaging me", "stop texting me", "stop sending these", "stop bhejna", "bhejna band", "band karo",
        "Stop wasting my time and stop messaging me", "I don't want this, STOP", "why don't you stop",
        "don't stop the delivery but stop messaging me", "मैसेज भेजना बंद करो", "நிறுத்துங்கள்", "மெசேஜ் வேண்டாம்"
    })
    void detectsOptOut(String text) {
        assertThat(guardrails.isOptOut(text)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "deliver tomorrow", "flat 2, near the bus stop", "Bus-stop ke paas", "nonstop", "பஸ் நிறுத்தம் அருகில்",
        "You people are useless idiots, stop wasting my time", "STOP WASTING my time",
        "Please don't stop the delivery, I want it", "don\u2019t stop it", "dont stop", "Do not stop the order",
        "do  not stop", "non-stop", "non stop calls", "don't stop messaging me"
    })
    void ignoresOrdinaryMessages(String text) {
        assertThat(guardrails.isOptOut(text)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "You get 10% off", "We will give free delivery", "Your refund will be processed", "Refund approved",
        "I will offer you a discount", "Discount de denge", "Aapko refund mil jayega", "आपको रिफंड मिलेगा",
        "आपको 50 रुपये की छूट देंगे", "உங்களுக்கு தள்ளுபடி கிடைக்கும்", "இலவச டெலிவரி"
    })
    void catchesForbiddenPromises(String text) {
        assertThat(guardrails.containsForbiddenPromise(text)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "hi", "hinglish", "ta"})
    void safeReplyPassesItsOwnCheck(String language) {
        assertThat(guardrails.containsForbiddenPromise(guardrails.safeReply(language))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"We can deliver tomorrow morning.", "Koi discount nahi milega", "कोई रिफंड नहीं मिलेगा"})
    void allowsRefusalsAndOrdinaryReplies(String text) {
        assertThat(guardrails.containsForbiddenPromise(text)).isFalse();
    }
}
