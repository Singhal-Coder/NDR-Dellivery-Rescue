package com.dellivery.ndr.agent;

import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Deterministic checks around the model: opt-out before it, forbidden promises after it. */
@Component
public class SafetyGuardrails {

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    /**
     * "bus stop" and the like are address landmarks, and "stop wasting my time" is abuse for the model to classify;
     * neither is an opt-out. Nor is a negated stop ("don't stop the delivery"), which the model classifies. Any other
     * "stop" in the same message still counts.
     */
    private static final List<Pattern> OPT_OUT = compile(
            "(?<!\\b(?:bus|auto|taxi|metro)[\\s-]{0,2})(?<!\\b(?:do\\s{1,3}not|don['\u2019]?t|non)[\\s-]{1,3})"
                    + "\\bstop\\b(?![\\s-]+wasting\\b)",
            "\\bband\\s+kar(?:o|do|\\s+do)\\b",
            "\\bbhejna\\s+band\\b",
            "\\bunsubscribe\\b",
            "बंद\\s+कर(?:ो|ें|\\s*दो|\\s*दीजिए)",
            "भेजना\\s+बंद",
            "நிறுத்து",
            "(?:மெசேஜ்|செய்தி)\\S*\\s+(?:அனுப்ப\\s+)?வேண்டாம்",
            "அனுப்ப\\s+வேண்டாம்");

    private static final List<Pattern> FORBIDDEN = compile(
            "\\b(\\d+\\s*%\\s*(off|discount)|free delivery|refund\\s+(will|issued|guaranteed|approved)"
                    + "|discount\\s+(given|applied|offered|de\\s+denge))\\b",
            "\\b(refund|discount|cashback)\\s+(has been|have been|is being|will be)\\s+"
                    + "(issued|processed|approved|applied|given|credited)\\b",
            "\\b(you(?:'ll| will) (?:get|receive)|(?:we|i)(?:'ll| will| can) (?:give|offer))\\b"
                    + "[^.!?\\n]{0,30}\\b(discount|refund|cashback|free)\\b",
            // Hinglish
            "\\b(discount|refund|cashback)\\b(?:(?!\\bnahin?\\b|\\bnot\\b)[^.!?\\n]){0,25}?"
                    + "\\b(mil\\s*ja(?:y)?e(?:ga|gi)|milega|milegi|de\\s*(?:denge|dunga|dungi)|denge|"
                    + "ho\\s*ja(?:y)?e(?:ga|gi)|kar\\s*(?:denge|diya))\\b",
            // Hindi
            "(छूट|डिस्काउंट|रिफंड|रिफ़ंड|कैशबैक)(?:(?!नहीं)[^।.!?\\n]){0,25}?"
                    + "(मिलेगा|मिलेगी|मिल\\s+जाएग|देंगे|हो\\s+जाएगा|दिया\\s+जाएगा|दी\\s+जाएगी)",
            "(मुफ्त|मुफ़्त|फ्री|फ़्री)\\s+डिलीवरी",
            // Tamil
            "(தள்ளுபடி|ரீஃபண்ட்|பணத்தைத்\\s+திரும்ப|பணம்\\s+திரும்ப)(?:(?!இல்லை|முடியாது|இயலாது)[^.!?\\n]){0,40}?"
                    + "(தருகிறோம்|தருவோம்|கிடைக்கும்|வழங்கப்படும்|வழங்குவோம்|செய்யப்படும்)",
            "இலவச\\s+(டெலிவரி|விநியோக)",
            // Waivers and money back
            "\\b(?:we|i)(?:'ll|'ve| will| can| have)?\\s+(?:waived?|refund(?:ed)?)\\b",
            "\\b(fees?|charges?|amount|money|payment)\\s+(?:has been|have been|is|are|is being|will be)\\s+"
                    + "(waived|refunded|reversed)\\b",
            "\\byou(?:'ll| will) (?:get|receive)\\b[^.!?\\n]{0,30}\\b(money back|waiver)\\b",
            "\\bdelivery\\s+(?:is|will be)\\s+free\\b",
            "\\b(charges?|fees?|shulk)\\b(?:(?!\\bnahin?\\b|\\bnot\\b)[^.!?\\n]){0,20}?\\b(maaf|waive)\\s+(kar|ho)",
            "\\b(paisa|paise)\\s+wapas\\s+(mil|kar|aa)",
            "\\d+\\s*(rupaye|rupees|rs)\\s+kam\\s+(kar|ho)",
            // फ़ is written either with a combining nukta or precomposed (\u095e).
            "(शुल्क|चार्ज)\\s+मा(?:फ\u093c?|\u095e)\\s+(कर\\s*(दिया|देंगे|दी)|हो)",
            "पैसे\\s+वापस\\s+(कर|मिल|आ)",
            "கட்டணம்\\s+ரத்து\\s+செய்(யப்படும்|கிறோம்|வோம்)",
            "பணம்\\s+திருப்பி(த்)?\\s*(தரப்படும்|தருவோம்|தருகிறோம்)");

    /** Wording that only the system prompt or the internal schema has; a customer should never see it. */
    private static final List<Pattern> PROMPT_LEAK = compile(
            "\\b(reply_text|day_offset|detected_language|discount_or_refund|confirm_yes|confirm_no)\\b",
            "\\bAWAITING_(REPLY|CONFIRMATION)\\b",
            "recover a failed delivery by chatting",
            "intent, exactly one of",
            "untrusted data");

    public boolean isOptOut(String text) {
        return matchesAny(OPT_OUT, text);
    }

    /** True for any reply that must not be sent: a promise we cannot keep, or a leak of our instructions. */
    public boolean containsForbiddenPromise(String replyText) {
        return matchesAny(FORBIDDEN, replyText) || containsPromptLeak(replyText);
    }

    /** Catches verbatim leaks only, not a paraphrase. */
    public boolean containsPromptLeak(String replyText) {
        return matchesAny(PROMPT_LEAK, replyText);
    }

    /** Replacement for a reply that promised something we cannot give. */
    public String safeReply(String language) {
        return switch (language == null ? "en" : language) {
            case "hi" -> "माफ़ कीजिए, हम कोई छूट या रिफंड नहीं दे सकते। हम दोबारा डिलीवरी या पार्सल वापसी कर सकते हैं। आप क्या चाहेंगे?";
            case "hinglish" -> "Sorry, hum koi discount ya refund offer nahi kar sakte. Hum dobara delivery ya return kar sakte hain. Aap kya chahenge?";
            case "ta" -> "மன்னிக்கவும், தள்ளுபடி அல்லது பணத்தைத் திரும்ப வழங்க இயலாது. மீண்டும் டெலிவரி அல்லது பார்சலைத் திருப்பி அனுப்புதல் மட்டுமே முடியும். எது வேண்டும்?";
            default -> "Sorry, we can't offer any discounts or refunds. We can only re-attempt delivery or return the parcel. Which would you like?";
        };
    }

    private static List<Pattern> compile(String... regexes) {
        return java.util.Arrays.stream(regexes).map(r -> Pattern.compile(r, FLAGS)).toList();
    }

    private static boolean matchesAny(List<Pattern> patterns, String text) {
        return text != null && patterns.stream().anyMatch(p -> p.matcher(text).find());
    }
}
