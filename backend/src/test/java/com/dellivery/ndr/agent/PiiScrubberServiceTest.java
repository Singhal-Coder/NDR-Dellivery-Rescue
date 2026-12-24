package com.dellivery.ndr.agent;

import static org.assertj.core.api.Assertions.assertThat;

import com.dellivery.ndr.domain.Shipment;
import org.junit.jupiter.api.Test;

class PiiScrubberServiceTest {

    private final PiiScrubberService scrubber = new PiiScrubberService();

    private static Shipment shipment() {
        Shipment s = new Shipment();
        s.setCustomerName("Asha Verma");
        s.setAddressLine1("12 MG Road (Flat 4)");
        return s;
    }

    @Test
    void masksPhoneNameAndAddress() {
        assertThat(scrubber.mask("I am ASHA VERMA at 12 mg road (flat 4), call +91 9876543210", shipment()))
                .isEqualTo("I am [CUSTOMER_NAME] at [ADDRESS], call [PHONE]");
    }

    @Test
    void masksPhoneFormats() {
        assertThat(scrubber.mask("9876543210, +91-9876543210, 919876543210, 98765 43210", shipment()))
                .isEqualTo("[PHONE], [PHONE], [PHONE], [PHONE]");
    }

    @Test
    void leavesPincodesAndLongNumbersAlone() {
        String text = "pincode 411021, order 123456789012345";
        assertThat(scrubber.mask(text, shipment())).isEqualTo(text);
    }

    @Test
    void toleratesBlankAddress() {
        Shipment s = shipment();
        s.setAddressLine1(" ");
        assertThat(scrubber.mask("hello there", s)).isEqualTo("hello there");
    }
}
