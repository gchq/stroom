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

import stroom.ai.api.ElasticEsql;
import stroom.ai.impl.tools.timeline.PeriodKeyHints.End;
import stroom.ai.impl.tools.timeline.PeriodKeyHints.Hint;
import stroom.ai.impl.tools.timeline.PeriodKeyHints.Row;
import stroom.ai.impl.tools.timeline.PeriodKeyHints.SourceIndex;
import stroom.ai.impl.tools.timeline.TimelinePeriods.Period;
import stroom.docref.DocRef;
import stroom.query.api.ExpressionOperator;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestPeriodKeyHints {

    private static final DocRef BADGES = new DocRef("ElasticIndex", "badges-uuid", "Badges");
    // The badge index's keyword fields, in name order, as read.
    private static final List<String> FIELDS = List.of("Door", "Host", "Site", "StreamId", "Zone", "code", "user");
    private static final List<String> COLUMNS = List.of("code", "Door", "Host", "Site", "Zone");

    private final ElasticEsql esql = Mockito.mock(ElasticEsql.class);
    private final List<ElasticEsql.Request> asked = new ArrayList<>();
    private final List<Period> periods = new ArrayList<>();
    private final Map<String, End> ends = new LinkedHashMap<>();
    private final List<List<Object>> rows = new ArrayList<>();

    @Test
    void twoSitesNameSiteAndZoneNeitherTheDoorThatDiffersWithinAPairNorTheHostOfOneValue() {
        visit("HQ", "L2", "north", "south");
        visit("Depot", "Yard", "gate-1", "gate-2");
        visit("HQ", "L2", "north", "west");

        final List<Hint> hints = find();

        assertThat(hints).singleElement().satisfies(hint -> {
            assertThat(hint.fields()).containsExactly("Site", "Zone");
            assertThat(hint.text(false)).isEqualTo("on_site periods are paired by kind alone (no key value found); "
                                                   + "Site, Zone hold one value through each of their periods and "
                                                   + "differ between them, so \"period_start on_site by Site, Zone\" "
                                                   + "would key them.");
            assertThat(hint.text(true)).startsWith("In Badges, on_site periods are paired by kind alone");
        });
        // One capped query of the user's events of the kind's codes, never its user, time, StreamId or code fields
        // kept as candidates.
        assertThat(asked).singleElement().satisfies(request -> {
            assertThat(request.limit()).isEqualTo(PeriodKeyHints.MAX_ROWS);
            assertThat(request.filter()).isNotNull();
            assertThat(request.pipeline()).isEqualTo("| WHERE TO_STRING(`code`) IN (\"badge.enter\", "
                                                     + "\"badge.leave\") | SORT `EventTime` ASC | KEEP `code`, "
                                                     + "`Door`, `Host`, `Site`, `Zone`");
        });
    }

    @Test
    void oneSiteGivesNoNote() {
        visit("HQ", "L2", "north", "south");
        visit("HQ", "L2", "north", "south");
        visit("HQ", "L2", "east", "west");

        assertThat(find()).isEmpty();
    }

    @Test
    void keyedPeriodsGiveNoNoteAndNothingIsRead() {
        visit("HQ", "L2", "north", "south");
        visit("Depot", "Yard", "gate-1", "gate-2");
        periods.set(0, period(1, "on_site", List.of("HQ, L2"), "e1", "e2"));
        periods.set(1, period(2, "on_site", List.of("Depot, Yard"), "e3", "e4"));

        assertThat(find()).isEmpty();
        assertThat(asked).isEmpty();
    }

    @Test
    void oneCrossSiteMispairIsStillTolerated() {
        for (int i = 0; i < 9; i++) {
            visit(i % 2 == 0
                    ? "HQ"
                    : "Depot", "L2", "north", "south");
        }
        // An enter at HQ whose leave was logged at the Depot: one pair in ten unequal.
        visit("HQ", "L2", "north", "south");
        rows.set(rows.size() - 1, row("badge.leave", "south", "badge-01", "Depot", "L2"));

        assertThat(find()).singleElement().extracting(Hint::fields).isEqualTo(List.of("Site"));

        // Two in ten are too many.
        rows.set(rows.size() - 3, row("badge.leave", "south", "badge-01", "Depot", "L2"));
        asked.clear();
        assertThat(find()).isEmpty();
    }

    @Test
    void aKindOfItsOwnKeyedByAConstantHostIsTakenForUnkeyed() {
        // Printing periods keyed by their host (a kind of its own's default), the same host throughout.
        for (final String printer : List.of("level2-colour", "level3-mono", "level2-colour")) {
            final int n = periods.size() + 1;
            periods.add(period(n, "printing", List.of("print-01"), "p" + n + "s", "p" + n + "e"));
            ends.put("p" + n + "s", new End(0, true, "job.start", Set.of("Host")));
            ends.put("p" + n + "e", new End(0, false, "job.end", Set.of("Host")));
            rows.add(row("job.start", "north", "print-01", printer, null));
            rows.add(row("job.end", "south", "print-01", printer, null));
        }

        final List<Hint> hints = find();

        // Host is the key's own field: never read. The Site column holds the printer here.
        assertThat(asked).singleElement().extracting(ElasticEsql.Request::pipeline).asString()
                .endsWith("KEEP `code`, `Door`, `Site`, `Zone`");
        assertThat(hints).singleElement().satisfies(hint -> {
            assertThat(hint.keyValue()).isEqualTo("print-01");
            assertThat(hint.fields()).containsExactly("Site");
            assertThat(hint.text(false)).isEqualTo("printing periods all have one key value (print-01), so are "
                                                   + "paired as if by kind alone; Site holds one value through each "
                                                   + "of their periods and differs between them, so \"period_start "
                                                   + "printing by Site\" would key them.");
        });
    }

    @Test
    void aFieldWithNoValueOnOneEndIsLeftOut() {
        visit("HQ", "L2", "north", "south");
        visit("Depot", "Yard", "gate-1", "gate-2");
        visit("HQ", "L2", "north", "west");
        // The zone on the enters only.
        for (int i = 1; i < rows.size(); i += 2) {
            rows.get(i).set(4, null);
        }

        assertThat(find()).singleElement().extracting(Hint::fields).isEqualTo(List.of("Site"));
    }

    @Test
    void noEsqlGivesNoNote() {
        visit("HQ", "L2", "north", "south");
        visit("Depot", "Yard", "gate-1", "gate-2");

        assertThat(PeriodKeyHints.find(periods, ends, i -> index(), null, null, null, null)).isEmpty();
        // A source that can't be read so (its user matched by a script, no time field) says nothing either.
        assertThat(PeriodKeyHints.find(periods, ends, i -> null, esql, null, null, null)).isEmpty();
        assertThat(asked).isEmpty();
    }

    @Test
    void endsWithNoStartBeforeThemAndStartsWithNoEndArePairedAsThePeriodsWere() {
        final List<Row> read = List.of(
                new Row(false, Map.of("Site", "HQ")),
                new Row(true, Map.of("Site", "Depot")),
                new Row(true, Map.of("Site", "HQ")),
                new Row(false, Map.of("Site", "HQ")),
                new Row(true, Map.of("Site", "Depot")),
                new Row(false, Map.of("Site", "Depot")));

        assertThat(PeriodKeyHints.candidates(read, List.of("Site"))).containsExactly("Site");
        // A single pair can't show the values differ between periods.
        assertThat(PeriodKeyHints.candidates(read.subList(0, 4), List.of("Site"))).isEmpty();
        assertThat(PeriodKeyHints.candidates(List.of(), List.of("Site"))).isEmpty();
    }

    // An on-site visit: its enter and leave events, the period unkeyed, and the rows its query reads.
    private void visit(final String site, final String zone, final String inDoor, final String outDoor) {
        final int n = periods.size() + 1;
        final String start = "v" + n + "s";
        final String end = "v" + n + "e";
        periods.add(period(n, "on_site", List.of(), start, end));
        ends.put(start, new End(0, true, "badge.enter", Set.of("Location/Site", "Location/Building")));
        ends.put(end, new End(0, false, "badge.leave", Set.of("Location/Site", "Location/Building")));
        rows.add(row("badge.enter", inDoor, "badge-01", site, zone));
        rows.add(row("badge.leave", outDoor, "badge-01", site, zone));
    }

    private static List<Object> row(final String code, final String door, final String host, final String site,
                                    final String zone) {
        final List<Object> row = new ArrayList<>();
        row.add(code);
        row.add(door);
        row.add(host);
        row.add(site);
        row.add(zone);
        return row;
    }

    private static Period period(final int n, final String kind, final List<String> key, final String start,
                                 final String end) {
        return new Period(n, kind, key, n * 1_000L, n * 1_000L + 500, TimelinePeriods.SEEN, TimelinePeriods.SEEN,
                List.of("badge-01"), List.of("Badges"), List.of(start, end), List.of(start, end), "badge.enter",
                "badge.leave", Map.of(), null);
    }

    private static SourceIndex index() {
        return new SourceIndex("Badges", BADGES, "EventTime", "code", FIELDS, Set.of("user", "StreamId",
                "EventId", "EventTime"), ExpressionOperator.builder().build());
    }

    private List<Hint> find() {
        Mockito.doAnswer(invocation -> {
            asked.add(invocation.getArgument(0));
            return ElasticEsql.Result.builder()
                    .query("FROM badges")
                    .indexName("badges")
                    .columns(COLUMNS.stream().map(name -> new ElasticEsql.Column(name, "keyword")).toList())
                    .rows(rows)
                    .tookMs(1)
                    .limit(PeriodKeyHints.MAX_ROWS)
                    .version("9.5.3")
                    .build();
        }).when(esql).query(Mockito.any());
        return PeriodKeyHints.find(periods, ends, i -> index(), esql, null, null, null);
    }
}
