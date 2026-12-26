package com.dellivery.ndr.agent;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Delivery-date rules, always in IST. A Sunday is rejected, never silently shifted. */
@Component
public class IstDateValidator {

    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    static final int MAX_DAY_OFFSET = 3;

    public sealed interface Result {}

    public record Valid(LocalDate date) implements Result {}

    public record SundayNotServiceable(LocalDate requestedSunday, LocalDate suggestedMonday) implements Result {}

    /**
     * Missing, in the past, more than {@link #MAX_DAY_OFFSET} days ahead, or a Sunday whose Monday is beyond that.
     */
    public record OutOfRange(Integer dayOffset) implements Result {}

    private final Clock clock;

    @Autowired
    public IstDateValidator() {
        this(Clock.systemUTC());
    }

    public IstDateValidator(Clock clock) {
        this.clock = clock.withZone(IST);
    }

    public LocalDate today() {
        return LocalDate.now(clock);
    }

    public Result validate(Integer dayOffset) {
        if (dayOffset == null || dayOffset < 0 || dayOffset > MAX_DAY_OFFSET) {
            return new OutOfRange(dayOffset);
        }
        LocalDate date = today().plusDays(dayOffset);
        if (date.getDayOfWeek() != DayOfWeek.SUNDAY) {
            return new Valid(date);
        }
        // Monday is offered only if it is inside the window too.
        return dayOffset < MAX_DAY_OFFSET
                ? new SundayNotServiceable(date, date.plusDays(1))
                : new OutOfRange(dayOffset);
    }

    /**
     * Up to {@code count} deliverable dates from tomorrow, never past today + {@link #MAX_DAY_OFFSET}, so every
     * date offered is one {@link #validate} accepts. A Sunday inside that window means fewer dates.
     */
    public List<LocalDate> nextValidDeliveryDates(int count) {
        LocalDate today = today();
        LocalDate last = today.plusDays(MAX_DAY_OFFSET);
        List<LocalDate> dates = new ArrayList<>();
        for (LocalDate date = today.plusDays(1); dates.size() < count && !date.isAfter(last); date = date.plusDays(1)) {
            if (date.getDayOfWeek() != DayOfWeek.SUNDAY) {
                dates.add(date);
            }
        }
        return dates;
    }
}
