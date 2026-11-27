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

package stroom.ai.impl.workspace;

import stroom.ai.impl.workspace.TableEngine.Format;
import stroom.ai.impl.workspace.TableJoin.During;
import stroom.ai.impl.workspace.TableJoin.Joined;
import stroom.ai.impl.workspace.TableJoin.Keep;
import stroom.ai.impl.workspace.TableJoin.Spec;
import stroom.ai.impl.workspace.TableJoin.Within;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestTableJoin {

    // Mail items read, then moved to Deleted Items, by message id: the shape of the chat that needed a join.
    private static final String ACCESSES = """
            user,msg,time,folder
            li.wei,m1,2026-11-10T00:00:17,Inbox
            li.wei,m2,2026-11-10T00:00:17,Inbox
            anja,m3,2026-11-10T00:02:24Z,Drafts
            anja,m4,2026-11-10T01:00:00Z,Inbox
            kate,,2026-11-10T00:00:00Z,Inbox
            """;
    private static final String DELETES = """
            user,msg,time,folder
            li.wei,m1,2026-11-10T00:00:26,Deleted Items
            li.wei,m2,2026-11-10T00:09:00,Deleted Items
            anja,m3,2026-11-10T00:01:00Z,Deleted Items
            omar,m4,2026-11-10T01:00:30Z,Deleted Items
            kate,,2026-11-10T00:00:10Z,Deleted Items
            """;

    @TempDir
    Path tempDir;

    @Test
    void rowsAreJoinedOnTheirKeysAndARightColumnTheLeftHasIsPrefixed() {
        final Joined joined = join(new Spec(List.of("user", "msg"), List.of(), Keep.BOTH, null));

        assertThat(joined.columns()).containsExactly("user", "msg", "time", "folder", "right.time",
                "right.folder");
        assertThat(joined.rows()).extracting(row -> row.get(1)).containsExactly("m1", "m2", "m3");
        assertThat(joined.rows().getFirst()).containsExactly("li.wei", "m1", "2026-11-10T00:00:17", "Inbox",
                "2026-11-10T00:00:26", "Deleted Items");
        assertThat(joined.leftRows()).isEqualTo(5);
        assertThat(joined.rightRows()).isEqualTo(5);
        assertThat(joined.leftMatched()).isEqualTo(3);
    }

    @Test
    void withinAfterKeepsOnlyARightRowAtOrSoonAfterTheLeftOne() {
        final Joined joined = join(new Spec(List.of("user", "msg"), List.of(), Keep.BOTH,
                new Within("time", null, 300, true)));

        // m2 was deleted 8 minutes later; m3's delete came before the access.
        assertThat(joined.rows()).extracting(row -> row.get(1)).containsExactly("m1");
        // Either side: m3's delete, 84 s before, counts too.
        final Joined around = join(new Spec(List.of("user", "msg"), List.of(), Keep.BOTH,
                new Within("time", null, 300, false)));
        assertThat(around.rows()).extracting(row -> row.get(1)).containsExactly("m1", "m3");
    }

    @Test
    void unmatchedKeepsTheLeftRowsNothingMatchesAndAnEmptyKeyMatchesNothing() {
        final Joined joined = join(new Spec(List.of("msg"), List.of(), Keep.UNMATCHED, null));

        assertThat(joined.columns()).containsExactly("user", "msg", "time", "folder");
        // kate's empty msg isn't matched to the other empty msg.
        assertThat(joined.rows()).extracting(row -> row.getFirst()).containsExactly("kate");
        assertThat(joined.leftMatched()).isEqualTo(4);
    }

    @Test
    void columnsNamedDifferentlyAreJoinedWithRightOn() {
        final Path left = file("left.csv", "who,id\nli.wei,m1\n");
        final Path right = file("right.csv", "account,message,size\nli.wei,m1,10\n");

        final Joined joined = TableJoin.join(left, Format.CSV, right, Format.CSV,
                new Spec(List.of("who", "id"), List.of("account", "message"), Keep.BOTH, null));

        assertThat(joined.columns()).containsExactly("who", "id", "size");
        assertThat(joined.rows()).containsExactly(List.of("li.wei", "m1", "10"));
    }

    @Test
    void aMissingColumnOrMismatchedKeysAreRefusedSayingWhatThereIs() {
        assertThatThrownBy(() -> join(new Spec(List.of("message"), List.of(), Keep.BOTH, null)))
                .isInstanceOf(WorkspaceException.class)
                .hasMessage("There is no column 'message' in the table. Its columns are: user, msg, time, folder.");
        assertThatThrownBy(() -> join(new Spec(List.of("user", "msg"), List.of("user"), Keep.BOTH, null)))
                .hasMessageContaining("as many columns as join.on (2)");
        assertThatThrownBy(() -> join(new Spec(List.of(), List.of(), Keep.BOTH, null)))
                .hasMessageContaining("Give join.on");
        assertThatThrownBy(() -> join(new Spec(List.of("msg"), List.of(), Keep.BOTH,
                new Within("when", null, 60, false))))
                .hasMessageContaining("no column 'when'");
    }

    @Test
    void aColumnNameDifferingOnlyInCaseIsFound() {
        final Joined joined = join(new Spec(List.of("USER", "Msg"), List.of(), Keep.BOTH, null));

        assertThat(joined.rows()).hasSize(3);
    }

    @Test
    void timesAreReadAsIsoUtcOrEpochMillis() {
        assertThat(TableJoin.millis("2026-11-10T00:00:17Z")).isEqualTo(1794268817000L);
        assertThat(TableJoin.millis("2026-11-10T00:00:17")).isEqualTo(1794268817000L);
        assertThat(TableJoin.millis("2026-11-10 00:00:17")).isEqualTo(1794268817000L);
        assertThat(TableJoin.millis("2026-11-10T00:00:17.000+00:00")).isEqualTo(1794268817000L);
        assertThat(TableJoin.millis("1794268817000")).isEqualTo(1794268817000L);
        assertThat(TableJoin.millis("")).isNull();
        assertThat(TableJoin.millis("yesterday")).isNull();
    }

    @Test
    void aRowWithoutATimeMatchesNothingAndIsCounted() {
        final Path left = file("left.csv", "user,time\nli.wei,soon\nanja,2026-11-10T00:00:00Z\n");
        final Path right = file("right.csv", "user,time\nli.wei,2026-11-10T00:00:00Z\nanja,2026-11-10T00:00:01Z\n");

        final Joined joined = TableJoin.join(left, Format.CSV, right, Format.CSV,
                new Spec(List.of("user"), List.of(), Keep.BOTH, new Within("time", null, 60, false)));

        assertThat(joined.rows()).extracting(row -> row.getFirst()).containsExactly("anja");
        assertThat(joined.untimed()).isEqualTo(1);
    }

    @Test
    void withinIsInclusiveAtItsEnds() {
        final Within after = new Within("t", null, 10, true);
        assertThat(TableJoin.within(after, 1_000L, 1_000L)).isTrue();
        assertThat(TableJoin.within(after, 1_000L, 11_000L)).isTrue();
        assertThat(TableJoin.within(after, 1_000L, 11_001L)).isFalse();
        assertThat(TableJoin.within(after, 1_000L, 999L)).isFalse();
        assertThat(TableJoin.within(new Within("t", null, 10, false), 11_000L, 1_000L)).isTrue();
        assertThat(TableJoin.within(after, null, 1_000L)).isFalse();
    }

    // On-site periods, by host: one closed, one overlapping it, one open (no end).
    private static final String PERIODS = """
            host,kind,start,end
            h1,on_site,2026-11-10T09:00:00Z,2026-11-10T12:00:00Z
            h1,on_site,2026-11-10T11:00:00Z,2026-11-10T13:00:00Z
            h2,on_site,2026-11-10T09:00:00Z,2026-11-10T10:00:00Z
            h2,on_site,2026-11-10T14:00:00Z,
            """;
    private static final String EVENTS = """
            host,time,what
            h1,2026-11-10T08:59:59Z,early
            h1,2026-11-10T09:00:00Z,at start
            h1,2026-11-10T11:30:00Z,in both
            h1,2026-11-10T13:00:00Z,at end
            h2,2026-11-10T09:30:00Z,in h2
            h2,2026-11-10T14:00:00Z,open
            h2,2026-11-10T15:00:00Z,past open
            h3,2026-11-10T09:30:00Z,no periods
            """;

    @Test
    void duringMatchesATimeFromAnIntervalsStartUpToButNotItsEnd() {
        final Joined joined = during(new Spec(List.of("host"), List.of(), Keep.BOTH, null,
                new During("time", "start", "end")));

        assertThat(joined.columns()).containsExactly("host", "time", "what", "kind", "start", "end");
        assertThat(joined.rows()).extracting(row -> row.get(2) + "@" + row.get(4))
                .containsExactly("at start@2026-11-10T09:00:00Z",
                        "in both@2026-11-10T09:00:00Z",
                        "in both@2026-11-10T11:00:00Z",
                        "in h2@2026-11-10T09:00:00Z",
                        "open@2026-11-10T14:00:00Z",
                        "past open@2026-11-10T14:00:00Z");
        assertThat(joined.leftMatched()).isEqualTo(5);
        assertThat(joined.openIntervals()).isEqualTo(1);
    }

    @Test
    void anOpenIntervalRunsToTheLatestTimeInEitherTableIncluded() {
        final Path periods = file("open.csv", """
                start,end
                2026-11-10T09:00:00Z,
                2026-11-10T08:00:00Z,2026-11-10T10:00:00Z
                """);
        final Path events = file("times.csv", "time\n2026-11-10T10:00:00Z\n2026-11-10T10:00:01Z\n");
        final Path later = file("later.csv", "time\n2026-11-10T12:00:00Z\n");

        final Joined joined = TableJoin.join(events, Format.CSV, periods, Format.CSV,
                new Spec(List.of(), List.of(), Keep.BOTH, null, new During("time", "start", "end")));

        // The latest time is the last event's, 10:00:01: the open row holds both events (the closed row ends at 10:00,
        // not holding it), as a period still open at the end of the data holds the events after its start.
        assertThat(joined.rows()).containsExactly(List.of("2026-11-10T10:00:00Z", "2026-11-10T09:00:00Z", ""),
                List.of("2026-11-10T10:00:01Z", "2026-11-10T09:00:00Z", ""));
        final Joined toLater = TableJoin.join(later, Format.CSV, periods, Format.CSV,
                new Spec(List.of(), List.of(), Keep.BOTH, null, new During("time", "start", "end")));
        assertThat(toLater.rows()).containsExactly(List.of("2026-11-10T12:00:00Z", "2026-11-10T09:00:00Z", ""));
    }

    @Test
    void duringWithNoKeysMatchesEveryIntervalAndUnmatchedKeepsTheRowsInNone() {
        final Joined unmatched = during(new Spec(List.of(), List.of(), Keep.UNMATCHED, null,
                new During("time", "start", "end")));

        // An open period runs to the data's end (the last event, 15:00, included), so 15:00 is in it.
        assertThat(unmatched.rows()).extracting(row -> row.get(2)).containsExactly("early", "at end");
        final Joined byHost = during(new Spec(List.of("host"), List.of(), Keep.UNMATCHED, null,
                new During("time", "start", "end")));
        assertThat(byHost.rows()).extracting(row -> row.get(2)).containsExactly("early", "at end", "no periods");
    }

    @Test
    void duringComparesTimesInAnyZoneAsInstants() {
        final Path periods = file("zoned.csv", "start,end\n2026-11-10T09:00:00+10:00,2026-11-10T10:00:00+10:00\n");
        final Path events = file("utc.csv", """
                time
                2026-11-09T23:30:00Z
                2026-11-10 00:30:00
                1794268800000
                """);

        final Joined joined = TableJoin.join(events, Format.CSV, periods, Format.CSV,
                new Spec(List.of(), List.of(), Keep.BOTH, null, new During("time", "start", "end")));

        // 09:30 at +10:00 is 23:30 UTC; a time with no zone is UTC (00:30, past the end); 1794268800000 is 2026-11-10
        // 00:00 UTC, past the end too.
        assertThat(joined.rows()).extracting(row -> row.getFirst()).containsExactly("2026-11-09T23:30:00Z");
    }

    @Test
    void anIntervalOrTimeThatCantBeReadMatchesNothingAndIsCounted() {
        final Path periods = file("bad.csv", """
                start,end
                soon,2026-11-10T10:00:00Z
                2026-11-10T10:00:00Z,2026-11-10T09:00:00Z
                2026-11-10T08:00:00Z,later
                2026-11-10T08:00:00Z,2026-11-10T11:00:00Z
                """);
        final Path events = file("some.csv", "time\n2026-11-10T09:00:00Z\nnot a time\n");

        final Joined joined = TableJoin.join(events, Format.CSV, periods, Format.CSV,
                new Spec(List.of(), List.of(), Keep.BOTH, null, new During("time", "start", "end")));

        assertThat(joined.rows()).hasSize(1);
        assertThat(joined.unreadIntervals()).isEqualTo(3);
        assertThat(joined.untimed()).isEqualTo(1);
    }

    @Test
    void noMatchGivesNoRows() {
        final Joined joined = during(new Spec(List.of("what"), List.of("kind"), Keep.BOTH, null,
                new During("time", "start", "end")));

        assertThat(joined.rows()).isEmpty();
        assertThat(joined.leftMatched()).isZero();
    }

    @Test
    void manyOverlappingIntervalsAreAllFoundAndTheRowsMadeAreCapped() {
        final StringBuilder periods = new StringBuilder("start,end\n");
        for (int i = 0; i < 50; i++) {
            periods.append("2026-11-10T0").append(i % 10).append(":00:00Z,2026-11-10T10:00:00Z\n");
        }
        final StringBuilder events = new StringBuilder("time\n");
        for (int i = 0; i < 10; i++) {
            events.append("2026-11-10T09:30:00Z\n");
        }
        final Path right = file("many.csv", periods.toString());
        final Path left = file("at.csv", events.toString());
        final Spec spec = new Spec(List.of(), List.of(), Keep.BOTH, null, new During("time", "start", "end"));

        assertThat(TableJoin.join(left, Format.CSV, right, Format.CSV, spec).rows()).hasSize(500);
        assertThatThrownBy(() -> TableJoin.join(left, Format.CSV, right, Format.CSV, spec, 499))
                .isInstanceOf(WorkspaceException.class)
                .hasMessageContaining("The join makes more than 499 rows");
    }

    @Test
    void duringInvalidInputIsRefusedSayingWhy() {
        assertThatThrownBy(() -> during(new Spec(List.of(), List.of(), Keep.BOTH, new Within("time", null, 5, false),
                new During("time", "start", "end"))))
                .hasMessage("Give join.within or join.during, not both.");
        assertThatThrownBy(() -> during(new Spec(List.of(), List.of(), Keep.BOTH, null,
                new During("when", "start", "end"))))
                .hasMessageContaining("no column 'when' in the table");
        assertThatThrownBy(() -> during(new Spec(List.of(), List.of(), Keep.BOTH, null,
                new During("time", "from", "end"))))
                .hasMessageContaining("no column 'from' in join.path");
    }

    private Joined during(final Spec spec) {
        return TableJoin.join(file("events.csv", EVENTS), Format.CSV, file("periods.csv", PERIODS), Format.CSV, spec);
    }

    private Joined join(final Spec spec) {
        return TableJoin.join(file("accesses.csv", ACCESSES), Format.CSV, file("deletes.csv", DELETES), Format.CSV,
                spec);
    }

    private Path file(final String name, final String content) {
        try {
            return Files.writeString(tempDir.resolve(name), content);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
