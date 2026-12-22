package lexicon.logic;

import lexicon.object.WeatherReport;
import lexicon.object.WeatherUnits;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The weather as Lexi says it. Lexi on the Pi and in the app only decide that a question is about the weather; the
 * answer is put together here, so both say the same thing and neither needs the brain.
 */
final class WeatherSpeech {

    private static final Pattern WEEKDAY = Pattern.compile(
            "\\b(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b(\\s+night)?");
    private static final Pattern TOMORROW = Pattern.compile("\\btomorrow\\b(\\s+night)?");
    private static final Pattern TONIGHT = Pattern.compile("\\b(tonight|this evening|overnight)\\b");
    private static final Pattern WEEKEND = Pattern.compile("\\bweekend\\b");

    private static final Map<String, String> SPOKEN_DIRECTIONS = Map.ofEntries(
            Map.entry("N", "north"), Map.entry("NNE", "north-northeast"), Map.entry("NE", "northeast"),
            Map.entry("ENE", "east-northeast"), Map.entry("E", "east"), Map.entry("ESE", "east-southeast"),
            Map.entry("SE", "southeast"), Map.entry("SSE", "south-southeast"), Map.entry("S", "south"),
            Map.entry("SSW", "south-southwest"), Map.entry("SW", "southwest"), Map.entry("WSW", "west-southwest"),
            Map.entry("W", "west"), Map.entry("WNW", "west-northwest"), Map.entry("NW", "northwest"),
            Map.entry("NNW", "north-northwest"));

    private WeatherSpeech() {
    }

    /** The answer to a weather question, with {@code now} in the place's time zone. */
    static String answer(WeatherReport report, String question, ZonedDateTime now) {
        String asked = question == null ? "" : question.toLowerCase(Locale.ROOT);
        List<WeatherReport.Period> periods = periodsAskedFor(report.daily(), asked, now);
        StringBuilder answer = new StringBuilder();
        if (periods == null) {
            answer.append(currentAnswer(report));
        } else if (periods.isEmpty()) {
            answer.append("The National Weather Service's forecast only goes about seven days ahead.");
        } else {
            for (WeatherReport.Period period : periods) {
                appendSentence(answer, period.name() + ": " + period.detailedForecast());
            }
        }
        appendSentence(answer, alertSentence(report.alerts()));
        if (report.stale()) {
            appendSentence(answer, "This is from " + report.updatedAt()
                    + ", because the National Weather Service isn't answering right now.");
        }
        return answer.toString();
    }

    /** The forecast periods a question asks about; null when it asks about now or today. */
    private static List<WeatherReport.Period> periodsAskedFor(List<WeatherReport.Period> daily, String asked,
                                                              ZonedDateTime now) {
        LocalDate today = now.toLocalDate();
        if (WEEKEND.matcher(asked).find()) {
            List<WeatherReport.Period> weekend = new ArrayList<>();
            weekend.addAll(periodsOn(daily, nextOrSame(today, DayOfWeek.SATURDAY), true));
            weekend.addAll(periodsOn(daily, nextOrSame(today, DayOfWeek.SUNDAY), true));
            return weekend;
        }
        Matcher tomorrow = TOMORROW.matcher(asked);
        if (tomorrow.find()) {
            return periodsOn(daily, today.plusDays(1), tomorrow.group(1) == null);
        }
        Matcher weekday = WEEKDAY.matcher(asked);
        if (weekday.find()) {
            DayOfWeek day = DayOfWeek.valueOf(weekday.group(1).toUpperCase(Locale.ROOT));
            return periodsOn(daily, nextOrSame(today, day), weekday.group(2) == null);
        }
        if (TONIGHT.matcher(asked).find()) {
            // The first night in the forecast is tonight, also after midnight when it is called "Overnight"
            return daily.stream().filter(period -> !period.daytime()).limit(1).toList();
        }
        return null;
    }

    private static List<WeatherReport.Period> periodsOn(List<WeatherReport.Period> daily, LocalDate date, boolean daytime) {
        return daily.stream()
                .filter(period -> period.startTime() != null && period.daytime() == daytime)
                .filter(period -> OffsetDateTime.parse(period.startTime()).toLocalDate().equals(date))
                .limit(1)
                .toList();
    }

    private static LocalDate nextOrSame(LocalDate from, DayOfWeek day) {
        LocalDate date = from;
        while (date.getDayOfWeek() != day) {
            date = date.plusDays(1);
        }
        return date;
    }

    private static String currentAnswer(WeatherReport report) {
        WeatherReport.Current current = report.current();
        StringBuilder answer = new StringBuilder();
        // "Minneapolis", not "Minneapolis, MN": the state's letters only get in the way when spoken
        String town = report.place() == null ? "" : report.place().split(",")[0].trim();
        String where = town.isEmpty() ? "It's " : "In " + town + " it's ";
        if (current.temperature() != null) {
            String sentence = where + current.temperature() + " degrees";
            if (current.description() != null) {
                sentence += " and " + current.description().toLowerCase(Locale.ROOT);
            }
            appendSentence(answer, sentence);
        } else if (current.description() != null) {
            appendSentence(answer, where + current.description().toLowerCase(Locale.ROOT));
        }
        if (current.feelsLike() != null && current.temperature() != null
                && Math.abs(current.feelsLike() - current.temperature()) >= 3) {
            appendSentence(answer, "It feels like " + current.feelsLike());
        }
        appendSentence(answer, spokenWind(current, report.units()));
        appendSentence(answer, report.summary());
        appendSentence(answer, highAndLow(report.daily()));
        return answer.toString();
    }

    private static String spokenWind(WeatherReport.Current current, WeatherUnits units) {
        if (current.windSpeed() == null) {
            return null;
        }
        if (current.windSpeed() < 1) {
            return "The wind is calm";
        }
        String speedWords = units == WeatherUnits.IMPERIAL ? " miles per hour" : " kilometers per hour";
        String direction = current.windDirection() == null ? "" : " " + SPOKEN_DIRECTIONS.get(current.windDirection());
        String sentence = "Wind" + direction + " at " + current.windSpeed() + speedWords;
        if (current.windGust() != null && current.windGust() > current.windSpeed()) {
            sentence += ", with gusts up to " + current.windGust();
        }
        return sentence;
    }

    /** "Today's high is 43, and tonight's low is 30", from the first day and night of the forecast. */
    private static String highAndLow(List<WeatherReport.Period> daily) {
        if (daily.isEmpty()) {
            return null;
        }
        WeatherReport.Period first = daily.get(0);
        if (first.temperature() == null) {
            return null;
        }
        if (!first.daytime()) {
            return "Tonight's low is " + first.temperature();
        }
        String sentence = "Today's high is " + first.temperature();
        if (daily.size() > 1 && !daily.get(1).daytime() && daily.get(1).temperature() != null) {
            sentence += ", and tonight's low is " + daily.get(1).temperature();
        }
        return sentence;
    }

    /** "There's a winter storm warning in effect", naming every alert. */
    private static String alertSentence(List<WeatherReport.Alert> alerts) {
        List<String> events = alerts.stream().map(alert -> alert.event().toLowerCase(Locale.ROOT)).distinct().toList();
        if (events.isEmpty()) {
            return null;
        }
        String named;
        if (events.size() == 1) {
            named = article(events.get(0)) + events.get(0);
        } else {
            List<String> withArticles = events.stream().map(event -> article(event) + event).toList();
            named = String.join(", ", withArticles.subList(0, withArticles.size() - 1)) + " and "
                    + withArticles.get(withArticles.size() - 1);
        }
        return "There's " + named + " in effect";
    }

    private static String article(String word) {
        return "aeiou".indexOf(word.charAt(0)) >= 0 ? "an " : "a ";
    }

    /** Adds a sentence, with a full stop if it has none, and a space after the one before. */
    private static void appendSentence(StringBuilder answer, String sentence) {
        if (sentence == null || sentence.isBlank()) {
            return;
        }
        if (!answer.isEmpty()) {
            answer.append(' ');
        }
        String trimmed = sentence.trim();
        answer.append(trimmed);
        char last = trimmed.charAt(trimmed.length() - 1);
        if (last != '.' && last != '!' && last != '?') {
            answer.append('.');
        }
    }
}
