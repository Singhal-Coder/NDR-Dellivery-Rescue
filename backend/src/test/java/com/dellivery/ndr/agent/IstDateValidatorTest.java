package com.dellivery.ndr.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class IstDateValidatorTest {

    /** Thursday 24 Dec 20:00 UTC is already Friday 25 Dec in India. */
    private final IstDateValidator dates =
            new IstDateValidator(Clock.fixed(Instant.parse("2026-12-24T20:00:00Z"), ZoneOffset.UTC));

    @Test
    void usesTheIndianDate() {
        assertThat(dates.today()).isEqualTo(LocalDate.of(2026, 12, 25));
    }

    @Test
    void acceptsOffsetsZeroToThreeExceptSunday() {
        assertThat(dates.validate(0)).isEqualTo(new IstDateValidator.Valid(LocalDate.of(2026, 12, 25)));
        assertThat(dates.validate(1)).isEqualTo(new IstDateValidator.Valid(LocalDate.of(2026, 12, 26)));
        assertThat(dates.validate(3)).isEqualTo(new IstDateValidator.Valid(LocalDate.of(2026, 12, 28)));
    }

    @Test
    void rejectsSundayAndProposesMonday() {
        assertThat(dates.validate(2)).isEqualTo(new IstDateValidator.SundayNotServiceable(
                LocalDate.of(2026, 12, 27), LocalDate.of(2026, 12, 28)));
    }

    @Test
    void thursdayRequestForSundayDoesNotOfferMondayBeyondTheWindow() {
        IstDateValidator thursday =
                new IstDateValidator(Clock.fixed(Instant.parse("2026-12-24T06:00:00Z"), ZoneOffset.UTC));

        assertThat(thursday.validate(3)).isEqualTo(new IstDateValidator.OutOfRange(3));
        assertThat(thursday.nextValidDeliveryDates(3)).containsExactly(
                LocalDate.of(2026, 12, 25), LocalDate.of(2026, 12, 26));
    }

    @Test
    void rejectsOutOfRange() {
        assertThat(dates.validate(-1)).isInstanceOf(IstDateValidator.OutOfRange.class);
        assertThat(dates.validate(4)).isInstanceOf(IstDateValidator.OutOfRange.class);
        assertThat(dates.validate(null)).isInstanceOf(IstDateValidator.OutOfRange.class);
    }

    @Test
    void nextDatesSkipSunday() {
        assertThat(dates.nextValidDeliveryDates(3)).containsExactly(
                LocalDate.of(2026, 12, 26), LocalDate.of(2026, 12, 28));
    }

    @Test
    void fridayAndSaturdayOpenersNeverOfferBeyondThreeDays() {
        assertThat(openerOn("2026-12-25T06:00:00Z")).containsExactly(
                LocalDate.of(2026, 12, 26), LocalDate.of(2026, 12, 28));
        assertThat(openerOn("2026-12-26T06:00:00Z")).containsExactly(
                LocalDate.of(2026, 12, 28), LocalDate.of(2026, 12, 29));
    }

    private static List<LocalDate> openerOn(String instant) {
        return new IstDateValidator(Clock.fixed(Instant.parse(instant), ZoneOffset.UTC)).nextValidDeliveryDates(3);
    }
}
