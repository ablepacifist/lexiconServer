package lexicon.logic;

import lexicon.logic.NationalWeatherServiceReader.AlertFacts;
import lexicon.logic.NationalWeatherServiceReader.Condition;
import lexicon.logic.NationalWeatherServiceReader.HourFacts;
import lexicon.logic.NationalWeatherServiceReader.Observation;
import lexicon.logic.NationalWeatherServiceReader.PeriodFacts;
import lexicon.logic.NationalWeatherServiceReader.Point;
import lexicon.object.PrecipitationKind;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static lexicon.logic.WeatherFixtures.NOW;
import static lexicon.logic.WeatherFixtures.load;
import static org.junit.jupiter.api.Assertions.*;

/** Reading the National Weather Service's real answers. */
class NationalWeatherServiceReaderTest {

    @Test
    void pointGivesTheGridSquareLinksTownAndTimeZone() {
        Point point = NationalWeatherServiceReader.readPoint(load("point.json"));

        assertEquals("MPX/108,72", point.gridKey());
        assertEquals("https://api.weather.gov/gridpoints/MPX/108,72", point.gridDataUrl());
        assertEquals("https://api.weather.gov/gridpoints/MPX/108,72/forecast", point.forecastUrl());
        assertEquals("https://api.weather.gov/gridpoints/MPX/108,72/stations", point.stationsUrl());
        assertEquals("Minneapolis, MN", point.placeName());
        assertEquals(ZoneId.of("America/Chicago"), point.timeZone());
    }

    @Test
    void stationsComeNearestFirst() {
        assertEquals(List.of("KMSP", "KMIC", "KSTP"), NationalWeatherServiceReader.readStationIds(load("stations.json")));
    }

    @Test
    void observationKeepsTheReadingsAndLeavesMissingOnesEmpty() {
        Observation reading = NationalWeatherServiceReader.readObservation(load("observation.json"));

        assertEquals(Instant.parse("2026-12-22T13:53:00Z"), reading.observedAt());
        assertEquals("KMSP", reading.station());
        assertEquals("Cloudy", reading.description());
        assertEquals(4.4, reading.temperature(), 0.001);
        assertEquals(100, reading.windDegrees(), 0.001);
        assertNotNull(reading.windChill());
        assertNull(reading.windGust(), "the station sent no gust");
        assertNull(reading.heatIndex());
        assertTrue(reading.conditions().isEmpty());
    }

    @Test
    void hoursStartWithTheCurrentHourAndSpreadLongerPeriods() {
        List<HourFacts> hours = NationalWeatherServiceReader.readHours(load("grid.json"), NOW, 48);

        assertEquals(48, hours.size());
        assertEquals(Instant.parse("2026-12-22T14:00:00Z"), hours.get(0).start());
        assertEquals(Instant.parse("2026-12-24T13:00:00Z"), hours.get(47).start());
        assertEquals(20, hours.get(0).precipitationChance());
        // 14:00 falls in "13:00/PT3H": patchy light drizzle
        assertEquals(List.of(new Condition("patchy", "drizzle", "light")), hours.get(0).conditions());
        // "2026-12-23T12:00/PT6H" holds 40.64 mm of snow, so each of its hours gets a sixth
        HourFacts snowyHour = hours.stream().filter(h -> h.start().equals(Instant.parse("2026-12-23T13:00:00Z")))
                .findFirst().orElseThrow();
        assertEquals(40.64 / 6, snowyHour.snowAmount(), 0.0001);
    }

    @Test
    void hoursStopAtTheEndOfTheForecast() {
        List<HourFacts> hours = NationalWeatherServiceReader.readHours(load("grid.json"),
                Instant.parse("2026-12-24T20:00:00Z"), 48);

        assertTrue(hours.size() < 48);
        assertFalse(hours.isEmpty());
    }

    @Test
    void intervalsOfDaysAreWholeHours() {
        assertEquals(127, NationalWeatherServiceReader.hoursOf("2026-12-24T18:00:00+00:00/P5DT7H").size());
        assertEquals(List.of(Instant.parse("2026-12-22T03:00:00Z")),
                NationalWeatherServiceReader.hoursOf("2026-12-22T03:00:00+00:00/PT1H"));
    }

    @Test
    void periodsAreReadInOrder() {
        List<PeriodFacts> periods = NationalWeatherServiceReader.readPeriods(load("forecast.json"));

        assertEquals("Today", periods.get(0).name());
        assertTrue(periods.get(0).daytime());
        assertEquals(43, periods.get(0).temperature());
        assertEquals("NNE", periods.get(0).windDirection());
        assertEquals("Areas Of Drizzle", periods.get(0).shortForecast());
        assertFalse(periods.get(1).daytime());
    }

    @Test
    void alertsGiveTheirEventTimesAndSender() {
        List<AlertFacts> alerts = NationalWeatherServiceReader.readAlerts(load("alerts.json"));

        assertEquals(1, alerts.size());
        AlertFacts warning = alerts.get(0);
        assertEquals("Winter Storm Warning", warning.event());
        assertEquals("Severe", warning.severity());
        assertEquals("NWS Twin Cities/Chanhassen MN", warning.sender());
        // onset and ends win over effective and expires: the storm itself, not this copy of the message
        assertEquals(Instant.parse("2026-12-23T12:00:00Z"), warning.starts().toInstant());
        assertEquals(Instant.parse("2026-12-24T12:00:00Z"), warning.ends().toInstant());
    }

    @Test
    void precipitationIsDescribedWithItsCoverageAndIntensity() {
        assertEquals("Chance of light snow",
                NationalWeatherServiceReader.describePrecipitation(List.of(new Condition("chance", "snow", "light"))));
        assertEquals("Snow likely",
                NationalWeatherServiceReader.describePrecipitation(List.of(new Condition("likely", "snow", "moderate"))));
        assertEquals("Patchy light drizzle",
                NationalWeatherServiceReader.describePrecipitation(List.of(new Condition("patchy", "drizzle", "light"))));
        assertEquals("Slight chance of rain showers and snow showers",
                NationalWeatherServiceReader.describePrecipitation(List.of(
                        new Condition("slight_chance", "rain_showers", null),
                        new Condition("slight_chance", "snow_showers", null))));
        assertEquals("Heavy snow", NationalWeatherServiceReader.describePrecipitation(
                List.of(new Condition("definite", "snow", "heavy"), new Condition("patchy", "blowing_snow", null))));
        assertNull(NationalWeatherServiceReader.describePrecipitation(List.of(new Condition("areas", "fog", null))));
    }

    @Test
    void theMostImportantKindWins() {
        assertEquals(PrecipitationKind.NONE, NationalWeatherServiceReader.precipitationKind(List.of()));
        assertEquals(PrecipitationKind.SNOW, NationalWeatherServiceReader.precipitationKind(
                List.of(new Condition("likely", "snow", "light"), new Condition("patchy", "blowing_snow", null))));
        assertEquals(PrecipitationKind.RAIN_AND_SNOW, NationalWeatherServiceReader.precipitationKind(
                List.of(new Condition("chance", "rain", null), new Condition("chance", "snow", null))));
        assertEquals(PrecipitationKind.FREEZING_RAIN, NationalWeatherServiceReader.precipitationKind(
                List.of(new Condition("chance", "snow", null), new Condition("chance", "freezing_rain", null))));
        assertEquals(PrecipitationKind.THUNDERSTORMS, NationalWeatherServiceReader.precipitationKind(
                List.of(new Condition("chance", "rain_showers", null), new Condition("chance", "thunderstorms", null))));
    }

    @Test
    void obscuringWeatherIsNamed() {
        assertEquals("Blowing snow", NationalWeatherServiceReader.obscuringWeather(
                List.of(new Condition("definite", "snow", null), new Condition("patchy", "blowing_snow", null))));
        assertNull(NationalWeatherServiceReader.obscuringWeather(List.of(new Condition("chance", "rain", null))));
    }
}
