package lexicon.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

/**
 * Reads the National Weather Service's API (api.weather.gov), the only outside service the weather feature uses.
 * It is free and needs no key, but asks every caller to name itself in the User-Agent header.
 *
 * Only addresses on api.weather.gov are fetched, so a link inside an answer can never send a request anywhere else.
 */
@Service
public class NationalWeatherServiceClient {

    public static final String BASE_URL = "https://api.weather.gov/";

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private final String userAgent;

    public NationalWeatherServiceClient(@Value("${weather.user-agent:LexiconWeather/1.0}") String userAgent) {
        this.userAgent = userAgent == null || userAgent.isBlank() ? "LexiconWeather/1.0" : userAgent.trim();
    }

    /** The forecast office, grid square, nearest town and links for a point. Two decimals are enough. */
    public JsonNode point(double latitude, double longitude) {
        return get(BASE_URL + String.format(Locale.ROOT, "points/%.2f,%.2f", latitude, longitude));
    }

    /** Warnings, watches and advisories in effect at a point right now. */
    public JsonNode activeAlerts(double latitude, double longitude) {
        return get(BASE_URL + String.format(Locale.ROOT, "alerts/active?status=actual&point=%.2f,%.2f",
                latitude, longitude));
    }

    /** The latest reading from one weather station, such as KMSP. */
    public JsonNode latestObservation(String stationId) {
        return get(BASE_URL + "stations/" + stationId + "/observations/latest");
    }

    /** Any address the API itself handed out, such as a point's forecast link. */
    public JsonNode get(String url) {
        if (url == null || !url.startsWith(BASE_URL)) {
            throw new NationalWeatherServiceException(0, "Refused an address outside api.weather.gov: " + url);
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(REQUEST_TIMEOUT)
                .header("User-Agent", userAgent)
                .header("Accept", "application/geo+json")
                .header("Accept-Encoding", "gzip")
                .GET()
                .build();
        HttpResponse<InputStream> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException e) {
            throw new NationalWeatherServiceException(0, "Could not reach the National Weather Service: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new NationalWeatherServiceException(0, "Interrupted while waiting for the National Weather Service");
        }
        boolean gzipped = response.headers().firstValue("Content-Encoding")
                .map(encoding -> encoding.equalsIgnoreCase("gzip")).orElse(false);
        try (InputStream body = gzipped ? new GZIPInputStream(response.body()) : response.body()) {
            if (response.statusCode() != 200) {
                throw new NationalWeatherServiceException(response.statusCode(),
                        "The National Weather Service answered " + response.statusCode() + " for " + url);
            }
            return JSON.readTree(body);
        } catch (IOException e) {
            throw new NationalWeatherServiceException(0, "Could not read the National Weather Service's answer: "
                    + e.getMessage());
        }
    }

    /** The National Weather Service did not answer, or answered with an error. */
    public static class NationalWeatherServiceException extends RuntimeException {
        private final int statusCode;

        public NationalWeatherServiceException(int statusCode, String message) {
            super(message);
            this.statusCode = statusCode;
        }

        /** The HTTP status it answered with, or 0 when it could not be reached at all. */
        public int getStatusCode() {
            return statusCode;
        }
    }
}
