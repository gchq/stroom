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

import stroom.ai.api.ElasticKeyStreams.Transform;
import stroom.ai.impl.tools.sequence.JoinKeys;
import stroom.ai.impl.tools.timeline.TimelineReader.RoleRead;
import stroom.ai.impl.tools.timeline.TimelineReader.Source;
import stroom.ai.impl.tools.timeline.TimelineSessions.Options;
import stroom.ai.impl.tools.timeline.TimelineSessions.Role;
import stroom.ai.impl.tools.timeline.TimelineSessions.Silence;
import stroom.ai.impl.tools.timeline.TimelineSilences.Checked;
import stroom.ai.impl.tools.timeline.TimelineSilences.Count;
import stroom.ai.impl.tools.timeline.TimelineSilences.Kind;
import stroom.docref.DocRef;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.search.elastic.shared.ElasticIndexDoc;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/// A timeline's silences told apart by one count each: silent on one host while the source reports from others (a
/// finding), silent everywhere (an outage), or not told apart.
class TestTimelineSilences {

    private static final Options OPTIONS = new Options(30 * 60_000L, at("12:00"), at("12:00"), ZoneOffset.UTC,
            List.of("Endpoint", "Proxy"), Set.of());

    @Test
    void aSourceStillReportingFromOtherHostsIsTargetedAndOneSilentEverywhereIsAnOutage() {
        final List<Silence> silences = List.of(silence(1, "ws-01", 12), silence(1, "ws-02", 4));
        final List<String[]> asked = new ArrayList<>();

        final List<Checked> checked = TimelineSilences.check(silences, sources("host.name"), OPTIONS,
                (source, host, fromMs, toMs) -> {
                    asked.add(new String[]{source.name(), host});
                    return "ws-01".equals(host)
                            ? new Count(340, 3)
                            : new Count(0, 0);
                });

        assertThat(checked).extracting(Checked::source, Checked::kind, Checked::otherEvents, Checked::otherHosts)
                .containsExactly(tuple("Proxy", Kind.TARGETED, 340L, 3L), tuple("Proxy", Kind.OUTAGE, 0L, 0L));
        assertThat(asked).extracting(pair -> pair[1]).containsExactly("ws-01", "ws-02");
        assertThat(TimelineSilences.said(checked.get(0), OPTIONS)).isEqualTo("Proxy on ws-01 from "
                + "2026-11-10T09:00 to 2026-11-10T10:30: silent on this host only (it reported 340 events from 3 "
                + "other host(s) then), a finding in timeline-findings.csv");
        assertThat(TimelineSilences.said(checked.get(1), OPTIONS)).endsWith(": silent on every host, an outage of "
                                                                            + "the source, not the person");
    }

    @Test
    void aSilenceWithNoHostFieldNoHostAFailedCountOrNoEsqlIsUncheckedNeverAFinding() {
        final Silence silence = silence(1, "ws-01", 12);

        assertThat(TimelineSilences.check(List.of(silence), sources(null), OPTIONS,
                (source, host, fromMs, toMs) -> new Count(5, 1))).extracting(Checked::kind, Checked::why)
                .containsExactly(tuple(Kind.UNCHECKED, "its source has no host field to count other hosts by"));
        assertThat(TimelineSilences.check(List.of(silence(1, TimelineSessions.NO_HOST, 12)), sources("host.name"),
                OPTIONS, (source, host, fromMs, toMs) -> new Count(5, 1))).extracting(Checked::kind)
                .containsExactly(Kind.UNCHECKED);
        assertThat(TimelineSilences.check(List.of(silence), sources("host.name"), OPTIONS,
                (source, host, fromMs, toMs) -> null)).extracting(Checked::why)
                .containsExactly("its events from other hosts couldn't be counted");
        final List<Checked> noEsql = TimelineSilences.check(List.of(silence), sources("host.name"), OPTIONS, null);
        assertThat(noEsql).extracting(Checked::kind).containsExactly(Kind.UNCHECKED);
        assertThat(TimelineSilences.said(noEsql.getFirst(), OPTIONS)).endsWith(": not told apart from an outage "
                                                                               + "(its source has no host field "
                                                                               + "to count other hosts by)");
        assertThat(TimelineSilences.findings(noEsql, "jsmith", null, List.of(), OPTIONS)).isEmpty();
        // A silence of a source not among those read (it can't be) is unchecked too.
        assertThat(TimelineSilences.check(List.of(silence(5, "ws-01", 12)), sources("host.name"), OPTIONS,
                (source, host, fromMs, toMs) -> new Count(5, 1))).extracting(Checked::kind)
                .containsExactly(Kind.UNCHECKED);
        assertThat(TimelineSilences.check(null, sources("host.name"), OPTIONS, null)).isEmpty();
    }

    @Test
    void onlySoManySilencesAreCountedInARun() {
        final List<Silence> silences = IntStream.range(0, TimelineSilences.MAX_CHECKED + 2)
                .mapToObj(i -> silence(1, "ws-" + i, 12))
                .toList();
        final int[] counted = new int[1];

        final List<Checked> checked = TimelineSilences.check(silences, sources("host.name"), OPTIONS,
                (source, host, fromMs, toMs) -> {
                    counted[0]++;
                    return new Count(1, 1);
                });

        assertThat(counted[0]).isEqualTo(TimelineSilences.MAX_CHECKED);
        assertThat(checked.subList(TimelineSilences.MAX_CHECKED, checked.size())).extracting(Checked::why)
                .containsOnly("past the 20 silences counted in a run");
    }

    @Test
    void aTargetedSilenceIsAFindingInTheFindingsColumnsItsConfidenceAtMostMediumForAPartialTimeline() {
        final Checked strong = new Checked(silence(1, "ws-01", 12), "Proxy", Kind.TARGETED, 340, 3, null);
        final Checked weak = new Checked(silence(1, "ws-02", 4), "Proxy", Kind.TARGETED, 9, 1, null);
        final Checked outage = new Checked(silence(1, "ws-03", 12), "Proxy", Kind.OUTAGE, 0, 0, null);

        final List<List<String>> whole = TimelineSilences.findings(List.of(strong, weak, outage), "jsmith", "leavers",
                List.of(), OPTIONS);
        final List<List<String>> partial = TimelineSilences.findings(List.of(strong), "jsmith", null,
                List.of("not every event of the period was read"), OPTIONS);

        assertThat(TimelineSilences.COLUMNS).containsExactly("indicator", "person", "time", "end", "source",
                "evidence", "why", "confidence", "skill");
        assertThat(whole).hasSize(2);
        assertThat(whole.getFirst()).containsExactly("targeted_silence", "jsmith", "2026-11-10T09:00:00Z",
                "2026-11-10T10:30:00Z", "Proxy", "7:1;7:2;7:3;7:4;7:5;7:6;7:7;7:8;7:9;7:10;7:11;7:12",
                "Proxy was silent on ws-01 from 2026-11-10T09:00 to 2026-11-10T10:30 while Endpoint showed the person "
                + "active there (12 events), yet it reported 340 events from 3 other host(s) then: silent on this "
                + "host only", "high", "leavers");
        assertThat(whole.get(1).get(7)).isEqualTo("medium");
        assertThat(partial.getFirst().get(6)).endsWith("; the timeline is incomplete (not every event of the period "
                                                       + "was read)");
        assertThat(partial.getFirst().get(7)).isEqualTo("medium");
        assertThat(partial.getFirst().get(8)).isEmpty();
    }

    @Test
    void theCountIsOfTheSourcesOwnEventsByItsRolesConditionsOrTheWholeIndex() {
        final ExpressionOperator focus = ExpressionOperator.builder().addTerm(ExpressionTerm.builder()
                .field("Action").condition(Condition.EQUALS).value("focus").build()).build();
        final ExpressionOperator copy = ExpressionOperator.builder().addTerm(ExpressionTerm.builder()
                .field("Action").condition(Condition.EQUALS).value("copy").build()).build();

        assertThat(TimelineSilences.filter(withRoles(List.of(new RoleRead(Role.FOCUS, null, focus)))))
                .isEqualTo(focus);
        assertThat(TimelineSilences.filter(withRoles(List.of(new RoleRead(Role.FOCUS, null, focus),
                new RoleRead(Role.ACTION, "file copy", copy))))).satisfies(any -> {
                    assertThat(any.op()).isEqualTo(ExpressionOperator.Op.OR);
                    assertThat(any.getChildren()).containsExactly(focus, copy);
                });
        // A role taking every event of the index, or none, counts the whole index.
        assertThat(TimelineSilences.filter(withRoles(List.of(new RoleRead(Role.FOCUS, null, focus),
                new RoleRead(Role.ACTION, null, null))))).isNull();
        assertThat(TimelineSilences.filter(withRoles(List.of()))).isNull();
    }

    @Test
    void theCountOfOtherHostsQuotesTheFieldAndTheHost() {
        assertThat(TimelineSilences.esql("host.name", "WS-01")).isEqualTo("| WHERE `host.name` IS NOT NULL AND "
                + "TO_LOWER(`host.name`) != \"ws-01\" | STATS events = COUNT(*), hosts = COUNT_DISTINCT(`host.name`)");
        assertThat(TimelineSilences.esql("odd`field", "a\"b\\c")).contains("`odd``field`").contains("\"a\\\"b\\\\c\"");
    }

    private static Silence silence(final int source, final String host, final int events) {
        return new Silence(source, host, at("09:00"), at("10:30"), events, List.of("Endpoint"),
                IntStream.rangeClosed(1, events).mapToObj(i -> "7:" + i).toList(), 0);
    }

    private static List<Source> sources(final String hostField) {
        return List.of(source("Endpoint", hostField), source("Proxy", hostField));
    }

    private static Source source(final String name, final String hostField) {
        return new Source(name, new DocRef(ElasticIndexDoc.TYPE, name + "-uuid", name), "UserId",
                JoinKeys.Kind.TEXT, List.<Transform>of(), hostField, null, null, null, null, null, true,
                List.of(new RoleRead(Role.ACTION, null, null)), true, List.of(), List.of("jsmith"),
                PersonScope.By.LOGON, List.of(), Map.of());
    }

    private static Source withRoles(final List<RoleRead> roles) {
        return new Source("Endpoint", new DocRef(ElasticIndexDoc.TYPE, "e-uuid", "Endpoint"), "UserId",
                JoinKeys.Kind.TEXT, List.<Transform>of(), "Computer", null, null, null, null, null, true, roles,
                false, List.of(), List.of("jsmith"), PersonScope.By.LOGON, List.of(), Map.of());
    }

    private static long at(final String time) {
        return Instant.parse("2026-11-10T" + time + ":00Z").toEpochMilli();
    }
}
