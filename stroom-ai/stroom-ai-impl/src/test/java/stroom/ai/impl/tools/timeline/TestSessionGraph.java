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

import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Activity;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Preceding;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.SessionWords;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.StrongLinks;
import stroom.ai.impl.tools.timeline.Leiden.Link;
import stroom.ai.impl.tools.timeline.TimelineSessions.Session;

import com.sun.management.ThreadMXBean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/// The characterisation's graph of sessions ([SessionGraph]), and the lookups that place items ([Preceding],
/// [StrongLinks]): the same as comparing every pair and keeping each session's top gave (done the simple way below),
/// the same as comparing every pair gave (the old code, kept below) where the bounds don't bite, over a range of
/// inputs, and many thousands of sessions linked in modest time and memory.
class TestSessionGraph {

    @ParameterizedTest
    @CsvSource({
            // sessions, documents, vocabulary, skew, shuffled, seed
            "0, 5, 10, 1, false, 1",
            "1, 5, 10, 1, false, 2",
            "2, 1, 3, 1, false, 3",
            "40, 4, 20, 1, false, 4",
            "40, 4, 20, 3, true, 5",
            "300, 30, 200, 1, false, 6",
            "300, 30, 200, 3, false, 7",
            "300, 300, 50, 2, true, 8",
            "1500, 150, 1000, 1, false, 9",
            "1000, 100, 800, 3, false, 10",
            "1500, 1000, 3000, 2, true, 11"
    })
    void theLinksAndHowEachSessionIsLinkedAreAsComparingEveryPairAndKeepingEachTopGave(final int count,
                                                                                       final int documents,
                                                                                       final int vocabulary,
                                                                                       final double skew,
                                                                                       final boolean shuffled,
                                                                                       final long seed) {
        final Random random = new Random(seed);
        final List<Session> sessions = new ArrayList<>(SessionGraphInputs.sessions(random, count, documents,
                vocabulary, skew));
        if (shuffled) {
            // Sessions not in their numbers' order, so a pair's shared words and its time are keyed apart.
            Collections.shuffle(sessions, random);
        }
        final Inputs inputs = Inputs.of(sessions);

        final Map<String, Set<String>> why = new HashMap<>();
        final List<Link> expected = BoundedLinks.links(sessions, inputs.words(), inputs.idf(),
                inputs.artifactsKept(), why);
        final SessionGraph graph = SessionGraph.of(sessions, inputs.words(), inputs.idf(), inputs.artifactsKept());

        assertThat(graph.links()).containsExactlyElementsOf(expected);
        assertClustersAndHows(graph, inputs, expected, why);
        if (count >= 300) {
            // The inputs are linked enough to say something, and enough for the bounds to bite.
            assertThat(expected).isNotEmpty();
            assertThat(bite(sessions, inputs)).isTrue();
        }
    }

    @ParameterizedTest
    @CsvSource({
            // sessions, documents, vocabulary, skew, shuffled, seed
            "0, 5, 10, 1, false, 1",
            "2, 1, 3, 1, false, 3",
            "30, 30, 400, 1, false, 12",
            "60, 60, 2000, 1, false, 13",
            "80, 80, 3000, 2, true, 14",
            "90, 40, 4000, 1, true, 15"
    })
    void whereNoSessionHasMoreThanTheTopsLinksAndNoTermsSpanTheWindowTheLinksAreAsComparingEveryPairGave(
            final int count,
            final int documents,
            final int vocabulary,
            final double skew,
            final boolean shuffled,
            final long seed) {
        final Random random = new Random(seed);
        final List<Session> sessions = new ArrayList<>(SessionGraphInputs.sessions(random, count, documents,
                vocabulary, skew));
        if (shuffled) {
            Collections.shuffle(sessions, random);
        }
        final Inputs inputs = Inputs.of(sessions);
        assertThat(bite(sessions, inputs)).as("the bounds bite").isFalse();

        final Map<String, Set<String>> why = new HashMap<>();
        final List<Link> expected = OldLinks.links(sessions, inputs.words(), inputs.idf(), inputs.artifactsKept(),
                why);
        final SessionGraph graph = SessionGraph.of(sessions, inputs.words(), inputs.idf(), inputs.artifactsKept());

        assertThat(graph.links()).containsExactlyElementsOf(expected);
        assertClustersAndHows(graph, inputs, expected, why);
        if (count >= 30) {
            assertThat(expected).isNotEmpty();
        }
    }

    @Test
    void sessionsSharingATermAreLinkedOnlyWhereTheyStartWithinTheWindow() {
        final long day = 24 * 60 * 60 * 1000L;
        for (final long apart : List.of(6 * day, 7 * day, 7 * day + 1, 8 * day)) {
            final List<Session> sessions = List.of(
                    session(1, 0, 60_000, "budget alpha"),
                    session(2, apart, apart + 60_000, "budget bravo"),
                    session(3, 20 * day, 20 * day + 60_000, "charlie"),
                    session(4, 30 * day, 30 * day + 60_000, "delta"));
            final Inputs inputs = Inputs.of(sessions);
            assertThat(inputs.idf()).containsKey("budget");

            final SessionGraph graph = SessionGraph.of(sessions, inputs.words(), inputs.idf(),
                    inputs.artifactsKept());

            if (apart <= SessionGraph.TERM_WINDOW_MS) {
                assertThat(graph.links()).as("%s ms apart", apart).extracting(Link::source, Link::target)
                        .containsExactly(tuple("s1", "s2"));
            } else {
                assertThat(graph.links()).as("%s ms apart", apart).isEmpty();
            }
        }
    }

    @Test
    void anArtifactsLinksAreNotBoundedByTheWindow() {
        final long day = 24 * 60 * 60 * 1000L;
        final List<Session> sessions = List.of(
                session(1, 0, 60_000, "Ledger redesign.docx - Word"),
                session(2, 30 * day, 30 * day + 60_000, "Ledger redesign.docx - Word"));
        final Inputs inputs = Inputs.of(sessions);

        final SessionGraph graph = SessionGraph.of(sessions, inputs.words(), inputs.idf(), inputs.artifactsKept());

        assertThat(graph.links()).extracting(Link::source, Link::target).containsExactly(tuple("s1", "s2"));
        assertThat(graph.strongestFor("s1", new int[]{0, 0})).isEqualTo(ActivityCharacterisation.BY_ARTIFACT);
    }

    @Test
    void eachSessionKeepsItsStrongestTermsLinksAndEveryArtifactAndTimeLink() {
        final List<Session> sessions = topsSessions();
        final Inputs inputs = Inputs.of(sessions);
        assertThat(inputs.idf()).containsKeys("alpha", "bravo", "charlie", "delta");

        final SessionGraph graph = SessionGraph.of(sessions, inputs.words(), inputs.idf(), inputs.artifactsKept());

        final Set<String> linked = new LinkedHashSet<>();
        graph.links().forEach(link -> linked.add(link.source() + "-" + link.target()));
        // Ties go to the lower ids: each of s1 to s20 keeps the first 20 others, each of s21 to s26 keeps s1 to s20,
        // so only the links among s21 to s26 (15 of them) are in neither end's top.
        for (int i = 1; i <= 26; i++) {
            for (int j = i + 1; j <= 26; j++) {
                assertThat(linked.contains("s" + i + "-s" + j)).as("s%s-s%s", i, j).isEqualTo(i <= 20);
            }
        }
        // Kept whatever their rank: the time link, and every one of the document's.
        assertThat(linked).contains("s1-s27");
        for (int i = 28; i <= 52; i++) {
            for (int j = i + 1; j <= 52; j++) {
                assertThat(linked).contains("s" + i + "-s" + j);
            }
        }
        assertThat(graph.links()).hasSize(26 * 25 / 2 - 15 + 1 + 25 * 24 / 2);
        assertThat(graph.links()).containsExactlyElementsOf(BoundedLinks.links(sessions, inputs.words(),
                inputs.idf(), inputs.artifactsKept(), new HashMap<>()));
    }

    @Test
    void aSmallerTopKeepsFewerTermsLinksAndStillEveryArtifactAndTimeLink() {
        final List<Session> sessions = topsSessions();
        final Inputs inputs = Inputs.of(sessions);

        final SessionGraph graph = SessionGraph.of(sessions, inputs.words(), inputs.idf(), inputs.artifactsKept(), 5);

        final Set<String> linked = new LinkedHashSet<>();
        graph.links().forEach(link -> linked.add(link.source() + "-" + link.target()));
        // Ties go to the lower ids: each of s1 to s5 keeps the first 5 others, each of s6 to s26 keeps s1 to s5, so
        // only the links with one end in s1 to s5 are in either end's top.
        for (int i = 1; i <= 26; i++) {
            for (int j = i + 1; j <= 26; j++) {
                assertThat(linked.contains("s" + i + "-s" + j)).as("s%s-s%s", i, j).isEqualTo(i <= 5);
            }
        }
        // Kept whatever their rank: the time link, and every one of the document's.
        assertThat(linked).contains("s1-s27");
        for (int i = 28; i <= 52; i++) {
            for (int j = i + 1; j <= 52; j++) {
                assertThat(linked).contains("s" + i + "-s" + j);
            }
        }
        assertThat(graph.links()).hasSize(25 + 24 + 23 + 22 + 21 + 1 + 25 * 24 / 2);
        assertThat(graph.links()).hasSizeLessThan(SessionGraph.of(sessions, inputs.words(), inputs.idf(),
                inputs.artifactsKept()).links().size());
        assertThat(graph.links()).containsExactlyElementsOf(BoundedLinks.links(sessions, inputs.words(),
                inputs.idf(), inputs.artifactsKept(), new HashMap<>(), 5));
    }

    @ParameterizedTest
    @CsvSource({
            // sessions, documents, vocabulary, skew, shuffled, seed, top links
            "300, 30, 200, 1, false, 6, 1",
            "300, 30, 200, 3, true, 7, 3",
            "1000, 100, 800, 3, false, 10, 7"
    })
    void anyTopGivesTheLinksComparingEveryPairAndKeepingEachTopGave(final int count,
                                                                     final int documents,
                                                                     final int vocabulary,
                                                                     final double skew,
                                                                     final boolean shuffled,
                                                                     final long seed,
                                                                     final int topLinks) {
        final Random random = new Random(seed);
        final List<Session> sessions = new ArrayList<>(SessionGraphInputs.sessions(random, count, documents,
                vocabulary, skew));
        if (shuffled) {
            Collections.shuffle(sessions, random);
        }
        final Inputs inputs = Inputs.of(sessions);

        final List<Link> expected = BoundedLinks.links(sessions, inputs.words(), inputs.idf(),
                inputs.artifactsKept(), new HashMap<>(), topLinks);
        final List<Link> links = SessionGraph.of(sessions, inputs.words(), inputs.idf(), inputs.artifactsKept(),
                topLinks).links();

        assertThat(links).containsExactlyElementsOf(expected);
        assertThat(links).hasSizeLessThan(SessionGraph.of(sessions, inputs.words(), inputs.idf(),
                inputs.artifactsKept()).links().size());
    }

    @Test
    void theDefaultTopIsTheSettingsDefault() {
        final List<Session> sessions = topsSessions();
        final Inputs inputs = Inputs.of(sessions);

        assertThat(new AiWorkspaceConfig().getCharacteriseTopLinks()).isEqualTo(SessionGraph.TOP_K);
        assertThat(SessionGraph.of(sessions, inputs.words(), inputs.idf(), inputs.artifactsKept(),
                SessionGraph.TOP_K).links())
                .containsExactlyElementsOf(SessionGraph.of(sessions, inputs.words(), inputs.idf(),
                        inputs.artifactsKept()).links());
    }

    @Test
    void aTopOfLessThanOneIsRefused() {
        final List<Session> sessions = topsSessions();
        final Inputs inputs = Inputs.of(sessions);

        assertThatThrownBy(() -> SessionGraph.of(sessions, inputs.words(), inputs.idf(), inputs.artifactsKept(), 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("topLinks");
        assertThatThrownBy(() -> SessionGraph.of(sessions, inputs.words(), inputs.idf(), inputs.artifactsKept(),
                -1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theSameInputsGiveTheSameLinks() {
        final List<Session> sessions = new ArrayList<>(SessionGraphInputs.sessions(new Random(21), 1500, 150, 300,
                3));
        Collections.shuffle(sessions, new Random(22));
        final Inputs inputs = Inputs.of(sessions);

        final List<Link> first = SessionGraph.of(sessions, inputs.words(), inputs.idf(), inputs.artifactsKept())
                .links();
        final List<Link> second = SessionGraph.of(sessions, inputs.words(), inputs.idf(), inputs.artifactsKept())
                .links();

        assertThat(second).containsExactlyElementsOf(first);
        assertThat(bite(sessions, inputs)).isTrue();
    }

    @Test
    @Timeout(60)
    void aTermInManySessionsOfOneWeekLinksEachOnlyToItsTop() {
        // 20,000 sessions in under a week, 40% sharing a term: every pair of those linked was ~32 million links.
        final int count = 20_000;
        final List<Session> sessions = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            final long start = 30_000L * i;
            sessions.add(session(i, start, start + 10_000, i % 5 < 2
                    ? "shared note" + i
                    : "other" + i));
        }
        final Inputs inputs = Inputs.of(sessions);
        assertThat(inputs.idf()).containsKey("shared");

        final long before = allocated();
        final SessionGraph graph = SessionGraph.of(sessions, inputs.words(), inputs.idf(), inputs.artifactsKept());
        final long allocated = allocated() - before;

        // Each session's top, and the time links (each session and the next).
        assertThat(graph.links()).hasSizeLessThanOrEqualTo(count * SessionGraph.TOP_K + count - 1);
        assertThat(graph.links()).hasSizeGreaterThan(count - 1);
        if (allocated >= 0) {
            assertThat(allocated).isLessThan(300L * 1024 * 1024);
        }
        final List<String> ids = new ArrayList<>(inputs.words().keySet());
        assertThat(Leiden.clusters(ids, graph.links())).hasSize(count);
    }

    @Test
    void aSessionsLinksAddUpWhereItSharesWordsAndIsCloseInTime() {
        final List<Session> sessions = List.of(
                session(1, 0, 60_000, "Ledger redesign.docx - Word"),
                session(2, 90_000, 120_000, "Ledger redesign.docx - Word"),
                session(3, 600_000, 660_000, "Holiday flights - Chrome"),
                session(4, 6_000_000, 6_060_000, "Holiday flights - Chrome"),
                session(5, 9_000_000, 9_060_000, "Inbox"),
                session(6, 9_100_000, 9_160_000, "Calendar"));
        final Inputs inputs = Inputs.of(sessions);

        final SessionGraph graph = SessionGraph.of(sessions, inputs.words(), inputs.idf(), inputs.artifactsKept());

        assertThat(graph.links()).containsExactlyElementsOf(OldLinks.links(sessions, inputs.words(), inputs.idf(),
                inputs.artifactsKept(), new HashMap<>()));
        // The document's sessions share an artifact and are close in time; the flights' share an artifact only; the
        // mail's are close in time only.
        assertThat(graph.links()).extracting(Link::source, Link::target)
                .contains(tuple("s1", "s2"),
                        tuple("s3", "s4"),
                        tuple("s5", "s6"));
        final int[] together = {0, 0, 1, 1, 2, 2};
        assertThat(graph.strongestFor("s1", together)).isEqualTo(ActivityCharacterisation.BY_ARTIFACT);
        assertThat(graph.strongestFor("s5", together)).isEqualTo(ActivityCharacterisation.BY_TIME);
        // Apart, nothing links it within its cluster.
        assertThat(graph.strongestFor("s1", new int[]{0, 1, 2, 3, 4, 5})).isEqualTo(ActivityCharacterisation.BY_TIME);
        assertThat(graph.strongestFor("s99", together)).isEqualTo(ActivityCharacterisation.BY_TIME);
    }

    @Test
    void noSessionsMakeNoLinks() {
        final SessionGraph graph = SessionGraph.of(List.of(), Map.of(), Map.of(), Set.of());

        assertThat(graph.links()).isEmpty();
    }

    @Test
    @Timeout(60)
    void manyThousandsOfSessionsAreLinkedWithoutComparingEveryPair() {
        // Comparing every pair of 20,000 sessions is 200 million comparisons; only those sharing a key are made.
        final List<Session> sessions = SessionGraphInputs.sessions(new Random(20_000), 20_000, 4_000, 20_000, 1);
        final Inputs inputs = Inputs.of(sessions);

        final long before = allocated();
        final SessionGraph graph = SessionGraph.of(sessions, inputs.words(), inputs.idf(), inputs.artifactsKept());
        final long allocated = allocated() - before;

        // Fewer than before the window: shared terms link only sessions starting within a week of each other.
        assertThat(graph.links()).hasSizeBetween(10_000, 2_000_000);
        if (allocated >= 0) {
            // What it allocated, not only what it kept: well within a modest heap.
            assertThat(allocated).isLessThan(1_500L * 1024 * 1024);
        }
    }

    @ParameterizedTest
    @CsvSource({"0, 1", "1, 2", "5, 3", "60, 4", "400, 5"})
    void theSessionBeforeAnItemIsAsGoingThroughEverySessionGave(final int count, final long seed) {
        final Random random = new Random(seed);
        final List<Session> sessions = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            // Few distinct times, so many end alike, some at their start.
            final long start = 60_000L * random.nextInt(Math.max(1, count / 3));
            final long end = start + 60_000L * random.nextInt(3);
            sessions.add(session(i + 1, start, end, "x"));
        }
        Collections.shuffle(sessions, random);
        final Preceding preceding = new Preceding(sessions);

        for (final Session session : sessions) {
            assertThat(preceding.before(session, 0)).isSameAs(oldBefore(sessions, session, 0));
        }
        for (int t = -1; t < count + 2; t++) {
            final long time = 30_000L * t;
            assertThat(preceding.before(null, time)).isSameAs(oldBefore(sessions, null, time));
        }
    }

    @Test
    void theSessionBeforeIsTheLatestToEndByThenTheFirstOfThoseEndingAlike() {
        final Session first = session(1, 0, 100, "x");
        final Session second = session(2, 50, 100, "x");
        final Session third = session(3, 100, 100, "x");
        final Preceding preceding = new Preceding(List.of(first, second, third));

        assertThat(preceding.before(third, 0)).isSameAs(first);
        assertThat(preceding.before(first, 0)).isNull();
        assertThat(preceding.before(null, 99)).isNull();
        assertThat(preceding.before(null, 100)).isSameAs(first);
        assertThat(new Preceding(List.of()).before(null, 100)).isNull();
    }

    @ParameterizedTest
    @CsvSource({"0, 1", "1, 2", "30, 3", "200, 4"})
    void theAnchorAnItemIsStronglyLinkedToIsAsGoingThroughEveryAnchorGave(final int count, final long seed) {
        final Random random = new Random(seed);
        final Map<String, Double> idf = new HashMap<>();
        for (int w = 0; w < 40; w += 2) {
            idf.put("word" + w, 1.0);
        }
        final List<Activity> anchors = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            final List<String> artifacts = new ArrayList<>();
            for (int a = random.nextInt(3); a > 0; a--) {
                artifacts.add(phrase(random, 1 + random.nextInt(3)) + (random.nextBoolean()
                        ? ".docx"
                        : ""));
            }
            final List<String> terms = new ArrayList<>(new LinkedHashSet<>(List.of(
                    phrase(random, 1), phrase(random, 1), phrase(random, 1))));
            anchors.add(new Activity("a" + (i + 1), "x", artifacts, terms, List.of(), List.of(), 0, 0, 0, false,
                    List.of()));
        }
        final StrongLinks strongLinks = new StrongLinks(anchors, idf);

        for (int item = 0; item < 300; item++) {
            final String text = phrase(random, 1 + random.nextInt(8)) + (random.nextInt(4) == 0
                    ? ", Re: " + phrase(random, 2)
                    : "");
            assertThat(strongLinks.anchor(text)).as(text).isEqualTo(oldStrongLink(text, anchors, idf));
        }
    }

    @Test
    void anItemNamingAnArtifactAsWholeWordsOrTwoKeyTermsIsStronglyLinked() {
        final List<Activity> anchors = List.of(
                new Activity("a1", "x", List.of("Ledger redesign v2.docx"), List.of("ledger", "redesign"), List.of(),
                        List.of(), 0, 0, 0, false, List.of()),
                new Activity("a2", "x", List.of("Pricing"), List.of("pricing", "benchmarks"), List.of(), List.of(),
                        0, 0, 0, false, List.of()));
        final StrongLinks strongLinks = new StrongLinks(anchors, Map.of("pricing", 1.0, "benchmarks", 1.0,
                "ledger", 1.0));

        assertThat(strongLinks.anchor("The LEDGER redesign is ready")).isEqualTo("a1");
        assertThat(strongLinks.anchor("Notes on the ledger redesigned")).isNull();
        assertThat(strongLinks.anchor("pricing benchmarks for Q3")).isEqualTo("a2");
        // A term not significant doesn't count; a name under four characters isn't looked for.
        assertThat(strongLinks.anchor("the redesign of the ledger")).isNull();
        assertThat(strongLinks.anchor("")).isNull();
        assertThat(new StrongLinks(List.of(), Map.of()).anchor("anything")).isNull();
    }

    // ------------------------------------------------------------------------------------------------

    private static void assertClustersAndHows(final SessionGraph graph,
                                              final Inputs inputs,
                                              final List<Link> expected,
                                              final Map<String, Set<String>> why) {
        final List<String> ids = new ArrayList<>(inputs.words().keySet());
        final int[] clusters = Leiden.clusters(ids, graph.links());
        assertThat(clusters).containsExactly(Leiden.clusters(ids, expected));
        final Map<Integer, List<String>> byCluster = new HashMap<>();
        for (int i = 0; i < ids.size(); i++) {
            byCluster.computeIfAbsent(clusters[i], c -> new ArrayList<>()).add(ids.get(i));
        }
        for (final List<String> members : byCluster.values()) {
            for (final String member : members) {
                assertThat(graph.strongestFor(member, clusters))
                        .as(member)
                        .isEqualTo(OldLinks.strongestFor(member, members, why));
            }
        }
    }

    // Whether the bounds change anything: a session with more links than its top keeps, or sessions sharing a
    // significant term with starts further apart than the window.
    private static boolean bite(final List<Session> sessions, final Inputs inputs) {
        final Map<String, Set<String>> why = new HashMap<>();
        final List<Link> links = OldLinks.links(sessions, inputs.words(), inputs.idf(), inputs.artifactsKept(), why);
        final Map<String, Integer> degrees = new HashMap<>();
        for (final Link link : links) {
            degrees.merge(link.source(), 1, Integer::sum);
            degrees.merge(link.target(), 1, Integer::sum);
        }
        if (degrees.values().stream().anyMatch(degree -> degree > SessionGraph.TOP_K)) {
            return true;
        }
        final Map<String, Long> starts = new HashMap<>();
        sessions.forEach(session -> starts.put(session.id(), session.start()));
        for (final Link link : links) {
            if (why.getOrDefault(link.source() + "\u0000" + link.target(), Set.of())
                        .contains(ActivityCharacterisation.BY_TERMS)
                && Math.abs(starts.get(link.source()) - starts.get(link.target())) > SessionGraph.TERM_WINDOW_MS) {
                return true;
            }
        }
        return false;
    }

    private static String phrase(final Random random, final int words) {
        final List<String> chosen = new ArrayList<>();
        for (int i = 0; i < words; i++) {
            chosen.add(random.nextInt(6) == 0
                    ? "the"
                    : "word" + random.nextInt(40));
        }
        return String.join(" ", chosen);
    }

    // 26 sessions linked by terms alone, all as strongly, one linked to the first by time only, 25 sharing a
    // document, and others so the shared terms are significant.
    private static List<Session> topsSessions() {
        final long hour = 60 * 60_000L;
        final List<Session> sessions = new ArrayList<>();
        // 26 sessions sharing four terms alike, an hour apart: 25 links each, all as strong.
        for (int c = 1; c <= 26; c++) {
            sessions.add(session(c, c * hour, c * hour + 60_000, "alpha bravo charlie delta c" + c));
        }
        // One right after the first, sharing nothing: linked by time only, weaker than its terms' links.
        sessions.add(session(27, hour + 90_000, hour + 120_000, "echo"));
        // 25 sessions sharing a document, an hour apart: 24 links each.
        for (int a = 28; a <= 52; a++) {
            sessions.add(session(a, a * hour, a * hour + 60_000, "Plan.docx"));
        }
        // Others, so the shared terms are significant.
        for (int o = 53; o <= 72; o++) {
            sessions.add(session(o, o * hour, o * hour + 60_000, "other" + o));
        }
        return sessions;
    }

    private static Session session(final int number, final long start, final long end, final String title) {
        return new Session(number, number, "ws-01", "x.exe", start, end, List.of(title), Map.of(), List.of(),
                List.of(), null, null, null);
    }

    private static long allocated() {
        if (ManagementFactory.getThreadMXBean() instanceof final ThreadMXBean threads) {
            return threads.getCurrentThreadAllocatedBytes();
        }
        return -1;
    }

    // The old code: the session before an item, through every session.
    private static Session oldBefore(final List<Session> sessions, final Session session, final long time) {
        Session found = null;
        for (final Session other : sessions) {
            if (other == session) {
                continue;
            }
            if (other.end() <= (session == null
                    ? time
                    : session.start()) && (found == null || other.end() > found.end())) {
                found = other;
            }
        }
        return found;
    }

    // The old code: an item's strong link, through every anchor.
    private static String oldStrongLink(final String text, final List<Activity> anchors,
                                        final Map<String, Double> idf) {
        final String normalised = " " + ActivityCharacterisation.normalise(text) + " ";
        final Set<String> terms = ActivityCharacterisation.terms(text);
        for (final Activity anchor : anchors) {
            for (final String artifact : anchor.artifacts()) {
                final String name = ActivityCharacterisation.normalise(artifact);
                if (name.length() >= 4 && normalised.contains(" " + name + " ")) {
                    return anchor.id();
                }
            }
            final long shared = anchor.terms().stream()
                    .filter(term -> terms.contains(term) && idf.containsKey(term))
                    .count();
            if (shared >= 2) {
                return anchor.id();
            }
        }
        return null;
    }


    // --------------------------------------------------------------------------------


    // The graph's inputs, as the characterisation makes them.
    private record Inputs(Map<String, SessionWords> words, Map<String, Double> idf, Set<String> artifactsKept) {

        static Inputs of(final List<Session> sessions) {
            final Map<String, SessionWords> words = new LinkedHashMap<>();
            final Map<String, String> suffixes = ActivityCharacterisation.titleSuffixes(sessions);
            for (final Session session : sessions) {
                words.put(session.id(), SessionWords.of(session, Map.of(),
                        suffixes.get(Objects.requireNonNullElse(session.process(), "").toLowerCase(Locale.ROOT))));
            }
            final Map<String, Set<String>> termSessions = new HashMap<>();
            final Map<String, Set<String>> artifactSessions = new HashMap<>();
            for (final SessionWords session : words.values()) {
                session.terms().forEach(term -> termSessions.computeIfAbsent(term, t -> new LinkedHashSet<>())
                        .add(session.id()));
                session.artifacts().keySet().forEach(artifact -> artifactSessions.computeIfAbsent(artifact,
                        a -> new LinkedHashSet<>()).add(session.id()));
            }
            final Map<String, Double> idf = new HashMap<>();
            termSessions.forEach((term, with) -> {
                if (with.size() >= 2 && with.size() <= ActivityCharacterisation.COMMON_SHARE * sessions.size()) {
                    idf.put(term, Math.log((double) sessions.size() / with.size()));
                }
            });
            final Set<String> artifactsKept = new LinkedHashSet<>();
            artifactSessions.forEach((artifact, with) -> {
                if (with.size() >= 2) {
                    artifactsKept.add(artifact);
                }
            });
            return new Inputs(words, idf, artifactsKept);
        }
    }


    // --------------------------------------------------------------------------------


    // The old code: every pair of sessions compared (as of 3f3996637e), how each pair links kept by id.
    private static final class OldLinks {

        static List<Link> links(final List<Session> sessions,
                                final Map<String, SessionWords> words,
                                final Map<String, Double> idf,
                                final Set<String> artifactsKept,
                                final Map<String, Set<String>> why) {
            final Map<String, Double> weights = new LinkedHashMap<>();
            for (int i = 0; i < sessions.size(); i++) {
                final SessionWords a = words.get(sessions.get(i).id());
                for (int j = i + 1; j < sessions.size(); j++) {
                    final SessionWords b = words.get(sessions.get(j).id());
                    double weight = 0;
                    final Set<String> artifacts = new LinkedHashSet<>(a.artifacts().keySet());
                    artifacts.retainAll(b.artifacts().keySet());
                    artifacts.retainAll(artifactsKept);
                    if (!artifacts.isEmpty()) {
                        weight += ActivityCharacterisation.ARTIFACT_WEIGHT * Math.min(2, artifacts.size());
                        note(why, a.id(), b.id(), ActivityCharacterisation.BY_ARTIFACT);
                    }
                    double terms = 0;
                    for (final String term : a.terms()) {
                        if (b.terms().contains(term) && idf.containsKey(term)) {
                            terms += idf.get(term) / 2;
                        }
                    }
                    if (terms > 0) {
                        weight += Math.min(ActivityCharacterisation.MAX_TERMS_WEIGHT, terms);
                        note(why, a.id(), b.id(), ActivityCharacterisation.BY_TERMS);
                    }
                    if (weight > 0) {
                        weights.merge(a.id() + "\u0000" + b.id(), weight, Double::sum);
                    }
                }
            }
            final List<Session> byStart = new ArrayList<>(sessions);
            byStart.sort(Comparator.comparingLong(Session::start));
            for (int i = 0; i + 1 < byStart.size(); i++) {
                final Session a = byStart.get(i);
                final Session b = byStart.get(i + 1);
                if (b.start() - a.end() <= ActivityCharacterisation.CLOSE_MS) {
                    final String first = a.id().compareTo(b.id()) < 0
                            ? a.id()
                            : b.id();
                    final String second = first.equals(a.id())
                            ? b.id()
                            : a.id();
                    final String key = ActivityCharacterisation.number(first)
                                       < ActivityCharacterisation.number(second)
                            ? first + "\u0000" + second
                            : second + "\u0000" + first;
                    weights.merge(key, ActivityCharacterisation.TIME_WEIGHT, Double::sum);
                    note(why, first, second, ActivityCharacterisation.BY_TIME);
                }
            }
            final List<Link> links = new ArrayList<>();
            weights.forEach((key, weight) -> {
                final String[] ends = key.split("\u0000");
                links.add(new Link(ends[0], ends[1], weight));
            });
            return links;
        }

        static String strongestFor(final String member, final List<String> members,
                                   final Map<String, Set<String>> why) {
            String best = null;
            for (final String other : members) {
                final Set<String> hows = why.getOrDefault(member + "\u0000" + other, Set.of());
                if (hows.contains(ActivityCharacterisation.BY_ARTIFACT)) {
                    return ActivityCharacterisation.BY_ARTIFACT;
                } else if (hows.contains(ActivityCharacterisation.BY_TERMS)) {
                    best = ActivityCharacterisation.BY_TERMS;
                } else if (hows.contains(ActivityCharacterisation.BY_TIME) && best == null) {
                    best = ActivityCharacterisation.BY_TIME;
                }
            }
            return Objects.requireNonNullElse(best, ActivityCharacterisation.BY_TIME);
        }

        private static void note(final Map<String, Set<String>> why, final String a, final String b,
                                 final String how) {
            why.computeIfAbsent(a + "\u0000" + b, k -> new LinkedHashSet<>()).add(how);
            why.computeIfAbsent(b + "\u0000" + a, k -> new LinkedHashSet<>()).add(how);
        }
    }


    // --------------------------------------------------------------------------------


    // The bounded graph, the simple way: every pair compared, shared terms counted only within the window, then each
    // session's links ranked (by weight, then by the partner's id number), a link kept where it's by an artifact or by
    // time or in either end's top. How each kept pair links is kept by id.
    private static final class BoundedLinks {

        static List<Link> links(final List<Session> sessions,
                                final Map<String, SessionWords> words,
                                final Map<String, Double> idf,
                                final Set<String> artifactsKept,
                                final Map<String, Set<String>> why) {
            return links(sessions, words, idf, artifactsKept, why, SessionGraph.TOP_K);
        }

        static List<Link> links(final List<Session> sessions,
                                final Map<String, SessionWords> words,
                                final Map<String, Double> idf,
                                final Set<String> artifactsKept,
                                final Map<String, Set<String>> why,
                                final int topLinks) {
            final Map<String, Long> starts = new HashMap<>();
            sessions.forEach(session -> starts.put(session.id(), session.start()));
            final Map<String, Double> weights = new LinkedHashMap<>();
            final Map<String, Set<String>> hows = new HashMap<>();
            for (int i = 0; i < sessions.size(); i++) {
                final SessionWords a = words.get(sessions.get(i).id());
                for (int j = i + 1; j < sessions.size(); j++) {
                    final SessionWords b = words.get(sessions.get(j).id());
                    final String key = a.id() + "\u0000" + b.id();
                    double weight = 0;
                    final Set<String> artifacts = new LinkedHashSet<>(a.artifacts().keySet());
                    artifacts.retainAll(b.artifacts().keySet());
                    artifacts.retainAll(artifactsKept);
                    if (!artifacts.isEmpty()) {
                        weight += ActivityCharacterisation.ARTIFACT_WEIGHT * Math.min(2, artifacts.size());
                        hows.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(
                                ActivityCharacterisation.BY_ARTIFACT);
                    }
                    double terms = 0;
                    if (Math.abs(starts.get(a.id()) - starts.get(b.id())) <= SessionGraph.TERM_WINDOW_MS) {
                        for (final String term : a.terms()) {
                            if (b.terms().contains(term) && idf.containsKey(term)) {
                                terms += idf.get(term) / 2;
                            }
                        }
                    }
                    if (terms > 0) {
                        weight += Math.min(ActivityCharacterisation.MAX_TERMS_WEIGHT, terms);
                        hows.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(ActivityCharacterisation.BY_TERMS);
                    }
                    if (weight > 0) {
                        weights.merge(key, weight, Double::sum);
                    }
                }
            }
            final List<Session> byStart = new ArrayList<>(sessions);
            byStart.sort(Comparator.comparingLong(Session::start));
            for (int i = 0; i + 1 < byStart.size(); i++) {
                final Session a = byStart.get(i);
                final Session b = byStart.get(i + 1);
                if (b.start() - a.end() <= ActivityCharacterisation.CLOSE_MS) {
                    final String first = a.id().compareTo(b.id()) < 0
                            ? a.id()
                            : b.id();
                    final String second = first.equals(a.id())
                            ? b.id()
                            : a.id();
                    final String key = ActivityCharacterisation.number(first)
                                       < ActivityCharacterisation.number(second)
                            ? first + "\u0000" + second
                            : second + "\u0000" + first;
                    weights.merge(key, ActivityCharacterisation.TIME_WEIGHT, Double::sum);
                    hows.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(ActivityCharacterisation.BY_TIME);
                }
            }

            // Each session's links, strongest first, and its top: the links (by key) in it. A pair linked both by
            // terms and, keyed the other way round, by time alone is two links, each ranked as itself.
            final Map<String, List<Ranked>> ranked = new HashMap<>();
            weights.forEach((key, weight) -> {
                final String[] ends = key.split("\u0000");
                ranked.computeIfAbsent(ends[0], k -> new ArrayList<>()).add(new Ranked(key, ends[1], weight));
                ranked.computeIfAbsent(ends[1], k -> new ArrayList<>()).add(new Ranked(key, ends[0], weight));
            });
            final Set<String> inTop = new HashSet<>();
            ranked.values().forEach(partners -> {
                partners.sort(Comparator.comparingDouble(Ranked::weight).reversed()
                        .thenComparingInt(entry -> ActivityCharacterisation.number(entry.partner())));
                partners.stream().limit(topLinks).forEach(entry -> inTop.add(entry.key()));
            });

            final List<Link> links = new ArrayList<>();
            weights.forEach((key, weight) -> {
                final String[] ends = key.split("\u0000");
                final Set<String> how = hows.get(key);
                if (how.contains(ActivityCharacterisation.BY_ARTIFACT)
                    || how.contains(ActivityCharacterisation.BY_TIME)
                    || inTop.contains(key)) {
                    links.add(new Link(ends[0], ends[1], weight));
                    for (final String each : how) {
                        OldLinks.note(why, ends[0], ends[1], each);
                    }
                }
            });
            return links;
        }


        // --------------------------------------------------------------------------------


        // A link in one end's ranking.
        private record Ranked(String key, String partner, double weight) {

        }
    }
}
