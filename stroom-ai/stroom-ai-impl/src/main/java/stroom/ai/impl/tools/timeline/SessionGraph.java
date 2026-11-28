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

import stroom.ai.impl.tools.timeline.ActivityCharacterisation.SessionWords;
import stroom.ai.impl.tools.timeline.Leiden.Link;
import stroom.ai.impl.tools.timeline.TimelineSessions.Session;
import stroom.ai.impl.workspace.ToolDeadline;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// The characterisation's graph of sessions (pass 1, the anchors): sessions linked by a shared artifact, by
/// significant terms they share, and by being close in time.
///
/// Only sessions that can link are compared (found 2026-11-28: comparing every pair grew with the square of the
/// sessions, and a full-scale week of the insider dataset ran out of heap): those in one posting list of an artifact
/// held by two sessions or more, or of a significant term (one with an idf; a term in more than
/// [ActivityCharacterisation#COMMON_SHARE] of the sessions has none, so is never a key), and each session and the
/// next to start.
///
/// The links are bounded (decided 2026-11-28: a term in just under half the sessions linked them all, tens of
/// millions of links for 20,000 sessions):
///
/// - Shared terms link two sessions only where their starts are within [#TERM_WINDOW_MS] of each other; the terms'
///   posting lists are in start order, so pairs further apart are never visited. Shared artifacts and closeness in
///   time are not bounded by it.
/// - Each session's strongest links are kept, as many as `characteriseTopLinks` ([#TOP_K] by default; by weight,
///   time included, then by the partner's id number, lower first, so the result is repeatable), a link kept where
///   it is in either end's top; a link by a shared artifact or by time is always kept, whatever its rank. Each
///   session keeps a heap of its top while the pairs are weighed, so the links dropped are never held.
///
/// The links kept, their weights and their order are those every pair's comparison gave: by the first session's
/// place, then the second's, each pair's weight summed in the first session's order of its terms; then the links of
/// time alone in start order.
final class SessionGraph {

    /// The strongest links each session keeps by default (links by a shared artifact or by time are kept besides):
    /// the default of `characteriseTopLinks`.
    static final int TOP_K = 20;
    /// The furthest apart two sessions' starts may be for shared terms to link them: 7 days.
    static final long TERM_WINDOW_MS = 7L * 24 * 60 * 60 * 1000;

    private static final byte ARTIFACT = 1;
    private static final byte TERMS = 2;
    private static final byte TIME = 4;
    // A ranked link kept whatever its rank (by an artifact or by time), so not taken from the tops.
    private static final byte ALWAYS = 8;

    private final Map<String, Integer> index;
    private final List<Link> links;
    // Each session's neighbours (by index), from offsets[i] to offsets[i + 1], and how each links it.
    private final int[] offsets;
    private final int[] neighbours;
    private final byte[] hows;

    private SessionGraph(final Map<String, Integer> index,
                         final List<Link> links,
                         final int[] offsets,
                         final int[] neighbours,
                         final byte[] hows) {
        this.index = index;
        this.links = links;
        this.offsets = offsets;
        this.neighbours = neighbours;
        this.hows = hows;
    }

    /// Builds the graph, each session keeping its [#TOP_K] strongest links.
    ///
    /// @param sessions      The sessions, each id once, in the order the clusters' input takes them.
    /// @param words         Each session's words, by its id.
    /// @param idf           Each significant term's inverse document frequency.
    /// @param artifactsKept The artifacts two sessions or more hold.
    /// @return The graph.
    static SessionGraph of(final List<Session> sessions,
                           final Map<String, SessionWords> words,
                           final Map<String, Double> idf,
                           final Set<String> artifactsKept) {
        return of(sessions, words, idf, artifactsKept, TOP_K);
    }

    /// Builds the graph.
    ///
    /// @param sessions      The sessions, each id once, in the order the clusters' input takes them.
    /// @param words         Each session's words, by its id.
    /// @param idf           Each significant term's inverse document frequency.
    /// @param artifactsKept The artifacts two sessions or more hold.
    /// @param topLinks      The strongest links each session keeps, at least 1 (links by a shared artifact or by
    ///                      time are kept besides).
    /// @return The graph.
    /// @throws IllegalArgumentException If `topLinks` is less than 1.
    static SessionGraph of(final List<Session> sessions,
                           final Map<String, SessionWords> words,
                           final Map<String, Double> idf,
                           final Set<String> artifactsKept,
                           final int topLinks) {
        if (topLinks < 1) {
            throw new IllegalArgumentException("topLinks must be at least 1, was " + topLinks);
        }
        final int count = sessions.size();
        final Map<String, Integer> index = new HashMap<>();
        final SessionWords[] sessionWords = new SessionWords[count];
        final long[] starts = new long[count];
        final int[] numbers = new int[count];
        for (int i = 0; i < count; i++) {
            final Session session = sessions.get(i);
            index.put(session.id(), i);
            sessionWords[i] = words.get(session.id());
            starts[i] = session.start();
            numbers[i] = ActivityCharacterisation.number(session.id());
        }
        final int[] byStart = byStart(starts);
        final TimePairs timePairs = TimePairs.of(sessions, index, byStart);
        final Map<String, Postings> postings = postings(sessionWords, idf, artifactsKept, byStart);
        final Edges always = new Edges();
        final Tops tops = new Tops(count, numbers, topLinks);

        // Shared artifacts and terms: each session's partners later in the order, from its keys' posting lists, the
        // terms' within the window of its start.
        final int[] seen = new int[count];
        final int[] sharedArtifacts = new int[count];
        final double[] sharedTerms = new double[count];
        final Postings partners = new Postings();
        for (int i = 0; i < count; i++) {
            ToolDeadline.checkStop();
            partners.clear();
            final SessionWords session = sessionWords[i];
            for (final String artifact : session.artifacts().keySet()) {
                if (artifactsKept.contains(artifact)) {
                    final Postings with = postings.get(artifactKey(artifact));
                    for (int at = with.after(i); at < with.size(); at++) {
                        final int j = with.get(at);
                        see(i, j, seen, sharedArtifacts, sharedTerms, partners);
                        sharedArtifacts[j]++;
                    }
                }
            }
            for (final String term : session.terms()) {
                final Double termIdf = idf.get(term);
                if (termIdf != null) {
                    final Postings with = postings.get(termKey(term));
                    final long last = starts[i] + TERM_WINDOW_MS;
                    for (int at = with.from(starts[i] - TERM_WINDOW_MS, starts);
                         at < with.size() && starts[with.get(at)] <= last;
                         at++) {
                        final int j = with.get(at);
                        if (j > i) {
                            see(i, j, seen, sharedArtifacts, sharedTerms, partners);
                            sharedTerms[j] += termIdf / 2;
                        }
                    }
                }
            }
            inOrder(partners, i, count, seen);
            for (int at = 0; at < partners.size(); at++) {
                final int j = partners.get(at);
                double value = 0;
                byte how = 0;
                if (sharedArtifacts[j] > 0) {
                    value += ActivityCharacterisation.ARTIFACT_WEIGHT * Math.min(2, sharedArtifacts[j]);
                    how |= ARTIFACT;
                }
                if (sharedTerms[j] > 0) {
                    value += Math.min(ActivityCharacterisation.MAX_TERMS_WEIGHT, sharedTerms[j]);
                    how |= TERMS;
                }
                if (value > 0) {
                    final int times = timePairs.times(i, j);
                    if ((how & ARTIFACT) != 0 || times > 0) {
                        always.add(i, j, value, how);
                        tops.offer(i, j, value + times * ActivityCharacterisation.TIME_WEIGHT, ALWAYS);
                    } else {
                        tops.offer(i, j, value, how);
                    }
                }
            }
        }
        // The links of time alone rank too.
        for (int p = 0; p < timePairs.size(); p++) {
            final int from = timePairs.from(p);
            final int to = timePairs.to(p);
            if (always.find(key(from, to), always.size()) < 0) {
                tops.offer(from, to, ActivityCharacterisation.TIME_WEIGHT, ALWAYS);
            }
        }

        // The shared artifacts' and terms' links kept, in order: those always kept, and those in either end's top.
        final Edges edges = new Edges();
        final Tops.Kept kept = tops.kept();
        int next = 0;
        for (int i = 0; i < count; i++) {
            for (int at = kept.offset(i); at < kept.offset(i + 1); at++) {
                final int j = kept.partner(at);
                while (next < always.size() && always.keyAt(next) < key(i, j)) {
                    edges.copy(always, next++);
                }
                edges.add(i, j, kept.weight(at), TERMS);
            }
            while (next < always.size() && always.from(next) == i) {
                edges.copy(always, next++);
            }
        }

        // Close in time: each session and the next to start (any host), so switching back and forth adds up. A pair
        // is keyed by its ids' numbers, smaller first, so it adds to the pair's link where that's its order too.
        final int contentEdges = edges.size();
        final Map<Long, Integer> timeOnly = new LinkedHashMap<>();
        for (int p = 0; p < timePairs.size(); p++) {
            final long key = key(timePairs.from(p), timePairs.to(p));
            final int found = edges.find(key, contentEdges);
            if (found >= 0) {
                edges.time(found);
            } else {
                final Integer added = timeOnly.get(key);
                if (added != null) {
                    edges.time(added);
                } else {
                    timeOnly.put(key, edges.size());
                    edges.add(timePairs.from(p), timePairs.to(p), ActivityCharacterisation.TIME_WEIGHT, TIME);
                }
            }
        }

        final List<Link> links = new ArrayList<>(edges.size());
        for (int e = 0; e < edges.size(); e++) {
            links.add(new Link(sessions.get(edges.from[e]).id(), sessions.get(edges.to[e]).id(), edges.weight[e]));
        }
        // Each session's neighbours, both ways round.
        final int[] offsets = new int[count + 1];
        for (int e = 0; e < edges.size(); e++) {
            offsets[edges.from[e] + 1]++;
            offsets[edges.to[e] + 1]++;
        }
        for (int i = 0; i < count; i++) {
            offsets[i + 1] += offsets[i];
        }
        final int[] fill = Arrays.copyOf(offsets, count);
        final int[] neighbours = new int[offsets[count]];
        final byte[] hows = new byte[offsets[count]];
        for (int e = 0; e < edges.size(); e++) {
            final int from = edges.from[e];
            final int to = edges.to[e];
            neighbours[fill[from]] = to;
            hows[fill[from]++] = edges.hows[e];
            neighbours[fill[to]] = from;
            hows[fill[to]++] = edges.hows[e];
        }
        return new SessionGraph(index, links, offsets, neighbours, hows);
    }

    /// @return The links, in the clusters' input order.
    List<Link> links() {
        return links;
    }

    /// How a session is most strongly linked within its cluster: by an artifact, else by terms, else (or with no
    /// link there) by time.
    ///
    /// @param member   A session's id.
    /// @param clusters Each session's cluster, by its place in the sessions the graph was built from.
    /// @return [ActivityCharacterisation#BY_ARTIFACT], [ActivityCharacterisation#BY_TERMS] or
    ///         [ActivityCharacterisation#BY_TIME].
    String strongestFor(final String member, final int[] clusters) {
        final Integer at = index.get(member);
        if (at == null) {
            return ActivityCharacterisation.BY_TIME;
        }
        byte within = 0;
        for (int n = offsets[at]; n < offsets[at + 1]; n++) {
            if (clusters[neighbours[n]] == clusters[at]) {
                within |= hows[n];
            }
        }
        if ((within & ARTIFACT) != 0) {
            return ActivityCharacterisation.BY_ARTIFACT;
        } else if ((within & TERMS) != 0) {
            return ActivityCharacterisation.BY_TERMS;
        }
        return ActivityCharacterisation.BY_TIME;
    }

    // The sessions' places in start order, those starting alike in their order.
    private static int[] byStart(final long[] starts) {
        final Integer[] order = new Integer[starts.length];
        for (int i = 0; i < starts.length; i++) {
            order[i] = i;
        }
        Arrays.sort(order, Comparator.comparingLong(i -> starts[i]));
        final int[] sorted = new int[starts.length];
        for (int i = 0; i < starts.length; i++) {
            sorted[i] = order[i];
        }
        return sorted;
    }

    // Each key and the sessions holding it: an artifact kept's in the sessions' order, a significant term's in start
    // order (so a window of starts is a run of it).
    private static Map<String, Postings> postings(final SessionWords[] sessions,
                                                  final Map<String, Double> idf,
                                                  final Set<String> artifactsKept,
                                                  final int[] byStart) {
        final Map<String, Postings> postings = new HashMap<>();
        for (int i = 0; i < sessions.length; i++) {
            for (final String artifact : sessions[i].artifacts().keySet()) {
                if (artifactsKept.contains(artifact)) {
                    postings.computeIfAbsent(artifactKey(artifact), k -> new Postings()).addOnce(i);
                }
            }
        }
        for (final int i : byStart) {
            for (final String term : sessions[i].terms()) {
                if (idf.containsKey(term)) {
                    postings.computeIfAbsent(termKey(term), k -> new Postings()).addOnce(i);
                }
            }
        }
        return postings;
    }

    // An artifact's and a term's keys, apart so an artifact and a term written alike stay apart.
    private static String artifactKey(final String artifact) {
        return "a:" + artifact;
    }

    private static String termKey(final String term) {
        return "t:" + term;
    }

    // Notes a partner of the session at i, the first time it's seen for it.
    private static void see(final int i,
                            final int j,
                            final int[] seen,
                            final int[] sharedArtifacts,
                            final double[] sharedTerms,
                            final Postings partners) {
        if (seen[j] != i + 1) {
            seen[j] = i + 1;
            sharedArtifacts[j] = 0;
            sharedTerms[j] = 0;
            partners.add(j);
        }
    }

    // Puts the partners of the session at i in order: sorted where they're few, else found again by going through
    // those after it (cheaper than sorting where most of them are partners).
    private static void inOrder(final Postings partners, final int i, final int count, final int[] seen) {
        if (partners.size() <= (count - i) / 8) {
            partners.sort();
        } else {
            partners.clear();
            for (int j = i + 1; j < count; j++) {
                if (seen[j] == i + 1) {
                    partners.add(j);
                }
            }
        }
    }

    private static long key(final int from, final int to) {
        return ((long) from << 32) | (to & 0xFFFF_FFFFL);
    }


    // --------------------------------------------------------------------------------


    // A growing list of session indexes.
    private static final class Postings {

        private int[] values = new int[4];
        private int size;

        void add(final int value) {
            if (size == values.length) {
                values = Arrays.copyOf(values, size + (size >> 1) + 1);
            }
            values[size++] = value;
        }

        // Adds a value not already last (a session's keys are added in its order, so a repeat is last).
        void addOnce(final int value) {
            if (size == 0 || values[size - 1] != value) {
                add(value);
            }
        }

        int get(final int at) {
            return values[at];
        }

        int size() {
            return size;
        }

        void clear() {
            size = 0;
        }

        void sort() {
            Arrays.sort(values, 0, size);
        }

        // The place of the first value whose start is at the given time or later, the values being in start order.
        int from(final long time, final long[] starts) {
            int low = 0;
            int high = size;
            while (low < high) {
                final int middle = (low + high) >>> 1;
                if (starts[values[middle]] < time) {
                    low = middle + 1;
                } else {
                    high = middle;
                }
            }
            return low;
        }

        // The place of the first value after the given one, the values being in order.
        int after(final int value) {
            final int found = Arrays.binarySearch(values, 0, size, value);
            return found >= 0
                    ? found + 1
                    : -found - 1;
        }
    }


    // --------------------------------------------------------------------------------


    // The links found, in order: their ends by index, weights and how each links.
    private static final class Edges {

        private int[] from = new int[16];
        private int[] to = new int[16];
        private double[] weight = new double[16];
        private byte[] hows = new byte[16];
        // The shared artifacts' and terms' links' keys, in order (by the first end, then the second).
        private long[] keys = new long[16];
        private int size;

        int size() {
            return size;
        }

        void add(final int a, final int b, final double value, final byte how) {
            if (size == from.length) {
                final int grown = size + (size >> 1) + 1;
                from = Arrays.copyOf(from, grown);
                to = Arrays.copyOf(to, grown);
                weight = Arrays.copyOf(weight, grown);
                hows = Arrays.copyOf(hows, grown);
                keys = Arrays.copyOf(keys, grown);
            }
            from[size] = a;
            to[size] = b;
            weight[size] = value;
            hows[size] = how;
            keys[size] = SessionGraph.key(a, b);
            size++;
        }

        // Adds another's link.
        void copy(final Edges other, final int at) {
            add(other.from[at], other.to[at], other.weight[at], other.hows[at]);
        }

        int from(final int at) {
            return from[at];
        }

        long keyAt(final int at) {
            return keys[at];
        }

        // The place of a shared artifacts' or terms' link, among the first ones; negative if none.
        int find(final long key, final int among) {
            final int found = Arrays.binarySearch(keys, 0, among, key);
            return found >= 0
                    ? found
                    : -1;
        }

        // Adds being close in time to a link.
        void time(final int at) {
            weight[at] += ActivityCharacterisation.TIME_WEIGHT;
            hows[at] |= TIME;
        }
    }


    // --------------------------------------------------------------------------------


    // The pairs close in time: each session and the next to start, in start order, keyed by their ids' numbers,
    // smaller first. A session is in two pairs at most.
    private static final class TimePairs {

        private final int[] from;
        private final int[] to;
        private final int size;
        // Each session's pairs (two slots, -1 for none).
        private final int[] pairs;

        private TimePairs(final int[] from, final int[] to, final int size, final int[] pairs) {
            this.from = from;
            this.to = to;
            this.size = size;
            this.pairs = pairs;
        }

        static TimePairs of(final List<Session> sessions, final Map<String, Integer> index, final int[] byStart) {
            final int count = sessions.size();
            final int[] from = new int[Math.max(0, count - 1)];
            final int[] to = new int[from.length];
            final int[] pairs = new int[2 * count];
            Arrays.fill(pairs, -1);
            int size = 0;
            for (int i = 0; i + 1 < count; i++) {
                final Session a = sessions.get(byStart[i]);
                final Session b = sessions.get(byStart[i + 1]);
                if (b.start() - a.end() <= ActivityCharacterisation.CLOSE_MS) {
                    final String first = a.id().compareTo(b.id()) < 0
                            ? a.id()
                            : b.id();
                    final String second = first.equals(a.id())
                            ? b.id()
                            : a.id();
                    final boolean firstSmaller = ActivityCharacterisation.number(first)
                                                 < ActivityCharacterisation.number(second);
                    from[size] = index.get(firstSmaller
                            ? first
                            : second);
                    to[size] = index.get(firstSmaller
                            ? second
                            : first);
                    note(pairs, from[size], size);
                    note(pairs, to[size], size);
                    size++;
                }
            }
            return new TimePairs(from, to, size, pairs);
        }

        private static void note(final int[] pairs, final int session, final int pair) {
            if (pairs[2 * session] < 0) {
                pairs[2 * session] = pair;
            } else {
                pairs[2 * session + 1] = pair;
            }
        }

        int size() {
            return size;
        }

        int from(final int pair) {
            return from[pair];
        }

        int to(final int pair) {
            return to[pair];
        }

        // The pairs from the session at a to the one at b, that way round.
        int times(final int a, final int b) {
            int times = 0;
            for (int slot = 2 * a; slot < 2 * a + 2; slot++) {
                final int pair = pairs[slot];
                if (pair >= 0 && from[pair] == a && to[pair] == b) {
                    times++;
                }
            }
            return times;
        }
    }


    // --------------------------------------------------------------------------------


    // Each session's strongest links so far: a heap of `top` links, the weakest first, a link weaker where its weight
    // is less, or alike where its partner's id number is greater.
    private static final class Tops {

        private final int[] numbers;
        private final int top;
        private final int[] partners;
        private final double[] weights;
        private final byte[] hows;
        private final int[] sizes;

        Tops(final int count, final int[] numbers, final int top) {
            this.numbers = numbers;
            this.top = top;
            final int slots = Math.multiplyExact(count, top);
            this.partners = new int[slots];
            this.weights = new double[slots];
            this.hows = new byte[slots];
            this.sizes = new int[count];
        }

        // Offers a link to both its ends' tops.
        void offer(final int a, final int b, final double weight, final byte how) {
            offerTo(a, b, weight, how);
            offerTo(b, a, weight, how);
        }

        private void offerTo(final int session, final int partner, final double weight, final byte how) {
            final int base = session * top;
            final int size = sizes[session];
            if (size < top) {
                // Up from the end.
                int at = size;
                while (at > 0) {
                    final int parent = (at - 1) / 2;
                    if (!weaker(weight, partner, weights[base + parent], partners[base + parent])) {
                        break;
                    }
                    put(base + at, base + parent);
                    at = parent;
                }
                set(base + at, partner, weight, how);
                sizes[session] = size + 1;
            } else if (weaker(weights[base], partners[base], weight, partner)) {
                // In place of the weakest, down from the top.
                int at = 0;
                while (true) {
                    final int left = 2 * at + 1;
                    if (left >= top) {
                        break;
                    }
                    final int right = left + 1;
                    final int child = right < top
                                      && weaker(weights[base + right], partners[base + right],
                                              weights[base + left], partners[base + left])
                            ? right
                            : left;
                    if (!weaker(weights[base + child], partners[base + child], weight, partner)) {
                        break;
                    }
                    put(base + at, base + child);
                    at = child;
                }
                set(base + at, partner, weight, how);
            }
        }

        private boolean weaker(final double weight, final int partner, final double other, final int otherPartner) {
            return weight < other || (weight == other && numbers[partner] > numbers[otherPartner]);
        }

        private void put(final int to, final int from) {
            partners[to] = partners[from];
            weights[to] = weights[from];
            hows[to] = hows[from];
        }

        private void set(final int at, final int partner, final double weight, final byte how) {
            partners[at] = partner;
            weights[at] = weight;
            hows[at] = how;
        }

        // The links in a top not always kept, under their first end (by place), each once, partners in order.
        Kept kept() {
            final int count = sizes.length;
            final int[] offsets = new int[count + 1];
            for (int s = 0; s < count; s++) {
                for (int at = s * top; at < s * top + sizes[s]; at++) {
                    if ((hows[at] & ALWAYS) == 0) {
                        offsets[Math.min(s, partners[at]) + 1]++;
                    }
                }
            }
            for (int s = 0; s < count; s++) {
                offsets[s + 1] += offsets[s];
            }
            // Each as its partner (the second end) and the slot holding its weight.
            final long[] entries = new long[offsets[count]];
            final int[] fill = Arrays.copyOf(offsets, count);
            for (int s = 0; s < count; s++) {
                for (int at = s * top; at < s * top + sizes[s]; at++) {
                    if ((hows[at] & ALWAYS) == 0) {
                        final int first = Math.min(s, partners[at]);
                        final int second = Math.max(s, partners[at]);
                        entries[fill[first]++] = ((long) second << 32) | at;
                    }
                }
            }
            final int[] keptOffsets = new int[count + 1];
            final int[] keptPartners = new int[entries.length];
            final double[] keptWeights = new double[entries.length];
            int size = 0;
            for (int s = 0; s < count; s++) {
                Arrays.sort(entries, offsets[s], offsets[s + 1]);
                for (int e = offsets[s]; e < offsets[s + 1]; e++) {
                    final int second = (int) (entries[e] >>> 32);
                    if (size == keptOffsets[s] || keptPartners[size - 1] != second) {
                        keptPartners[size] = second;
                        keptWeights[size++] = weights[(int) entries[e]];
                    }
                }
                keptOffsets[s + 1] = size;
            }
            return new Kept(keptOffsets, keptPartners, keptWeights);
        }


        // --------------------------------------------------------------------------------


        // The links taken from the tops: each first end's from offsets[i] to offsets[i + 1].
        record Kept(int[] offsets, int[] partners, double[] weights) {

            int offset(final int session) {
                return offsets[session];
            }

            int partner(final int at) {
                return partners[at];
            }

            double weight(final int at) {
                return weights[at];
            }
        }
    }
}
