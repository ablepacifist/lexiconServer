package lexicon.logic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lexicon.service.NationalWeatherServiceClient;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Real National Weather Service answers for downtown Minneapolis, saved on 22 December 2026 and trimmed (drizzle that
 * day, a winter storm warning, and snow the next), plus a stand-in for the service that answers with them.
 */
final class WeatherFixtures {

    static final double LATITUDE = 44.98;
    static final double LONGITUDE = -93.27;
    /** 8:30 AM in Minneapolis, a little after the saved station reading (7:53 AM). */
    static final Instant NOW = Instant.parse("2026-12-22T14:30:00Z");
    static final ZoneId ZONE = ZoneId.of("America/Chicago");

    private static final ObjectMapper JSON = new ObjectMapper();

    private WeatherFixtures() {
    }

    static JsonNode load(String name) {
        try (InputStream input = WeatherFixtures.class.getResourceAsStream("/weather/" + name)) {
            if (input == null) {
                throw new IllegalStateException("Missing test fixture " + name);
            }
            return JSON.readTree(input);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A clock the test moves forward by hand, in Minneapolis's time zone. */
    static final class MovableClock extends Clock {
        private Instant now;

        MovableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZONE;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** Answers every request with the saved answers, and can be told to fail. */
    static class FakeWeatherService extends NationalWeatherServiceClient {
        final List<String> requests = new ArrayList<>();
        /** 0 means answer; anything else is the status every request fails with. */
        int failWithStatus = 0;
        /** Points with this latitude are outside the area the service covers. */
        Double latitudeOutsideArea = null;
        JsonNode alerts = load("alerts.json");

        FakeWeatherService() {
            super("LexiconWeatherTest/1.0");
        }

        @Override
        public JsonNode point(double latitude, double longitude) {
            requests.add("point:" + latitude + "," + longitude);
            failIfTold();
            if (latitudeOutsideArea != null && latitudeOutsideArea == latitude) {
                throw new NationalWeatherServiceException(404, "outside the area");
            }
            return load("point.json");
        }

        @Override
        public JsonNode activeAlerts(double latitude, double longitude) {
            requests.add("alerts:" + latitude + "," + longitude);
            failIfTold();
            return alerts;
        }

        @Override
        public JsonNode latestObservation(String stationId) {
            requests.add("observation:" + stationId);
            failIfTold();
            return load("observation.json");
        }

        @Override
        public JsonNode get(String url) {
            requests.add(url);
            failIfTold();
            if (url.endsWith("/stations")) {
                return load("stations.json");
            }
            if (url.contains("/forecast")) {
                return load("forecast.json");
            }
            return load("grid.json");
        }

        long count(String prefix) {
            return requests.stream().filter(request -> request.startsWith(prefix)).count();
        }

        private void failIfTold() {
            if (failWithStatus != 0) {
                throw new NationalWeatherServiceException(failWithStatus, "told to fail");
            }
        }
    }
}
