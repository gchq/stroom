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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.tools.accounts.AccountLinking;
import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.sequence.KeyGroupSource;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Activity;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Characterised;
import stroom.ai.impl.tools.timeline.PairInference.Candidate;
import stroom.ai.impl.tools.timeline.TimelineReader.Read;
import stroom.ai.impl.tools.timeline.TimelineReader.Source;
import stroom.ai.impl.tools.timeline.TimelineRun.EventRange;
import stroom.ai.impl.tools.timeline.TimelineRun.EventsXml;
import stroom.ai.impl.tools.timeline.TimelineRun.SourceNote;
import stroom.ai.impl.tools.timeline.TimelineRun.View;
import stroom.ai.impl.tools.timeline.TimelineRun.XmlRead;
import stroom.ai.impl.tools.timeline.TimelineSessions.Flag;
import stroom.ai.impl.tools.timeline.TimelineSessions.Session;
import stroom.ai.impl.tools.timeline.TimelineSessions.Timeline;
import stroom.ai.impl.tools.timeline.TimelineSpans.Built;
import stroom.ai.impl.tools.timeline.TimelineSpans.Kind;
import stroom.ai.impl.tools.timeline.TimelineSpans.PairUse;
import stroom.ai.impl.tools.timeline.TimelineSpans.Span;
import stroom.ai.impl.tools.timeline.TimelineTables.Files;
import stroom.ai.impl.tools.workspace.GanttChartTool;
import stroom.ai.impl.tools.workspace.JoinedValues;
import stroom.util.shared.NullSafe;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/// What `activity_timeline` returns: over MCP JSON (also its structured content), in a chat Markdown, each with the
/// sources and how each index's user field was found, how the events were classified, the spans by kind, the pairs
/// used and borderline, the views and the gantt_chart arguments that draw each (and when one is too dense for one
/// chart), what was learned for the skill, and the data-quality flags.
final class TimelineResult {

    /// The sessions and themes shown in the result; the rest are in the tables.
    static final int SHOWN = 15;
    // How a dense chart is drawn for one theme: redrawn from the saved tables (chat 200).
    private static final String ONE_THEME = TimelineRedraw.THEMES_ARG + " with its label or id, which redraws the "
                                            + "chart from the saved tables";
    /// What the active time by host and application is said to be, so it isn't taken for the themes' (chat 200).
    static final String BY_APPLICATION = "Active time by host (or source) and application (or place), not by "
                                         + "theme (each theme's own figures are with the themes)";
    /// Which table answers "which events make up a span": one line in the result.
    static final String MEMBERSHIP = "Which events make up an activity (a span), a task, a theme or a period: "
                                     + "events.csv's span, task (a thematic span or run), theme "
                                     + "and periods columns give each event's ids, with its StreamId and "
                                     + "EventId; its events are those with its id there, not those in its times.";
    /// The most periods the JSON result lists.
    static final int PERIODS_LISTED = 20;
    /// The most periods the chat's result lists.
    static final int PERIODS_SHOWN = 10;
    /// The most bars gantt_chart draws in one chart (as `GanttCharts` keeps).
    static final int MAX_BARS = 200;
    /// The most lanes gantt_chart draws in one chart (as `GanttCharts` keeps).
    static final int MAX_LANES = 20;
    /// What the noise the user declined to leave out says: the form is the only way to leave it out.
    static final String DECLINED_NOISE = "the user declined the form: if they ask to leave it out, call again "
                                         + "with the same sources and they're asked which";

    // Why a source's events weren't deduplicated.
    /// Where what each level was made of, and why, is: shown only when the user asks.
    static final String WORKINGS_SAID = "Each row of the levels table names what it was made of (made_of: spans, "
                                        + "or a run's events) and, where the model described it, its one-line "
                                        + "reason; show them only when the user asks.";
    /// How the spans view's lanes are chosen.
    static final String LANES_CHOOSE = "Other lanes (lanes: account, combined, a pair, any field) are the user's "
                                       + "choice: offer the recommendation, or one fitting their question; "
                                       + "keep_fields counts more fields.";
    /// How a linked account's events are shown.
    static final String ACCOUNT_LANES = "a linked account's events are in lanes of their own, its host and the "
                                        + "account; the others' are left out";
    /// How an `## Accounts` line is offered.
    static final String OFFER_HOW = "offer it with propose_instructions in an AGENTS doc where the index is (a user "
                                    + "with Edit on the doc accepts it); a link kept for the chat only is never "
                                    + "written as a line of its own.";
    private static final String NOT_DEDUPLICATED = "its index has no StreamId and EventId, so an event read twice "
                                                   + "can't be told";
    // The most types listed for each origin of a source's roles.
    private static final int MAX_TYPES_LISTED = 20;
    // The most days an overview's result lists (the busiest); every day is in its file.
    private static final int OVERVIEW_DAYS_SHOWN = 62;

    private TimelineResult() {
        // Static only.
    }

    /// @param run   The run.
    /// @param files The tables written.
    /// @return The result as JSON.
    static Map<String, Object> structured(final TimelineRun run, final Files files) {
        final Timeline timeline = run.timeline();
        final Map<String, Object> map = new LinkedHashMap<>();
        // A partial timeline says so first, so it never reads as a whole one.
        final List<String> incomplete = TimelineCompleteness.reasons(run);
        if (!incomplete.isEmpty()) {
            map.put("incomplete", Map.of("reasons", incomplete, "lead", TimelineCompleteness.lead(incomplete)));
        }
        map.put("entity", run.entity());
        final Map<String, Object> time = new LinkedHashMap<>();
        time.put("from", TimelineTables.iso(run.period().fromMs()));
        time.put("to", TimelineTables.iso(run.period().toMs()));
        NullSafe.consume(run.period().note(), note -> time.put("note", note));
        time.put("around", TimelineWindow.around(run.period(), run.zone().zone(), System.currentTimeMillis()));
        map.put("time", time);
        map.put("idle_cap_minutes", run.capMs() / 60_000);
        map.put("sources_chosen", run.chosen());
        final List<Map<String, Object>> sources = new ArrayList<>();
        final Map<Integer, String> noApplication = FocusApplications.notes(run);
        for (int i = 0; i < run.sources().size(); i++) {
            final Map<String, Object> source = new LinkedHashMap<>();
            source.put("name", run.sources().get(i).name());
            source.put("index", run.sources().get(i).doc().getName());
            source.put("events", i < run.read().counts().size()
                    ? run.read().counts().get(i)
                    : 0L);
            source.put("user_field", run.sources().get(i).userField());
            source.put("by", run.sources().get(i).by().label());
            final Map<String, Long> accounts = accounts(run, i);
            if (run.sources().get(i).by() == PersonScope.By.LOGON) {
                source.put("accounts", accounts);
            }
            final SourceNote note = note(run, run.sources().get(i).name());
            if (note != null) {
                NullSafe.consume(note.userFrom(), from -> source.put("user_field_from", from));
                NullSafe.consume(note.transform(), transform -> source.put("user_transform", transform));
                NullSafe.consume(note.hint(), hint -> source.put("hint", hint));
                NullSafe.consume(unmappedText(run, i, note), unmapped -> source.put("not_mapped", unmapped));
                if (contentSaid(run, i, note)) {
                    source.put("no_object_or_title", TimelineFieldHints.noContent(note.contentFields()));
                }
            }
            final Map<String, Object> routes = new LinkedHashMap<>();
            run.classification().routes().getOrDefault(i, Map.of()).forEach((route, count) ->
                    routes.put(route.description(), count));
            source.put("classified_by", routes);
            source.put("fields", fields(run.sources().get(i)));
            final Map<String, Map<String, Long>> byStream = reading(run).byStream().get(i);
            if (byStream != null && !byStream.isEmpty()) {
                source.put("fields_by_pipeline", byStream);
            }
            final Integer duplicates = reading(run).duplicates().get(i);
            if (duplicates != null && duplicates > 0) {
                source.put("duplicates_left_out", duplicates);
            }
            if (reading(run).notDeduplicated().contains(i)) {
                source.put("not_deduplicated", NOT_DEDUPLICATED);
            }
            final Map<String, Set<String>> origins = NullSafe.map(run.classification().roleFrom()).get(i);
            if (origins != null && !origins.isEmpty()) {
                final Map<String, Object> from = new LinkedHashMap<>();
                origins.forEach((origin, types) -> from.put(origin, types.stream().limit(MAX_TYPES_LISTED)
                        .toList()));
                source.put("roles_from", from);
            }
            NullSafe.consume(noApplication.get(i), said -> source.put("no_application", said));
            sources.add(source);
        }
        map.put("sources", sources);
        NullSafe.consume(periodRolesReplaced(run), said -> map.put("period_roles_replaced", said));
        if (byLogon(run)) {
            map.put("other_accounts", PersonScope.OTHER_ACCOUNTS_LINKED);
        }
        final List<String> suggested = suggestions(run.notes());
        if (!suggested.isEmpty()) {
            map.put("fields_lines_to_offer", suggested);
        }
        final List<Map<String, Object>> leftOut = run.notes().stream()
                .filter(note -> note.leftOut() != null)
                .map(note -> Map.<String, Object>of("index", note.index(), "why", note.leftOut()))
                .toList();
        if (!leftOut.isEmpty()) {
            map.put("left_out", leftOut);
        }
        map.put("events_read", run.read().events().size());
        NullSafe.consume(keptFields(run), found -> map.put("kept_fields", found));
        NullSafe.consume(accounts(run), found -> map.put("other_accounts_found", found));
        NullSafe.consume(noise(run), found -> map.putAll(found));
        map.put("scans", run.read().scans());
        if (!NullSafe.list(run.ranges()).isEmpty()) {
            map.put("none_in_period", run.ranges().stream().map(TimelineResult::range).toList());
            final List<Map<String, Object>> windows = activityWindows(run.ranges(), run.zone().zone()).stream()
                    .map(window -> Map.<String, Object>of("days", window.days(), "time_from", window.timeFrom(),
                            "time_to", window.timeTo()))
                    .toList();
            if (!windows.isEmpty()) {
                map.put("up_to_last_event", windows);
            }
        }
        if (run.classification().ignored() > 0) {
            map.put("events_ignored", run.classification().ignored());
        }
        final Map<String, Object> xml = xml(run.xml());
        if (!reading(run).xmlPaths().isEmpty()) {
            xml.put("paths_read", reading(run).xmlPaths().stream().map(paths -> Map.<String, Object>of(
                    "source", paths.source(), "index", paths.index(), "paths", paths.paths(), "events",
                    paths.events(), "suggestion", paths.suggestion())).toList());
        }
        map.put("events_xml", xml);
        if (!reading(run).offers().isEmpty()) {
            map.put("event_types_lines_to_offer", Map.of("by_index", reading(run).offers(), "how",
                    "The event codes classified this run, as an AGENTS doc's ## Event types lines: offer them "
                    + "(propose_instructions, in the index's folder) so later runs take them from the doc."));
        }
        map.put("ended_early", endedEarly(run.read()));
        map.put("span_count", run.built().spans().size());
        map.put("span_hosts", spanHosts(run.built()));
        map.put("session_count", timeline.sessions().size());
        map.put("hosts", timeline.sessions().stream().map(Session::host).distinct().toList());
        map.put("uncertain_sessions", timeline.sessions().stream().filter(Session::uncertain).count());
        map.put("actions", run.built().actions().size());
        map.put("unattached_actions", (int) run.built().unattached());
        final Map<String, Object> spans = new LinkedHashMap<>();
        for (final Kind kind : Kind.values()) {
            spans.put(kind.key(), (int) run.built().count(kind));
        }
        map.put("spans", spans);
        if (run.built().count(Kind.ACTIVITY) > 0) {
            map.put("activity_periods_show", TimelineSpans.ACTIVITY_MEANS);
        }
        map.put("pairs", pairs(run));
        if (!NullSafe.list(run.periods()).isEmpty()) {
            map.put("periods", periods(run, files));
        }
        if (files.levelRows() > 0) {
            map.put("levels", levels(run, files));
        }
        if (!run.borderline().isEmpty()) {
            map.put("borderline_pairs", run.borderline().stream().map(candidate -> borderline(run, candidate))
                    .toList());
        }
        // Active time by lane and label over the period (focus sessions and activity periods), the most first: not
        // the themes' (chat 200's answer gave a theme an application's minutes).
        map.put("rows_are", BY_APPLICATION);
        map.put("columns", List.of("host", "process", "sessions", "active_minutes"));
        map.put("rows", byApplication(run.built().combined()).stream()
                .map(row -> List.<Object>of(row.host(), row.process(), row.sessions(),
                        Math.round(row.activeMs() / 6_000.0) / 10.0))
                .toList());
        final Map<String, Object> quality = new LinkedHashMap<>();
        for (final Flag flag : run.built().combined().flags()) {
            quality.put(flag.name().key(), Map.of("count", flag.count(), "what", flag.name().description(),
                    "examples", flag.examples()));
        }
        map.put("data_quality", quality);
        final List<String> silences = NullSafe.list(run.silences()).stream()
                .map(silence -> TimelineSilences.said(silence, run.options()))
                .toList();
        if (!silences.isEmpty()) {
            map.put("silences", silences);
        }
        final Map<String, Object> written = new LinkedHashMap<>();
        written.put("sessions", files.sessions().toString());
        written.put("spans", files.spans().toString());
        written.put("themes", files.activities().toString());
        written.put("actions", files.actions().toString());
        written.put("events", files.events().toString());
        written.put("daily", files.daily().toString());
        written.put("windows", files.windows().toString());
        written.put("data_quality", files.quality().toString());
        if (files.items() != null) {
            written.put("items", files.items().toString());
        }
        written.put("periods", files.periods().toString());
        written.put("findings", files.findings().toString());
        if (files.levelRows() > 0) {
            written.put("levels", files.levels().toString());
        }
        written.put("membership", MEMBERSHIP);
        map.put("files", written);
        map.put("gantt", Map.of("path", files.sessions().toString(), "start", "start", "end", "end", "label",
                "process", "lane", "host"));
        map.put("view", views(run, files));
        if (run.characterised() != null) {
            map.put("characterisation", characterisation(run.characterised(), files, timeline.sessions().size()
                                                                                     + (int) run.built()
                    .count(Kind.ACTIVITY), run.zone()));
        }
        if (run.learned() != null && (!run.learned().lines().isEmpty() || !run.learned().borderline().isEmpty())) {
            final Map<String, Object> learned = new LinkedHashMap<>();
            learned.put("event_chains", run.learned().lines());
            if (!run.learned().borderline().isEmpty()) {
                learned.put("borderline_to_confirm", run.learned().borderline());
            }
            learned.put("can_record", run.learned().canRecord());
            NullSafe.consume(run.learned().file(), file -> learned.put("file", file.toString()));
            NullSafe.consume(run.learned().offer(), offer -> learned.put("offer", offer));
            map.put("learned", learned);
        }
        if (run.targets() != null) {
            map.put("done_to_them", TimelineTargets.structured(run.targets(), run.zone().zone()));
        }
        map.put("time_zone", run.zone().zone().getId());
        map.put("derived", ActivityTimelineTool.DERIVED);
        map.put("caveat", ActivityTimelineTool.CAVEAT);
        return map;
    }

    /// A long period's overview, in place of a timeline: its events counted per source, more than a timeline reads,
    /// and a day at a time (by source, and by type where the index holds it), for days to be picked.
    ///
    /// @param entity Whose events.
    /// @param period The period.
    /// @param cap    The events a timeline reads.
    /// @param known  The events counted in the period.
    /// @param counts Each source's count, first and last.
    /// @param days   Each source's days.
    /// @param file   The workspace file of every day, source and type.
    /// @param chat   True in a chat (the user picks the days), false over MCP (the calling model does).
    /// @return The result as JSON.
    static Map<String, Object> overview(final String entity,
                                        final TimelineRun.Period period,
                                        final int cap,
                                        final long known,
                                        final List<TimelineOverview.Counted> counts,
                                        final List<TimelineOverview.SourceDays> days,
                                        final String file,
                                        final boolean chat) {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("entity", entity);
        final Map<String, Object> time = new LinkedHashMap<>();
        time.put("from", TimelineTables.iso(period.fromMs()));
        time.put("to", TimelineTables.iso(period.toMs()));
        NullSafe.consume(period.note(), note -> time.put("note", note));
        map.put("time", time);
        map.put("overview", true);
        map.put("why", (period.note() == null
                ? ""
                : period.note() + " ") + known + " events in the period, more than the " + cap + " a timeline reads "
                       + "(stroom.ai.workspace.timelineMaxEvents): none was read; here they are a day at a time.");
        map.put("events_in_period", counts.stream().map(counted -> {
            final Map<String, Object> one = new LinkedHashMap<>();
            one.put("source", counted.source());
            if (counted.events() < 0) {
                one.put("events", "not counted (its user is matched by a script or by several fields)");
            } else {
                one.put("events", counted.events());
            }
            NullSafe.consume(counted.first(), first -> one.put("first", first));
            NullSafe.consume(counted.last(), last -> one.put("last", last));
            return one;
        }).toList());
        final Map<String, Map<String, Long>> byDay = new TreeMap<>();
        boolean cut = false;
        for (final TimelineOverview.SourceDays source : days) {
            source.byDay().forEach((day, events) -> byDay.computeIfAbsent(day, k -> new LinkedHashMap<>())
                    .put(source.source(), events));
            cut |= source.cut();
        }
        final List<Map<String, Object>> rows = new ArrayList<>();
        byDay.forEach((day, bySource) -> {
            final Map<String, Object> row = new LinkedHashMap<>();
            row.put("day", day);
            row.put("events", bySource.values().stream().mapToLong(Long::longValue).sum());
            row.put("by_source", bySource);
            rows.add(row);
        });
        map.put("active_days", byDay.size());
        map.put("days", rows.size() > OVERVIEW_DAYS_SHOWN
                ? rows.stream().sorted(Comparator.comparingLong((Map<String, Object> row) ->
                        (Long) row.get("events")).reversed()).limit(OVERVIEW_DAYS_SHOWN).sorted(
                        Comparator.comparing(row -> (String) row.get("day"))).toList()
                : rows);
        if (rows.size() > OVERVIEW_DAYS_SHOWN) {
            map.put("days_shown", "the " + OVERVIEW_DAYS_SHOWN + " busiest of " + rows.size() + " active days; "
                                  + "every day is in the file");
        }
        if (cut) {
            map.put("cut", "Some days or types were past the rows an overview gives: the file has those given.");
        }
        map.put("file", file);
        map.put("columns", List.of("day", "source", "type", "events"));
        map.put("next", (chat
                ? "Ask the user which days to read in detail"
                : "Pick the days to read in detail") + " (each day's events are above, by type in the file), then "
                        + "call again with time_from and time_to around them, fewer than " + cap + " events in all.");
        return map;
    }

    /// @param overview A long period's overview ([#overview]).
    /// @return It for the chat.
    @SuppressWarnings("unchecked")
    static String overviewMarkdown(final Map<String, Object> overview) {
        final StringBuilder sb = new StringBuilder("**Too many events for one timeline.** ")
                .append(overview.get("why"));
        sb.append("\n\n| day | events | by source |\n| --- | --- | --- |");
        for (final Map<String, Object> row : (List<Map<String, Object>>) overview.get("days")) {
            sb.append("\n| ").append(row.get("day")).append(" | ").append(row.get("events")).append(" | ")
                    .append(((Map<String, Long>) row.get("by_source")).entrySet().stream()
                            .map(entry -> entry.getKey() + " " + entry.getValue())
                            .reduce((a, b) -> a + ", " + b)
                            .orElse(""))
                    .append(" |");
        }
        NullSafe.consume(overview.get("days_shown"), shown -> sb.append("\n\n(").append(shown).append(")"));
        sb.append("\n\nEvery day by source and type: `").append(overview.get("file")).append("`.\n\n")
                .append(overview.get("next"));
        return sb.toString();
    }

    /// @param ranges Each source's first and last events at any time, for a period with none.
    /// @param zone   The call's zone.
    /// @return What a result says of them, with the windows of the user's activity up to their last event across
    /// the sources ([TimelineWindow#upTo]): empty for none.
    static String rangesText(final List<EventRange> ranges, final ZoneId zone) {
        if (NullSafe.list(ranges).isEmpty()) {
            return "";
        }
        final StringBuilder sb = new StringBuilder("\n\nNone in the period. Their events at any time, per source:");
        for (final EventRange range : ranges) {
            sb.append("\n- ").append(range.source()).append(": ");
            if (range.events() < 0) {
                sb.append("not known (").append(NullSafe.nonBlankStringElse(range.why(), "it couldn't be asked"))
                        .append(')');
            } else if (range.events() == 0) {
                sb.append("none");
            } else {
                sb.append(range.events()).append(" event(s), first ").append(range.first()).append(", last ")
                        .append(range.last());
            }
        }
        for (final TimelineWindow.ActivityWindow window : activityWindows(ranges, zone)) {
            sb.append("\n- The ").append(window.days()).append(" days of their activity up to their last event: ")
                    .append("time_from ").append(window.timeFrom()).append(", time_to ").append(window.timeTo());
        }
        return sb.toString();
    }

    // The windows of the user's activity up to their latest event across the sources; none where none is known.
    private static List<TimelineWindow.ActivityWindow> activityWindows(final List<EventRange> ranges,
                                                                       final ZoneId zone) {
        return NullSafe.list(ranges).stream()
                .map(range -> TimelineWindow.instantOf(range.last()))
                .filter(Objects::nonNull)
                .max(Comparator.naturalOrder())
                .map(last -> TimelineWindow.upTo(last, zone))
                .orElse(List.of());
    }

    private static Map<String, Object> range(final EventRange range) {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("source", range.source());
        if (range.events() >= 0) {
            map.put("events", range.events());
        } else {
            map.put("not_known", NullSafe.nonBlankStringElse(range.why(), "it couldn't be asked"));
        }
        NullSafe.consume(range.first(), first -> map.put("first", first));
        NullSafe.consume(range.last(), last -> map.put("last", last));
        return map;
    }

    // The events of each value a source was filtered on (each logon id), the accounts covered.
    private static Map<String, Long> accounts(final TimelineRun run, final int source) {
        return source < NullSafe.list(run.read().accounts()).size()
                ? run.read().accounts().get(source)
                : Map.of();
    }

    // True if any source was read by logon id.
    private static boolean byLogon(final TimelineRun run) {
        return run.sources().stream().anyMatch(source -> source.by() == PersonScope.By.LOGON);
    }

    private static SourceNote note(final TimelineRun run, final String name) {
        return run.notes().stream()
                .filter(note -> note.leftOut() == null && note.name().equals(name))
                .findFirst()
                .orElse(null);
    }

    // How the run read its sources; none known for a run without it.
    private static TimelineReading reading(final TimelineRun run) {
        return run.reading() == null
                ? TimelineReading.NONE
                : run.reading();
    }

    // The fields a source's events were read by, each thing's: the call's or those mapped for its index.
    private static Map<String, String> fields(final Source source) {
        final Map<String, String> out = new LinkedHashMap<>();
        out.put(InstructionRules.USER_FIELD, source.userField());
        NullSafe.consume(source.hostField(), field -> out.put(InstructionRules.HOST_FIELD, field));
        NullSafe.consume(source.processField(), field -> out.put(InstructionRules.APPLICATION_FIELD, field));
        NullSafe.consume(source.titleField(), field -> out.put(InstructionRules.TITLE_FIELD, field));
        NullSafe.consume(source.objectField(), field -> out.put(InstructionRules.OBJECT_FIELD, field));
        NullSafe.consume(source.textField(), field -> out.put(InstructionRules.TEXT_FIELD, field));
        return out;
    }

    // What the cap left unread, and what to do about it.
    private static String pastCapText(final XmlRead xml, final String capSetting) {
        if (xml.mode() == EventsXml.EACH) {
            return "More than " + xml.cap() + " events" + capSetting + " had Events XML to read ("
                   + ActivityTimelineTool.READ_EVENTS_XML_ARG + " " + EventsXml.EACH.argName() + "): " + xml.pastCap()
                   + " weren't read: they were classified by their code (from its events read, else its role) or "
                   + "the index's fields. Narrow the period to classify them all by their own XML.";
        }
        return "More than " + xml.cap() + " events" + capSetting + " had Events XML to read: the rest were "
               + "classified by the index's fields. Narrow the period to classify them all by their XML.";
    }

    private static Map<String, Object> xml(final XmlRead xml) {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("mode", xml.mode().argName());
        map.put("with_ids", xml.wanted());
        map.put("read", xml.read());
        map.put("gone_or_not_events", xml.missing());
        map.put("too_large", xml.unreadable());
        map.put("past_the_cap", xml.pastCap());
        if (xml.notAllowed() > 0) {
            map.put("not_read_no_view_data_permission", xml.notAllowed());
        }
        if (xml.pastCap() > 0) {
            map.put("narrow_the_period", pastCapText(xml, " (stroom.ai.workspace.timelineMaxXmlEvents)"));
        }
        return map;
    }

    private static List<Map<String, Object>> pairs(final TimelineRun run) {
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final PairUse use : run.built().pairs()) {
            if (use.spans() == 0 && use.unpairedEnds() == 0) {
                continue;
            }
            final Map<String, Object> pair = new LinkedHashMap<>();
            pair.put("source", use.rule().source() < 0
                    ? "any"
                    : run.sourceName(use.rule().source()));
            pair.put("start", use.rule().start());
            pair.put("end", use.rule().end());
            pair.put("by", Objects.requireNonNullElse(use.rule().by(), "host"));
            pair.put("origin", use.rule().originName());
            pair.put("alternating_percent", (int) Math.round(use.rule().share() * 100));
            pair.put("spans", use.spans());
            pair.put("unpaired_starts", use.unpairedStarts());
            pair.put("unpaired_ends", use.unpairedEnds());
            NullSafe.consume(use.rule().keyNote(), note -> pair.put("key_check", note));
            out.add(pair);
        }
        return out;
    }

    private static Map<String, Object> borderline(final TimelineRun run, final Candidate candidate) {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("source", run.sourceName(candidate.source()));
        map.put("start", candidate.start());
        map.put("end", candidate.end());
        map.put("by", Objects.requireNonNullElse(candidate.by(), "host"));
        map.put("alternating_percent", candidate.percent());
        map.put("keys", candidate.keys());
        map.put("starts", candidate.startCount());
        map.put("ends", candidate.endCount());
        NullSafe.consume(candidate.keyNote(), note -> map.put("key_check", note));
        map.put("used", false);
        return map;
    }

    // The view asked for, the gantt_chart arguments that draw it, and whether it is too dense for one chart.
    private static Map<String, Object> views(final TimelineRun run, final Files files) {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("view", run.view().argName());
        final List<Map<String, Object>> charts = new ArrayList<>();
        final List<String> dense = new ArrayList<>();
        if (run.view() != View.SPANS) {
            charts.add(activitiesChart(run, files));
            if (isDense(run, files, true)) {
                dense.add("the levels view has " + files.activityRows() + " bars in " + activityLanes(run, files)
                          + " lanes: draw one day (time_from and time_to) or one theme (" + ONE_THEME + ")");
            }
        }
        if (run.view() != View.LEVELS) {
            charts.add(spansChart(run, files));
            if (isDense(run, files, false)) {
                dense.add("the spans view has " + files.spanRows() + " bars in " + spanLanes(run, files)
                          + " lanes, too many for one chart: draw one day (time_from and time_to) or one theme "
                          + (run.characterised() == null
                        ? "(table, filtering " + files.spans() + " by theme, into a new file)"
                        : "(" + ONE_THEME + ")"));
            }
        }
        map.put("gantt_charts", charts);
        if (run.view() != View.LEVELS) {
            map.put("lanes", lanes(run));
        }
        if (!dense.isEmpty()) {
            map.put("too_dense", dense);
        }
        if (run.view() != View.SPANS && run.characterised() == null) {
            map.put("note", ActivityTimelineTool.THEMES_FILE + " is empty: no themes were found.");
        }
        map.put("dashboard", "A dashboard can't read the workspace: " + ProposeTimelineDashboardTool.NAME
                             + " writes " + files.spans() + " (table spans) or " + files.levels()
                             + " (table levels) as a CSV Data Connection with its timeline chart, in a "
                             + "folder the user chooses, then a dashboard of them.");
        return map;
    }

    // The spans view's lanes: as chosen, what they're titled, what was said of them, and the choices a
    // recommendation is made from, each with its count of values and share of events covered.
    private static Map<String, Object> lanes(final TimelineRun run) {
        final TimelineLanes.Choice choice = run.laneChoice().choice();
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("by", choice == null || choice.isDefault()
                ? TimelineLanes.HOST
                : choice.text());
        map.put("title", run.spanLaneTitle());
        map.put("lanes_drawn", lanesDrawn(run));
        if (run.laneChoice().inForm()) {
            map.put("chosen_in_form", true);
        }
        final LaneLine line = laneLine(run);
        if (!line.recommended().isEmpty()) {
            map.put("recommended", line.recommended().stream().map(TimelineLaneAdvice.Option::lanes).toList());
        }
        map.put("said", line.text());
        if (!run.laneChoice().notes().isEmpty()) {
            map.put("notes", run.laneChoice().notes());
        }
        map.put("lane_candidates", run.laneChoice().candidates().stream()
                .map(candidate -> {
                    final Map<String, Object> one = new LinkedHashMap<>();
                    one.put("lanes", candidate.lanes());
                    one.put("values", candidate.values());
                    one.put("events_covered_percent", Math.round(candidate.coverage() * 100));
                    one.put("fits_one_chart", candidate.fits());
                    return one;
                })
                .toList());
        map.put("choose", LANES_CHOOSE);
        return map;
    }

    // The spans view's lanes in the chat: the line naming them and what is recommended, and what was said of them.
    private static String lanesText(final TimelineRun run) {
        final StringBuilder sb = new StringBuilder(laneLine(run).text()).append(' ').append(LANES_CHOOSE)
                .append('\n');
        run.laneChoice().notes().forEach(note -> sb.append("- ").append(note).append('\n'));
        return sb.toString();
    }

    // The spans view's lanes as drawn and what is recommended (decided by the user 2026-11-28), e.g. "Lanes by host
    // (1 lane). Recommended: application (4 values, 98% of events), or account (2 accounts: pat, admin adm-pat).":
    // account first where the person has linked accounts; where the default (by host) collapses, the best candidate
    // too; the other candidates that fit one chart as also possible.
    private static LaneLine laneLine(final TimelineRun run) {
        final TimelineLanes.Choice choice = run.laneChoice().choice();
        final TimelineLaneAdvice.Advice advice = run.laneChoice().advice();
        final boolean byDefault = choice == null || choice.isDefault();
        final String by = byDefault
                ? TimelineLanes.HOST
                : choice.text();
        final int drawn = lanesDrawn(run);
        final StringBuilder sb = new StringBuilder("Lanes by ").append(by).append(" (").append(drawn)
                .append(" lane").append(drawn == 1
                        ? ""
                        : "s").append(')');
        if (run.laneChoice().inForm()) {
            sb.append(", as the user chose in the form");
        }
        final List<TimelineLaneAdvice.Option> recommended = new ArrayList<>();
        final List<TimelineLaneAdvice.Option> others = new ArrayList<>();
        for (final TimelineLaneAdvice.Option option : advice.recommended()) {
            if (option.lanes().equals(by)) {
                continue;
            }
            if (TimelineLanes.ACCOUNT.equals(option.lanes()) || (byDefault && advice.collapsed())) {
                recommended.add(option);
            } else {
                others.add(option);
            }
        }
        advice.others().stream().filter(option -> !option.lanes().equals(by)).forEach(others::add);
        if (!recommended.isEmpty()) {
            sb.append(". Recommended: ").append(String.join(", or ", recommended.stream()
                    .map(TimelineLaneAdvice.Option::said).toList()));
        }
        final List<String> also = others.stream().limit(TimelineLanes.CANDIDATES_SHOWN)
                .map(TimelineLaneAdvice.Option::said).toList();
        if (!also.isEmpty()) {
            sb.append("; also possible: ").append(String.join(", ", also));
        }
        return new LaneLine(sb.append('.').toString(), recommended);
    }

    // How many lanes the spans view draws for the person's own spans.
    private static int lanesDrawn(final TimelineRun run) {
        return (int) run.built().spans().stream().flatMap(span -> run.lanesOf(span).stream()).distinct().count();
    }

    /// The chart a chat's result draws ready for the reply: the view's (the levels first, for both) that has
    /// rows and isn't too dense for one chart.
    ///
    /// @param run   The run.
    /// @param files Its tables.
    /// @return The gantt_chart arguments that draw it (as the result's `gantt_charts` give them), or null if no
    /// view's chart can be drawn as it is.
    static Map<String, Object> readyChart(final TimelineRun run, final Files files) {
        if (run.view() != View.SPANS && files.activityRows() > 0 && !isDense(run, files, true)) {
            return activitiesChart(run, files);
        }
        if (run.view() != View.LEVELS && files.spanRows() > 0 && !isDense(run, files, false)) {
            return spansChart(run, files);
        }
        return null;
    }

    // The levels' chart: of every level where there are levels (the chat draws them a level at a time, from the
    // broadest, the themes), else of the themes.
    // Lanes combined (asked for in chat 197, 2026-11-29: "a continuous timeline with a single lane") draw them in one
    // lane, with no day sections.
    // Lanes by day are a row a week past a week (decided by the user 2026-11-29: chat 199's 30 days were 23 rows).
    private static Map<String, Object> activitiesChart(final TimelineRun run, final Files files) {
        return levelsChart((files.levelRows() > 0
                ? files.levels()
                : files.activities()).toString(), run.entity(), run.lanes(), run.period(),
                TimelineCompleteness.reasons(run));
    }

    /// The gantt_chart arguments of a levels (or themes) table's chart, as a timeline's result gives them.
    ///
    /// @param path    The table.
    /// @param entity  Whose timeline it is.
    /// @param lanes   The lanes asked for, or null for the default (by day).
    /// @param period  The timeline's period.
    /// @param reasons Why the timeline is incomplete; empty if it is whole.
    /// @return The arguments.
    static Map<String, Object> levelsChart(final String path,
                                           final String entity,
                                           final String lanes,
                                           final TimelineRun.Period period,
                                           final List<String> reasons) {
        final boolean oneLane = isCombined(lanes);
        final String byTime = TimelineWindow.byWeek(period)
                ? "week"
                : "day";
        final String byColumn = isByHost(lanes)
                ? TimelineLanes.HOST
                : isByTheme(lanes)
                        ? TimelineLanes.THEME
                        : byTime;
        return chart(path, "bar_label", oneLane
                ? GanttChartTool.ONE_LANE
                : isByHost(lanes)
                        ? "lane"
                        : isByTheme(lanes)
                                ? "theme_label"
                                : byTime, TimelineCompleteness.title(entity + (oneLane
                ? ": themes"
                : ": themes by " + byColumn), reasons));
    }

    // True for lanes by host: the levels a lane a host (decided by the user 2026-11-30).
    private static boolean isByHost(final String lanes) {
        final TimelineLanes.Choice choice = TimelineLanes.parse(lanes);
        return choice != null && TimelineLanes.HOST.equals(choice.text());
    }

    // True for lanes by theme (as an older Stroom named it, by activity, too).
    private static boolean isByTheme(final String lanes) {
        final TimelineLanes.Choice choice = TimelineLanes.parse(lanes);
        return choice != null && TimelineLanes.THEME.equals(choice.text());
    }

    // True for lanes combined into one.
    private static boolean isCombined(final String lanes) {
        final TimelineLanes.Choice choice = TimelineLanes.parse(lanes);
        return choice != null && choice.combined();
    }

    // The spans' chart: its lanes the lane column, as chosen (by host unless the call chose otherwise).
    private static Map<String, Object> spansChart(final TimelineRun run, final Files files) {
        return spansChart(files.spans().toString(), run.entity(), run.laneChoice().choice(),
                TimelineCompleteness.reasons(run));
    }

    /// The gantt_chart arguments of a spans table's chart, as a timeline's result gives them.
    ///
    /// @param path    The table.
    /// @param entity  Whose timeline it is.
    /// @param choice  The lanes drawn, or null for the default (by host).
    /// @param reasons Why the timeline is incomplete; empty if it is whole.
    /// @return The arguments.
    static Map<String, Object> spansChart(final String path,
                                          final String entity,
                                          final TimelineLanes.Choice choice,
                                          final List<String> reasons) {
        return chart(path, "label", "lane", TimelineCompleteness.title(entity
                + (choice != null && choice.combined()
                ? ": spans"
                : ": spans by " + (choice == null || choice.isDefault()
                        ? TimelineLanes.HOST
                        : choice.text())), reasons));
    }

    private static boolean isDense(final TimelineRun run, final Files files, final boolean activities) {
        return activities
                ? files.activityRows() > MAX_BARS || activityLanes(run, files) > MAX_LANES
                : files.spanRows() > MAX_BARS || spanLanes(run, files) > MAX_LANES;
    }

    private static int activityLanes(final TimelineRun run, final Files files) {
        return isCombined(run.lanes())
                ? 1
                : isByTheme(run.lanes())
                        ? files.activityNames()
                        : !isByHost(run.lanes()) && TimelineWindow.byWeek(run.period())
                                ? files.activityWeeks()
                                : files.activityLanes();
    }

    private static int spanLanes(final TimelineRun run, final Files files) {
        return files.hostLanes();
    }

    // A gantt_chart call: its title says what the lanes (the chart's sections) are, as a gantt has no lane axis, in a
    // word (by day, host, source or theme): the lanes' fuller titles (a host field's description, the days' zone)
    // made titles cut short with the zone twice (chat 197), and the chart adds the zone itself.
    private static Map<String, Object> chart(final String path,
                                             final String label,
                                             final String lane,
                                             final String title) {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("path", path);
        map.put("start", "start");
        map.put("end", "end");
        map.put("label", label);
        map.put("lane", lane);
        map.put("start_event", "start_event");
        map.put("end_event", "end_event");
        map.put("title", title);
        return map;
    }

    // Each theme's own figures, by its id.
    private static Map<String, ThemeFigures.Figure> figures(final Files files) {
        final Map<String, ThemeFigures.Figure> byId = new LinkedHashMap<>();
        NullSafe.list(files.themeFigures()).forEach(figure -> byId.put(figure.id(), figure));
        return byId;
    }

    // The themes, the most active first (by their own figures), those with no rows last in their order.
    private static List<Activity> ordered(final Characterised characterised,
                                          final Map<String, ThemeFigures.Figure> figures) {
        final List<String> order = new ArrayList<>(figures.keySet());
        return characterised.activities().stream()
                .sorted(Comparator.comparingInt(activity -> {
                    final int at = order.indexOf(activity.id());
                    return at < 0
                            ? Integer.MAX_VALUE
                            : at;
                }))
                .toList();
    }

    // A theme's own figures; none (zero) where it has no rows.
    private static ThemeFigures.Figure figureOf(final Activity activity,
                                                final Map<String, ThemeFigures.Figure> figures) {
        return figures.getOrDefault(activity.id(), new ThemeFigures.Figure(activity.id(), activity.label(), 0, 0, 0,
                null, null));
    }

    // An activity's minor parts, said apart so they stay in view without shaping its name (asked for by the user,
    // 2026-11-26; seen in chat 197: a 6-second archive named seven hours of build work).
    static String alsoInIt(final Activity activity) {
        final List<String> minor = activity.minorParts().stream()
                .map(part -> part.artifact() + " (" + Math.round(part.activeMs() / 6_000.0) / 10.0 + " min)")
                .toList();
        return minor.isEmpty()
                ? ""
                : "; also in it: " + String.join(", ", minor);
    }

    private static Map<String, Object> characterisation(final Characterised characterised,
                                                        final Files files,
                                                        final int sessions,
                                                        final ToolTimeZone zone) {
        final Map<String, Object> map = new LinkedHashMap<>();
        final List<Map<String, Object>> activities = new ArrayList<>();
        final Map<String, ThemeFigures.Figure> figures = figures(files);
        final List<Activity> ordered = ordered(characterised, figures);
        for (final Activity activity : ordered.stream().limit(ThemeFigures.SHOWN).toList()) {
            final Map<String, Object> one = new LinkedHashMap<>();
            one.put("id", activity.id());
            one.put("label", activity.label());
            one.put("label_is", ActivityCharacterisation.INFERRED);
            one.put("found_by", activity.fromModel()
                    ? "the model (a theme several items share)"
                    : "the sessions' graph (Leiden clusters)");
            // Its own figures, as its rows of themes.csv and its events give them (chat 200).
            one.putAll(ThemeFigures.structured(figureOf(activity, figures), zone));
            one.put("sessions", activity.sessionCount());
            one.put("items", activity.items());
            NullSafe.consume(activity.reason(), reason -> one.put("reason", reason));
            one.put("applications", activity.applications());
            one.put("artifacts", activity.artifacts());
            if (!activity.minorParts().isEmpty()) {
                final List<Map<String, Object>> minor = new ArrayList<>();
                activity.minorParts().forEach(part -> minor.add(Map.of("artifact", part.artifact(),
                        "active_minutes", Math.round(part.activeMs() / 6_000.0) / 10.0)));
                one.put("also_in_it", minor);
            }
            one.put("terms", activity.terms());
            activities.add(one);
        }
        map.put("themes", activities);
        if (ordered.size() > ThemeFigures.SHOWN) {
            map.put("themes_more", "+" + (ordered.size() - ThemeFigures.SHOWN) + " more in " + files.activities());
        }
        map.put("sessions_in_no_theme", sessions - (int) characterised.sessions().values().stream()
                .filter(placement -> placement.activity().startsWith("a"))
                .count());
        final Map<String, Long> placed = new TreeMap<>();
        characterised.items().values().forEach(placement -> placed.merge(placement.activity().startsWith("a")
                ? "in_a_theme"
                : placement.activity(), 1L, Long::sum));
        map.put("items", characterised.allItems().size());
        map.put("items_placed", placed);
        map.put("model_calls", characterised.calls());
        // The effort that ran, its budget, and what it left to code (decided by the user, 2026-11-28).
        final ActivityCharacterisation.Spend spend = characterised.spend();
        map.put("effort", spend.level().name().toLowerCase(Locale.ROOT));
        map.put("budget_calls", spend.budget());
        map.put("distinct_texts", characterised.counts().distinct());
        map.put("questions_asked", characterised.counts().questions());
        if (spend.questionsLeft() > 0 || spend.themesLeft() > 0) {
            map.put("left_to_code", Map.of("items", characterised.skipped(), "distinct_texts", spend.questionsLeft(),
                    "task_questions", spend.themesLeft()));
        }
        map.put("items_linked_in_code", characterised.counts().linked());
        map.put("items_reused", characterised.counts().reused());
        map.put("items_asked", characterised.asked());
        map.put("items_classified", characterised.asked() - characterised.counts().failed());
        map.put("items_failed", characterised.counts().failed());
        if (characterised.counts().failedWhy() != null) {
            map.put("failed_why", characterised.counts().failedWhy());
        }
        map.put("items_not_classified", characterised.skipped());
        map.put("items_unclear", unclear(characterised));
        final List<Map<String, Object>> unclear = new ArrayList<>();
        characterised.items().values().stream()
                .filter(placement -> ActivityCharacterisation.UNCLEAR.equals(placement.activity()))
                .limit(ActivityCharacterisation.UNCLEAR_SHOWN)
                .forEach(placement -> unclear.add(Map.of("item", placement.id(), "reason",
                        NullSafe.string(placement.reason()))));
        map.put("unclear", unclear);
        map.put("modularity", Math.round(characterised.modularity() * 100) / 100.0);
        map.put("notes", characterised.notes());
        map.put("gantt", Map.of("path", files.activities().toString(), "start", "start", "end", "end", "label",
                "bar_label", "lane", "day"));
        return map;
    }

    static String endedEarly(final Read read) {
        if (read.reached() == null) {
            return read.cut()
                    ? "A role of a source had more than " + KeyGroupSource.MAX_KEY_ROWS + " events: the rest were "
                      + "counted, not kept. Narrow the period."
                    : null;
        }
        return switch (read.reached()) {
            case ROWS -> "Reading stopped at the events cap (stroom.ai.workspace.timelineMaxEvents): narrow the "
                         + "period.";
            case TIME -> "Reading stopped at the time limit: narrow the period, or the sources' roles.";
            default -> "Reading stopped early.";
        };
    }

    // Each lane's labels (a host's applications; a source's places), the most active time first.
    static List<ByApplication> byApplication(final Timeline timeline) {
        final Map<String, long[]> totals = new LinkedHashMap<>();
        for (final Session session : timeline.sessions()) {
            final long[] total = totals.computeIfAbsent(session.host() + "\u0000" + NullSafe.string(
                    session.process()), key -> new long[2]);
            total[0] += session.activeMs();
            total[1]++;
        }
        final List<ByApplication> rows = new ArrayList<>();
        totals.forEach((key, total) -> {
            final String[] parts = key.split("\u0000", -1);
            rows.add(new ByApplication(parts[0], parts[1], (int) total[1], total[0]));
        });
        rows.sort((a, b) -> a.activeMs() == b.activeMs()
                ? (a.host() + a.process()).compareTo(b.host() + b.process())
                : Long.compare(b.activeMs(), a.activeMs()));
        return rows;
    }

    /// @param run   The run.
    /// @param files The tables written.
    // Each logon id's events, those with none included.
    /// @param notes The sources' notes.
    /// @return The `## Fields` lines that would make the fields found by a guess the site's, of the sources read,
    ///         each once.
    static List<String> suggestions(final List<SourceNote> notes) {
        return NullSafe.list(notes).stream()
                .filter(note -> note.leftOut() == null)
                .flatMap(note -> NullSafe.list(note.suggestions()).stream())
                .distinct()
                .toList();
    }

    private static String accountsText(final Map<String, Long> accounts, final List<String> values) {
        final Map<String, Long> all = new LinkedHashMap<>(accounts);
        values.forEach(value -> all.putIfAbsent(value, 0L));
        return String.join(", ", all.entrySet().stream()
                .map(entry -> entry.getKey() + " " + entry.getValue())
                .toList());
    }

    /// @return The result as Markdown, for a chat.
    // How a source's things were read where its feeding pipelines' plans put them in different fields.
    private static String fieldsByPipelineText(final TimelineRun run, final int i) {
        final Map<String, Map<String, Long>> byThing = reading(run).byStream().get(i);
        if (byThing == null || byThing.isEmpty()) {
            return "";
        }
        final List<String> things = new ArrayList<>();
        byThing.forEach((thing, ways) -> things.add(thing + " by " + String.join(", ", ways.entrySet().stream()
                .map(way -> way.getKey() + " " + way.getValue())
                .toList())));
        return "; its feeding pipelines' plans differ, so each event's own was read: " + String.join("; ", things);
    }

    // A source's documents of events read more than once, left out, or why it wasn't deduplicated.
    private static String dedupeText(final TimelineRun run, final int i) {
        final Integer duplicates = reading(run).duplicates().get(i);
        if (reading(run).notDeduplicated().contains(i)) {
            return "; not deduplicated (" + NOT_DEDUPLICATED + ")";
        }
        return duplicates == null || duplicates == 0
                ? ""
                : "; " + duplicates + " duplicate document(s) left out (an event counted once by its raw stream "
                  + "and record)";
    }

    /// @param run The run.
    /// @return The one line saying which period roles the call's or the skill's roles replaced; null if none.
    static String periodRolesReplaced(final TimelineRun run) {
        final Set<String> kindsMade = NullSafe.list(run.periods()).stream()
                .map(TimelinePeriods.Period::kind)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(HashSet::new));
        return TypeRoleLookup.replacedText(NullSafe.list(run.classification().periodRolesReplaced()), kindsMade);
    }

    /// @param run   The run.
    /// @param files Its tables.
    /// @return The chat's result, as [#markdown(TimelineRun, Files, Map, String)] gives it with no chart drawn.
    static String markdown(final TimelineRun run, final Files files) {
        return markdown(run, files, null, null);
    }

    /// @param run        The run.
    /// @param files      Its tables.
    /// @param ready      The gantt_chart arguments of the chart drawn ready for the reply ([#readyChart]), or null.
    /// @param readyChart That chart, as gantt_chart's result gives it, or null if none was drawn.
    /// @return The chat's result: what was found, how to draw each view, and the chart drawn ready for the reply.
    static String markdown(final TimelineRun run,
                           final Files files,
                           final Map<String, Object> ready,
                           final String readyChart) {
        final ZoneId zoneId = run.zone().zone();
        final Timeline timeline = run.timeline();
        final StringBuilder sb = new StringBuilder();
        NullSafe.consume(TimelineCompleteness.lead(TimelineCompleteness.reasons(run)), lead -> sb.append(lead)
                .append("\n\n"));
        sb.append("Activity timeline of ").append(run.entity()).append(", ")
                .append(local(run.period().fromMs(), zoneId)).append(" to ").append(local(run.period().toMs(), zoneId))
                .append(": ").append(spansText(run.built())).append(", ")
                .append(run.built().actions().size()).append(" action(s) (").append(run.built().unattached())
                .append(" in no session or span), from ").append(run.read().events().size()).append(" event(s): ");
        final List<String> counts = new ArrayList<>();
        for (int i = 0; i < run.sources().size(); i++) {
            counts.add(run.sources().get(i).name() + " " + (i < run.read().counts().size()
                    ? run.read().counts().get(i)
                    : 0));
        }
        sb.append(String.join(", ", counts)).append(". Idle cap ").append(run.capMs() / 60_000).append(" minutes.\n");
        NullSafe.consume(run.period().note(), note -> sb.append(note).append('\n'));
        final String early = endedEarly(run.read());
        if (early != null) {
            sb.append("\n").append(early).append("\n");
        }
        if (!NullSafe.list(run.ranges()).isEmpty()) {
            sb.append(rangesText(run.ranges(), run.zone().zone()).substring(1)).append('\n');
        }
        sb.append("\nSources: ").append(run.chosen()).append(".\n");
        for (int i = 0; i < run.sources().size(); i++) {
            final SourceNote note = note(run, run.sources().get(i).name());
            final List<String> routes = new ArrayList<>();
            run.classification().routes().getOrDefault(i, Map.of()).forEach((route, count) ->
                    routes.add(count + " by " + route.description()));
            final Source source = run.sources().get(i);
            sb.append("- ").append(source.name()).append(source.by() == PersonScope.By.PERSON
                    ? ": person field "
                    : ": user field ")
                    .append(source.userField()).append(note == null || note.userFrom() == null
                            ? ""
                            : " (from " + note.userFrom() + ")").append(note == null || note.transform() == null
                            ? ""
                            : ", " + note.transform()).append(", ").append(source.by().label())
                    .append(source.by() == PersonScope.By.LOGON
                            ? "; accounts " + accountsText(accounts(run, i), source.values())
                            : "").append(routes.isEmpty()
                            ? ""
                            : "; events classified " + String.join(", ", routes))
                    .append(dedupeText(run, i)).append(fieldsByPipelineText(run, i)).append('\n');
        }
        // A blank line before it, so Markdown doesn't read it as part of the Sources list's last bullet.
        NullSafe.consume(periodRolesReplaced(run), said -> sb.append('\n').append(said).append('\n'));
        if (byLogon(run)) {
            sb.append(PersonScope.OTHER_ACCOUNTS_LINKED).append('\n');
        }
        run.notes().stream().filter(note -> note.leftOut() == null && note.hint() != null)
                .forEach(note -> sb.append("- ").append(note.name()).append(": nothing as given. ")
                        .append(note.hint()).append(".\n"));
        for (int i = 0; i < run.sources().size(); i++) {
            final SourceNote note = note(run, run.sources().get(i).name());
            final String unmapped = note == null || note.leftOut() != null
                    ? null
                    : unmappedText(run, i, note);
            if (unmapped != null) {
                sb.append("- ").append(note.name()).append(": ").append(unmapped).append(".\n");
            }
            if (note != null && contentSaid(run, i, note)) {
                sb.append("- ").append(note.name()).append(": ")
                        .append(TimelineFieldHints.noContent(note.contentFields())).append(".\n");
            }
        }
        FocusApplications.notes(run).forEach((i, said) -> sb.append("- ").append(run.sources().get(i).name())
                .append(": ").append(said).append(".\n"));
        final List<String> suggested = suggestions(run.notes());
        if (!suggested.isEmpty()) {
            sb.append("Fields found by a convention or the documentation (offer to make them the site's): ")
                    .append(String.join(" ", suggested)).append('\n');
        }
        run.notes().stream().filter(note -> note.leftOut() != null).forEach(note -> sb.append("- left out: ")
                .append(note.index()).append(" (").append(note.leftOut()).append(")\n"));
        if (run.xml().mode() == EventsXml.EACH) {
            sb.append("Events XML: every event's read (").append(ActivityTimelineTool.READ_EVENTS_XML_ARG).append(' ')
                    .append(EventsXml.EACH.argName()).append("), each classified from its own.\n");
        }
        if (run.xml().pastCap() > 0) {
            sb.append(pastCapText(run.xml(), "")).append('\n');
        }
        reading(run).xmlPaths().forEach(paths -> sb.append(TimelineReadNotes.xmlLine(paths)).append('\n'));
        sb.append("\nSpans: ").append(kindsText(run.built()));
        if (run.built().count(Kind.ACTIVITY) > 0) {
            sb.append(" (an activity period shows ").append(TimelineSpans.ACTIVITY_MEANS).append(")");
        }
        sb.append(".\n");
        for (final Map<String, Object> pair : pairs(run)) {
            sb.append("- pair ").append(pair.get("start")).append(" -> ").append(pair.get("end")).append(" by ")
                    .append(pair.get("by")).append(" (").append(pair.get("origin")).append(", ")
                    .append(pair.get("alternating_percent")).append("% alternating, ").append(pair.get("source"))
                    .append("): ").append(pair.get("spans")).append(" span(s)")
                    .append(pair.containsKey("key_check")
                            ? "; " + pair.get("key_check")
                            : "").append('\n');
        }
        sb.append(keptFieldsText(run));
        sb.append(accountsText(run));
        sb.append(noiseText(run));
        sb.append(periodsText(run, files));
        if (!run.borderline().isEmpty()) {
            sb.append("Borderline pairs (not used; ask the user whether any is a real pair):\n");
            run.learned().borderline().forEach(line -> sb.append("- ").append(line).append('\n'));
        }
        if (run.targets() != null) {
            sb.append(TimelineTargets.markdown(run.targets(), zoneId));
        }
        sb.append("\n").append(BY_APPLICATION).append(":\n\n| host | process | sessions | "
                  + "active minutes |\n| --- | --- | --- | --- |\n");
        byApplication(run.built().combined()).stream().limit(SHOWN).forEach(row -> sb.append("| ")
                .append(row.host()).append(" | ").append(row.process()).append(" | ").append(row.sessions())
                .append(" | ").append(Math.round(row.activeMs() / 6_000.0) / 10.0).append(" |\n"));
        sb.append("\nData quality (missing events are flagged, never smoothed over):");
        if (run.built().combined().flags().isEmpty()) {
            sb.append(" nothing flagged.\n");
        } else {
            sb.append('\n');
            for (final Flag flag : run.built().combined().flags()) {
                sb.append("- ").append(flag.name().key()).append(": ").append(flag.count()).append(" ")
                        .append(flag.name().description()).append(", e.g. ")
                        .append(String.join("; ", flag.examples())).append('\n');
            }
        }
        final List<TimelineSilences.Checked> silences = NullSafe.list(run.silences());
        if (!silences.isEmpty()) {
            sb.append("Silences told apart (only one on a single host while the source reported from others is a "
                      + "finding):\n");
            silences.forEach(silence -> sb.append("- ").append(TimelineSilences.said(silence, run.options()))
                    .append('\n'));
        }
        final Characterised characterised = run.characterised();
        if (characterised != null) {
            sb.append("\nWhat ").append(run.entity()).append(" was working on, the themes (labels are inferences "
                                                              + "from the evidence), the most active first, each "
                                                              + "with its own figures (its rows of ")
                    .append(files.activities()).append(" and its events), times in ").append(run.zone().id())
                    .append(":\n");
            final Map<String, ThemeFigures.Figure> figures = figures(files);
            final List<Activity> ordered = ordered(characterised, figures);
            for (final Activity activity : ordered.stream().limit(ThemeFigures.SHOWN).toList()) {
                sb.append("- ").append(ThemeFigures.line(figureOf(activity, figures), run.zone())).append(", ")
                        .append(activity.items()).append(" item(s); ").append(String.join(", ",
                                activity.applications())).append(activity.artifacts().isEmpty()
                                ? ""
                                : "; artifacts: " + String.join(", ", activity.artifacts()))
                        .append(alsoInIt(activity))
                        .append(activity.fromModel()
                                ? " (a theme the model found in several items)"
                                : "").append('\n');
            }
            if (ordered.size() > ThemeFigures.SHOWN) {
                sb.append("- +").append(ordered.size() - ThemeFigures.SHOWN).append(" more in ")
                        .append(files.activities()).append('\n');
            }
            sb.append(itemsText(characterised, files.items()));
            characterised.notes().forEach(note -> sb.append("- ").append(note).append('\n'));
        }
        sb.append("\nTables: ").append(files.spans()).append(" (the finest spans, the activities: focus sessions, "
                                                             + "pairs and activity periods), ")
                .append(files.activities())
                .append(" (the themes rolled up from them), ").append(files.sessions()).append(" (focus sessions), ")
                .append(files.actions()).append(" (actions, with where each was attached), ").append(files.daily())
                .append(" (per day), ").append(files.windows()).append(" (window lifetimes), ").append(files.events())
                .append(" (the events, with their StreamId and EventId and how each was classified), ")
                .append(files.quality()).append(" (data quality), ").append(files.findings())
                .append(" (findings: a source silent on one host only), ").append(files.periods()).append(" (periods)")
                .append(files.levelRows() > 0
                        ? ", " + files.levels() + " (every level: themes, tasks and activities, each row's id "
                          + "and parent)"
                        : "").append(".\n").append(MEMBERSHIP).append('\n');
        final Map<String, Object> views = views(run, files);
        final List<?> charts = ((List<?>) views.get("gantt_charts")).stream()
                .filter(chart -> readyChart == null || !chart.equals(ready))
                .toList();
        sb.append("View '").append(run.view().argName()).append("': ");
        if (readyChart != null) {
            sb.append("the chart of ").append(ready.get("path")).append(" is drawn ready for your reply, its marker "
                                                                        + "at the end of this result");
            sb.append(charts.isEmpty()
                    ? ""
                    : "; draw the other in the chat with gantt_chart:");
        } else {
            sb.append("draw it in the chat with gantt_chart:");
        }
        for (final Object chart : charts) {
            final Map<?, ?> args = (Map<?, ?>) chart;
            sb.append(" path ").append(args.get("path")).append(", start start, end end, label ")
                    .append(args.get("label")).append(", lane ").append(args.get("lane"))
                    .append(", start_event start_event, end_event end_event, title '")
                    .append(args.get("title")).append("';");
        }
        if (!charts.isEmpty()) {
            sb.setLength(sb.length() - 1);
        }
        sb.append(". On a dashboard instead: ").append(ProposeTimelineDashboardTool.NAME)
                .append(" (entity, table spans or levels).\n");
        if (views.get("too_dense") instanceof final List<?> dense) {
            dense.forEach(line -> sb.append("Too dense for one chart: ").append(line).append(".\n"));
        }
        if (run.view() != View.LEVELS) {
            sb.append(lanesText(run));
        }
        if (run.learned() != null && run.learned().offer() != null) {
            sb.append("\nLearned for the skill:");
            run.learned().lines().forEach(line -> sb.append("\n").append(line));
            sb.append("\n").append(run.learned().offer()).append('\n');
        }
        sb.append("\n").append(run.zone().stated(run.period().fromMs(), run.period().toMs()))
                .append(" The tables' times are UTC. ")
                .append(TimelineWindow.around(run.period(), run.zone().zone(), System.currentTimeMillis()))
                .append("\n\n")
                .append(ActivityTimelineTool.DERIVED).append(' ').append(ActivityTimelineTool.CAVEAT);
        if (readyChart != null) {
            sb.append("\n\nThe chart of ").append(ready.get("path")).append(":\n").append(readyChart);
        }
        return sb.toString();
    }

    /// The periods as the JSON result gives them: how many of each kind, how many with an end not seen, and each
    /// (up to [#PERIODS_LISTED]) with its facts, its description (the model's, checked, else its label) and its
    /// evidence.
    ///
    /// @param run   The run.
    /// @param files Its tables.
    /// @return The periods' part of the result.
    static Map<String, Object> periods(final TimelineRun run, final Files files) {
        final List<TimelinePeriods.Period> periods = NullSafe.list(run.periods());
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("count", periods.size());
        map.put("by_kind", byKind(periods));
        map.put("start_not_seen", (int) periods.stream()
                .filter(period -> !TimelinePeriods.SEEN.equals(period.startSeen())).count());
        map.put("end_not_seen", (int) periods.stream()
                .filter(period -> !TimelinePeriods.SEEN.equals(period.endSeen())).count());
        map.put("means", TimelinePeriods.MEANS);
        if (!run.unkeyedPeriods().isEmpty()) {
            map.put("unkeyed", unkeyedTexts(run));
        }
        final List<Map<String, Object>> listed = new ArrayList<>();
        for (final TimelinePeriods.Period period : periods.stream().limit(PERIODS_LISTED).toList()) {
            final Map<String, Object> one = new LinkedHashMap<>();
            one.put("id", period.id());
            one.put("kind", period.kind());
            one.put("key", period.keyText());
            one.put("start", TimelineTables.iso(period.start()));
            one.put("end", TimelineTables.iso(period.end()));
            one.put("start_seen", period.startSeen());
            one.put("end_seen", period.endSeen());
            one.put("description", period.shown());
            one.put("described_by", period.description() == null
                    ? "label"
                    : "model");
            one.put("evidence", period.refs());
            listed.add(one);
        }
        map.put("list", listed);
        if (run.characterised() != null && run.characterised().worded().rejected() > 0) {
            // Answers that failed the checks: those periods keep their labels.
            map.put("descriptions_rejected", run.characterised().worded().rejected());
        }
        map.put("table", files.periods().toString());
        return map;
    }

    // The levels view's levels: how many rows of each, and what the model did for the middle level, the tasks.
    private static Map<String, Object> levels(final TimelineRun run, final Files files) {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("table", files.levels().toString());
        map.put("rows", files.levelRows());
        final ThematicSpans.Levels levels = run.levels();
        if (levels != null) {
            map.put("tasks", levels.units().size());
            map.put("model_calls", levels.calls());
            map.put("questions_asked", levels.asked());
            if (levels.left() > 0) {
                map.put("questions_left_to_code", levels.left());
            }
            if (levels.rejected() > 0) {
                map.put("answers_rejected", levels.rejected());
            }
            NullSafe.consume(levels.note(), note -> map.put("note", note));
        }
        map.put("made_of", WORKINGS_SAID);
        return map;
    }

    // The person's other accounts, each decided with the line or evidence that decided it, the lines to offer and
    // the name candidates to put to the user, for the JSON result; null where none were looked for.
    private static Map<String, Object> accounts(final TimelineRun run) {
        final TimelineAccounts.Outcome accounts = run.accounts();
        if (accounts == null || !accounts.any()) {
            return null;
        }
        final Map<String, Object> map = new LinkedHashMap<>();
        final List<Map<String, Object>> linked = new ArrayList<>();
        final List<Map<String, Object>> notLinked = new ArrayList<>();
        for (final AccountLinking.Decision decision : accounts.decisions()) {
            final Map<String, Object> one = new LinkedHashMap<>();
            one.put("account", decision.account());
            one.put("to", decision.to());
            NullSafe.consume(decision.label(), label -> one.put("label", label));
            one.put("by", decision.by());
            if (decision.linked()) {
                one.put("lane", TimelineAccounts.lane(decision, "<host>"));
                NullSafe.consume(decision.worthALook(), worth -> one.put("worth_a_look", worth));
                linked.add(one);
            } else {
                notLinked.add(one);
            }
        }
        if (!linked.isEmpty()) {
            map.put("linked", linked);
            map.put("shown", ACCOUNT_LANES);
        }
        if (!notLinked.isEmpty()) {
            map.put("not_linked", notLinked);
        }
        if (!accounts.undecided().isEmpty()) {
            map.put("to_ask", "Name matches alone, not linked: ask the user whose "
                              + String.join(", ", accounts.undecided().stream().map(AccountLinking.Decision::account)
                    .toList()) + (accounts.undecided().size() == 1
                    ? " is"
                    : " are") + ", and give their answer as " + TimelineAccounts.ACCOUNT_LINKS_ARG
                              + " {account: true or false}.");
        }
        if (!accounts.offers().isEmpty()) {
            map.put("accounts_lines_to_offer", Map.of("lines", accounts.offers().stream()
                    .map(offer -> Map.of("line", offer.line(), "why", offer.why()))
                    .toList(), "how", OFFER_HOW));
        }
        if (!accounts.notes().isEmpty()) {
            map.put("notes", accounts.notes());
        }
        return map;
    }

    // The chat's lines of the person's other accounts; empty where none were looked for.
    private static String accountsText(final TimelineRun run) {
        final TimelineAccounts.Outcome accounts = run.accounts();
        if (accounts == null || !accounts.any()) {
            return "";
        }
        final StringBuilder sb = new StringBuilder("\nOther accounts (" + ACCOUNT_LANES + "):\n");
        accounts.decisions().forEach(decision -> sb.append("- ").append(decision.describe()).append('\n'));
        if (!accounts.undecided().isEmpty()) {
            sb.append("Name matches alone aren't linked: ask the user, and give their answer as ")
                    .append(TimelineAccounts.ACCOUNT_LINKS_ARG).append(".\n");
        }
        accounts.offers().forEach(offer -> sb.append("Offer the ## Accounts line `").append(offer.line())
                .append("` (").append(offer.why()).append("): ").append(OFFER_HOW).append('\n'));
        accounts.notes().forEach(note -> sb.append("- ").append(note).append('\n'));
        return sb.toString();
    }

    // The fields kept with the events, as columns of events.csv, and those asked and not kept, for the JSON result;
    // null where none were asked.
    private static Map<String, Object> keptFields(final TimelineRun run) {
        final TimelineKeptFields.Kept kept = run.keptFields();
        if (kept == null || kept.isEmpty()) {
            return null;
        }
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("columns", kept.columns());
        final Map<String, Object> bySource = new LinkedHashMap<>();
        for (int i = 0; i < run.sources().size(); i++) {
            if (!kept.of(i).isEmpty()) {
                bySource.put(run.sourceName(i), kept.of(i));
            }
        }
        map.put("by_source", bySource);
        if (!kept.wholeFields().isEmpty()) {
            final Map<String, Object> whole = new LinkedHashMap<>();
            whole.put("fields", kept.wholeFields());
            whole.put("file", TimelineWholeFields.FILE);
            if (!kept.wholeSaid().isEmpty()) {
                whole.put("said", kept.wholeSaid());
            }
            map.put("whole", whole);
        }
        final List<String> multiValued = multiValued(run);
        if (!multiValued.isEmpty()) {
            map.put("multi_valued", multiValued);
        }
        if (!kept.notes().isEmpty()) {
            map.put("not_kept", kept.notes());
        }
        return map;
    }

    // The chat's line of the fields kept with the events; empty where none were asked.
    private static String keptFieldsText(final TimelineRun run) {
        final TimelineKeptFields.Kept kept = run.keptFields();
        if (kept == null || kept.isEmpty()) {
            return "";
        }
        final StringBuilder sb = new StringBuilder("\nFields kept with the events (columns of events.csv): ");
        final List<String> parts = new ArrayList<>();
        for (int i = 0; i < run.sources().size(); i++) {
            if (!kept.of(i).isEmpty()) {
                parts.add(run.sourceName(i) + ": " + String.join(", ", kept.of(i)));
            }
        }
        sb.append(parts.isEmpty()
                ? "none"
                : String.join("; ", parts)).append(".\n");
        multiValued(run).forEach(note -> sb.append("- ").append(note).append('\n'));
        kept.wholeSaid().forEach(note -> sb.append("- ").append(note).append('\n'));
        kept.notes().forEach(note -> sb.append("- ").append(note).append('\n'));
        return sb.toString();
    }

    // Each kept field some event holds several values of: how its cell holds them, and the column counting them.
    private static List<String> multiValued(final TimelineRun run) {
        final List<String> out = new ArrayList<>();
        for (final String column : run.keptFields().columns()) {
            if (run.read().multiValued().contains(column)) {
                out.add(column + " is multi-valued: an event's values are joined with '"
                        + JoinedValues.SEPARATOR + "' in its cell (a comma in a value written \\, and a backslash "
                        + "\\\\; table split gives a row a value), counted in " + column
                        + TimelineKeptFields.COUNT_SUFFIX + " (in the order the index gives them; Elasticsearch "
                        + "gives a document's own order, a repeated value kept).");
            }
        }
        return out;
    }

    // What the noise left out and what it proposes, for the JSON result; null for neither.
    private static Map<String, Object> noise(final TimelineRun run) {
        final TimelineNoise.Outcome noise = run.noise();
        if (noise == null || (noise.applied().leftOut() == 0 && noise.proposed().isEmpty())) {
            return null;
        }
        final Map<String, Object> map = new LinkedHashMap<>();
        if (noise.applied().leftOut() > 0) {
            final List<Map<String, Object>> left = new ArrayList<>();
            noise.applied().left().forEach((exclusion, count) -> {
                final Map<String, Object> pattern = new LinkedHashMap<>();
                pattern.put("pattern", exclusion.said());
                pattern.put("events", count);
                NullSafe.consume(noise.applied().objects().get(exclusion), objects -> pattern.put(
                        "distinct_objects", objects));
                left.add(pattern);
            });
            map.put("excluded", Map.of("events", noise.applied().leftOut(), "patterns", left, "kept_in",
                    noise.file()));
        }
        if (!noise.proposed().isEmpty()) {
            final List<Map<String, Object>> proposed = new ArrayList<>();
            noise.proposed().forEach(found -> proposed.add(Map.of("pattern", found.said(), "examples",
                    found.examples())));
            map.put("noise_proposed", Map.of("patterns", proposed, "how", noise.declined()
                    ? DECLINED_NOISE
                    : "Not left out: the user wasn't asked. Ask whether to leave them out."));
        }
        return map;
    }

    // The chat's lines of the noise left out and proposed; empty for neither.
    private static String noiseText(final TimelineRun run) {
        final TimelineNoise.Outcome noise = run.noise();
        if (noise == null) {
            return "";
        }
        final StringBuilder sb = new StringBuilder();
        if (noise.applied().leftOut() > 0) {
            final List<String> left = new ArrayList<>();
            noise.applied().left().forEach((exclusion, count) -> left.add(exclusion.said() + " "
                                                                           + noise.applied().leftText(exclusion)));
            sb.append("\nLeft out as noise (the user's choices kept for this chat in ").append(noise.file())
                    .append("; an ## Exclusions line names its AGENTS doc or skill): ")
                    .append(noise.applied().leftOut()).append(" event(s): ").append(String.join("; ", left))
                    .append(".\n");
        }
        if (!noise.proposed().isEmpty()) {
            sb.append("\nLooks like noise, not left out (").append(noise.declined()
                    ? DECLINED_NOISE
                    : "ask the user").append("):\n");
            noise.proposed().forEach(found -> sb.append("- ").append(found.said()).append('\n'));
        }
        return sb.toString();
    }

    // A source's things not mapped, with what is lost where the event type is among them: its events nothing
    // classified (seen in eval case 113 on Sonnet, 2026-11-27: the hint for the event type passed over, 162 of 174
    // events unclassified and no periods). Null where the source has nothing unmapped.
    private static String unmappedText(final TimelineRun run, final int i, final SourceNote note) {
        final String unmapped = note.unmapped(contentSaid(run, i, note));
        if (unmapped == null) {
            return null;
        }
        final long unclassified = run.classification().routes().getOrDefault(i, Map.of())
                .getOrDefault(EventXmlClassifier.Route.NONE, 0);
        final long events = i < run.read().counts().size()
                ? run.read().counts().get(i)
                : 0L;
        return unclassified > 0 && unmapped.contains(InstructionRules.EVENT_TYPE_FIELD + " (")
                ? unmapped + " (without the event type, " + unclassified + " of " + events + " event(s) are "
                  + "unclassified: no role, so no session or period of them)"
                : unmapped;
    }

    // True where a characterising run's source maps neither an object nor a title field and none of its events
    // holds either as classified (an object from its Events XML, say), so nothing of it could form a thematic span
    // or theme: said once, with its likely fields, for the calling model to give (seen in eval case 114 on Haiku,
    // 2026-11-28).
    private static boolean contentSaid(final TimelineRun run, final int i, final SourceNote note) {
        return note.leftOut() == null && note.contentFields() != null && run.characterised() != null
               && run.classification().events().stream()
                       .noneMatch(event -> event.source() == i && (NullSafe.isNonBlankString(event.object())
                                                                   || NullSafe.isNonBlankString(event.title())));
    }

    // The periods' count by kind, in order of first seen.
    private static Map<String, Integer> byKind(final List<TimelinePeriods.Period> periods) {
        final Map<String, Integer> out = new LinkedHashMap<>();
        periods.forEach(period -> out.merge(period.kind(), 1, Integer::sum));
        return out;
    }

    // The kinds whose periods were paired by kind alone, each in a sentence naming its source where there are
    // several.
    private static List<String> unkeyedTexts(final TimelineRun run) {
        final boolean named = run.sources().size() > 1;
        return run.unkeyedPeriods().stream().map(hint -> hint.text(named)).toList();
    }

    // The chat's lines of the periods: by kind, then each up to [#PERIODS_SHOWN].
    private static String periodsText(final TimelineRun run, final Files files) {
        final List<TimelinePeriods.Period> periods = NullSafe.list(run.periods());
        if (periods.isEmpty()) {
            return "";
        }
        final ZoneId zone = run.zone().zone();
        final List<String> kinds = new ArrayList<>();
        byKind(periods).forEach((kind, count) -> kinds.add(kind + " " + count));
        final StringBuilder sb = new StringBuilder("\nPeriods (").append(TimelinePeriods.MEANS).append("): ")
                .append(String.join(", ", kinds)).append("; in ").append(files.periods()).append(".\n");
        if (!run.unkeyedPeriods().isEmpty()) {
            sb.append(String.join(" ", unkeyedTexts(run))).append('\n');
        }
        for (final TimelinePeriods.Period period : periods.stream().limit(PERIODS_SHOWN).toList()) {
            sb.append("- ").append(period.id()).append(" ").append(period.shown()).append(", ")
                    .append(local(period.start(), zone)).append(" to ").append(local(period.end(), zone));
            if (period.uncertain()) {
                sb.append(" (").append(TimelinePeriods.SEEN.equals(period.startSeen())
                        ? period.endSeen()
                        : TimelinePeriods.SEEN.equals(period.endSeen())
                                ? period.startSeen()
                                : period.startSeen() + ", " + period.endSeen()).append(")");
            }
            sb.append("; evidence ").append(String.join(", ", period.refs())).append('\n');
        }
        if (periods.size() > PERIODS_SHOWN) {
            sb.append("- and ").append(periods.size() - PERIODS_SHOWN).append(" more\n");
        }
        return sb.toString();
    }

    /// The spans of every kind and the hosts they are on, e.g. `313 span(s) on 1 host(s) (0 focus session(s), 246
    /// pair span(s), 67 activity period(s))`: focus sessions are only a part of them.
    ///
    /// @param built The spans.
    /// @return The text.
    static String spansText(final Built built) {
        return built.spans().size() + " span(s) on " + spanHosts(built).size() + " host(s) (" + kindsText(built)
               + ")";
    }

    // Each kind's spans: focus sessions, pairs and activity periods always, spans bounded by a key where there are.
    private static String kindsText(final Built built) {
        return built.count(Kind.FOCUS) + " focus session(s), " + built.count(Kind.PAIR) + " pair span(s), "
               + built.count(Kind.ACTIVITY) + " activity period(s)" + (built.count(Kind.KEY) > 0
                ? ", " + built.count(Kind.KEY) + " key span(s)"
                : "");
    }

    // The hosts the spans are on, in order; a span with no host (in a source's lane) is on none.
    private static List<String> spanHosts(final Built built) {
        return built.spans().stream()
                .map(Span::host)
                .filter(NullSafe::isNonBlankString)
                .distinct()
                .toList();
    }

    /// What became of the characterisation's items: placed in code, reused from an earlier run, sent to the model
    /// (classified, or not as their calls failed, and why), not sent; and how many are unclear in all.
    ///
    /// @param characterised The characterisation.
    /// @param itemsFile     The items' table.
    /// @return The line, ending with a new line.
    static String itemsText(final Characterised characterised, final Object itemsFile) {
        final ActivityCharacterisation.Counts counts = characterised.counts();
        final StringBuilder sb = new StringBuilder().append(characterised.allItems().size())
                .append(" item(s) (messages, prompts, spans and sessions the graph left out): ")
                .append(counts.linked()).append(" placed in code (a shared artifact or terms)");
        if (counts.reused() > 0) {
            sb.append(", ").append(counts.reused()).append(" reused from an earlier run");
        }
        sb.append(", ").append(characterised.asked()).append(" sent to the model in ").append(characterised.calls())
                .append(" call(s) outside this conversation");
        if (counts.questions() > 0 && counts.questions() < characterised.asked()) {
            sb.append(" (").append(counts.questions()).append(" distinct text(s))");
        }
        sb.append(": ").append(characterised.asked() - counts.failed()).append(" classified");
        if (counts.failed() > 0) {
            sb.append(", ").append(counts.failed()).append(" not classified as the calls failed (")
                    .append(NullSafe.nonBlankStringElse(counts.failedWhy(), "the model couldn't be asked"))
                    .append(')');
        }
        if (characterised.skipped() > 0) {
            sb.append("; ").append(characterised.skipped()).append(" not sent (see below)");
        }
        return sb.append("; ").append(unclear(characterised)).append(" unclear in all (").append(itemsFile)
                .append(" has each with its reason).\n").toString();
    }

    private static long unclear(final Characterised characterised) {
        return characterised.items().values().stream()
                .filter(placement -> ActivityCharacterisation.UNCLEAR.equals(placement.activity()))
                .count();
    }

    private static String local(final long ms, final ZoneId zone) {
        return Instant.ofEpochMilli(ms).atZone(zone).toLocalDateTime().toString().replace('T', ' ');
    }


    // --------------------------------------------------------------------------------


    // A lane's label over the period.
    record ByApplication(String host, String process, int sessions, long activeMs) {

    }


    // --------------------------------------------------------------------------------


    // The lanes' line and the recommendation it names.
    private record LaneLine(String text, List<TimelineLaneAdvice.Option> recommended) {

    }
}
