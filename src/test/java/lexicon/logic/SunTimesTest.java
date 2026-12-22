package lexicon.logic;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.*;

/** Sunrise and sunset against the US Naval Observatory's published times. */
class SunTimesTest {

    private static final ZoneId CENTRAL = ZoneId.of("America/Chicago");
    private static final Duration CLOSE_ENOUGH = Duration.ofMinutes(3);

    private static void assertNear(LocalTime expected, ZonedDateTime actual) {
        Duration difference = Duration.between(expected, actual.toLocalTime()).abs();
        assertTrue(difference.compareTo(CLOSE_ENOUGH) <= 0, () -> "expected about " + expected + ", got " + actual);
    }

    @Test
    void minneapolisAtTheWinterSolstice() {
        LocalDate date = LocalDate.of(2026, 12, 21);

        // Published: sunrise 7:49, sunset 4:34 (CST)
        assertNear(LocalTime.of(7, 49), SunTimes.sunrise(date, 44.98, -93.27, CENTRAL));
        assertNear(LocalTime.of(16, 34), SunTimes.sunset(date, 44.98, -93.27, CENTRAL));
    }

    @Test
    void minneapolisAtTheSummerSolsticeInDaylightTime() {
        LocalDate date = LocalDate.of(2026, 6, 21);

        // Published: sunrise 5:26, sunset 9:03 (CDT)
        ZonedDateTime sunset = SunTimes.sunset(date, 44.98, -93.27, CENTRAL);
        assertNear(LocalTime.of(5, 26), SunTimes.sunrise(date, 44.98, -93.27, CENTRAL));
        assertNear(LocalTime.of(21, 3), sunset);
        assertEquals(date, sunset.toLocalDate(), "an evening sunset stays on its own day");
    }

    @Test
    void theSunDoesNotRiseInAPolarNight() {
        LocalDate date = LocalDate.of(2026, 12, 21);
        ZoneId alaska = ZoneId.of("America/Anchorage");

        assertNull(SunTimes.sunrise(date, 71.29, -156.79, alaska)); // Utqiagvik
        assertNull(SunTimes.sunset(date, 71.29, -156.79, alaska));
    }
}
