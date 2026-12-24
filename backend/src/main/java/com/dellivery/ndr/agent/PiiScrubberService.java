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

    /** Ten digits starting 6-9, optionally +91, and optionally split 5+5 ("98765 43210"). */
    private static final Pattern PHONE_PATTERN =
            Pattern.compile("(?<!\\d)(\\+?91[-\\s]?)?[6-9]\\d{4}[-\\s]?\\d{5}(?!\\d)");

    public String mask(String rawText, Shipment shipment) {
        if (rawText == null) {
            return null;
        }
        String masked = PHONE_PATTERN.matcher(rawText).replaceAll(PHONE);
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
