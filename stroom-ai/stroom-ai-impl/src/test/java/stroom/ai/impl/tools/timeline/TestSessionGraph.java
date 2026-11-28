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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/// The characterisation's graph of sessions ([SessionGraph]), and the lookups that place items ([Preceding],
/// [StrongLinks]): the same as comparing every pair gave (the old code, kept below), over a range of inputs, and
/// many thousands of sessions linked in modest time and memory.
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
    void theLinksAndHowEachSessionIsLinkedAreAsComparingEveryPairGave(final int count,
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
        final List<Link> expected = OldLinks.links(sessions, inputs.words(), inputs.idf(), inputs.artifactsKept(),
                why);
        final SessionGraph graph = SessionGraph.of(sessions, inputs.words(), inputs.idf(), inputs.artifactsKept());

        assertThat(graph.links()).containsExactlyElementsOf(expected);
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
        if (count >= 300) {
            // The inputs are linked enough to say something.
            assertThat(expected).isNotEmpty();
            assertThat(byCluster.values()).anyMatch(members -> members.size() > 1);
        }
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

        assertThat(graph.links()).hasSizeBetween(20_000, 2_000_000);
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

    private static String phrase(final Random random, final int words) {
        final List<String> chosen = new ArrayList<>();
        for (int i = 0; i < words; i++) {
            chosen.add(random.nextInt(6) == 0
                    ? "the"
                    : "word" + random.nextInt(40));
        }
        return String.join(" ", chosen);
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
}
