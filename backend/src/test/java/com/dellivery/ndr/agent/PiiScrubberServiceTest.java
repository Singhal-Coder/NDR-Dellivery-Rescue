package com.dellivery.ndr.agent;

import static org.assertj.core.api.Assertions.assertThat;

import com.dellivery.ndr.domain.Shipment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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

    @ParameterizedTest
    @ValueSource(strings = {
        "09876543210",
        "+91-09876543210",
        "987 654 3210",
        "9876 543 210",
        "98765.43210",
        "98765  43210",
        "+91 98765-43210",
        "011-23456789",
        "0120-2456789",
        "080-25551234"
    })
    void masksTrunkGroupedAndLandlineNumbers(String phone) {
        assertThat(scrubber.mask("call " + phone + " today", shipment())).isEqualTo("call [PHONE] today");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "I will wait at the bus stop near gate 2, come after 6.30 pm",
        "pincode 700001 28-12 is fine",
        "new pincode 600001 2026-12-28",
        "COD 1499, flat 7, 3rd floor, deliver 28.12.2026"
    })
    void leavesNormalTextAlone(String text) {
        assertThat(scrubber.mask(text, shipment())).isEqualTo(text);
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
