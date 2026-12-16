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

package stroom.ai.impl.tools.compare;

import stroom.ai.impl.McpElicitations;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.compare.AggregateQuery.Bucket;
import stroom.ai.impl.tools.compare.AggregateRunner.Context;
import stroom.ai.impl.tools.compare.AggregateRunner.Distinct;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.util.shared.NullSafe;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/// How large a population screen is, worked out before it reads anything (decided with the user 2026-11-27): each
/// source's people (a count of the person field's distinct values over the period, one query a source), the pages
/// of its aggregates by person to read (fewer where the pages kept hold the earlier days: a re-screen fetches only
/// the new days), and an estimated time. A large screen is put to the user first: past the people setting
/// (`screenAskPeople`) always, or estimated past the screen time limit (`screenTimeLimit`, so it would end early);
/// in the chat a short plain form (screen them all, or
/// narrow it: fewer sources, a shorter window, a filter); over MCP the call is refused with the estimate unless it
/// gives `run_anyway`, as characterisation's model calls are.
final class ScreenEstimate {

    /// About how long a page of an aggregate takes to read, conservatively.
    static final Duration PAGE_TIME = Duration.ofMillis(500);
    /// About how long a person takes to score in a source, conservatively.
    static final Duration PERSON_TIME = Duration.ofMillis(25);
    /// The form's key.
    static final String FORM = "screen";
    /// Screen everyone.
    static final String SCREEN = "Screen them all";
    /// Narrow it first.
    static final String NARROW = "Narrow it first";
    /// The hours a person is taken to be active a day, for the pages by hour.
    private static final int ACTIVE_HOURS = 10;
    /// The values a person is taken to have of a field, for the pages of a value's first and last times.
    private static final int VALUES = 50;

    private final List<Counted> sources;
    private final List<String> queries;

    private ScreenEstimate(final List<Counted> sources, final List<String> queries) {
        this.sources = List.copyOf(sources);
        this.queries = List.copyOf(queries);
    }

    /// Counts each source's people and works out its pages.
    ///
    /// @param names   Each source's name, in order.
    /// @param paged   Each source's aggregates by person read in pages, by name (empty for a source read whole).
    /// @param pages   The pages kept.
    /// @param runner  Counts the people.
    /// @param context The call's zone, limits and stop.
    /// @return The estimate.
    static ScreenEstimate count(final List<String> names,
                                final List<Map<String, AggregateQuery>> paged,
                                final ScreenPages pages,
                                final AggregateRunner runner,
                                final Context context) {
        final List<Counted> counted = new ArrayList<>();
        final List<String> texts = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            final Map<String, AggregateQuery> queries = paged.get(i);
            final AggregateQuery daily = queries.get(PopulationScreen.DAILY);
            if (daily == null) {
                counted.add(new Counted(names.get(i), -1, -1, 0, 0, null));
                continue;
            }
            final Optional<Distinct> distinct = runner.distinct(daily, context);
            distinct.map(Distinct::text).filter(NullSafe::isNonBlankString).ifPresent(texts::add);
            final long people = distinct.map(Distinct::people).orElse(-1L);
            final long events = distinct.map(Distinct::events).orElse(-1L);
            long toRead = 0;
            long kept = 0;
            Instant freshFrom = null;
            for (final AggregateQuery query : queries.values()) {
                final long all = pages(query, people, events, query.from());
                final Optional<Instant> held = pages.heldUntil(query);
                final long fresh = held.map(from -> pages(query, people, events, from)).orElse(all);
                toRead += fresh;
                kept += Math.max(0, all - fresh);
                if (held.isPresent() && query.bucket() != Bucket.NONE) {
                    freshFrom = freshFrom == null || held.get().isBefore(freshFrom)
                            ? held.get()
                            : freshFrom;
                }
            }
            counted.add(new Counted(names.get(i), people, events, toRead, kept, freshFrom));
        }
        return new ScreenEstimate(counted, texts);
    }

    // The pages a query is estimated at from a start: its rows (at most its events) over a page's.
    private static long pages(final AggregateQuery query,
                              final long people,
                              final long events,
                              final Instant from) {
        if (people < 0) {
            return 0;
        }
        final Instant start = query.bucket() == Bucket.NONE
                ? query.from()
                : from;
        if (!query.to().isAfter(start)) {
            return 0;
        }
        final long millis = Duration.between(start, query.to()).toMillis();
        final long days = (millis + Duration.ofDays(1).toMillis() - 1) / Duration.ofDays(1).toMillis();
        final long perPerson = switch (query.bucket()) {
            case DAY -> days * (query.groups().size() > 1
                    ? 3
                    : 1);
            case HOUR -> days * ACTIVE_HOURS;
            case NONE -> VALUES;
        };
        final double share = query.bucket() == Bucket.NONE
                ? 1
                : Math.min(1, (double) millis / Duration.between(query.from(), query.to()).toMillis());
        final long rows = events < 0
                ? people * perPerson
                : Math.min(people * perPerson, Math.round(events * share));
        // The last page read is the empty one after the last key.
        return (rows + ScreenPages.PAGE_SIZE - 1) / ScreenPages.PAGE_SIZE + 1;
    }

    /// @return Each source's count, in order.
    List<Counted> sources() {
        return sources;
    }

    /// @return The counts as run, for the audit log.
    List<String> queries() {
        return queries;
    }

    /// @return The people across the sources (a person in several counted in each); 0 where none were counted.
    long people() {
        return sources.stream().mapToLong(source -> Math.max(0, source.people())).sum();
    }

    /// @param at A source's place.
    /// @return Its people, or -1 where they weren't counted.
    long people(final int at) {
        return sources.get(at).people();
    }

    /// @return The pages to read.
    long pages() {
        return sources.stream().mapToLong(Counted::pages).sum();
    }

    /// @return The pages to be read from those kept.
    long kept() {
        return sources.stream().mapToLong(Counted::kept).sum();
    }

    /// @return The estimated time to read the pages and score the people.
    Duration time() {
        return PAGE_TIME.multipliedBy(pages()).plus(PERSON_TIME.multipliedBy(people()));
    }

    /// @param zone The zone the days are in.
    /// @return The day from which a re-screen fetches pages (the pages kept hold the days before it), if every source
    /// counted has pages kept; else empty.
    Optional<LocalDate> rescreenFrom(final ZoneId zone) {
        final List<Counted> counted = sources.stream().filter(source -> source.people() >= 0).toList();
        if (counted.isEmpty() || counted.stream().anyMatch(source -> source.freshFrom() == null)) {
            return Optional.empty();
        }
        return counted.stream()
                .map(source -> source.freshFrom().atZone(zone).toLocalDate())
                .min(LocalDate::compareTo);
    }

    /// @param zone The zone the days are in.
    /// @return What the estimate says, e.g. "about 12,000 people in 2 source(s): about 3,400 pages of aggregates to
    /// read, about 50 minutes".
    String text(final ZoneId zone) {
        final StringBuilder sb = new StringBuilder("about ").append(number(people())).append(" people in ")
                .append(sources.stream().filter(source -> source.people() >= 0).count()).append(" source(s) (");
        sb.append(String.join(", ", sources.stream()
                .filter(source -> source.people() >= 0)
                .map(source -> source.name() + " " + number(source.people()))
                .toList())).append("): about ").append(number(pages())).append(" page(s) of aggregates to read");
        rescreenFrom(zone).ifPresent(day -> sb.append(" (a re-screen: only the days from ").append(day)
                .append(" are fetched; ").append(number(kept())).append(" page(s) are read from those kept)"));
        return sb.append(", about ").append(duration(time())).toString();
    }

    /// Whether the screen is put to the user first: past the people setting, or estimated past the screen time
    /// limit.
    ///
    /// @param askPeople The people setting.
    /// @param timeLimit The screen time limit.
    /// @return True to ask.
    boolean large(final int askPeople, final Duration timeLimit) {
        return people() > askPeople || time().compareTo(timeLimit) > 0;
    }

    /// Puts a large screen to the user: in the chat a short form, over MCP the estimate unless `run_anyway`.
    ///
    /// @param context   The call's context.
    /// @param callId    The call's id, for the form.
    /// @param tool      The tool's name.
    /// @param runAnyway True if the call gives `run_anyway`.
    /// @param askPeople The people setting.
    /// @param timeLimit The screen time limit.
    /// @param zone      The zone the days are in.
    /// @return What the result says of it, or null where the screen wasn't large.
    /// @throws WorkspaceException if the user chose to narrow it, or over MCP without `run_anyway`.
    String confirm(final ToolCallContext context,
                   final String callId,
                   final String tool,
                   final boolean runAnyway,
                   final int askPeople,
                   final Duration timeLimit,
                   final ZoneId zone) {
        if (!large(askPeople, timeLimit)) {
            return null;
        }
        final String text = text(zone);
        if (runAnyway) {
            return "Screened as run_anyway asked: " + text + ".";
        }
        if (!context.session().isChat() || !context.userQuestions().canAsk()) {
            throw new WorkspaceException("Not run: the screen is large: " + text + ". Narrow it (fewer sources, a "
                                         + "shorter window, or a where filter), or ask the user and call again with "
                                         + CompareActivityTool.RUN_ANYWAY_ARG + "=true to screen them all.");
        }
        final Map<String, Object> field = new LinkedHashMap<>();
        field.put("type", "string");
        field.put("title", "Screen them all?");
        field.put("enum", List.of(SCREEN, NARROW));
        field.put("default", SCREEN);
        final Map<String, Object> form = new LinkedHashMap<>();
        form.put("type", "object");
        form.put("properties", Map.of(FORM, field));
        form.put("required", List.of(FORM));
        final String question = "This screen reads " + text + ". Screen them all, or narrow it first (fewer "
                                + "sources, a shorter window, or a filter)?";
        final ElicitResult answer = context.formTitled("Population screen").userQuestions().ask(tool,
                UserQuestions.formCallId(callId, FORM),
                question, form);
        McpElicitations.unlessSentInstead(answer, question, tool, "");
        final String chosen = answer.action() == ElicitResult.Action.ACCEPT
                ? String.valueOf(NullSafe.map(answer.content()).get(FORM))
                : NARROW;
        if (!SCREEN.equals(chosen)) {
            throw new WorkspaceException("The user chose to narrow the screen (" + text + "), so nothing was read. "
                                         + "Narrow it with them: fewer sources, a shorter window, or a where "
                                         + "filter.");
        }
        return "Screened as the user chose: " + text + ".";
    }

    private static String number(final long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    /// @param time A time.
    /// @return It in words, e.g. "40 seconds", "12 minutes", "2.5 hours".
    static String duration(final Duration time) {
        final long seconds = Math.max(1, time.toSeconds());
        if (seconds < 90) {
            return seconds + " seconds";
        } else if (seconds < 90 * 60) {
            return Math.round(seconds / 60.0) + " minutes";
        }
        return String.format(Locale.ROOT, "%.1f hours", seconds / 3600.0);
    }


    // --------------------------------------------------------------------------------


    /// One source counted.
    ///
    /// @param name      Its name.
    /// @param people    Its people, or -1 where they weren't counted (an index read whole).
    /// @param events    Its events, or -1.
    /// @param pages     The pages of its aggregates to read.
    /// @param kept      The pages to be read from those kept.
    /// @param freshFrom The earliest day its aggregates by time are fetched from, where pages are kept; else null.
    record Counted(String name, long people, long events, long pages, long kept, Instant freshFrom) {

    }
}
