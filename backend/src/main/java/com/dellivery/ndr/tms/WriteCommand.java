package com.dellivery.ndr.tms;

import com.dellivery.ndr.domain.WriteActionType;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * A TMS write. The record components form the request body; {@link #keyFields()} are the values that make two
 * writes "the same" for idempotency. Free text (note, reason) is left out of the key, so a reworded retry does
 * not become a second write.
 */
public sealed interface WriteCommand {

    WriteActionType actionType();

    /** Last segment of {@code /v1/shipments/{awb}/...}. */
    String pathSegment();

    List<String> keyFields();

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Reattempt(LocalDate date, String slot, String note) implements WriteCommand {
        public Reattempt {
            Objects.requireNonNull(date, "date");
            Objects.requireNonNull(slot, "slot");
        }

        @Override
        public WriteActionType actionType() {
            return WriteActionType.REATTEMPT;
        }

        @Override
        public String pathSegment() {
            return "reattempt";
        }

        @Override
        public List<String> keyFields() {
            return List.of(date.toString(), canonical(slot));
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record AddressUpdate(String line1, String landmark, String city, String pincode) implements WriteCommand {
        @Override
        public WriteActionType actionType() {
            return WriteActionType.ADDRESS_UPDATE;
        }

        @Override
        public String pathSegment() {
            return "address";
        }

        @Override
        public List<String> keyFields() {
            return List.of(canonical(line1), canonical(landmark), canonical(city), canonical(pincode));
        }
    }

    record PrepaidConversion(String mode) implements WriteCommand {
        public PrepaidConversion() {
            this("prepaid");
        }

        @Override
        public WriteActionType actionType() {
            return WriteActionType.PREPAID_CONVERSION;
        }

        @Override
        public String pathSegment() {
            return "payment-mode";
        }

        @Override
        public List<String> keyFields() {
            return List.of(canonical(mode));
        }
    }

    record Rto(String reason) implements WriteCommand {
        @Override
        public WriteActionType actionType() {
            return WriteActionType.RTO;
        }

        @Override
        public String pathSegment() {
            return "rto";
        }

        @Override
        public List<String> keyFields() {
            return List.of();
        }
    }

    record OptOut() implements WriteCommand {
        @Override
        public WriteActionType actionType() {
            return WriteActionType.OPT_OUT;
        }

        @Override
        public String pathSegment() {
            return "opt-out";
        }

        @Override
        public List<String> keyFields() {
            return List.of();
        }
    }

    private static String canonical(String value) {
        return value == null ? "" : value.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
