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

import stroom.ai.impl.FakeTabWorkspace;
import stroom.ai.impl.tools.compare.AggregateQuery.Bucket;
import stroom.ai.impl.tools.compare.AggregateQuery.Kind;
import stroom.ai.impl.tools.compare.AggregateQuery.Metric;
import stroom.ai.impl.tools.compare.AggregateRunner.Context;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.task.api.TaskTerminatedException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// A population screen's pages ([ScreenPages]): an aggregate by person read a page at a time in person order, each
/// person given once with their rows from every page; the pages kept, so a stopped read resumes after its last page
/// kept and a re-screen fetches only the new days; an aggregate not by time read whole each time.
class TestScreenPages {

    private static final int CHAT = 3;
    private static final ZoneId ZONE = ZoneId.of("Australia/Sydney");
    private static final LocalDate FROM = LocalDate.of(2026, 3, 2);
    private static final LocalDate TO = LocalDate.of(2026, 4, 27);
    private static final String ROOT = "/outputs/compare/";
    private static final String FOLDER = ROOT + "population/pages/";
    // Another screen's pages in the same chat (another where condition).
    private static final String OTHER = ROOT + "population/host.name_h1/pages/";

    @TempDir
    Path tempDir;

    private FakeTabWorkspace files;
    private CompareFixtures fixtures;
    private final Context context = new Context(ZONE, Duration.ofMinutes(1), 1, () -> false);

    @BeforeEach
    void setUp() {
        files = new FakeTabWorkspace(tempDir);
        fixtures = new CompareFixtures(ZONE);
        for (int i = 0; i < 6; i++) {
            fixtures.workdays("p" + i, FROM, TO.plusDays(14), 9, 11, date -> 2, date -> Map.of("host.name",
                    "h" + (date.getDayOfMonth() % 3)));
        }
        // Small pages, so a person's rows are cut across them.
        fixtures.aggregates().pageSize(7);
    }

    @Test
    void anAggregateIsReadAPersonAtATimeAcrossPages() {
        final AggregateQuery query = daily(FROM, TO);

        final Map<String, List<Map<String, String>>> read = readAll(pages(), query);

        assertThat(read.keySet()).containsExactly("p0", "p1", "p2", "p3", "p4", "p5");
        // Each person's every working day, the person taken out.
        assertThat(read.get("p0")).hasSize(40).allSatisfy(row -> assertThat(row)
                .containsOnlyKeys(AggregateQuery.BUCKET_COLUMN, ActivityProfiles.EVENTS)
                .containsEntry(ActivityProfiles.EVENTS, "4"));
        assertThat(fixtures.aggregates().paged()).hasSize(6 * 40 / 7 + 2);
    }

    @Test
    void aStoppedReadKeepsItsPagesAndARerunResumesAfterTheLast() {
        final AggregateQuery query = daily(FROM, TO);
        final AtomicInteger pages = new AtomicInteger();
        fixtures.aggregates().onPage(() -> {
            if (pages.incrementAndGet() > 12) {
                throw new TaskTerminatedException();
            }
        });
        assertThatThrownBy(() -> readAll(pages(), query)).isInstanceOf(TaskTerminatedException.class);
        assertThat(files.content(FOLDER + ScreenPages.INDEX_FILE)).isPresent();

        fixtures.aggregates().onPage(() -> {
        });
        fixtures.aggregates().paged().clear();
        final ScreenPages again = pages();
        final Map<String, List<Map<String, String>>> read = readAll(again, query);

        // Every row, the 12 pages kept read back and only the rest fetched.
        assertThat(read.values().stream().mapToInt(List::size).sum()).isEqualTo(6 * 40);
        assertThat(read.get("p3")).hasSize(40);
        assertThat(again.pagesHeld()).isEqualTo(12);
        assertThat(fixtures.aggregates().paged()).hasSize(6 * 40 / 7 + 2 - 12);
    }

    @Test
    void aRescreenFetchesOnlyTheDaysThePagesKeptDontHold() {
        readAll(pages(), daily(FROM, TO));
        fixtures.aggregates().paged().clear();

        // A week later: the same baseline start, a week more.
        final ScreenPages later = pages();
        final AggregateQuery longer = daily(FROM, TO.plusDays(7));
        assertThat(later.heldUntil(longer)).contains(start(TO.minusDays(1)));
        final Map<String, List<Map<String, String>>> read = readAll(later, longer);

        // Fetched from the last day kept (it may have been part of a day), the rest read back.
        assertThat(fixtures.aggregates().paged()).isNotEmpty().allSatisfy(query ->
                assertThat(query.from()).isEqualTo(start(TO.minusDays(1))));
        assertThat(read.get("p0")).hasSize(45);
        assertThat(read.get("p0").stream().map(row -> row.get(AggregateQuery.BUCKET_COLUMN)).distinct().count())
                .isEqualTo(45);
        assertThat(later.pagesHeld()).isPositive();

        // And a period starting later uses what it holds from its own start.
        fixtures.aggregates().paged().clear();
        final Map<String, List<Map<String, String>>> moved = readAll(pages(), daily(FROM.plusDays(7),
                TO.plusDays(7)));
        assertThat(moved.get("p0")).hasSize(40);
        assertThat(fixtures.aggregates().paged()).allSatisfy(query ->
                assertThat(query.from()).isEqualTo(start(TO.plusDays(6))));
    }

    @Test
    void anAggregateNotByTimeIsReadWholeEachTime() {
        final List<Metric> metrics = List.of(new Metric(Kind.COUNT, null, ActivityProfiles.EVENTS));
        final AggregateQuery seen = new AggregateQuery(CompareFixtures.SOURCE, Map.of(), start(FROM), start(TO),
                Bucket.NONE, List.of(CompareFixtures.PERSON_FIELD, "host.name"), metrics, ActivityProfiles.MAX_ROWS);
        readAll(pages(), seen);
        fixtures.aggregates().paged().clear();

        final ScreenPages again = pages();
        assertThat(again.heldUntil(seen)).isEmpty();
        final Map<String, List<Map<String, String>>> read = readAll(again, seen);

        assertThat(read.get("p1")).extracting(row -> row.get(AggregateQuery.groupColumn(0)))
                .containsExactlyInAnyOrder("h0", "h1", "h2");
        assertThat(fixtures.aggregates().paged()).isNotEmpty().allSatisfy(query ->
                assertThat(query.from()).isEqualTo(start(FROM)));
        assertThat(again.pagesHeld()).isZero();
    }

    @Test
    void everyPageAndIndexIsWrittenAsAKeptPageHeldApartFromTheWorkspaceCaps() {
        fixtures.aggregates().pageSize(2);
        readAll(pages(), daily(FROM, TO));
        readAll(pages(OTHER, Long.MAX_VALUE), daily(FROM, TO));

        // Every file the screen keeps is a kept page (in a pages folder, held apart from the chat's and user's
        // caps), never an ordinary file.
        assertThat(files.paths()).isNotEmpty();
        assertThat(files.keptPages()).containsExactlyInAnyOrderElementsOf(files.paths());
        // The folders compare_activity's population screen uses are the ones the workspace holds apart.
        for (final String folder : List.of(CompareActivityTool.FOLDER + CompareActivityTool.POPULATION + "/"
                                           + CompareActivityTool.PAGES_FOLDER, CompareActivityTool.FOLDER
                                                                               + CompareActivityTool.POPULATION
                                                                               + "/host.name_h1/"
                                                                               + CompareActivityTool.PAGES_FOLDER)) {
            assertThat(ChatWorkspace.isKeptPagesPath(WorkspacePath.parse(folder + ScreenPages.INDEX_FILE)))
                    .as(folder).isTrue();
            assertThat(ChatWorkspace.isKeptPagesPath(WorkspacePath.parse(folder + "s1/0.jsonl"))).as(folder)
                    .isTrue();
        }
    }

    @Test
    void pagesPastAChunkAreKeptInMoreChunksAndReadBack() {
        fixtures.aggregates().pageSize(2);
        final AggregateQuery query = daily(FROM, TO);
        readAll(pages(), query);
        assertThat(files.paths()).anySatisfy(path -> assertThat(path).startsWith(FOLDER).endsWith("/0.jsonl"))
                .anySatisfy(path -> assertThat(path).startsWith(FOLDER).endsWith("/1.jsonl"));

        fixtures.aggregates().paged().clear();
        final ScreenPages again = pages();
        final Map<String, List<Map<String, String>>> read = readAll(again, daily(FROM, TO.plusDays(1)));

        assertThat(read.get("p5")).hasSize(41);
        assertThat(again.pagesHeld()).isGreaterThan(ScreenPages.CHUNK_PAGES);
    }

    @Test
    void pastTheChatsCapTheOldestPagesKeptAreDroppedFirstAndARescreenFetchesThoseDaysAgain() {
        final AggregateQuery query = daily(FROM, TO);
        readAll(pages(OTHER, Long.MAX_VALUE), query);
        final long one = keptBytes(OTHER);
        assertThat(one).isPositive();

        // The same aggregate kept again by another screen: the two pass a cap of one and a half.
        final ScreenPages capped = pages(FOLDER, one * 3 / 2);
        readAll(capped, query);

        assertThat(capped.notes()).singleElement().asString()
                .startsWith("The pages kept for a re-screen passed the chat's cap (")
                .contains("stroom.ai.workspace.maxKeptPagesBytes), so the oldest kept were dropped: 2026-03-02 to "
                          + "2026-04-26 (" + OTHER + ")")
                .endsWith("A re-screen fetches those days again.");
        assertThat(files.paths().stream().filter(path -> path.startsWith(OTHER) && path.endsWith(".jsonl")))
                .isEmpty();
        assertThat(keptBytes(FOLDER)).isPositive();
        assertThat(keptBytes(OTHER) + keptBytes(FOLDER)).isLessThanOrEqualTo(one * 3 / 2);

        // The screen whose pages were dropped fetches its days again; the other's are read back.
        fixtures.aggregates().paged().clear();
        final ScreenPages dropped = pages(OTHER, Long.MAX_VALUE);
        assertThat(dropped.heldUntil(query)).isEmpty();
        assertThat(readAll(dropped, query).get("p0")).hasSize(40);
        assertThat(dropped.pagesHeld()).isZero();
        assertThat(fixtures.aggregates().paged()).hasSize(6 * 40 / 7 + 2);
        fixtures.aggregates().paged().clear();
        final ScreenPages kept = pages(FOLDER, Long.MAX_VALUE);
        readAll(kept, query);
        assertThat(kept.pagesHeld()).isPositive();
    }

    @Test
    void aScreensOwnPagesPastTheCapAreNoLongerKeptAndItSaysSo() {
        fixtures.aggregates().pageSize(2);
        final ScreenPages capped = pages(FOLDER, 1);

        final Map<String, List<Map<String, String>>> read = readAll(capped, daily(FROM, TO));

        // Every row still read: only the keeping stops, after the first chunk.
        assertThat(read.get("p5")).hasSize(40);
        assertThat(capped.notes()).singleElement().asString()
                .startsWith("The pages this screen read pass the chat's cap on pages kept for a re-screen (")
                .endsWith("on their own: the rest weren't kept, so a re-screen reads them again.");
        assertThat(files.paths()).noneSatisfy(path -> assertThat(path).startsWith(FOLDER).endsWith("/1.jsonl"));
    }

    @Test
    void cursorsOfASourceAreMergedAPersonAtATime() {
        final ScreenPages pages = pages();
        final Map<String, ScreenPages.Cursor> cursors = new LinkedHashMap<>();
        cursors.put("daily", pages.open("daily", daily(FROM, TO)));
        // Only some people have this host.
        cursors.put("hosts", pages.open("hosts", new AggregateQuery(CompareFixtures.SOURCE,
                Map.of("host.name", List.of("h0")), start(FROM), start(TO), Bucket.NONE,
                List.of(CompareFixtures.PERSON_FIELD), List.of(new Metric(Kind.COUNT, null,
                ActivityProfiles.EVENTS)), ActivityProfiles.MAX_ROWS)));
        final ScreenPages.Merged merged = ScreenPages.merged(cursors);

        final List<String> order = new ArrayList<>();
        Optional<ScreenPages.Person> next = merged.next();
        while (next.isPresent()) {
            order.add(next.get().person());
            assertThat(next.get().rows()).containsOnlyKeys("daily", "hosts");
            assertThat(next.get().rows().get("daily")).hasSize(40);
            assertThat(next.get().rows().get("hosts")).hasSize(1);
            next = merged.next();
        }
        merged.close();

        assertThat(order).containsExactly("p0", "p1", "p2", "p3", "p4", "p5");
    }

    @Test
    void keysSortByCodePointAsElasticsearchSortsTerms() {
        assertThat(List.of("b", "a", "B", "é", "aa").stream().sorted(AggregateRunner.KEY_ORDER).toList())
                .containsExactly("B", "a", "aa", "b", "é");
        // A character past the basic plane after one within it, as its UTF-8 bytes sort.
        assertThat(AggregateRunner.KEY_ORDER.compare("😀", "�")).isPositive();
        assertThat(AggregateRunner.KEY_ORDER.compare("20", "100")).isNegative();
    }

    private ScreenPages pages() {
        return pages(FOLDER, Long.MAX_VALUE);
    }

    private ScreenPages pages(final String folder, final long maxKeptBytes) {
        return new ScreenPages(fixtures.aggregates(), new SessionWorkspace(files.workspace(), CHAT), folder, context,
                ScreenPages.PAGE_SIZE, ROOT, maxKeptBytes);
    }

    // The bytes of the pages kept in a folder (its index and chunks).
    private long keptBytes(final String folder) {
        return files.paths().stream()
                .filter(path -> path.startsWith(folder))
                .mapToLong(path -> files.content(path).orElseThrow().getBytes(StandardCharsets.UTF_8).length)
                .sum();
    }

    private static AggregateQuery daily(final LocalDate from, final LocalDate to) {
        return new AggregateQuery(CompareFixtures.SOURCE, Map.of(), start(from), start(to), Bucket.DAY,
                List.of(CompareFixtures.PERSON_FIELD), List.of(new Metric(Kind.COUNT, null, ActivityProfiles.EVENTS)),
                ActivityProfiles.MAX_ROWS);
    }

    private static Instant start(final LocalDate date) {
        return date.atStartOfDay(ZONE).toInstant();
    }

    // Every person's rows, the cursor closed whatever happens.
    private static Map<String, List<Map<String, String>>> readAll(final ScreenPages pages,
                                                                 final AggregateQuery query) {
        final ScreenPages.Merged merged = ScreenPages.merged(Map.of("q", pages.open("q", query)));
        final Map<String, List<Map<String, String>>> read = new LinkedHashMap<>();
        try {
            Optional<ScreenPages.Person> next = merged.next();
            while (next.isPresent()) {
                read.put(next.get().person(), next.get().rows().get("q"));
                next = merged.next();
            }
        } finally {
            merged.close();
        }
        return read;
    }
}
