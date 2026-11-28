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
/// next to start. The links, their weights and their order are those every pair's comparison gave: by the first
/// session's place, then the second's, each pair's weight summed in the first session's order of its terms; then the
/// links of time alone in start order.
final class SessionGraph {

    private static final byte ARTIFACT = 1;
    private static final byte TERMS = 2;
    private static final byte TIME = 4;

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

    /// Builds the graph.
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
        final int count = sessions.size();
        final Map<String, Integer> index = new HashMap<>();
        final SessionWords[] sessionWords = new SessionWords[count];
        for (int i = 0; i < count; i++) {
            index.put(sessions.get(i).id(), i);
            sessionWords[i] = words.get(sessions.get(i).id());
        }
        final Map<String, Postings> postings = postings(sessionWords, idf, artifactsKept);
        final Edges edges = new Edges();

        // Shared artifacts and terms: each session's partners later in the order, from its keys' posting lists.
        final int[] seen = new int[count];
        final Postings partners = new Postings();
        for (int i = 0; i < count; i++) {
            ToolDeadline.checkStop();
            partners.clear();
            for (final String key : keys(sessionWords[i], idf, artifactsKept)) {
                final Postings with = postings.get(key);
                for (int at = with.after(i); at < with.size(); at++) {
                    final int j = with.get(at);
                    if (seen[j] != i + 1) {
                        seen[j] = i + 1;
                        partners.add(j);
                    }
                }
            }
            partners.sort();
            for (int at = 0; at < partners.size(); at++) {
                final int j = partners.get(at);
                edges.content(i, j, sessionWords[i], sessionWords[j], idf, artifactsKept);
            }
        }

        // Close in time: each session and the next to start (any host), so switching back and forth adds up. A pair
        // is keyed by its ids' numbers, smaller first, so it adds to the pair's link where that's its order too.
        final List<Session> byStart = new ArrayList<>(sessions);
        byStart.sort(Comparator.comparingLong(Session::start));
        final int contentEdges = edges.size();
        final Map<Long, Integer> timeOnly = new LinkedHashMap<>();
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
                final boolean firstSmaller = ActivityCharacterisation.number(first)
                                             < ActivityCharacterisation.number(second);
                final int from = index.get(firstSmaller
                        ? first
                        : second);
                final int to = index.get(firstSmaller
                        ? second
                        : first);
                final long key = key(from, to);
                final int found = edges.find(key, contentEdges);
                if (found >= 0) {
                    edges.time(found);
                } else {
                    final Integer added = timeOnly.get(key);
                    if (added != null) {
                        edges.time(added);
                    } else {
                        timeOnly.put(key, edges.size());
                        edges.add(from, to, ActivityCharacterisation.TIME_WEIGHT, TIME);
                    }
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

    // Each key (an artifact kept, a significant term) and the sessions holding it, in their order.
    private static Map<String, Postings> postings(final SessionWords[] sessions,
                                                  final Map<String, Double> idf,
                                                  final Set<String> artifactsKept) {
        final Map<String, Postings> postings = new HashMap<>();
        for (int i = 0; i < sessions.length; i++) {
            for (final String key : keys(sessions[i], idf, artifactsKept)) {
                postings.computeIfAbsent(key, k -> new Postings()).addOnce(i);
            }
        }
        return postings;
    }

    // A session's keys: its artifacts kept, as "a:" keys, and its significant terms, as "t:" keys, so an artifact
    // and a term written alike stay apart.
    private static List<String> keys(final SessionWords session,
                                     final Map<String, Double> idf,
                                     final Set<String> artifactsKept) {
        final List<String> keys = new ArrayList<>();
        for (final String artifact : session.artifacts().keySet()) {
            if (artifactsKept.contains(artifact)) {
                keys.add("a:" + artifact);
            }
        }
        for (final String term : session.terms()) {
            if (idf.containsKey(term)) {
                keys.add("t:" + term);
            }
        }
        return keys;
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
            keys[size] = key(a, b);
            size++;
        }

        // The link of two sessions sharing an artifact or a significant term, weighted as every pair's
        // comparison weighted it.
        void content(final int a,
                     final int b,
                     final SessionWords first,
                     final SessionWords second,
                     final Map<String, Double> idf,
                     final Set<String> artifactsKept) {
            double value = 0;
            byte how = 0;
            int artifacts = 0;
            for (final String artifact : first.artifacts().keySet()) {
                if (second.artifacts().containsKey(artifact) && artifactsKept.contains(artifact)) {
                    artifacts++;
                }
            }
            if (artifacts > 0) {
                value += ActivityCharacterisation.ARTIFACT_WEIGHT * Math.min(2, artifacts);
                how |= ARTIFACT;
            }
            double terms = 0;
            for (final String term : first.terms()) {
                if (second.terms().contains(term) && idf.containsKey(term)) {
                    terms += idf.get(term) / 2;
                }
            }
            if (terms > 0) {
                value += Math.min(ActivityCharacterisation.MAX_TERMS_WEIGHT, terms);
                how |= TERMS;
            }
            if (value > 0) {
                add(a, b, value, how);
            }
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
}
