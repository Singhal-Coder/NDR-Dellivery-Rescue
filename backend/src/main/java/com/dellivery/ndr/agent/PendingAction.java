package com.dellivery.ndr.agent;

import com.dellivery.ndr.domain.WriteActionType;
import com.dellivery.ndr.tms.WriteCommand;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDate;

/** An action proposed to the customer and not yet confirmed; stored in {@code conversations.pending_action_json}. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PendingAction(
        WriteActionType type,
        LocalDate date,
        String slot,
        String line1,
        String landmark,
        String city,
        String pincode) {

    static PendingAction reattempt(LocalDate date, String slot) {
        return new PendingAction(WriteActionType.REATTEMPT, date, slot, null, null, null, null);
    }

    static PendingAction address(String line1, String landmark, String city, String pincode) {
        return new PendingAction(WriteActionType.ADDRESS_UPDATE, null, null, line1, landmark, city, pincode);
    }

    static PendingAction of(WriteActionType type) {
        return new PendingAction(type, null, null, null, null, null, null);
    }

    WriteCommand toCommand() {
        return switch (type) {
            case REATTEMPT -> new WriteCommand.Reattempt(date, slot, "Confirmed by customer in chat");
            case ADDRESS_UPDATE -> new WriteCommand.AddressUpdate(line1, landmark, city, pincode);
            case PREPAID_CONVERSION -> new WriteCommand.PrepaidConversion();
            case RTO -> new WriteCommand.Rto("Customer asked to return the shipment");
            case OPT_OUT -> new WriteCommand.OptOut();
        };
    }
}
