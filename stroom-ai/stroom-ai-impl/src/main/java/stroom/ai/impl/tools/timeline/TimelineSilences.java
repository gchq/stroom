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

import stroom.ai.impl.tools.timeline.TimelineReader.RoleRead;
import stroom.ai.impl.tools.timeline.TimelineReader.Source;
import stroom.ai.impl.tools.timeline.TimelineSessions.Options;
import stroom.ai.impl.tools.timeline.TimelineSessions.Silence;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/// A timeline's silences told apart (decided by the user 2026-11-27). Of three kinds of gap (quiet: the person away,
/// which the idle periods and the other sources' silence already leave out; an outage: a source down everywhere; a
/// targeted silence: a source down on one host while the person is active there), only the third is an indicator.
/// One aggregate count a silence ([Reach]) says which, of the source's own events (its roles' conditions, where it
/// shares an index with others): the same source still reporting from other hosts over the interval makes it silent
/// on this host only, a finding in `timeline-findings.csv`, in the findings convention's columns ([#COLUMNS]); silent
/// everywhere, an outage, a data-quality note. A silence whose source has no host field, or that can't be counted,
/// stays a data-quality flag only, said as unchecked. Tamper events themselves (an agent stopped, a log cleared) are
/// product and site specific: a skill names and reports them, never a list here.
final class TimelineSilences {

    /// The most silences counted in a run (one aggregate each); the rest are said as unchecked.
    static final int MAX_CHECKED = 20;
    /// A targeted silence's indicator, in `timeline-findings.csv`.
    static final String INDICATOR = "targeted_silence";
    /// The flag of a silence that is an outage, in the data quality.
    static final String OUTAGE = "source_outage";
    /// The file a timeline's findings are written to, in its folder.
    static final String FILE = "timeline-findings.csv";
    /// The findings' columns, as the findings convention has them.
    static final List<String> COLUMNS = List.of("indicator", "person", "time", "end", "source", "evidence", "why",
            "confidence", "skill");
    /// The fewest other hosts the source reported from, and events showing the person active, for a high
    /// confidence (a whole timeline only).
    static final int HIGH_HOSTS = 2;
    /// See [#HIGH_HOSTS].
    static final int HIGH_EVENTS = 10;

    private TimelineSilences() {
        // Static only.
    }

    /// Tells each silence's kind by one aggregate count of its source's events from other hosts over it.
    ///
    /// @param silences The silences found ([TimelineSessions]).
    /// @param sources  The sources read, by their places.
    /// @param options  The sources' names.
    /// @param reach    Counts a source's events from other hosts; null where none can be counted.
    /// @return Each silence with its kind, in the order given.
    static List<Checked> check(final List<Silence> silences,
                               final List<Source> sources,
                               final Options options,
                               final Reach reach) {
        final List<Checked> out = new ArrayList<>();
        int counted = 0;
        for (final Silence silence : NullSafe.list(silences)) {
            ToolDeadline.checkStop();
            final String name = options.sourceName(silence.source());
            final Source source = silence.source() >= 0 && silence.source() < NullSafe.list(sources).size()
                    ? sources.get(silence.source())
                    : null;
            if (reach == null || source == null || NullSafe.isBlankString(source.hostField())
                || TimelineSessions.NO_HOST.equals(silence.host())) {
                out.add(new Checked(silence, name, Kind.UNCHECKED, 0, 0, "its source has no host field to count "
                                                                         + "other hosts by"));
                continue;
            }
            if (counted >= MAX_CHECKED) {
                out.add(new Checked(silence, name, Kind.UNCHECKED, 0, 0, "past the " + MAX_CHECKED + " silences "
                                                                         + "counted in a run"));
                continue;
            }
            counted++;
            final Count count = reach.count(source, silence.host(), silence.fromMs(), silence.toMs());
            if (count == null) {
                out.add(new Checked(silence, name, Kind.UNCHECKED, 0, 0, "its events from other hosts couldn't be "
                                                                         + "counted"));
            } else if (count.events() > 0) {
                out.add(new Checked(silence, name, Kind.TARGETED, count.events(), count.hosts(), null));
            } else {
                out.add(new Checked(silence, name, Kind.OUTAGE, 0, 0, null));
            }
        }
        return List.copyOf(out);
    }

    /// The findings rows of the targeted silences, in [#COLUMNS]' order.
    ///
    /// @param checked    The silences told apart.
    /// @param person     Whose timeline it is.
    /// @param skill      The skill in use, or null.
    /// @param incomplete Why the timeline is incomplete ([TimelineCompleteness]); empty if it is whole.
    /// @param options    The user's zone, for the words.
    /// @return A row per targeted silence.
    static List<List<String>> findings(final List<Checked> checked,
                                       final String person,
                                       final String skill,
                                       final List<String> incomplete,
                                       final Options options) {
        final List<List<String>> rows = new ArrayList<>();
        for (final Checked one : NullSafe.list(checked)) {
            if (one.kind() != Kind.TARGETED) {
                continue;
            }
            final Silence silence = one.silence();
            rows.add(List.of(INDICATOR, NullSafe.string(person), TimelineTables.iso(silence.fromMs()),
                    TimelineTables.iso(silence.toMs()), one.source(), String.join(";", silence.evidence()),
                    why(one, incomplete, options), confidence(one, incomplete), NullSafe.string(skill)));
        }
        return rows;
    }

    /// @param one        A targeted silence.
    /// @param incomplete Why its timeline is incomplete; empty if it is whole.
    /// @return Its confidence: high with the source reporting from [#HIGH_HOSTS] other hosts and [#HIGH_EVENTS]
    /// events showing the person active, else medium; at most medium for an incomplete timeline.
    static String confidence(final Checked one, final List<String> incomplete) {
        final boolean strong = one.otherHosts() >= HIGH_HOSTS && one.silence().events() >= HIGH_EVENTS;
        return strong && NullSafe.isEmptyCollection(incomplete)
                ? "high"
                : "medium";
    }

    // One line: what was silent where, what showed the person active, and that the source still reported elsewhere.
    private static String why(final Checked one, final List<String> incomplete, final Options options) {
        final Silence silence = one.silence();
        return one.source() + " was silent on " + silence.host() + " from " + options.at(silence.fromMs()) + " to "
               + options.at(silence.toMs()) + " while " + String.join(" and ", silence.showing()) + " showed the "
               + "person active there (" + silence.events() + " events), yet it reported " + one.otherEvents()
               + " events from " + one.otherHosts() + " other host(s) then: silent on this host only"
               + (NullSafe.isEmptyCollection(incomplete)
                ? ""
                : "; the timeline is incomplete (" + String.join("; ", incomplete) + ")");
    }

    /// @param one A silence told apart.
    /// @param options The user's zone.
    /// @return It in words, as the result and the data quality say it.
    static String said(final Checked one, final Options options) {
        final Silence silence = one.silence();
        final String what = one.source() + " on " + silence.host() + " from " + options.at(silence.fromMs())
                            + " to " + options.at(silence.toMs());
        return switch (one.kind()) {
            case TARGETED -> what + ": silent on this host only (it reported " + one.otherEvents() + " events from "
                             + one.otherHosts() + " other host(s) then), a finding in " + FILE;
            case OUTAGE -> what + ": silent on every host, an outage of the source, not the person";
            case UNCHECKED -> what + ": not told apart from an outage (" + one.why() + ")";
        };
    }

    /// @param source A source.
    /// @return What tells its events apart in its index: any of its roles' conditions; null where a role takes
    /// every event of the index (or it has none), so the count is of the whole index.
    static ExpressionOperator filter(final Source source) {
        final List<ExpressionOperator> conditions = new ArrayList<>();
        for (final RoleRead role : NullSafe.list(source.roles())) {
            if (role.filter() == null) {
                return null;
            }
            conditions.add(role.filter());
        }
        if (conditions.isEmpty()) {
            return null;
        }
        if (conditions.size() == 1) {
            return conditions.getFirst();
        }
        final ExpressionOperator.Builder any = ExpressionOperator.builder().op(Op.OR);
        conditions.forEach(any::addOperator);
        return any.build();
    }

    /// The ES|QL commands that count a source's events from hosts other than one, over a silence's time range.
    ///
    /// @param hostField The source's host field.
    /// @param host      The silent host.
    /// @return The commands after `FROM`.
    static String esql(final String hostField, final String host) {
        final String field = "`" + hostField.replace("`", "``") + "`";
        return "| WHERE " + field + " IS NOT NULL AND TO_LOWER(" + field + ") != \""
               + host.toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("\"", "\\\"") + "\" | STATS events = "
               + "COUNT(*), hosts = COUNT_DISTINCT(" + field + ")";
    }


    // --------------------------------------------------------------------------------


    /// Counts a source's events from hosts other than one over a time range, everyone's.
    interface Reach {

        /// @param source The silent source.
        /// @param host   The silent host.
        /// @param fromMs The silence's start.
        /// @param toMs   Its end.
        /// @return The source's events from other hosts then, and how many hosts; null if they can't be counted.
        Count count(Source source, String host, long fromMs, long toMs);
    }


    // --------------------------------------------------------------------------------


    /// A source's events from other hosts over a silence.
    ///
    /// @param events How many.
    /// @param hosts  From how many hosts.
    record Count(long events, long hosts) {

    }


    // --------------------------------------------------------------------------------


    /// What a silence is.
    enum Kind {
        /// Silent on this host only, while the source reported from others: a finding.
        TARGETED,
        /// Silent on every host: an outage of the source, a data-quality note.
        OUTAGE,
        /// Not told apart: no host field, past the counts a run makes, or the count failed.
        UNCHECKED
    }


    // --------------------------------------------------------------------------------


    /// A silence told apart.
    ///
    /// @param silence     The silence.
    /// @param source      Its source's name.
    /// @param kind        What it is.
    /// @param otherEvents The source's events from other hosts over it.
    /// @param otherHosts  How many other hosts.
    /// @param why         Why it is unchecked, or null.
    record Checked(Silence silence, String source, Kind kind, long otherEvents, long otherHosts, String why) {

    }
}
