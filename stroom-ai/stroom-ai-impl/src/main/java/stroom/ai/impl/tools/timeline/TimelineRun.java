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

import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Characterised;
import stroom.ai.impl.tools.timeline.PairInference.Candidate;
import stroom.ai.impl.tools.timeline.TimelineReader.Read;
import stroom.ai.impl.tools.timeline.TimelineReader.Source;
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.tools.timeline.TimelineSessions.Timeline;
import stroom.ai.impl.tools.timeline.TimelineSpans.Built;
import stroom.query.api.TimeRange;
import stroom.util.shared.NullSafe;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// Everything one run of `activity_timeline` worked out, for its tables ([TimelineTables]) and its result
/// ([TimelineResult]).
///
/// @param entity         The user.
/// @param period         The period read.
/// @param capMs          The idle cap.
/// @param sources        The sources read.
/// @param notes          Each index considered: its user field and where it came from, or why it was left out.
/// @param chosen         How the sources were chosen.
/// @param read           What was read.
/// @param classification How the automatic sources' events were classified.
/// @param xml            What of their Events XML was read.
/// @param timeline       The focus sessions.
/// @param built          The spans of every kind, and the actions' attachment.
/// @param byId           Every event, by its id.
/// @param borderline     The borderline pairs, listed, not used.
/// @param characterised  The themes (level 1), or null.
/// @param view           The view asked for.
/// @param lanes          The lanes asked for, or null for the view's default.
/// @param learned        What was learned for the skill, and the offer to record it.
/// @param zone           The user's zone.
/// @param ranges         Where the period has no events, each source's first and last at any time; else empty.
/// @param targets        What was done to the person (`include_targets`), kept apart from their activity; null if
///                       not asked.
/// @param hostLanes      What the lanes by host are: the field holding the host, described
///                       ([TimelineLaneTitles#hosts]); null for lanes by source.
/// @param reading        How the sources were read: the scans, each event's own pipeline's fields, the Events XML
///                       paths read, the `## Event types` lines to offer.
/// @param periods        The periods ([TimelinePeriods]), in time order, each with the model's description where it
///                       has one.
/// @param noise          The noise proposed and the exclusions applied ([TimelineNoise]).
/// @param levels         The levels view's middle level, its tasks ([ThematicSpans]); none for the spans view.
/// @param keptFields     The fields kept with the events, as columns of `events.csv` ([TimelineKeptFields]).
/// @param silences       The sources' silences told apart ([TimelineSilences]): targeted, an outage, or unchecked.
/// @param skill          The skill in use's name, or null.
/// @param accounts       The person's other accounts, each decided ([TimelineAccounts]).
/// @param laneChoice     The spans view's lanes as chosen, each event's values of them and the choices a
///                       recommendation is made from ([TimelineLanes]).
/// @param eventLabels    Each event's label in the imperative, and the spans' ([EventLabels]).
/// @param unkeyedPeriods The kinds whose periods were paired by kind alone, each with the fields that would key them
///                       ([PeriodKeyHints]); empty for none.
record TimelineRun(String entity,
                   Period period,
                   long capMs,
                   List<Source> sources,
                   List<SourceNote> notes,
                   String chosen,
                   Read read,
                   TimelineClassification.Result classification,
                   XmlRead xml,
                   Timeline timeline,
                   Built built,
                   Map<String, Event> byId,
                   List<Candidate> borderline,
                   Characterised characterised,
                   View view,
                   String lanes,
                   TimelineLearning.Learned learned,
                   ToolTimeZone zone,
                   List<EventRange> ranges,
                   TimelineTargets.Asked targets,
                   String hostLanes,
                   TimelineReading reading,
                   List<TimelinePeriods.Period> periods,
                   TimelineNoise.Outcome noise,
                   ThematicSpans.Levels levels,
                   TimelineKeptFields.Kept keptFields,
                   List<TimelineSilences.Checked> silences,
                   String skill,
                   TimelineAccounts.Outcome accounts,
                   TimelineLanes.Applied laneChoice,
                   EventLabels eventLabels,
                   List<PeriodKeyHints.Hint> unkeyedPeriods) {

    /// Without a lane choice: none; without labels: the events' own; without unkeyed periods: none.
    TimelineRun {
        unkeyedPeriods = List.copyOf(NullSafe.list(unkeyedPeriods));
        laneChoice = Objects.requireNonNullElse(laneChoice, TimelineLanes.Applied.NONE);
        eventLabels = Objects.requireNonNullElse(eventLabels, EventLabels.PLAIN);
    }

    /// @param source A source, by its place.
    /// @return Its name.
    String sourceName(final int source) {
        return source >= 0 && source < sources.size()
                ? sources.get(source).name()
                : "source " + (source + 1);
    }

    /// @param span A span of the person's own activity.
    /// @return The lanes it is drawn in: one, or one per value of a multi-valued field ([TimelineLanes#lanes]).
    List<String> lanesOf(final TimelineSpans.Span span) {
        return TimelineLanes.lanes(laneChoice.choice(), span, byId, laneChoice.values(), this::sourceName);
    }

    /// @param span A span of the person's own activity.
    /// @return Its label as drawn ([TimelineLanes#label]).
    String labelOf(final TimelineSpans.Span span) {
        return TimelineLanes.label(laneChoice.choice(), span, byId, laneChoice.values(), this::sourceName);
    }

    /// @param span A span of the person's own activity.
    /// @return Its accounts ([TimelineLanes#account]).
    String accountOf(final TimelineSpans.Span span) {
        return TimelineLanes.account(span, byId, laneChoice.values());
    }

    /// @param event An event of the timeline.
    /// @return The account it was by, as its lanes read it, or empty.
    String accountOf(final Event event) {
        return TimelineLanes.account(event, laneChoice.values());
    }

    /// @return The title of the spans' lanes ([TimelineLaneTitles#spans]).
    String spanLaneTitle() {
        return TimelineLaneTitles.spans(lanes, hostLanes);
    }

    /// @return The title of the themes' lanes ([TimelineLaneTitles#activities]).
    String activityLaneTitle() {
        return TimelineLaneTitles.activities(lanes, zone.id(), TimelineWindow.byWeek(period));
    }

    /// @return What the sessions were worked out with, for wording times in the user's zone.
    TimelineSessions.Options options() {
        return new TimelineSessions.Options(capMs, period.toMs(), period.toMs(), zone.zone(), names(), Set.of());
    }

    /// @return The sources' names, by their places.
    List<String> names() {
        return sources.stream().map(Source::name).toList();
    }


    // --------------------------------------------------------------------------------


    /// The period read.
    ///
    /// @param fromMs    Its start.
    /// @param toMs      Its end.
    /// @param timeRange It as a time range of instants.
    /// @param note      Why it was read where the call didn't name it and the default held no events (the week to
    ///                  the person's latest instead), or null.
    record Period(long fromMs, long toMs, TimeRange timeRange, String note) {

        /// A period as given.
        ///
        /// @param fromMs    Its start.
        /// @param toMs      Its end.
        /// @param timeRange It as a time range of instants.
        Period(final long fromMs, final long toMs, final TimeRange timeRange) {
            this(fromMs, toMs, timeRange, null);
        }
    }


    // --------------------------------------------------------------------------------


    /// One index considered.
    ///
    /// @param name      Its name in the result.
    /// @param index     The index's name.
    /// @param userField The field holding the user, or null.
    /// @param userFrom  Where that came from, or null.
    /// @param transform The transforms its user field was matched with (scripted, slower), or null for exact.
    /// @param leftOut   Why it was left out, or null if it was read.
    /// @param by        Whether its user field holds the person id or the logon id, or null if neither was found.
    /// @param hint      Where it was read by logon id exactly and held none: the hint that logon_forms would match
    ///                  other written forms, slower; else null.
    /// @param suggestions The `## Fields` lines that would make the fields found for it by a guess (a convention or
    ///                    the index's documentation) the site's ([TimelineFields.Found#suggestion]); empty for none.
    /// @param hints       The likely fields of the things it doesn't map, by thing ([TimelineFieldHints#unmapped]);
    ///                    empty for none.
    /// @param contentFields Where it maps neither an object nor a title field, the likely fields of those
    ///                    ([TimelineFieldHints#contentFields], maybe empty); null where it maps either.
    record SourceNote(String name, String index, String userField, String userFrom, String transform,
                      String leftOut, PersonScope.By by, String hint, List<String> suggestions,
                      Map<String, List<String>> hints, List<String> contentFields) {

        /// A source with nothing unmapped to name.
        ///
        /// @param name        The source's name.
        /// @param index       Its index's name.
        /// @param userField   Its user field, or null.
        /// @param userFrom    Where the user field came from, or null.
        /// @param transform   How the user was matched, or null.
        /// @param leftOut     Why it was left out, or null.
        /// @param by          By person or logon id.
        /// @param hint        A hint for it, or null.
        /// @param suggestions The ## Fields lines to offer.
        SourceNote(final String name, final String index, final String userField, final String userFrom,
                   final String transform, final String leftOut, final PersonScope.By by, final String hint,
                   final List<String> suggestions) {
            this(name, index, userField, userFrom, transform, leftOut, by, hint, suggestions, Map.of(), null);
        }

        /// @param contentSaid True where the result says the source has no object or title field
        ///                    ([TimelineFieldHints#noContent]), so those aren't named again.
        /// @return The things it doesn't map, with their likely fields ([TimelineFieldHints#said]); null for none.
        String unmapped(final boolean contentSaid) {
            final Map<String, List<String>> left = new LinkedHashMap<>(NullSafe.map(hints));
            if (contentSaid) {
                TimelineFieldHints.CONTENT.forEach(left::remove);
            }
            return TimelineFieldHints.said(left);
        }
    }


    // --------------------------------------------------------------------------------


    /// What of the automatic sources' Events XML was read.
    ///
    /// @param wanted     The events with a StreamId and EventId, of the automatic sources.
    /// @param read       Those whose XML was read.
    /// @param missing    Those whose stream or event is gone (retention), or isn't Events.
    /// @param unreadable Those larger than the limit.
    /// @param pastCap    Those past the cap, not read.
    /// @param notAllowed Those not read as the user may not view data.
    /// @param cap        The cap.
    /// @param mode       Which events' XML was wanted: as needed, or every event's.
    record XmlRead(int wanted,
                   int read,
                   int missing,
                   int unreadable,
                   int pastCap,
                   int notAllowed,
                   int cap,
                   EventsXml mode) {

        /// @param mode Which events' XML was wanted.
        /// @return Nothing to read, in the mode.
        static XmlRead none(final EventsXml mode) {
            return new XmlRead(0, 0, 0, 0, 0, 0, 0, mode);
        }
    }


    // --------------------------------------------------------------------------------


    /// Which events' Events XML a timeline reads (decided with the user 2026-11-25).
    enum EventsXml {
        /// Only what the index doesn't map: an unsettled code classified once from a few of its events, the rest
        /// of its events read for their keys within the cap (the default).
        AS_NEEDED,
        /// Every event's, within the cap, each classified from its own: for sources whose codes don't settle an
        /// event's type.
        EACH;

        /// @return Its name in a call.
        String argName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }


    // --------------------------------------------------------------------------------


    /// A view: which level the timeline is drawn at.
    enum View {
        /// The levels chart: themes (what the user was working on, a lane a day or a theme a lane), the tasks in them
        /// and their activities.
        LEVELS("activities"),
        /// The finest spans, the activities: lanes by host (or source). Called `actions` for a while, and `detail`
        /// before that (decided by the user 2026-11-29: `activities` keeps naming the levels view, as it did).
        SPANS("actions", "detail"),
        /// Both.
        BOTH;

        // What an older Stroom called it, read as it.
        private final List<String> oldNames;

        View(final String... oldNames) {
            this.oldNames = List.of(oldNames);
        }

        /// @return Its name in a call.
        String argName() {
            return name().toLowerCase(Locale.ROOT);
        }

        /// @return What an older Stroom called it, read as it.
        List<String> oldNames() {
            return oldNames;
        }

        /// @param given A call's view argument.
        /// @return The view it names, by its name or a name an older Stroom gave it (case ignored), or null.
        static View named(final String given) {
            final String text = NullSafe.trim(given);
            for (final View view : values()) {
                if (view.argName().equalsIgnoreCase(text)
                    || view.oldNames.stream().anyMatch(text::equalsIgnoreCase)) {
                    return view;
                }
            }
            return null;
        }
    }


    // --------------------------------------------------------------------------------


    /// A source's first and last events of whom the timeline is of, at any time: given where the period has none.
    ///
    /// @param source Its name.
    /// @param first  The first event's time, or null if there is none.
    /// @param last   The last event's time, or null.
    /// @param events How many events there are, or -1 if that isn't known.
    /// @param why    Why it isn't known, or null.
    record EventRange(String source, String first, String last, long events, String why) {

    }
}
