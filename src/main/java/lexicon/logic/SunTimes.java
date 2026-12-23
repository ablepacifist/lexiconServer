package lexicon.logic;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

/**
 * Sunrise and sunset, worked out here instead of asking another service. Uses the almanac formula from the US Naval
 * Observatory's "Almanac for Computers", which is within a minute or two of the published times.
 */
final class SunTimes {

    /** The sun's centre 50 arc minutes below the horizon: refraction plus the sun's own radius. */
    private static final double OFFICIAL_ZENITH_DEGREES = 90.833;

    private SunTimes() {
    }

    /** When the sun rises at a place on a day, or null when it does not rise that day. */
    static ZonedDateTime sunrise(LocalDate date, double latitude, double longitude, ZoneId zone) {
        return sunEvent(date, latitude, longitude, zone, true);
    }

    /** When the sun sets at a place on a day, or null when it does not set that day. */
    static ZonedDateTime sunset(LocalDate date, double latitude, double longitude, ZoneId zone) {
        return sunEvent(date, latitude, longitude, zone, false);
    }

    private static ZonedDateTime sunEvent(LocalDate date, double latitude, double longitude, ZoneId zone, boolean rising) {
        int dayOfYear = date.getDayOfYear();
        double longitudeHours = longitude / 15;
        double approximateTime = dayOfYear + ((rising ? 6 : 18) - longitudeHours) / 24;

        double meanAnomaly = 0.9856 * approximateTime - 3.289;
        double trueLongitude = normalizeDegrees(meanAnomaly + 1.916 * sin(meanAnomaly)
                + 0.020 * sin(2 * meanAnomaly) + 282.634);

        double rightAscension = normalizeDegrees(Math.toDegrees(Math.atan(0.91764 * tan(trueLongitude))));
        // Put the right ascension in the same quadrant as the true longitude
        rightAscension += Math.floor(trueLongitude / 90) * 90 - Math.floor(rightAscension / 90) * 90;
        rightAscension /= 15;

        double sinDeclination = 0.39782 * sin(trueLongitude);
        double cosDeclination = Math.cos(Math.asin(sinDeclination));
        double cosHourAngle = (cos(OFFICIAL_ZENITH_DEGREES) - sinDeclination * sin(latitude))
                / (cosDeclination * cos(latitude));
        if (cosHourAngle > 1 || cosHourAngle < -1) {
            return null; // polar night or midnight sun
        }
        double hourAngle = Math.toDegrees(Math.acos(cosHourAngle));
        if (rising) {
            hourAngle = 360 - hourAngle;
        }
        hourAngle /= 15;

        double localMeanTime = hourAngle + rightAscension - 0.06571 * approximateTime - 6.622;
        double universalHours = ((localMeanTime - longitudeHours) % 24 + 24) % 24;
        long secondOfDay = Math.round(universalHours * 3600) % 86_400;
        ZonedDateTime inUniversalTime = ZonedDateTime.of(date, LocalTime.ofSecondOfDay(secondOfDay), ZoneOffset.UTC);
        ZonedDateTime local = inUniversalTime.withZoneSameInstant(zone);
        // The formula works on the UTC day; west of Greenwich an evening event can land on the next UTC day
        if (local.toLocalDate().isBefore(date)) {
            local = local.plusDays(1);
        } else if (local.toLocalDate().isAfter(date)) {
            local = local.minusDays(1);
        }
        return local;
    }

    private static double sin(double degrees) {
        return Math.sin(Math.toRadians(degrees));
    }

    private static double cos(double degrees) {
        return Math.cos(Math.toRadians(degrees));
    }

    private static double tan(double degrees) {
        return Math.tan(Math.toRadians(degrees));
    }

    private static double normalizeDegrees(double degrees) {
        return (degrees % 360 + 360) % 360;
    }
}
