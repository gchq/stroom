/*
 * Copyright 2026 Crown Copyright
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.sample.FeedSampling;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/// What the streams a survey_feed call read cover (asked for by the user, 2026-12-01: a spread over a feed's life can
/// land mostly on off-peak streams with little user activity, and nothing said so): when they were made (the first
/// and last, the days, the hours of the day, in UTC), the records each held, which are quiet (few or no records
/// against the busiest), and, when most are quiet, a busier window to survey.
final class StreamCoverage {

    /// The result's key for it.
    static final String KEY = "stream_coverage";
    // The most days and quiet streams listed.
    private static final int MOST_LISTED = 31;
    // A stream is quiet when it holds no more than this share of the records of the busiest (the 90th percentile).
    private static final int QUIET_PART = 2;

    private StreamCoverage() {
        // Static methods only.
    }

    /// @param perStream A call's `per_stream` entries: those with `records` and `created` are a stream each.
    /// @return What they cover; empty when none says when it was made.
    static Optional<Map<String, Object>> of(final List<Map<String, Object>> perStream) {
        final List<Read> read = new ArrayList<>();
        for (final Map<String, Object> entry : perStream) {
            if (entry.get("stream") instanceof final Number stream
                && entry.get("records") instanceof final Number records
                && entry.get("created") instanceof final String created) {
                try {
                    read.add(new Read(stream.longValue(), Instant.parse(created), records.longValue()));
                } catch (final DateTimeParseException e) {
                    // Not when it was made: left out.
                }
            }
        }
        if (read.isEmpty()) {
            return Optional.empty();
        }
        read.sort(Comparator.comparing(Read::created));
        final Set<String> days = new TreeSet<>();
        final Set<Integer> hours = new TreeSet<>();
        read.forEach(stream -> {
            final ZonedDateTime at = stream.created().atZone(ZoneOffset.UTC);
            days.add(LocalDate.from(at).toString());
            hours.add(at.getHour());
        });
        final List<Long> counts = read.stream().map(Read::records).sorted().toList();
        final long busiest = counts.get(Math.min(counts.size() - 1, (int) Math.ceil(counts.size() * 0.9) - 1));
        final List<Read> quiet = read.stream().filter(stream -> quiet(stream.records(), busiest)).toList();
        final Map<String, Object> coverage = new LinkedHashMap<>();
        coverage.put("first", FeedSampling.iso(read.getFirst().created().toEpochMilli()));
        coverage.put("last", FeedSampling.iso(read.getLast().created().toEpochMilli()));
        coverage.put("days", days.size() <= MOST_LISTED
                ? List.copyOf(days)
                : days.size() + " days");
        coverage.put("hours_of_day_utc", List.copyOf(hours));
        coverage.put("records_per_stream", Map.of("fewest", counts.getFirst(),
                "median", counts.get(counts.size() / 2), "most", counts.getLast()));
        if (!quiet.isEmpty()) {
            coverage.put("quiet_streams", quiet.stream().map(Read::stream).limit(MOST_LISTED).toList());
        }
        final boolean mostlyQuiet = quiet.size() * 2 > read.size();
        coverage.put("said", said(read, days.size(), hours.size(), quiet.size(), mostlyQuiet));
        if (mostlyQuiet) {
            busierWindow(read, quiet).ifPresent(window -> coverage.put("busier_window", window));
        }
        return Optional.of(coverage);
    }

    // Whether a stream holds few or no records against the busiest.
    private static boolean quiet(final long records, final long busiest) {
        return records == 0 || (busiest >= QUIET_PART && records * QUIET_PART <= busiest);
    }

    private static String said(final List<Read> read,
                               final int days,
                               final int hours,
                               final int quiet,
                               final boolean mostlyQuiet) {
        return read.size() + " stream(s) read, made over " + days + " day(s), in " + hours + " of the 24 hours of "
               + "the day (UTC)" + (quiet == 0
                ? "."
                : "; " + quiet + " quiet (few or no records against the busiest)" + (mostlyQuiet
                        ? ": most are, so what happens at busier times (what users do, say) may be missed. Survey "
                          + "a busier window too (busier_window, time_from= time_to=), as the user agrees."
                        : "."));
    }

    // The busiest day's hours: from the hour its first busy stream was made to the end of the hour of its last.
    private static Optional<Map<String, Object>> busierWindow(final List<Read> read, final List<Read> quiet) {
        final Map<LocalDate, List<Read>> busyByDay = new TreeMap<>();
        read.stream()
                .filter(stream -> !quiet.contains(stream))
                .forEach(stream -> busyByDay.computeIfAbsent(LocalDate.from(stream.created().atZone(ZoneOffset.UTC)),
                        day -> new ArrayList<>()).add(stream));
        return busyByDay.values().stream()
                .max(Comparator.comparingInt(List::size))
                .map(busy -> {
                    final Instant from = busy.getFirst().created().truncatedTo(ChronoUnit.HOURS);
                    final Instant to = busy.getLast().created().truncatedTo(ChronoUnit.HOURS).plus(1, ChronoUnit.HOURS);
                    final Map<String, Object> window = new LinkedHashMap<>();
                    window.put(SurveyWindow.TIME_FROM_ARG, FeedSampling.iso(from.toEpochMilli()));
                    window.put(SurveyWindow.TIME_TO_ARG, FeedSampling.iso(to.toEpochMilli()));
                    window.put("why", "the hours of the day with the most busy streams read (" + busy.size() + ")");
                    return window;
                });
    }


    // --------------------------------------------------------------------------------


    // A stream read: its id, when it was made, and the records read of it.
    private record Read(long stream, Instant created, long records) {

    }
}
