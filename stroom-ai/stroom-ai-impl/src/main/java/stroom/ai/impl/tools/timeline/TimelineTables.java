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

import stroom.ai.impl.tools.ToolTables;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Activity;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Characterised;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Item;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Part;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Placement;
import stroom.ai.impl.tools.timeline.EventXmlClassifier.Classified;
import stroom.ai.impl.tools.timeline.TimelineSessions.Action;
import stroom.ai.impl.tools.timeline.TimelineSessions.Daily;
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.tools.timeline.TimelineSessions.Flag;
import stroom.ai.impl.tools.timeline.TimelineSessions.Session;
import stroom.ai.impl.tools.timeline.TimelineSessions.Window;
import stroom.ai.impl.tools.timeline.TimelineSpans.Kind;
import stroom.ai.impl.tools.timeline.TimelineSpans.Span;
import stroom.ai.impl.tools.workspace.JoinedValues;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.MermaidGantt;
import stroom.util.shared.NullSafe;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

/// The tables a timeline writes to the chat's workspace under `/outputs/timelines/<entity>/`, every run: the focus
/// sessions, the actions with where each was attached, the events with their StreamId and EventId and how each was
/// classified, each day's active time, the window lifetimes, the data-quality flags; the finest spans (`spans.csv`:
/// focus sessions, pairs and activity periods), the themes rolled up from them (`themes.csv`, filled when the run
/// characterises) and every level (`levels.csv`: themes, tasks, activities); and the characterisation's items
/// (`theme-items.csv`). Times are UTC. The spans
/// and actions say each row's role: `actor` for the person's own, `target` for what was done to them
/// (`include_targets`: an instant each, in a lane of its own per source, labelled by its type and who did it). The
/// spans, themes and levels say the events in Stroom each row starts and ends at (`start_ref` and `end_ref`,
/// `StreamId:EventId`, empty where it has none), for the chat's chart to open them.
final class TimelineTables {

    /// The column of how many events fell during a period's time (decided by the user 2026-11-29: its bar's
    /// tooltip says so, as a link to them, where its `events` are the two it starts and ends at).
    static final String DURING = "events_during";
    /// How a theme's piece was made where the levels are in a lane a host ([Cut#HOST]): it holds only its host's
    /// (else source's) members and events, as its events dialog lists them ([SpanEvents]).
    static final String BY_HOST_HOW = "characterisation, by host";
    /// The column of what was done in a level's row (decided by the user 2026-11-29, for the chat's chart's "By
    /// action" colours): a theme's or task's the model named the action it picked with its name from its events'
    /// (every piece or part of it alike; decided by the user 2026-11-30), a run's event's action, any other row's
    /// its events' commonest ([EventLabels#leadAction]), as their labels show it; empty for a row of no events known.
    static final String ACTION = "action";
    /// The columns of `spans.csv`, each row's `start_detail` and `end_detail` the labels of the events it starts and
    /// ends at ([EventLabels]), shown when its bar in the chat is pointed at; a period's `events_during` how many
    /// events fell in its time, which its bar's events table lists (its `events` its start and end).
    static final List<String> SPAN_COLUMNS = List.of("span", "start", "end", "label", "action", "lane", "kind",
            "theme", "theme_label", "host", "source", "events", "how", "uncertain", "role", "start_event",
            "end_event", "account", "start_ref", "end_ref", "start_detail", "end_detail", DURING);
    /// The columns of `periods.csv`.
    static final List<String> PERIOD_COLUMNS = List.of("period", "kind", "key", "start", "end", "start_seen",
            "end_seen", "label", "description", "lane", "host", "source", "events", "start_event", "end_event");
    /// A period's kind in `spans.csv`.
    static final String PERIOD_KIND = "period";
    /// The columns of `levels.csv`: every level of the levels view (1 themes, 2 tasks, 3 activities), each row with
    /// its id, level and
    /// parent, how its members were chosen and how many events it holds; a finest span's also the events it starts
    /// and ends at, each labelled in the imperative ([EventLabels], e.g. `View Q3 board report`), shown when its bar
    /// in the chat is pointed at (a run's event's marker labelled so too);
    /// then its kind (a theme, a period, a task grouped in code (`task`; `merged` in an older Stroom), a run, a focus
    /// session...), what it is in plain words (the model's reason, else how it was made) and the minutes of it that
    /// were active (a theme's or a task's spans' time), and, for a period's band, how many events fell in its time
    /// (`events_during`), for the chat's chart; and what was done in it ([#ACTION]), for the chart to colour by.
    static final List<String> LEVEL_COLUMNS = List.of("id", "level", "parent", "theme", "theme_label", "day",
            "start", "end", "bar_label", "lane", "how", "events", "evidence", "start_event", "end_event", "made_of",
            "reason", "start_detail", "end_detail", "kind", "description", "active_minutes", "start_ref", "end_ref",
            "week", ACTION, DURING);
    /// The most ids a level's row lists of what it was made from; the rest are counted.
    static final int MADE_OF_LISTED = 50;
    /// The membership columns of `events.csv`: each event's finest spans (`span`: its activities), its task (`task`:
    /// a thematic span or run; `merged` in an older Stroom), its theme (`theme`), and the periods it fell in.
    static final List<String> MEMBERSHIP_COLUMNS = List.of("span", "task", "theme", "periods");
    /// The columns of `events.csv` of its own, its membership columns last; the fields kept with the events
    /// ([TimelineKeptFields]) follow them.
    static final List<String> EVENT_COLUMNS = Stream.concat(Stream.of("time", "source", "role", "kind", "host",
            "account", "process", "title", "object", "label", "StreamId", "EventId", "type", "classified_by"),
            MEMBERSHIP_COLUMNS.stream()).toList();
    /// The lane of a level's row in no theme.
    static final String NO_ACTIVITY = "(no theme)";
    /// The columns of `themes.csv`.
    static final List<String> ACTIVITY_COLUMNS = List.of("theme", "theme_label", "day", "start", "end",
            "active_minutes", "spans", "actions", "lanes", "evidence", "start_event", "end_event", "bar_label",
            "start_ref", "end_ref", "week");
    // The columns of spans.csv counted for how dense a view is: its lane and its source.
    private static final int SPAN_LANE = SPAN_COLUMNS.indexOf("lane");
    private static final int SPAN_SOURCE = SPAN_COLUMNS.indexOf("source");
    // What a level's row of an activity the model didn't name was described as.
    private static final String LABELLED_IN_CODE = "labelled in code";

    private TimelineTables() {
        // Static only.
    }

    /// Writes the tables.
    ///
    /// @param workspace The chat's workspace.
    /// @param folder    The timeline's folder.
    /// @param run       The run.
    /// @return The tables written.
    static Files write(final SessionWorkspace workspace, final String folder, final TimelineRun run) {
        final String sourceDoc = run.sources().size() == 1
                ? run.sources().getFirst().doc().getUuid()
                : null;
        final Characterised characterised = run.characterised();
        // Every table's rows are made before any is written, checking the call's stop as they are, so a stop
        // leaves the folder's tables as they were rather than some of this run's beside some of the last.
        final List<Runnable> writes = new ArrayList<>();
        final Map<String, String> labels = new LinkedHashMap<>();
        if (characterised != null) {
            characterised.activities().forEach(activity -> labels.put(activity.id(), activity.label()));
        }

        final List<List<String>> sessionRows = new ArrayList<>();
        for (final Session session : run.timeline().sessions()) {
            ToolDeadline.checkStop();
            final String activity = activityOf(characterised, session.id());
            sessionRows.add(List.of(session.id(), NullSafe.string(session.host()), NullSafe.string(session.process()),
                    iso(session.start()), iso(session.end()), minutes(session.activeMs()),
                    String.join("; ", session.titles().stream().limit(3).toList()), kinds(session.actionsByKind()),
                    NullSafe.string(session.startMark()), NullSafe.string(session.endMark()), session.endReason(),
                    activity, activity.isEmpty()
                            ? ""
                            : labels.getOrDefault(activity, activity)));
        }
        final WorkspacePath sessionsPath = path(folder, ActivityTimelineTool.SESSIONS_FILE);
        writes.add(() -> ToolTables.write(workspace, sessionsPath, List.of("session", "host", "process", "start", "end",
                "active_minutes", "titles", "actions", "start_mark", "end_mark", "ended_by", "theme",
                "theme_label"), sessionRows, sourceDoc));

        final List<List<String>> actionRows = new ArrayList<>();
        for (final Action action : run.built().actions()) {
            ToolDeadline.checkStop();
            final Event event = action.event();
            actionRows.add(List.of(iso(event.time()), NullSafe.string(event.host()), NullSafe.string(event.process()),
                    NullSafe.string(event.kind()), NullSafe.string(event.object()), run.eventLabels().label(event),
                    action.session() == 0
                            ? ""
                            : "s" + action.session(), action.by() == null
                            ? ""
                            : action.by().toString(), run.sourceName(event.source()),
                    NullSafe.string(event.streamId()), NullSafe.string(event.eventId()), TimelineTargets.ACTOR));
        }
        final List<TimelineTargets.Done> done = run.targets() == null
                ? List.of()
                : run.targets().read().events();
        for (final TimelineTargets.Done event : done) {
            actionRows.add(List.of(iso(event.time()), NullSafe.string(event.host()), "", event.label(),
                    NullSafe.string(event.object()), event.label(), "", "", event.name(),
                    NullSafe.string(event.streamId()), NullSafe.string(event.eventId()), TimelineTargets.TARGET));
        }
        final WorkspacePath actionsPath = path(folder, ActivityTimelineTool.ACTIONS_FILE);
        writes.add(() -> ToolTables.write(workspace, actionsPath,
                List.of("time", "host", "process", "kind", "object", "label", "session", "by",
                "source", "StreamId", "EventId", "role"), actionRows, sourceDoc));

        final Membership membership = Membership.of(run, characterised);
        final TimelineKeptFields.Kept keptFields = Objects.requireNonNullElse(run.keptFields(),
                TimelineKeptFields.Kept.NONE);
        final List<String> keptColumns = keptFields.columns();
        // A kept field an event holds several values of: its values joined in its cell, and counted in a column of
        // its own.
        final List<String> multiValued = keptColumns.stream().filter(run.read().multiValued()::contains).toList();
        final List<List<String>> eventRows = new ArrayList<>();
        for (final Event event : run.byId().values().stream()
                .sorted(Comparator.comparingLong(Event::time))
                .toList()) {
            ToolDeadline.checkStop();
            final Classified c = run.classification().byId().get(event.id());
            final List<String> eventRow = new ArrayList<>(List.of(iso(event.time()), run.sourceName(event.source()),
                    event.role().argName(),
                    NullSafe.string(event.kind()), NullSafe.string(event.host()), run.accountOf(event),
                    NullSafe.string(event.process()),
                    NullSafe.string(event.title()), NullSafe.string(event.object()), run.eventLabels().label(event),
                    NullSafe.string(event.streamId()), NullSafe.string(event.eventId()), c == null
                            ? ""
                            : NullSafe.string(c.type()), c == null
                            ? EventXmlClassifier.Route.ROLES.description()
                            : c.route().description()));
            eventRow.addAll(membership.of(event));
            if (!keptColumns.isEmpty()) {
                final List<String> kept = keptFields.of(event.source());
                final Map<String, String> values = run.read().extras().getOrDefault(event.id(), Map.of());
                for (final String column : keptColumns) {
                    eventRow.add(!kept.contains(column)
                            ? ""
                            : multiValued.contains(column)
                                    ? JoinedValues.join(run.read().values(event.id(), column))
                                    : NullSafe.string(values.get(column)));
                }
                for (final String column : multiValued) {
                    eventRow.add(kept.contains(column)
                            ? String.valueOf(run.read().values(event.id(), column).size())
                            : "");
                }
            }
            eventRows.add(eventRow);
        }
        final WorkspacePath eventsPath = path(folder, ActivityTimelineTool.EVENTS_FILE);
        final List<String> eventColumns = new ArrayList<>(EVENT_COLUMNS);
        eventColumns.addAll(keptColumns);
        multiValued.forEach(column -> eventColumns.add(column + TimelineKeptFields.COUNT_SUFFIX));
        writes.add(() -> ToolTables.write(workspace, eventsPath, eventColumns, eventRows, sourceDoc));

        final List<List<String>> dailyRows = new ArrayList<>();
        for (final Daily daily : run.built().combined().daily()) {
            dailyRows.add(List.of(daily.day().toString(), daily.host(), NullSafe.string(daily.process()),
                    minutes(daily.activeMs()), String.valueOf(daily.sessions())));
        }
        final WorkspacePath dailyPath = path(folder, ActivityTimelineTool.DAILY_FILE);
        writes.add(() -> ToolTables.write(workspace, dailyPath,
                List.of("day", "host", "process", "active_minutes", "sessions"),
                dailyRows, sourceDoc));

        final List<List<String>> windowRows = new ArrayList<>();
        for (final Window window : run.timeline().windows()) {
            windowRows.add(List.of(window.host(), NullSafe.string(window.process()), NullSafe.string(window.window()),
                    window.opened() == null
                            ? ""
                            : iso(window.opened()), window.closed() == null
                            ? ""
                            : iso(window.closed())));
        }
        final WorkspacePath windowsPath = path(folder, ActivityTimelineTool.WINDOWS_FILE);
        writes.add(() -> ToolTables.write(workspace, windowsPath,
                List.of("host", "process", "window", "opened", "closed"), windowRows,
                sourceDoc));

        final List<List<String>> qualityRows = new ArrayList<>();
        for (final Flag flag : run.built().combined().flags()) {
            qualityRows.add(List.of(flag.name().key(), String.valueOf(flag.count()), flag.name().description(),
                    String.join(" | ", flag.examples())));
        }
        // The silences that are outages, or couldn't be told apart, as notes beside the flags; the targeted ones
        // are findings.
        for (final TimelineSilences.Checked silence : NullSafe.list(run.silences())) {
            if (silence.kind() != TimelineSilences.Kind.TARGETED) {
                qualityRows.add(List.of(silence.kind() == TimelineSilences.Kind.OUTAGE
                        ? TimelineSilences.OUTAGE
                        : TimelineSessions.FlagName.SOURCE_SILENCE.key(), "1", silence.kind()
                        == TimelineSilences.Kind.OUTAGE
                        ? "a source silent on every host over a silence: an outage, not the person"
                        : "a silence not told apart from an outage", TimelineSilences.said(silence,
                        run.options())));
            }
        }
        final WorkspacePath qualityPath = path(folder, ActivityTimelineTool.QUALITY_FILE);
        writes.add(() -> ToolTables.write(workspace, qualityPath,
                List.of("flag", "count", "what", "examples"), qualityRows,
                sourceDoc));

        final List<List<String>> spanRows = new ArrayList<>();
        final Map<String, Event> byRef = byRef(run);
        for (final Span span : run.built().spans()) {
            ToolDeadline.checkStop();
            final String activity = activityOf(characterised, span);
            // Drawn in the lane chosen (by host unless the call chose otherwise), with the account it was by; by a
            // multi-valued field, in each of its values' lanes.
            for (final String lane : run.lanesOf(span)) {
                spanRows.add(List.of(span.id(), iso(span.start()), iso(span.end()), run.labelOf(span),
                        span.action(), lane, span.kind().key(), activity, activity.isEmpty()
                                ? ""
                                : labels.getOrDefault(activity, activity), NullSafe.string(span.host()),
                        span.sources(), String.valueOf(span.eventIds().size()), span.how(), span.mark(),
                        TimelineTargets.ACTOR, NullSafe.string(span.startEvent()), NullSafe.string(span.endEvent()),
                        run.accountOf(span), ref(span.startRef()), ref(span.endRef()), spanEdge(run, byRef, span,
                                true), spanEdge(run, byRef, span, false)));
            }
        }
        for (int i = 0; i < done.size(); i++) {
            final TimelineTargets.Done event = done.get(i);
            spanRows.add(List.of("t" + (i + 1), iso(event.time()), iso(event.time()), event.label(), event.label(),
                    event.lane(), TimelineTargets.TARGET, "", "", NullSafe.string(event.host()), event.lane(), "1",
                    TimelineTargets.LANE, "", TimelineTargets.TARGET, "", "", "", ref(event.streamId() == null
                            || event.eventId() == null
                            ? null
                            : event.streamId() + ":" + event.eventId()), "", event.label(), ""));
        }
        // Each period a span of its own, on its kind's lane (e.g. `remote session`), labelled by its description.
        for (final TimelinePeriods.Period period : NullSafe.list(run.periods())) {
            spanRows.add(List.of(period.id(), iso(period.start()), iso(period.end()), period.shown(),
                    periodAction(period), period.words(), PERIOD_KIND, "", "", String.join("; ", period.hosts()),
                    String.join("; ", period.sources()), String.valueOf(period.eventIds().size()), periodHow(period),
                    periodMark(period), TimelineTargets.ACTOR, NullSafe.string(period.startEvent()),
                    NullSafe.string(period.endEvent()), "", ref(periodRef(period, true)), ref(periodRef(period,
                            false)), periodLabel(run, period, true), periodLabel(run, period, false)));
        }
        final Map<String, List<Long>> duringPeriods = membership.periodEventTimes(run.byId().values());
        final List<List<String>> spanTable = withDuring(spanRows, 0, -1, -1, duringPeriods);
        final WorkspacePath spansPath = path(folder, ActivityTimelineTool.SPANS_FILE);
        writes.add(() -> ToolTables.write(workspace, spansPath, SPAN_COLUMNS, spanTable, sourceDoc));

        // The level-1 rows are cut where the chart's lanes are: at midnight in day lanes, at Monday's in week
        // lanes, nowhere in one continuous lane (combined, or by theme).
        // By host, the levels' themes a piece a host; themes.csv a theme's intervals across its hosts, uncut, so
        // its figures count a minute once.
        final Cut cut = Cut.of(run.lanes(), run.period());
        final List<ActivityRow> rolledUp = rolledUp(run, characterised, labels, cut.byHost()
                ? Cut.NONE
                : cut);
        final List<ActivityRow> levelPieces = cut.byHost()
                ? rolledUp(run, characterised, labels, cut)
                : rolledUp;
        final List<List<String>> activityRows = new ArrayList<>();
        for (final ActivityRow row : rolledUp) {
            ToolDeadline.checkStop();
            // A minor part's marker ends as it starts (gantt_chart and the dashboard's timeline chart both draw such
            // a row as a marker; the dashboard's leaves out a row with no end), with its own bar label; the
            // activity's label still names its lane and colour.
            activityRows.add(List.of(row.activity(), row.label(), row.day().toString(), iso(row.start()),
                    row.marker()
                            ? iso(row.start())
                            : iso(row.end()), row.marker()
                            ? ""
                            : minutes(row.activeMs()), String.join(" ", row.spans()),
                    TimelineSpans.typesText(row.actions()), String.join("; ", row.lanes()),
                    String.join("; ", row.evidence()), NullSafe.string(row.startEvent()),
                    NullSafe.string(row.endEvent()), row.barLabel(), ref(row.startRef()), row.marker()
                            ? ""
                            : ref(row.endRef()), TimelineWindow.week(row.start(), run.zone().zone())));
        }
        final WorkspacePath activitiesPath = path(folder, ActivityTimelineTool.THEMES_FILE);
        writes.add(() -> ToolTables.write(workspace, activitiesPath, ACTIVITY_COLUMNS, activityRows, sourceDoc));

        final List<List<String>> levelRows = characterised == null
                ? List.of()
                : withDuring(levelRows(run, levelPieces, membership, labels, cut), LEVEL_COLUMNS.indexOf("theme"),
                        LEVEL_COLUMNS.indexOf("start"), LEVEL_COLUMNS.indexOf("end"), duringPeriods);
        final WorkspacePath levelsPath = path(folder, ActivityTimelineTool.LEVELS_FILE);
        writes.add(() -> ToolTables.write(workspace, levelsPath, LEVEL_COLUMNS, levelRows, sourceDoc));

        final List<List<String>> periodRows = new ArrayList<>();
        for (final TimelinePeriods.Period period : NullSafe.list(run.periods())) {
            periodRows.add(List.of(period.id(), period.kind(), period.keyText(), iso(period.start()),
                    iso(period.end()), period.startSeen(), period.endSeen(), period.label(),
                    NullSafe.string(period.description()), period.words(), String.join("; ", period.hosts()),
                    String.join("; ", period.sources()), String.join(" ", period.refs()),
                    NullSafe.string(period.startEvent()), NullSafe.string(period.endEvent())));
        }
        final WorkspacePath periodsPath = path(folder, ActivityTimelineTool.PERIODS_FILE);
        writes.add(() -> ToolTables.write(workspace, periodsPath, PERIOD_COLUMNS, periodRows, sourceDoc));

        WorkspacePath itemsPath = null;
        if (characterised != null) {
            final List<List<String>> itemRows = new ArrayList<>();
            for (final ActivityCharacterisation.Item item : characterised.allItems()) {
                ToolDeadline.checkStop();
                final Placement placement = item.id().startsWith("s") && characterised.sessions()
                        .containsKey(item.id())
                        ? characterised.sessions().get(item.id())
                        : characterised.items().get(item.id());
                itemRows.add(List.of(item.id(), iso(item.time()), item.source(), NullSafe.string(item.host()),
                        item.session() == null
                                ? ""
                                : item.session().id(), placement == null
                                ? ""
                                : placement.activity(), placement == null
                                ? "not classified"
                                : NullSafe.string(placement.how()), placement == null
                                ? ""
                                : NullSafe.string(placement.confidence()), placement == null
                                ? ""
                                : NullSafe.string(placement.reason())));
            }
            final WorkspacePath items = path(folder, ActivityTimelineTool.THEME_ITEMS_FILE);
            itemsPath = items;
            writes.add(() -> ToolTables.write(workspace, items,
                    List.of("item", "time", "source", "host", "session", "theme",
                    "how", "confidence", "reason"), itemRows, sourceDoc));
        }
        // The targeted silences, as findings (indicators for an analyst to weigh), in the findings' columns; written
        // with none too, so a re-run's never leaves an earlier run's in the folder.
        final List<List<String>> findingRows = TimelineSilences.findings(run.silences(), run.entity(), run.skill(),
                TimelineCompleteness.reasons(run), run.options());
        final WorkspacePath findingsPath = path(folder, TimelineSilences.FILE);
        writes.add(() -> ToolTables.write(workspace, findingsPath, TimelineSilences.COLUMNS, findingRows,
                sourceDoc));
        ToolDeadline.checkStop();
        writes.forEach(Runnable::run);
        // How dense the levels chart is, as it draws levels.csv (themes.csv where it has no rows): its broadest
        // level's bars, in their days, weeks or themes' lanes (every level's rows by theme, a lane each; by host,
        // every level's rows' hosts).
        final boolean levelsDrawn = !levelRows.isEmpty();
        final List<List<String>> broadest = levelRows.stream()
                .filter(row -> String.valueOf(ThematicSpans.THEMES).equals(row.get(LEVEL_COLUMNS.indexOf("level"))))
                .toList();
        return new Files(sessionsPath, actionsPath, eventsPath, dailyPath, windowsPath, qualityPath, spansPath,
                activitiesPath, itemsPath, periodsPath, levelsPath, levelRows.size(), spanRows.size(),
                levelsDrawn
                        ? broadest.size()
                        : activityRows.size(),
                distinct(spanRows, SPAN_LANE), levelsDrawn
                        ? cut.byHost()
                                ? distinct(levelRows, LEVEL_COLUMNS.indexOf("lane"))
                                : distinct(broadest, LEVEL_COLUMNS.indexOf("day"))
                        : distinct(activityRows, 2), levelsDrawn
                        ? distinct(levelRows, LEVEL_COLUMNS.indexOf("theme_label"))
                        : distinct(activityRows, 1),
                distinct(spanRows, SPAN_SOURCE), levelsDrawn
                        ? distinct(broadest, LEVEL_COLUMNS.indexOf("week"))
                        : distinct(activityRows, ACTIVITY_COLUMNS.indexOf("week")),
                findingsPath, ThemeFigures.of(ACTIVITY_COLUMNS, activityRows, eventColumns, eventRows));
    }

    // What a level's row was made of, `;`-separated: at most MADE_OF_LISTED ids, the rest counted.
    private static String madeOf(final List<String> ids) {
        final List<String> listed = NullSafe.list(ids).stream().limit(MADE_OF_LISTED).toList();
        final int more = NullSafe.list(ids).size() - listed.size();
        return String.join("; ", listed) + (more > 0
                ? "; and " + more + " more"
                : "");
    }

    /// The activities rolled up from their spans, cut at midnight ([Cut#DAY]), as day lanes draw them.
    ///
    /// @param spans         The spans.
    /// @param characterised The characterisation.
    /// @param labels        Each activity's label.
    /// @param capMs         The idle cap.
    /// @param zone          The user's zone.
    /// @return The intervals, in time order.
    static List<ActivityRow> rollUp(final List<Span> spans,
                                    final Characterised characterised,
                                    final Map<String, String> labels,
                                    final long capMs,
                                    final ZoneId zone) {
        return rollUp(spans, characterised, labels, capMs, zone, Cut.DAY);
    }

    /// The activities rolled up from their spans: an activity's spans following each other within the idle cap,
    /// across sources and hosts, merge into one interval, keeping its spans and evidence; an interval over a cut
    /// (midnight, or Monday's, in the user's zone) is split at it, so a day's (or week's) row holds that day's.
    ///
    /// @param spans         The spans.
    /// @param characterised The characterisation.
    /// @param labels        Each activity's label.
    /// @param capMs         The idle cap.
    /// @param zone          The user's zone.
    /// @param cut           Where an interval is cut.
    /// @return The intervals, in time order.
    static List<ActivityRow> rollUp(final List<Span> spans,
                                    final Characterised characterised,
                                    final Map<String, String> labels,
                                    final long capMs,
                                    final ZoneId zone,
                                    final Cut cut) {
        final Map<String, List<Span>> byActivity = new LinkedHashMap<>();
        // By host, each activity's spans on each host (else source) apart, an interval of their own.
        final Map<List<String>, List<Span>> byPiece = new LinkedHashMap<>();
        for (final Span span : spans) {
            ToolDeadline.checkStop();
            final String activity = activityOf(characterised, span);
            // A session's pair (a logon to its logoff) holds the activities, so it isn't one's.
            if (activity.startsWith("a") && (span.kind() != Kind.PAIR || span.isItem())) {
                byActivity.computeIfAbsent(activity, a -> new ArrayList<>()).add(span);
                byPiece.computeIfAbsent(List.of(activity, cut.byHost()
                        ? NullSafe.string(span.lane())
                        : ""), a -> new ArrayList<>()).add(span);
            }
        }
        final Map<String, List<String>> evidence = new LinkedHashMap<>();
        characterised.activities().forEach(activity -> {
            final List<String> items = new ArrayList<>(activity.artifacts().stream().limit(3).toList());
            activity.applications().stream().limit(2).forEach(items::add);
            evidence.put(activity.id(), items);
        });
        final List<ActivityRow> rows = new ArrayList<>();
        byPiece.forEach((key, list) -> {
            final String activity = key.getFirst();
            list.sort(Comparator.comparingLong(Span::start));
            Interval current = null;
            for (final Span span : list) {
                if (current != null && span.start() - current.end <= capMs) {
                    current.add(span);
                } else {
                    if (current != null) {
                        rows.addAll(current.days(activity, labels, evidence, zone, cut));
                    }
                    current = new Interval(span);
                }
            }
            if (current != null) {
                rows.addAll(current.days(activity, labels, evidence, zone, cut));
            }
        });
        rows.addAll(minorMarkers(byActivity, characterised, labels, zone));
        rows.addAll(looseRows(byActivity.keySet(), characterised, labels, evidence, capMs, zone, cut));
        rows.sort(Comparator.comparingLong(ActivityRow::start).thenComparing(ActivityRow::activity));
        return rows;
    }

    // The rows of each activity made of loose items alone (messages, commands: in no span of it), so it has a bar
    // and a level-1 row as one of spans has, its runs' parent (found building eval case 115, 2026-11-27): its items
    // following each other within the idle cap make one interval, from the first's time to the last's, split at
    // the cut; its evidence the activity's, else its first items' text.
    private static List<ActivityRow> looseRows(final Set<String> withSpans,
                                               final Characterised characterised,
                                               final Map<String, String> labels,
                                               final Map<String, List<String>> evidence,
                                               final long capMs,
                                               final ZoneId zone,
                                               final Cut cut) {
        // By host, each activity's items on each host (else source) apart.
        final Map<List<String>, List<Item>> byActivity = new LinkedHashMap<>();
        for (final Item item : characterised.allItems()) {
            final Placement placement = characterised.items().get(item.id());
            if (placement != null && NullSafe.string(placement.activity()).startsWith("a")
                && !withSpans.contains(placement.activity())) {
                byActivity.computeIfAbsent(List.of(placement.activity(), cut.byHost()
                        ? itemLane(item)
                        : ""), a -> new ArrayList<>()).add(item);
            }
        }
        final List<ActivityRow> rows = new ArrayList<>();
        byActivity.forEach((key, items) -> {
            final String activity = key.getFirst();
            items.sort(Comparator.comparingLong(Item::time).thenComparing(Item::id));
            final List<String> shown = NullSafe.list(evidence.get(activity)).isEmpty()
                    ? items.stream().map(item -> ActivityCharacterisation.excerpt(item.text(), 60))
                    .filter(text -> !text.isBlank()).distinct().limit(3).toList()
                    : evidence.get(activity);
            List<Item> run = new ArrayList<>();
            for (final Item item : items) {
                if (!run.isEmpty() && item.time() - run.getLast().time() > capMs) {
                    rows.addAll(looseDays(activity, labels, shown, run, zone, cut));
                    run = new ArrayList<>();
                }
                run.add(item);
            }
            rows.addAll(looseDays(activity, labels, shown, run, zone, cut));
        });
        return rows;
    }

    // One interval of loose items, a row a day (or week) it covers, as the cut has it.
    private static List<ActivityRow> looseDays(final String activity,
                                               final Map<String, String> labels,
                                               final List<String> evidence,
                                               final List<Item> run,
                                               final ZoneId zone,
                                               final Cut cut) {
        final long start = run.getFirst().time();
        final long end = run.getLast().time();
        final String label = labels.getOrDefault(activity, activity);
        final List<ActivityRow> rows = new ArrayList<>();
        long from = start;
        do {
            final LocalDate day = Instant.ofEpochMilli(from).atZone(zone).toLocalDate();
            final long to = Math.min(end, cut.next(from, zone));
            final long dayFrom = from;
            final List<String> lanes = run.stream()
                    .filter(item -> item.time() >= dayFrom && item.time() <= to)
                    .map(TimelineTables::itemLane)
                    .distinct()
                    .toList();
            rows.add(new ActivityRow(activity, label, day, from, to, to - from, List.of(), Map.of(), lanes,
                    evidence, null, null, label, false, null, null));
            from = to;
        } while (from < end);
        return rows;
    }

    // An item's lane: its host, else its source.
    private static String itemLane(final Item item) {
        return NullSafe.nonBlankStringElse(item.host(), NullSafe.string(item.source()));
    }

    // A marker for each span of an activity's minor part ([Activity#minorParts()]), where it happened, named
    // "<artifact>, in <activity>", so what doesn't shape the activity's name stays in view on its chart (asked for by
    // the user, 2026-11-26; seen in chat 197: a 6-second archive inside seven hours of build work, its bar too short
    // to be drawn). A span is a part's where its label names the part's artifact.
    private static List<ActivityRow> minorMarkers(final Map<String, List<Span>> byActivity,
                                                  final Characterised characterised,
                                                  final Map<String, String> labels,
                                                  final ZoneId zone) {
        final List<ActivityRow> markers = new ArrayList<>();
        for (final Activity activity : characterised.activities()) {
            final List<Span> spans = byActivity.getOrDefault(activity.id(), List.of());
            // One marker a span, for its largest minor part (the parts come the largest first).
            final Set<String> marked = new HashSet<>();
            for (final Part part : activity.minorParts()) {
                final String artifact = part.artifact().toLowerCase(Locale.ROOT);
                for (final Span span : spans) {
                    if (!NullSafe.string(span.label()).toLowerCase(Locale.ROOT).contains(artifact)
                        || !marked.add(span.id())) {
                        continue;
                    }
                    final String label = labels.getOrDefault(activity.id(), activity.label());
                    markers.add(new ActivityRow(activity.id(), label,
                            Instant.ofEpochMilli(span.start()).atZone(zone).toLocalDate(), span.start(), span.end(),
                            span.end() - span.start(), List.of(span.id()), span.types(),
                            List.of(NullSafe.string(span.lane())), List.of(part.artifact()), span.startEvent(),
                            span.endEvent(), part.artifact() + ", in " + label, true, span.startRef(), null));
                }
            }
        }
        return markers;
    }

    /// @param characterised The characterisation, or null.
    /// @param span          A span.
    /// @return Its activity: an item's placement for a span placed as an item (by its item id, never a session's),
    /// else its session's; empty for none.
    static String activityOf(final Characterised characterised, final Span span) {
        if (!span.isItem()) {
            return activityOf(characterised, span.id());
        }
        if (characterised == null) {
            return "";
        }
        final Placement placement = characterised.items().get(span.itemId());
        return placement == null
                ? ""
                : placement.activity();
    }

    private static String activityOf(final Characterised characterised, final String id) {
        if (characterised == null) {
            return "";
        }
        final Placement placement = characterised.sessions().get(id);
        return placement == null
                ? ""
                : placement.activity();
    }

    // Every level's rows of the levels view: the themes and period bands (1), the tasks (thematic spans and
    // runs, 2), the activities (the finest spans and the runs' events, 3), each naming its parent and how many
    // events it holds (as its events dialog lists them, [SpanEvents]); each within its parent, of its parent's
    // theme, and cut where the themes are (an activity crossing midnight in day rows a piece each day, decided by the
    // user 2026-11-30), as the invariants audit of 2026-11-30 found they weren't ([TimelineInvariants]).
    private static List<List<String>> levelRows(final TimelineRun run,
                                                final List<ActivityRow> rolledUp,
                                                final Membership membership,
                                                final Map<String, String> labels,
                                                final Cut cut) {
        final ZoneId zone = run.zone().zone();
        final Map<String, Span> spansById = new HashMap<>();
        run.built().spans().forEach(span -> spansById.put(span.id(), span));
        final Map<String, Event> byRef = byRef(run);
        // The model's reason for each activity's name, where it gave one.
        final Map<String, String> reasons = new HashMap<>();
        NullSafe.list(NullSafe.get(run.characterised(), Characterised::activities)).forEach(activity ->
                NullSafe.consume(activity.reason(), reason -> reasons.put(activity.id(), reason)));
        // The action the model picked for each theme it named, which its every piece takes (decided by the user
        // 2026-11-30); a theme code labelled keeps its pieces' commonest.
        final Map<String, String> picked = pickedActions(run.characterised());
        final Pieces pieces = Pieces.of(rolledUp, cut.byHost());
        // Each theme's events, as events.csv's theme column has them, for its pieces' counts.
        final Map<String, List<Event>> themeEvents = membership.themeEvents(run.byId().values());
        final List<List<String>> rows = new ArrayList<>();
        // Each task's parts (one, unless it is in no theme and crosses a cut), in time order, for its children.
        final Map<String, List<UnitPart>> parts = new HashMap<>();
        // Each piece's label made from its own events, as an activity's bar is, for a piece with no children.
        final Map<String, String> ownLabels = new HashMap<>();
        for (final ActivityRow row : rolledUp) {
            ToolDeadline.checkStop();
            if (!row.marker() && !row.activity().startsWith("pr") && !row.spans().isEmpty()) {
                NullSafe.consume(run.eventLabels().span(row.spans().stream().map(spansById::get)
                        .filter(Objects::nonNull).flatMap(span -> span.eventIds().stream())
                        .map(id -> run.byId().get(id)).filter(Objects::nonNull).toList()), label ->
                        ownLabels.put(pieces.idOf(row), label));
            }
            // A period's its start and end events; a minor part's marker its span's; a theme's piece its theme's
            // events in its time (the theme's own, its loose items' too, not another's in its spans), as its
            // events dialog lists them (found in the invariants audit of 2026-11-30: a piece counted every event
            // of each span touching it, a span crossing midnight whole in both).
            final int events = row.activity().startsWith("pr")
                    ? NullSafe.list(run.periods()).stream().filter(period -> period.id().equals(row.activity()))
                    .mapToInt(period -> period.eventIds().size()).sum()
                    : row.marker()
                            ? row.spans().stream().map(spansById::get).filter(Objects::nonNull)
                            .mapToInt(span -> span.eventIds().size()).sum()
                            : (int) NullSafe.list(themeEvents.get(row.activity())).stream()
                            .filter(event -> pieces.holds(row, event.time()) && (!cut.byHost()
                                                                                 || Pieces.laneOf(row).equals(
                                    eventLane(run, event))))
                            .count();
            // Each piece an id of its own; a minor part's marker under the piece it is in, so it is coloured as
            // its activity.
            rows.add(List.of(pieces.idOf(row), String.valueOf(ThematicSpans.THEMES), row.marker()
                            ? pieces.covering(row.activity(), Pieces.laneOf(row), row.start())
                            : "", row.activity(), row.label(),
                    row.day().toString(), iso(row.start()), row.marker()
                            ? iso(row.start())
                            : iso(row.end()), row.barLabel(), String.join("; ", row.lanes()),
                    row.activity().startsWith("pr")
                            ? "period"
                            : cut.byHost() && !row.marker()
                                    ? BY_HOST_HOW
                                    : "characterisation", String.valueOf(events), String.join("; ",
                            row.evidence()),
                    NullSafe.string(row.startEvent()), NullSafe.string(row.endEvent()), madeOf(row.spans()),
                    NullSafe.string(reasons.get(row.activity())), rowLabel(run, byRef, row, membership, spansById,
                            true),
                    row.marker()
                            ? ""
                            : rowLabel(run, byRef, row, membership, spansById, false), row.marker()
                            ? "minor part"
                            : row.activity().startsWith("pr")
                                    ? "period"
                                    : "theme", described(reasons.get(row.activity()), row.activity()
                            .startsWith("pr")
                            ? "period"
                            : run.characterised() == null || run.characterised().isNamed(row.activity())
                                    ? "characterisation"
                                    : LABELLED_IN_CODE), row.marker()
                            ? ""
                            : minutes(row.activeMs()), ref(row.startRef()), row.marker()
                            ? ""
                            : ref(row.endRef()), TimelineWindow.week(row.start(), zone),
                    picked.containsKey(row.activity())
                            ? picked.get(row.activity())
                            : leadAction(run, row.activity().startsWith("pr")
                                    ? NullSafe.list(run.periods()).stream().filter(period -> period.id()
                                    .equals(row.activity())).flatMap(period -> period.eventIds().stream()).toList()
                                    : row.spans().stream().map(spansById::get).filter(Objects::nonNull)
                                    .flatMap(span -> span.eventIds().stream()).toList())));
        }
        for (final ThematicSpans.Unit unit : membership.units()) {
            final String activity = NullSafe.string(unit.activity());
            final String label = activity.isEmpty()
                    ? NO_ACTIVITY
                    : labels.getOrDefault(activity, activity);
            final List<String> evidence = ThematicSpans.Unit.RUN.equals(unit.kind())
                    ? unit.eventIds().stream().limit(3).map(id -> run.byId().get(id)).filter(Objects::nonNull)
                    .map(Event::ref).toList()
                    : unit.spans().stream().limit(3).map(spansById::get).filter(Objects::nonNull)
                    .map(Span::shownLabel).toList();
            // Within its theme's piece: a span of it crossing the piece's cut (midnight, in day rows) is cut there.
            final String parent = pieces.covering(activity, unit.lane(), unit.start());
            final ActivityRow piece = activity.isEmpty()
                    ? null
                    : pieces.piece(parent);
            final long start = piece == null
                    ? unit.start()
                    : Math.max(unit.start(), piece.start());
            final long end = piece == null || Math.min(unit.end(), piece.end()) < start
                    ? unit.end()
                    : Math.min(unit.end(), piece.end());
            final String action = NullSafe.isBlankString(unit.action())
                    ? leadAction(run, membership.eventsOf(unit))
                    : unit.action();
            final List<String> eventIds = membership.eventsOf(unit);
            // Cut where the themes' rows are (at midnight in day rows, at Monday's in week rows) where it is in no
            // theme, so no piece of it is held by another day's row: a part each (`t5`, `t5_2`), each holding its
            // events in its time, as its events dialog lists them (the headless round of 2026-11-30: a task in no
            // theme over midnight was one row holding both days' pieces of its activities). Within its theme's piece
            // it is one part.
            long from = start;
            int number = 1;
            do {
                final long to = activity.isEmpty()
                        ? Math.min(end, cut.next(from, zone))
                        : end;
                final boolean first = number == 1;
                final boolean last = to == end;
                final long partFrom = from;
                final String id = first
                        ? unit.id()
                        : unit.id() + "_" + number;
                parts.computeIfAbsent(unit.id(), u -> new ArrayList<>()).add(new UnitPart(id, partFrom));
                final int events = first && last
                        ? eventIds.size()
                        : (int) eventIds.stream().map(eventId -> run.byId().get(eventId)).filter(Objects::nonNull)
                                .filter(event -> SpanEvents.inPiece(event.time(), partFrom, to, !last))
                                .count();
                // What it was made of: its spans, or a run's events; and the model's reason, where it described it.
                rows.add(List.of(id, String.valueOf(ThematicSpans.MERGED), parent, activity, label,
                        day(from, zone), iso(from), iso(to), unit.label(), unit.lane(),
                        unit.how(), String.valueOf(events), String.join("; ", evidence), "",
                        "", madeOf(ThematicSpans.Unit.RUN.equals(unit.kind())
                                ? unit.eventIds().stream().map(eventId -> run.byId().get(eventId))
                                .filter(Objects::nonNull).map(Event::ref).toList()
                                : unit.spans()), unit.reason(), first
                                ? unitLabel(unit, run, byRef, spansById, true)
                                : "", last
                                ? unitLabel(unit, run, byRef, spansById, false)
                                : "", ThematicSpans.Unit.RUN.equals(unit.kind())
                                ? "run"
                                : "task", described(unit.reason(), unit.how()),
                        ThematicSpans.Unit.RUN.equals(unit.kind())
                                ? ""
                                : minutes(Interval.covered(unit.spans().stream().map(spansById::get)
                                        .filter(Objects::nonNull).toList(), from, to)),
                        first
                                ? ref(unitRef(unit, run, spansById, true))
                                : "", last
                                ? ref(unitRef(unit, run, spansById, false))
                                : "", TimelineWindow.week(from, zone), action));
                from = to;
                number++;
            } while (from < end);
        }
        for (final Span span : run.built().spans()) {
            ToolDeadline.checkStop();
            if (!ThematicSpans.isFinest(span)) {
                continue;
            }
            final String activity = membership.activityOf(span);
            final String unit = membership.unitOf(span);
            final String madeOf = madeOf(span.eventIds().stream().map(id -> run.byId().get(id))
                    .filter(Objects::nonNull).map(Event::ref).toList());
            final String action = leadAction(run, span.eventIds());
            // Cut where its theme is (at midnight in day rows, at Monday's in week rows), a piece each (`s12`,
            // `s12_2`), each holding the span's events; its first piece under its task, the rest under their
            // theme's piece (under a task in no theme, its part in their time).
            long from = span.start();
            int number = 1;
            do {
                final long to = Math.min(span.end(), cut.next(from, zone));
                final boolean first = number == 1;
                final boolean last = to == span.end();
                final String parent = !unit.isEmpty() && (first || activity.isEmpty())
                        ? partCovering(parts, unit, from)
                        : pieces.covering(activity, span.lane(), from);
                rows.add(List.of(first
                                ? span.id()
                                : span.id() + "_" + number, String.valueOf(ThematicSpans.FINEST), parent, activity,
                        activity.isEmpty()
                                ? NO_ACTIVITY
                                : labels.getOrDefault(activity, activity), day(from, zone), iso(from), iso(to),
                        span.shownLabel(), span.lane(), span.how(), String.valueOf(span.eventIds().size()), "",
                        first
                                ? NullSafe.string(span.startEvent())
                                : "", last
                                ? NullSafe.string(span.endEvent())
                                : "", madeOf, "", first
                                ? spanEdge(run, byRef, span, true)
                                : "", last
                                ? spanEdge(run, byRef, span, false)
                                : "", kindWords(span.kind()), described(null, span.how()), "", first
                                ? ref(span.startRef())
                                : "", last
                                ? ref(span.endRef())
                                : "", TimelineWindow.week(from, zone), action));
                from = to;
                number++;
            } while (from < span.end());
        }
        for (final ThematicSpans.Unit unit : membership.units()) {
            if (!ThematicSpans.Unit.RUN.equals(unit.kind())) {
                continue;
            }
            final String activity = NullSafe.string(unit.activity());
            for (final String id : unit.eventIds()) {
                final Event event = run.byId().get(id);
                if (event == null) {
                    continue;
                }
                rows.add(List.of(event.ref(), String.valueOf(ThematicSpans.FINEST), partCovering(parts,
                                unit.id(), event.time()), activity,
                        activity.isEmpty()
                                ? NO_ACTIVITY
                                : labels.getOrDefault(activity, activity), day(event.time(), zone),
                        iso(event.time()), iso(event.time()), run.eventLabels().label(event),
                        NullSafe.nonBlankStringElse(event.host(), run.sourceName(event.source())),
                        "event of the run", "1", event.ref(),
                        NullSafe.string(event.kind()), "", "", "", run.eventLabels().label(event), "", "event",
                        described(null, "event of the run"), "",
                        ref(event.streamRef()), "", TimelineWindow.week(event.time(), zone),
                        NullSafe.string(run.eventLabels().action(event))));
            }
        }
        final Characterised characterised = run.characterised();
        final Predicate<String> codeLabelled = theme -> characterised != null && !characterised.isNamed(theme);
        final List<List<String>> labelled = new ArrayList<>(piecesLabelled(rows, codeLabelled, ownLabels::get));
        labelled.sort(Comparator.comparing((List<String> row) -> row.get(1)).thenComparing(row -> row.get(6)));
        return labelled;
    }

    // The id of a task's part holding a time: the last starting at or before it (an instant at a cut is the later
    // part's), else its first; the task's own id where it has no parts.
    private static String partCovering(final Map<String, List<UnitPart>> parts, final String unit, final long time) {
        final List<UnitPart> its = parts.get(unit);
        if (NullSafe.isEmptyCollection(its)) {
            return unit;
        }
        String covering = its.getFirst().id();
        for (final UnitPart part : its) {
            if (part.start() <= time) {
                covering = part.id();
            }
        }
        return covering;
    }

    /// @param run   The run.
    /// @param event One of its events.
    /// @return Its lane by host: its host, else its source's name, as a span's ([TimelineSpans#lane]) and as
    /// events.csv's host and source columns give it.
    static String eventLane(final TimelineRun run, final Event event) {
        return NullSafe.nonBlankStringElse(event.host(), run.sourceName(event.source()));
    }

    // The action the model picked for each theme it named (by the theme's id), with its name; none for a theme it
    // didn't name (labelled in code), or with no pick of the actions offered.
    private static Map<String, String> pickedActions(final Characterised characterised) {
        final Map<String, String> picked = new HashMap<>();
        if (characterised != null) {
            NullSafe.list(characterised.activities()).forEach(activity -> {
                if (NullSafe.isNonBlankString(activity.action()) && characterised.isNamed(activity.id())) {
                    picked.put(activity.id(), activity.action());
                }
            });
        }
        return picked;
    }

    // The commonest action of some events, by their ids, as their labels show it ([EventLabels#leadAction]); empty
    // for none known.
    private static String leadAction(final TimelineRun run, final List<String> eventIds) {
        return NullSafe.string(run.eventLabels().leadAction(NullSafe.list(eventIds).stream()
                .map(id -> run.byId().get(id)).filter(Objects::nonNull).toList()));
    }

    /// Labels each piece of a theme drawn in pieces (a bar a day, or between gaps past the idle cap: `a1`, `a1_2`)
    /// that code labelled by its own children, as its tooltip's Contains lists them (the levels rows naming it as
    /// their parent, the most events first), within the label budget ([CodeLabels#listed]), rather than by the whole
    /// theme's (decided by the user 2026-11-29); a piece with no children by its own events, as an activity's bar is
    /// ([EventLabels#span(List)]: their commonest actions and thing, and how many there are), not the whole theme's
    /// list its tooltip doesn't show (decided by the user 2026-11-29). A theme the model or the analyst named keeps its
    /// name on every piece; one drawn in a single piece keeps its label, as does a piece with neither children nor
    /// events of its own.
    ///
    /// @param rows         The levels table's rows ([#LEVEL_COLUMNS]).
    /// @param codeLabelled True for a theme's id whose label code gave it.
    /// @param ownLabel     A piece's label made from its own events, by its id; null for none.
    /// @return The rows, in the same order, with those pieces' bar labels replaced.
    static List<List<String>> piecesLabelled(final List<List<String>> rows,
                                             final Predicate<String> codeLabelled,
                                             final Function<String, String> ownLabel) {
        final int idAt = LEVEL_COLUMNS.indexOf("id");
        final int levelAt = LEVEL_COLUMNS.indexOf("level");
        final int parentAt = LEVEL_COLUMNS.indexOf("parent");
        final int themeAt = LEVEL_COLUMNS.indexOf("theme");
        final int labelAt = LEVEL_COLUMNS.indexOf("bar_label");
        final int eventsAt = LEVEL_COLUMNS.indexOf("events");
        final String broadest = String.valueOf(ThematicSpans.THEMES);
        // Each code-labelled theme's pieces, and each piece's children.
        final Map<String, Integer> piecesOf = new HashMap<>();
        final Set<String> pieces = new HashSet<>();
        for (final List<String> row : rows) {
            final String theme = row.get(themeAt);
            if (broadest.equals(row.get(levelAt)) && NullSafe.isNonBlankString(theme) && codeLabelled.test(theme)) {
                piecesOf.merge(theme, 1, Integer::sum);
                pieces.add(row.get(idAt));
            }
        }
        final Map<String, List<List<String>>> children = new HashMap<>();
        for (final List<String> row : rows) {
            if (!broadest.equals(row.get(levelAt)) && pieces.contains(row.get(parentAt))) {
                children.computeIfAbsent(row.get(parentAt), parent -> new ArrayList<>()).add(row);
            }
        }
        final List<List<String>> out = new ArrayList<>();
        for (final List<String> row : rows) {
            if (!broadest.equals(row.get(levelAt)) || !pieces.contains(row.get(idAt))
                || piecesOf.getOrDefault(row.get(themeAt), 0) < 2) {
                out.add(row);
                continue;
            }
            final List<List<String>> its = children.get(row.get(idAt));
            final String label = its == null
                    ? NullSafe.string(ownLabel.apply(row.get(idAt)))
                    : CodeLabels.listed(its.stream()
                            .sorted(Comparator.comparingInt((List<String> child) -> count(child.get(eventsAt)))
                                    .reversed())
                            .map(child -> child.get(labelAt))
                            .toList());
            if (label.isEmpty()) {
                out.add(row);
            } else {
                final List<String> relabelled = new ArrayList<>(row);
                relabelled.set(labelAt, label);
                out.add(List.copyOf(relabelled));
            }
        }
        return out;
    }

    /// Adds the [#DURING] column to a table's rows: for a period's row, how many events fell in its time (in a
    /// piece of it drawn a day at a time, in the piece's), as its bar's events table lists them ([SpanEvents]: the
    /// events naming it in their periods); empty for any other row.
    ///
    /// @param rows    The rows, each without the column.
    /// @param idAt    The column holding the period's id.
    /// @param startAt The column of a row's start, or -1 to count all of the period's events.
    /// @param endAt   The column of a row's end, or -1 likewise.
    /// @param during  Each period's events' times, by its id ([Membership#periodEventTimes]).
    /// @return The rows, in the same order, with the column last.
    static List<List<String>> withDuring(final List<List<String>> rows,
                                         final int idAt,
                                         final int startAt,
                                         final int endAt,
                                         final Map<String, List<Long>> during) {
        final List<List<String>> out = new ArrayList<>(rows.size());
        for (final List<String> row : rows) {
            final List<Long> times = during.get(row.get(idAt));
            String count = "";
            if (times != null) {
                final Long from = startAt < 0
                        ? null
                        : millis(row.get(startAt));
                final Long to = endAt < 0
                        ? null
                        : millis(row.get(endAt));
                // An instant at a cut is the later piece's, as its events table lists it.
                final boolean endShared = to != null && rows.stream()
                        .anyMatch(other -> other != row && other.get(idAt).equals(row.get(idAt))
                                           && to.equals(millis(other.get(startAt))));
                count = String.valueOf(times.stream()
                        .filter(time -> from == null || to == null
                                ? (from == null || time >= from) && (to == null || time <= to)
                                : SpanEvents.inPiece(time, from, to, endShared))
                        .count());
            }
            final List<String> withCount = new ArrayList<>(row);
            withCount.add(count);
            out.add(List.copyOf(withCount));
        }
        return out;
    }

    // A time as a table holds it, in milliseconds; null for none that reads.
    private static Long millis(final String time) {
        try {
            return Instant.parse(NullSafe.trim(time)).toEpochMilli();
        } catch (final DateTimeParseException e) {
            return null;
        }
    }

    // A count as a table holds it; 0 for none, or none that reads.
    private static int count(final String text) {
        try {
            return Integer.parseInt(NullSafe.trim(text));
        } catch (final NumberFormatException e) {
            return 0;
        }
    }

    // An event in Stroom as a table holds it: `StreamId:EventId`, or empty where it has none (or none that reads).
    private static String ref(final String ref) {
        final MermaidGantt.Ref read = MermaidGantt.Ref.parse(ref);
        return read == null
                ? ""
                : read.text();
    }

    // The event in Stroom a period starts (or ends) at: of its evidence, the first (its start's) where its start was
    // seen, the last (its end's) where its end was; null where it wasn't, or the event has none.
    private static String periodRef(final TimelinePeriods.Period period, final boolean start) {
        if (period.refs().isEmpty() || (start
                ? period.startEvent()
                : period.endEvent()) == null) {
            return null;
        }
        return start
                ? period.refs().getFirst()
                : period.refs().getLast();
    }

    // The event in Stroom a thematic span or run starts (or ends) at: a run's first (or last) event's, a thematic
    // span's of the span starting (or ending) it; null for none.
    private static String unitRef(final ThematicSpans.Unit unit,
                                  final TimelineRun run,
                                  final Map<String, Span> spansById,
                                  final boolean start) {
        if (ThematicSpans.Unit.RUN.equals(unit.kind())) {
            final List<Event> events = unit.eventIds().stream().map(id -> run.byId().get(id))
                    .filter(Objects::nonNull).sorted(Comparator.comparingLong(Event::time)).toList();
            return events.isEmpty()
                    ? null
                    : (start
                            ? events.getFirst()
                            : events.getLast()).streamRef();
        }
        return Interval.refAt(unit.spans().stream().map(spansById::get).filter(Objects::nonNull).toList(), start
                ? unit.start()
                : unit.end(), start);
    }

    // The label of the event a row of the activities level starts (or ends) at ([EventLabels]): a period's start
    // (or end) event's where it was seen, else that of the first (or last) event of the span, or of the run placed
    // in its activity, starting (or ending) the row; empty for none (a row cut at midnight starts at no event).
    private static String rowLabel(final TimelineRun run,
                                   final Map<String, Event> byRef,
                                   final ActivityRow row,
                                   final Membership membership,
                                   final Map<String, Span> spansById,
                                   final boolean start) {
        if (row.activity().startsWith("pr")) {
            return NullSafe.list(run.periods()).stream()
                    .filter(period -> period.id().equals(row.activity()))
                    .findFirst()
                    .map(period -> periodLabel(run, period, start))
                    .orElse("");
        }
        final long time = start
                ? row.start()
                : row.end();
        final String label = labelAt(run, byRef, row.spans().stream().map(spansById::get).filter(Objects::nonNull)
                .toList(), time, start);
        if (!label.isEmpty()) {
            return label;
        }
        return membership.units().stream()
                .filter(unit -> ThematicSpans.Unit.RUN.equals(unit.kind())
                                && row.activity().equals(unit.activity())
                                && (start
                        ? unit.start()
                        : unit.end()) == time)
                .map(unit -> edgeLabel(run, unit.eventIds(), start))
                .filter(found -> !found.isEmpty())
                .findFirst()
                .orElse("");
    }

    // The label of the event a thematic span or run starts (or ends) at: a run's first (or last) event's, a thematic
    // span's of the span starting (or ending) it; empty for none.
    private static String unitLabel(final ThematicSpans.Unit unit,
                                    final TimelineRun run,
                                    final Map<String, Event> byRef,
                                    final Map<String, Span> spansById,
                                    final boolean start) {
        if (ThematicSpans.Unit.RUN.equals(unit.kind())) {
            return edgeLabel(run, unit.eventIds(), start);
        }
        return labelAt(run, byRef, unit.spans().stream().map(spansById::get).filter(Objects::nonNull).toList(), start
                ? unit.start()
                : unit.end(), start);
    }

    // The label of the event a period starts (or ends) at, of its evidence the first (or last), where its start (or
    // end) was seen; empty where it wasn't.
    private static String periodLabel(final TimelineRun run,
                                      final TimelinePeriods.Period period,
                                      final boolean start) {
        if ((start
                ? period.startEvent()
                : period.endEvent()) == null) {
            return "";
        }
        return edgeLabel(run, period.eventIds(), start);
    }

    // The label of the event the spans starting (or ending) at a time start (or end) at; empty for none.
    private static String labelAt(final TimelineRun run,
                                  final Map<String, Event> byRef,
                                  final List<Span> spans,
                                  final long time,
                                  final boolean start) {
        for (final Span span : spans) {
            if ((start
                    ? span.start()
                    : span.end()) == time) {
                final String label = spanEdge(run, byRef, span, start);
                if (!label.isEmpty()) {
                    return label;
                }
            }
        }
        return "";
    }

    // The timeline's events by their event in Stroom (`StreamId:EventId`), for a span's edges.
    private static Map<String, Event> byRef(final TimelineRun run) {
        final Map<String, Event> out = new HashMap<>();
        run.byId().values().forEach(event -> NullSafe.consume(event.streamRef(), ref -> out.putIfAbsent(ref,
                event)));
        return out;
    }

    // The label of the event a span starts (or ends) at, its start (or end) ref's: an activity span ends at the event
    // after its own (e.g. a screen lock, or the next application's), not its own last one (the headless checks of
    // 2026-11-29); else its first (or last) event's; empty for none known.
    private static String spanEdge(final TimelineRun run,
                                   final Map<String, Event> byRef,
                                   final Span span,
                                   final boolean start) {
        final String ref = start
                ? span.startRef()
                : span.endRef();
        final Event at = ref == null
                ? null
                : byRef.get(ref);
        if (at != null) {
            return NullSafe.string(run.eventLabels().label(at));
        }
        return edgeLabel(run, span.eventIds(), start);
    }

    // The label of the first (or last) in time of some events; empty for none known.
    private static String edgeLabel(final TimelineRun run, final List<String> eventIds, final boolean first) {
        final List<Event> events = NullSafe.list(eventIds).stream().map(id -> run.byId().get(id))
                .filter(Objects::nonNull).sorted(Comparator.comparingLong(Event::time)).toList();
        if (events.isEmpty()) {
            return "";
        }
        return NullSafe.string(run.eventLabels().label(first
                ? events.getFirst()
                : events.getLast()));
    }

    // A span's kind as a level's row says it, for the chat to colour it by.
    private static String kindWords(final Kind kind) {
        return switch (kind) {
            case FOCUS -> "focus session";
            case PAIR -> "pair";
            case ACTIVITY -> "activity period";
            case KEY -> "key span";
        };
    }

    /// @param reason The model's reason for a row's description, or null or empty for none.
    /// @param how    How its members were chosen, as the `how` column says it.
    /// @return What the row is, in plain words, for its bar's tooltip in the chat: the model's reason where it gave
    /// one, else how it was made, e.g. `Grouped in code: spans sharing pull request` for `code: sharing pull
    /// request` (asked for by the user, 2026-11-28: the tooltip read "About: code: sharing pull request").
    static String described(final String reason, final String how) {
        if (NullSafe.isNonBlankString(reason)) {
            return reason.strip();
        }
        final String text = NullSafe.string(how).strip();
        final String run = "code: a run by ";
        final String cap = " within the idle cap";
        if (text.startsWith("code: sharing ")) {
            return "Grouped in code: spans sharing " + text.substring("code: sharing ".length());
        } else if (text.startsWith(run) && text.endsWith(cap)) {
            return "Grouped in code: events by " + text.substring(run.length(), text.length() - cap.length())
                   + ", each within the idle cap of the one before";
        } else if (text.equals("code: every event of the run has one text signature")) {
            return "Grouped in code: every event of the run has the same text pattern";
        } else if (text.startsWith("model (") && text.contains("): ")) {
            final int close = text.indexOf("): ");
            return "Grouped by the model (" + text.substring("model (".length(), close) + " confidence): "
                   + text.substring(close + 3);
        } else if (text.startsWith("pair ") && text.contains(" to ") && text.endsWith(")")
                   && text.lastIndexOf(" (") > text.indexOf(" to ")) {
            final int open = text.lastIndexOf(" (");
            final String origin = text.substring(open + 2, text.length() - 1);
            return "From " + text.substring("pair ".length(), open) + ", a pair "
                   + switch (origin) {
                case "schema" -> "the event schema defines";
                case "inferred" -> "inferred from the events";
                case "skill" -> "the timeline skill holds";
                case "call" -> "the call gave";
                default -> "from " + origin;
            };
        }
        return switch (text) {
            case "by: activity" -> "Actions in one place, none further apart than the idle cap";
            case "focus" -> "A window in focus";
            case "characterisation" -> "Named by the model from its events";
            case LABELLED_IN_CODE -> "Labelled in code from what it holds (the model named none)";
            case "period" -> "A period, from its start event to its end";
            case "event of the run" -> "One event of the run";
            default -> text;
        };
    }

    // The themes rolled up from their spans, cut as given, with the periods as bands beside them, a lane and colour
    // for each kind; none without a characterisation.
    private static List<ActivityRow> rolledUp(final TimelineRun run,
                                              final Characterised characterised,
                                              final Map<String, String> labels,
                                              final Cut cut) {
        if (characterised == null) {
            return new ArrayList<>();
        }
        final List<ActivityRow> rows = new ArrayList<>(rollUp(run.built().spans(), characterised, labels,
                run.capMs(), run.zone().zone(), cut));
        rows.addAll(periodRows(NullSafe.list(run.periods()), run.zone().zone(), cut));
        rows.sort(Comparator.comparingLong(ActivityRow::start).thenComparing(ActivityRow::activity));
        return rows;
    }

    private static String day(final long ms, final ZoneId zone) {
        return Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toString();
    }

    /// The periods as rows of the activities' table: a band each, split at the cut in the user's zone as the
    /// activities are, its lane and colour its kind's words, its bar labelled by its description.
    ///
    /// @param periods The periods.
    /// @param zone    The user's zone.
    /// @param cut     Where a band is cut.
    /// @return Their rows, in time order.
    static List<ActivityRow> periodRows(final List<TimelinePeriods.Period> periods,
                                        final ZoneId zone,
                                        final Cut cut) {
        final List<ActivityRow> rows = new ArrayList<>();
        for (final TimelinePeriods.Period period : periods) {
            long from = period.start();
            do {
                final LocalDate day = Instant.ofEpochMilli(from).atZone(zone).toLocalDate();
                final long to = Math.min(period.end(), cut.next(from, zone));
                rows.add(new ActivityRow(period.id(), period.words(), day, from, to, to - from,
                        List.of(period.id()), Map.of(), period.hosts(), period.refs(), from == period.start()
                        ? period.startEvent()
                        : null, to == period.end()
                        ? period.endEvent()
                        : null, period.shown(), false, from == period.start()
                        ? periodRef(period, true)
                        : null, to == period.end()
                        ? periodRef(period, false)
                        : null));
                from = to;
            } while (from < period.end());
        }
        return rows;
    }

    // What happened in a period, e.g. `Authenticate/Connect to Authenticate/Disconnect`.
    private static String periodAction(final TimelinePeriods.Period period) {
        return NullSafe.nonBlankStringElse(period.startEvent(), "(start not seen)") + " to "
               + NullSafe.nonBlankStringElse(period.endEvent(), "(end not seen)");
    }

    private static String periodHow(final TimelinePeriods.Period period) {
        return "period " + period.kind() + (period.key().isEmpty()
                ? ""
                : " by " + period.keyText());
    }

    // Why a period's start or end is uncertain, or empty.
    private static String periodMark(final TimelinePeriods.Period period) {
        final List<String> marks = new ArrayList<>();
        if (!TimelinePeriods.SEEN.equals(period.startSeen())) {
            marks.add(period.startSeen());
        }
        if (!TimelinePeriods.SEEN.equals(period.endSeen())) {
            marks.add(period.endSeen());
        }
        return String.join("; ", marks);
    }

    private static int distinct(final List<List<String>> rows, final int column) {
        final Set<String> values = new LinkedHashSet<>();
        rows.forEach(row -> values.add(row.get(column)));
        return values.size();
    }

    private static WorkspacePath path(final String folder, final String file) {
        return WorkspacePath.parse(folder + file);
    }

    /// @param ms Epoch milliseconds.
    /// @return It as an ISO 8601 instant, in UTC, as gantt_chart reads it.
    static String iso(final long ms) {
        return Instant.ofEpochMilli(ms).toString();
    }

    /// @param ms A length of time.
    /// @return It in minutes, to a tenth.
    static String minutes(final long ms) {
        return String.valueOf(Math.round(ms / 6_000.0) / 10.0);
    }

    private static String kinds(final Map<String, Integer> byKind) {
        final List<String> parts = new ArrayList<>();
        byKind.forEach((kind, count) -> parts.add(kind + ": " + count));
        return String.join("; ", parts);
    }


    // --------------------------------------------------------------------------------


    /// One interval of an activity on one day.
    ///
    /// @param activity The activity's id.
    /// @param label    Its label.
    /// @param day      The day, in the user's zone.
    /// @param start    The interval's start.
    /// @param end      Its end.
    /// @param activeMs The time its spans cover in it.
    /// @param spans    Its spans' ids.
    /// @param actions  Its spans' event types (a focus session's actions by kind), and how many of each.
    /// @param lanes    Its spans' lanes.
    /// @param evidence The activity's evidence: its top artifacts and applications.
    /// @param startEvent The type of the event it starts at: of the span starting it, or null where it starts at
    ///                 midnight (a day's cut) or the span doesn't say.
    /// @param endEvent The type of the event it ends at, the same way.
    /// @param barLabel What its bar or marker is labelled on the chart: the activity's label, or a minor part's.
    /// @param marker   True for a minor part's marker, drawn where its span starts.
    /// @param startRef The event in Stroom it starts at (`StreamId:EventId`), the same way as its start event, or
    ///                 null.
    /// @param endRef   The event in Stroom it ends at, or null.
    record ActivityRow(String activity,
                       String label,
                       LocalDate day,
                       long start,
                       long end,
                       long activeMs,
                       List<String> spans,
                       Map<String, Integer> actions,
                       List<String> lanes,
                       List<String> evidence,
                       String startEvent,
                       String endEvent,
                       String barLabel,
                       boolean marker,
                       String startRef,
                       String endRef) {

    }


    // --------------------------------------------------------------------------------


    /// The tables written, and how dense each view's is.
    ///
    /// @param sessions       The focus sessions.
    /// @param actions        The actions.
    /// @param events         The events.
    /// @param daily          The daily totals.
    /// @param windows        The window lifetimes.
    /// @param quality        The data-quality flags.
    /// @param spans          The finest spans (`spans.csv`).
    /// @param activities     The themes rolled up (`themes.csv`).
    /// @param items          The characterisation's items, or null.
    /// @param periods        The periods.
    /// @param levels         Every level of the levels view (`levels.csv`).
    /// @param levelRows      Its rows.
    /// @param spanRows       The detail spans' rows.
    /// @param activityRows   The levels chart's bars: its broadest level's rows of `levels.csv` (the themes' rows
    ///                       where it has none), as the chart draws them.
    /// @param hostLanes      The detail spans' lanes, as drawn (by host unless the call chose otherwise).
    /// @param activityLanes  Those bars' days.
    /// @param activityNames  The levels chart's lanes by theme: the themes' labels of every level's rows.
    /// @param sourceLanes    The detail spans' sources.
    /// @param activityWeeks  Those bars' weeks (the levels chart's rows past a week, [TimelineWindow#byWeek]).
    /// @param findings       The targeted silences' findings ([TimelineSilences]), the columns alone where there are
    ///                       none.
    /// @param themeFigures   Each theme's own figures, from its rows of `themes.csv` and `events.csv`
    ///                       ([ThemeFigures]), the most active first; empty where the run didn't characterise.
    record Files(WorkspacePath sessions,
                 WorkspacePath actions,
                 WorkspacePath events,
                 WorkspacePath daily,
                 WorkspacePath windows,
                 WorkspacePath quality,
                 WorkspacePath spans,
                 WorkspacePath activities,
                 WorkspacePath items,
                 WorkspacePath periods,
                 WorkspacePath levels,
                 int levelRows,
                 int spanRows,
                 int activityRows,
                 int hostLanes,
                 int activityLanes,
                 int activityNames,
                 int sourceLanes,
                 int activityWeeks,
                 WorkspacePath findings,
                 List<ThemeFigures.Figure> themeFigures) {

    }


    // --------------------------------------------------------------------------------


    // Which spans, thematic spans, runs, activity and periods each event belongs to; and each unit placed in its
    // activity.
    private static final class Membership {

        private final Map<String, List<String>> spans = new HashMap<>();
        private final Map<String, String> merged = new HashMap<>();
        private final Map<String, String> activities = new HashMap<>();
        private final Map<String, String> spanActivities = new HashMap<>();
        private final Map<String, String> spanUnits = new HashMap<>();
        private final Map<String, List<String>> unitEvents = new HashMap<>();
        private final List<ThematicSpans.Unit> units = new ArrayList<>();
        private final List<TimelinePeriods.Period> periods;

        private Membership(final List<TimelinePeriods.Period> periods) {
            this.periods = periods;
        }

        static Membership of(final TimelineRun run, final Characterised characterised) {
            final Membership membership = new Membership(NullSafe.list(run.periods()));
            final Map<String, Span> byId = new HashMap<>();
            for (final Span span : run.built().spans()) {
                ToolDeadline.checkStop();
                byId.put(span.id(), span);
                span.eventIds().forEach(id -> membership.spans.computeIfAbsent(id, k -> new ArrayList<>())
                        .add(span.id()));
                final String activity = TimelineTables.activityOf(characterised, span);
                if (!activity.isEmpty() && activity.startsWith("a")) {
                    membership.spanActivities.put(span.id(), activity);
                    span.eventIds().forEach(id -> membership.activities.putIfAbsent(id, activity));
                }
            }
            if (characterised != null) {
                characterised.items().forEach((id, placement) -> {
                    if (placement.activity() != null && placement.activity().startsWith("a")) {
                        membership.activities.putIfAbsent(id, placement.activity());
                    }
                });
            }
            final ThematicSpans.Levels levels = run.levels() == null
                    ? ThematicSpans.Levels.NONE
                    : run.levels();
            // One task a span: the first listing it (found in the invariants audit of 2026-11-30: where tasks
            // overlapped, a span's parent was the last listing it, its events' task the first).
            final Map<String, String> owners = new HashMap<>();
            levels.units().stream()
                    .filter(unit -> !ThematicSpans.Unit.RUN.equals(unit.kind()))
                    .forEach(unit -> unit.spans().forEach(spanId -> owners.putIfAbsent(spanId, unit.id())));
            // The tasks holding each event, in order.
            final Map<String, List<ThematicSpans.Unit>> holding = new LinkedHashMap<>();
            for (final ThematicSpans.Unit unit : levels.units()) {
                ToolDeadline.checkStop();
                final List<String> events = new ArrayList<>();
                final Map<String, Integer> votes = new LinkedHashMap<>();
                ThematicSpans.Unit kept = unit;
                if (ThematicSpans.Unit.RUN.equals(unit.kind())) {
                    events.addAll(unit.eventIds());
                    events.forEach(id -> NullSafe.consume(membership.activities.get(id), activity ->
                            votes.merge(activity, 1, Integer::sum)));
                } else {
                    final List<Span> owned = unit.spans().stream()
                            .filter(spanId -> unit.id().equals(owners.get(spanId)))
                            .map(byId::get)
                            .filter(Objects::nonNull)
                            .toList();
                    if (owned.isEmpty()) {
                        continue;
                    }
                    for (final Span span : owned) {
                        membership.spanUnits.put(span.id(), unit.id());
                        events.addAll(span.eventIds());
                        NullSafe.consume(membership.spanActivities.get(span.id()), activity -> votes.merge(
                                activity, 1, Integer::sum));
                    }
                    if (owned.size() < unit.spans().size()) {
                        // Its time its own spans'.
                        kept = new ThematicSpans.Unit(unit.id(), unit.kind(), unit.lane(),
                                owned.stream().mapToLong(Span::start).min().orElseThrow(),
                                owned.stream().mapToLong(Span::end).max().orElseThrow(), unit.label(), unit.how(),
                                owned.stream().map(Span::id).toList(), unit.eventIds(), unit.activity(),
                                unit.activityLabel(), unit.reason(), unit.action());
                    }
                }
                final String activity = votes.entrySet().stream()
                        .max(Map.Entry.comparingByValue())
                        .map(Map.Entry::getKey)
                        .orElse(null);
                final ThematicSpans.Unit placed = kept.placed(activity, null);
                membership.units.add(placed);
                new LinkedHashSet<>(events).forEach(id -> holding.computeIfAbsent(id, k -> new ArrayList<>())
                        .add(placed));
            }
            // Each event's task: the first holding it of its own theme, else the first; a task's events those
            // naming it, as its events dialog lists them.
            final Map<String, List<String>> unitEvents = new HashMap<>();
            holding.forEach((id, units) -> {
                final String theme = membership.activities.getOrDefault(id, "");
                final ThematicSpans.Unit task = units.stream()
                        .filter(unit -> theme.equals(NullSafe.string(unit.activity())))
                        .findFirst()
                        .orElse(units.getFirst());
                membership.merged.put(id, task.id());
                unitEvents.computeIfAbsent(task.id(), k -> new ArrayList<>()).add(id);
            });
            unitEvents.forEach((unit, events) -> membership.unitEvents.put(unit, List.copyOf(events)));
            return membership;
        }

        // Each theme's events' times, by its id: the events naming it in their theme column.
        Map<String, List<Event>> themeEvents(final Collection<Event> events) {
            final Map<String, List<Event>> out = new HashMap<>();
            for (final Event event : events) {
                NullSafe.consumeNonBlankString(activities.get(event.id()), theme -> out.computeIfAbsent(theme,
                        k -> new ArrayList<>()).add(event));
            }
            return out;
        }

        List<ThematicSpans.Unit> units() {
            return units;
        }

        List<String> eventsOf(final ThematicSpans.Unit unit) {
            return unitEvents.getOrDefault(unit.id(), List.of());
        }

        String activityOf(final Span span) {
            return spanActivities.getOrDefault(span.id(), "");
        }

        String unitOf(final Span span) {
            return spanUnits.getOrDefault(span.id(), "");
        }

        // The periods an event fell in (its periods column): those it starts or ends, or in whose time it is.
        List<String> periodsOf(final Event event) {
            return periods.stream()
                    .filter(period -> period.eventIds().contains(event.id())
                                      || (period.start() <= event.time() && event.time() <= period.end()))
                    .map(TimelinePeriods.Period::id)
                    .toList();
        }

        // Each period's events' times, by its id: the events naming it in their periods column.
        Map<String, List<Long>> periodEventTimes(final Collection<Event> events) {
            final Map<String, List<Long>> times = new HashMap<>();
            periods.forEach(period -> times.put(period.id(), new ArrayList<>()));
            if (periods.isEmpty()) {
                return times;
            }
            for (final Event event : events) {
                periodsOf(event).forEach(id -> times.get(id).add(event.time()));
            }
            return times;
        }

        // An event's membership columns, as MEMBERSHIP_COLUMNS names them.
        List<String> of(final Event event) {
            final List<String> in = periodsOf(event);
            return List.of(String.join(" ", spans.getOrDefault(event.id(), List.of())),
                    merged.getOrDefault(event.id(), ""), activities.getOrDefault(event.id(), ""),
                    String.join(" ", in));
        }
    }


    // --------------------------------------------------------------------------------


    /// The pieces each level-1 row of the activities' table is of an activity or period (split at a cut, or by
    /// the idle cap): each an id of its own, the first the activity's (`a1`), the rest numbered after it in time order
    /// (`a1_2`), and a minor part's marker its own (`a1_m1`); and the piece a finer row of the activity belongs to,
    /// the one covering its start (found in chat 197, 2026-11-28: every child named the first piece, so the chat's
    /// links ran across the chart). A task's members are cut to the pieces by the same ([TaskPieces]).
    static final class Pieces {

        private final Map<ActivityRow, String> ids = new IdentityHashMap<>();
        private final Map<String, List<ActivityRow>> byActivity = new HashMap<>();
        // By host, each activity's pieces on each host (else source), by the activity and its lane.
        private final Map<List<String>, List<ActivityRow>> byLane = new HashMap<>();
        private final boolean byHost;

        private Pieces(final boolean byHost) {
            this.byHost = byHost;
        }

        /// @param rows The level-1 rows ([#rollUp]).
        /// @return Their pieces, each with its id.
        static Pieces of(final List<ActivityRow> rows) {
            return of(rows, false);
        }

        /// @param rows   The level-1 rows ([#rollUp]).
        /// @param byHost True where they are cut a piece a host ([Cut#HOST]), so a time is held by its host's piece.
        /// @return Their pieces, each with its id.
        static Pieces of(final List<ActivityRow> rows, final boolean byHost) {
            final Pieces pieces = new Pieces(byHost);
            final Map<String, Integer> counts = new HashMap<>();
            final Map<String, Integer> markers = new HashMap<>();
            rows.stream()
                    .sorted(Comparator.comparingLong(ActivityRow::start))
                    .forEach(row -> {
                        if (row.marker()) {
                            final int number = markers.merge(row.activity(), 1, Integer::sum);
                            pieces.ids.put(row, row.activity() + "_m" + number);
                        } else {
                            final int number = counts.merge(row.activity(), 1, Integer::sum);
                            pieces.ids.put(row, number == 1
                                    ? row.activity()
                                    : row.activity() + "_" + number);
                            pieces.byActivity.computeIfAbsent(row.activity(), a -> new ArrayList<>()).add(row);
                            pieces.byLane.computeIfAbsent(List.of(row.activity(), laneOf(row)),
                                    a -> new ArrayList<>()).add(row);
                        }
                    });
            return pieces;
        }

        /// @param row A level-1 row.
        /// @return Its piece's id.
        String idOf(final ActivityRow row) {
            return ids.getOrDefault(row, row.activity());
        }

        /// @param activity An activity's (a theme's) id.
        /// @param time     A time.
        /// @return The id of its piece covering the time: the one whose time holds it ([#holds]: an instant at a
        /// cut is the later piece's, found in the invariants audit of 2026-11-30, as its day is), else the last
        /// starting before it, else the first; the activity's own id where it has no pieces (or none is given).
        String covering(final String activity, final long time) {
            return covering(activity, null, time);
        }

        /// @param activity An activity's (a theme's) id.
        /// @param lane     The host (else source) of what it is for, or null for any.
        /// @param time     A time.
        /// @return The id of its piece covering the time, as [#covering(String, long)] gives it; by host, of its
        /// pieces on the lane, where it has any there.
        String covering(final String activity, final String lane, final long time) {
            final List<ActivityRow> onLane = byHost && lane != null
                    ? byLane.get(List.of(NullSafe.string(activity), lane))
                    : null;
            final List<ActivityRow> list = onLane == null
                    ? byActivity.get(activity)
                    : onLane;
            if (activity == null || activity.isEmpty() || list == null || list.isEmpty()) {
                return NullSafe.string(activity);
            }
            ActivityRow before = null;
            for (final ActivityRow piece : list) {
                if (holds(piece, time)) {
                    return idOf(piece);
                }
                if (piece.start() <= time) {
                    before = piece;
                }
            }
            return idOf(before == null
                    ? list.getFirst()
                    : before);
        }

        /// @param piece A piece (a level-1 row, not a marker).
        /// @param time  A time.
        /// @return True if the piece's time holds it: from its start up to its end, its end too unless the next
        /// piece of its activity starts there ([SpanEvents#inPiece]).
        boolean holds(final ActivityRow piece, final long time) {
            return SpanEvents.inPiece(time, piece.start(), piece.end(), endShared(piece));
        }

        /// @param piece A piece.
        /// @return True where the next piece of its activity starts as it ends (cut at midnight, or Monday's).
        boolean endShared(final ActivityRow piece) {
            return NullSafe.list(byActivity.get(piece.activity())).stream()
                    .anyMatch(other -> other != piece && other.start() == piece.end()
                                       && (!byHost || laneOf(other).equals(laneOf(piece))));
        }

        /// @param piece A piece.
        /// @return Its host (else source): its first lane; empty for none.
        static String laneOf(final ActivityRow piece) {
            return piece.lanes().isEmpty()
                    ? ""
                    : NullSafe.string(piece.lanes().getFirst());
        }

        /// @return True where its pieces are a piece a host.
        boolean byHost() {
            return byHost;
        }

        /// @param id A piece's id.
        /// @return The piece, or null for none of that id (or a marker's).
        ActivityRow piece(final String id) {
            for (final List<ActivityRow> list : byActivity.values()) {
                for (final ActivityRow piece : list) {
                    if (idOf(piece).equals(id)) {
                        return piece;
                    }
                }
            }
            return null;
        }
    }


    // --------------------------------------------------------------------------------


    // An activity's interval as its spans are merged.
    private static final class Interval {

        private final long start;
        private final List<Span> spans = new ArrayList<>();
        private long end;

        Interval(final Span first) {
            this.start = first.start();
            this.end = first.end();
            spans.add(first);
        }

        void add(final Span span) {
            spans.add(span);
            end = Math.max(end, span.end());
        }

        List<ActivityRow> days(final String activity,
                               final Map<String, String> labels,
                               final Map<String, List<String>> evidence,
                               final ZoneId zone,
                               final Cut cut) {
            final List<ActivityRow> rows = new ArrayList<>();
            long from = start;
            do {
                final LocalDate day = Instant.ofEpochMilli(from).atZone(zone).toLocalDate();
                final long to = Math.min(end, cut.next(from, zone));
                final long dayFrom = from;
                final List<Span> inDay = spans.stream()
                        .filter(span -> span.end() >= dayFrom && span.start() <= to)
                        .toList();
                final Map<String, Integer> actions = new LinkedHashMap<>();
                inDay.forEach(span -> span.types().forEach((type, count) -> actions.merge(type, count,
                        Integer::sum)));
                rows.add(new ActivityRow(activity, labels.getOrDefault(activity, activity), day, from, to,
                        covered(inDay, from, to), inDay.stream().map(Span::id).toList(), actions, inDay.stream()
                        .map(Span::lane).distinct().toList(), evidence.getOrDefault(activity, List.of()),
                        eventAt(inDay, from, true), eventAt(inDay, to, false),
                        labels.getOrDefault(activity, activity), false, refAt(inDay, from, true), refAt(inDay, to,
                        false)));
                from = to;
            } while (from < end);
            return rows;
        }

        // The type of the event a span starts (or ends) at at a time, or null if none does.
        private static String eventAt(final List<Span> spans, final long time, final boolean start) {
            for (final Span span : spans) {
                if ((start
                        ? span.start()
                        : span.end()) == time) {
                    final String event = start
                            ? span.startEvent()
                            : span.endEvent();
                    if (event != null) {
                        return event;
                    }
                }
            }
            return null;
        }

        // The event in Stroom a span starts (or ends) at at a time, or null if none does or it has none.
        static String refAt(final List<Span> spans, final long time, final boolean start) {
            for (final Span span : spans) {
                if ((start
                        ? span.start()
                        : span.end()) == time) {
                    final String ref = start
                            ? span.startRef()
                            : span.endRef();
                    if (ref != null) {
                        return ref;
                    }
                }
            }
            return null;
        }

        // The time the spans cover within the interval, overlaps counted once.
        private static long covered(final List<Span> spans, final long from, final long to) {
            final List<long[]> cut = spans.stream()
                    .map(span -> new long[]{Math.max(from, span.start()), Math.min(to, span.end())})
                    .filter(range -> range[1] > range[0])
                    .sorted(Comparator.comparingLong(range -> range[0]))
                    .toList();
            long total = 0;
            long reached = Long.MIN_VALUE;
            for (final long[] range : cut) {
                final long begin = Math.max(range[0], reached);
                if (range[1] > begin) {
                    total += range[1] - begin;
                }
                reached = Math.max(reached, range[1]);
            }
            return total;
        }
    }


    // --------------------------------------------------------------------------------


    /// Where a level-1 row (a theme's interval, or a period's band) is cut, as the chart's lanes are: a row a day in
    /// day lanes, a row a week in week lanes (Monday to Monday), uncut in one continuous lane (decided by the user
    /// 2026-11-29 for lanes combined: a bar crossing midnight was drawn as two bars side by side; a lane a theme is
    /// as continuous, so is uncut too).
    enum Cut {
        /// At midnight, in day lanes.
        DAY,
        /// At Monday's midnight, in week lanes.
        WEEK,
        /// Nowhere, in one continuous lane (lanes combined, or a lane a theme).
        NONE,
        /// Nowhere in time, in a continuous lane a host (decided by the user 2026-11-30): a theme a piece for each
        /// host (else source) its members were on, holding only that host's.
        HOST;

        /// @return True where a theme is cut into a piece a host ([#HOST]).
        boolean byHost() {
            return this == HOST;
        }

        /// The cut of a run's lanes: none where the lanes are combined or by theme, else by week where the levels
        /// chart draws a row a week ([TimelineWindow#byWeek]), else by day.
        ///
        /// @param lanes  The lanes asked for, or null for the default (by day).
        /// @param period The timeline's period.
        /// @return The cut.
        static Cut of(final String lanes, final TimelineRun.Period period) {
            final TimelineLanes.Choice choice = TimelineLanes.parse(lanes);
            if (choice != null && (choice.combined() || TimelineLanes.THEME.equals(choice.text()))) {
                return NONE;
            }
            if (choice != null && TimelineLanes.HOST.equals(choice.text())) {
                return HOST;
            }
            return period != null && TimelineWindow.byWeek(period)
                    ? WEEK
                    : DAY;
        }

        /// @param ms   A time.
        /// @param zone The user's zone.
        /// @return The first cut after it; [Long#MAX_VALUE] for none.
        long next(final long ms, final ZoneId zone) {
            final LocalDate day = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate();
            return switch (this) {
                case DAY -> day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
                case WEEK -> day.with(TemporalAdjusters.next(DayOfWeek.MONDAY)).atStartOfDay(zone).toInstant()
                        .toEpochMilli();
                case NONE, HOST -> Long.MAX_VALUE;
            };
        }
    }


    // --------------------------------------------------------------------------------


    // A part of a task in the levels table: its id (the task's, or `t5_2` past a cut) and its start.
    private record UnitPart(String id, long start) {

    }
}
