package com.dellivery.ndr.agent;

import com.dellivery.ndr.domain.Shipment;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/** Deterministic masking, applied before any text reaches the model or a log. */
@Service
public class PiiScrubberService {

    static final String PHONE = "[PHONE]";
    static final String CUSTOMER_NAME = "[CUSTOMER_NAME]";
    static final String ADDRESS = "[ADDRESS]";

    /**
     * Ten digits starting 6-9, optionally after +91 and/or a trunk 0. Written solid or grouped 5+5,
     * 3+3+4 or 4+3+3. The three-part forms need both separators, so a pincode followed by another
     * number is not mistaken for a phone.
     */
    private static final Pattern MOBILE_PATTERN = Pattern.compile(
            "(?<!\\d)(?:\\+?91[-.\\s]{0,2})?(?:0[-.\\s]?)?[6-9]"
                    + "(?:\\d{4}[-.\\s]{0,2}\\d{5}"
                    + "|\\d{2}[-.\\s]{1,2}\\d{3}[-.\\s]{1,2}\\d{4}"
                    + "|\\d{3}[-.\\s]{1,2}\\d{3}[-.\\s]{1,2}\\d{3})"
                    + "(?!\\d)");

    /** STD code with its leading 0, a separator, then the subscriber number. */
    private static final Pattern LANDLINE_PATTERN =
            Pattern.compile("(?<!\\d)0\\d{2,4}[-.\\s]{1,2}\\d{6,8}(?!\\d)");

    public String mask(String rawText, Shipment shipment) {
        if (rawText == null) {
            return null;
        }
        String masked = MOBILE_PATTERN.matcher(rawText).replaceAll(PHONE);
        masked = LANDLINE_PATTERN.matcher(masked).replaceAll(PHONE);
        // Address first: it may contain the customer's name.
        masked = replaceIgnoreCase(masked, shipment.getAddressLine1(), ADDRESS);
        return replaceIgnoreCase(masked, shipment.getCustomerName(), CUSTOMER_NAME);
    }

    private static String replaceIgnoreCase(String text, String secret, String token) {
        if (secret == null || secret.isBlank()) {
            return text;
        }
        return Pattern.compile(Pattern.quote(secret.strip()), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                .matcher(text)
                .replaceAll(Matcher.quoteReplacement(token));
    }
}
