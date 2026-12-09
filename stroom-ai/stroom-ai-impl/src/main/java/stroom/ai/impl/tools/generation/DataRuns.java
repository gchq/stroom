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

package stroom.ai.impl.tools.generation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// Runs of Data entries several rules write the same way, in a row, `data_run_min` or more: each is written once as a
/// template. Chosen greedily, the run saving most first: saving = the run's length × (count − 1), where count sums
/// the rules writing each place it is written (one list may hold a run twice only if they don't overlap); ties go to
/// the longer run, then to the run first met reading the lists in order.
final class DataRuns {

    private DataRuns() {
    }

    /// The runs to write once each, in the order chosen, by enumerating every run of every list: quadratic in the
    /// Data a list holds in the runs it keeps, cubic in the memory it takes (the search used up to 2026-12-09; kept to
    /// check [#choose] against).
    ///
    /// @param lists   Each distinct list of Data tokens.
    /// @param writers The number of rules writing each list.
    /// @param least   The fewest entries a run holds.
    /// @return The runs chosen, in order.
    static List<Choice> chooseByEnumeration(final List<List<String>> lists, final int[] writers, final long least) {
        final List<Choice> choices = new ArrayList<>();
        final List<boolean[]> taken = lists.stream().map(tokens -> new boolean[tokens.size()]).toList();
        while (true) {
            final Map<List<String>, List<int[]>> places = new LinkedHashMap<>();
            for (int n = 0; n < lists.size(); n++) {
                final List<String> tokens = lists.get(n);
                for (int i = 0; i < tokens.size(); i++) {
                    for (int j = i + 1; j <= tokens.size(); j++) {
                        if (taken.get(n)[j - 1]) {
                            break;
                        }
                        if (j - i >= least) {
                            places.computeIfAbsent(List.copyOf(tokens.subList(i, j)), ignored -> new ArrayList<>())
                                    .add(new int[]{n, i});
                        }
                    }
                }
            }
            // Where a run occurs in distinct places (one list may hold it twice only if they don't overlap).
            List<String> best = null;
            List<int[]> bestSpots = null;
            int bestSaving = 0;
            for (final Map.Entry<List<String>, List<int[]>> place : places.entrySet()) {
                final List<String> run = place.getKey();
                final List<int[]> spots = new ArrayList<>();
                final Map<Integer, Integer> last = new HashMap<>();
                for (final int[] found : place.getValue()) {
                    if (found[1] >= last.getOrDefault(found[0], -1)) {
                        spots.add(found);
                        last.put(found[0], found[1] + run.size());
                    }
                }
                final int count = spots.stream().mapToInt(spot -> writers[spot[0]]).sum();
                final int saving = run.size() * (count - 1);
                if (count > 1 && (saving > bestSaving || (saving == bestSaving && best != null
                                                          && run.size() > best.size()))) {
                    best = run;
                    bestSpots = spots;
                    bestSaving = saving;
                }
            }
            if (best == null) {
                break;
            }
            final List<Spot> chosen = new ArrayList<>();
            for (final int[] spot : bestSpots) {
                for (int k = spot[1]; k < spot[1] + best.size(); k++) {
                    taken.get(spot[0])[k] = true;
                }
                chosen.add(new Spot(spot[0], spot[1]));
            }
            choices.add(new Choice(best.size(), List.copyOf(chosen)));
        }
        return choices;
    }

    /// The runs to write once each, in the order chosen: the same runs, in the same order, as
    /// [#chooseByEnumeration], found from a suffix array of the lists, in memory linear in the Data they hold.
    ///
    /// @param lists   Each distinct list of Data tokens.
    /// @param writers The number of rules writing each list.
    /// @param least   The fewest entries a run holds.
    /// @return The runs chosen, in order.
    static List<Choice> choose(final List<List<String>> lists, final int[] writers, final long least) {
        final Text text = new Text(lists, writers);
        final List<Choice> choices = new ArrayList<>();
        while (true) {
            final Choice best = text.best(Math.max(least, 1));
            if (best == null) {
                break;
            }
            text.take(best);
            choices.add(best);
        }
        return choices;
    }

    /// The run chosen: how many entries it holds and where it is written.
    ///
    /// @param length The entries it holds.
    /// @param spots  Where it is written, by list then start, ascending.
    record Choice(int length, List<Spot> spots) {

    }

    /// A place a run is written.
    ///
    /// @param list  The list's index.
    /// @param start The index of its first entry in the list.
    record Spot(int list, int start) {

    }

    // The lists as one text of numbered tokens, each list (and each run already taken) ended by a separator of its
    // own, so no two places match across one.
    //
    // Which runs can win a pass. A candidate is a run (a token string W, |W| >= least) of free entries with count > 1;
    // the winner is the greatest by (saving, length, first place), the first place being where the enumeration first
    // met it (list, then start: for runs of one length, the order the enumeration's LinkedHashMap held them in).
    // Comparing that key exactly over any subset of the candidates that holds the winner picks the winner, so it is
    // enough to find such a subset.
    //
    // Let P(W) be the starts of W's free places. In a suffix tree of the text, W either ends at a node (its places
    // are followed by two different tokens, or one is followed by a separator) or within an edge, where every place
    // is followed by the same free token c, so P(Wc) = P(W). In the second case Wc is a candidate too (free, longer
    // than least), and if count(Wc) >= count(W) then saving(Wc) = (|W| + 1)(count(Wc) - 1) > |W|(count(W) - 1):
    // W can't win. So a winner within an edge has count(Wc) != count(W) over the same starts: the places chosen
    // (scanned in order, a place kept if it starts at or past the end of the last one kept in its list) differ for
    // length |W| + 1 from those for |W|, which needs two places of one list exactly |W| apart (the only pair whose
    // overlap changes). The candidates searched are therefore:
    // - each internal node's run (two or more places), at its full length;
    // - each internal node's edge at every length (above its parent's, below its own) that is the distance between
    //   two of its places in one list;
    // - each leaf's run (one place, up to the separator ending it), if its list has two or more writers: a run with
    //   one place within a leaf's edge has no second place to be |W| apart from, so it can't win.
    // Each is a run the enumeration also considers, and its saving, length and first place are worked out as the
    // enumeration works them out (the places in list then start order, kept if not overlapping the last kept).
    private static final class Text {

        private final int[] writers;
        private final int[] offsets;
        private final int[] listOf;
        private final int[] tokens;
        private final boolean[] taken;
        private final List<List<String>> lists;

        private Text(final List<List<String>> lists, final int[] writers) {
            this.lists = lists;
            this.writers = writers;
            final Map<String, Integer> numbers = new HashMap<>();
            int size = 0;
            offsets = new int[lists.size()];
            for (int n = 0; n < lists.size(); n++) {
                offsets[n] = size;
                size += lists.get(n).size() + 1;
            }
            tokens = new int[size];
            listOf = new int[size];
            taken = new boolean[size];
            for (int n = 0; n < lists.size(); n++) {
                final List<String> list = lists.get(n);
                for (int i = 0; i < list.size(); i++) {
                    tokens[offsets[n] + i] = numbers.computeIfAbsent(list.get(i), ignored -> numbers.size());
                    listOf[offsets[n] + i] = n;
                }
                // The list's end: a separator.
                taken[offsets[n] + list.size()] = true;
                listOf[offsets[n] + list.size()] = n;
            }
        }

        private void take(final Choice choice) {
            for (final Spot spot : choice.spots()) {
                final int start = offsets[spot.list()] + spot.start();
                for (int k = start; k < start + choice.length(); k++) {
                    taken[k] = true;
                }
            }
        }

        // The run the enumeration would choose next, or null if none saves anything.
        private Choice best(final long least) {
            final int size = tokens.length;
            // Free entries keep their token's number; each taken one or list end is a symbol of its own.
            final int[] text = new int[size];
            int symbols = 0;
            for (final int token : tokens) {
                symbols = Math.max(symbols, token + 1);
            }
            boolean repeats = false;
            final boolean[] seen = new boolean[symbols];
            for (int g = 0; g < size; g++) {
                if (taken[g]) {
                    text[g] = symbols++;
                } else {
                    text[g] = tokens[g];
                    repeats |= seen[tokens[g]] || writers[listOf[g]] > 1;
                    seen[tokens[g]] = true;
                }
            }
            if (!repeats) {
                return null;    // no entry is written twice: nothing to share
            }
            final int[] suffixes = suffixArray(text, symbols);
            final int[] common = commonPrefixes(text, suffixes);
            final int[] ends = segmentEnds();
            final Best best = new Best();
            // Leaves: one place, up to its separator, counted once per writer.
            for (int k = 0; k < size; k++) {
                final int g = suffixes[k];
                if (!taken[g] && writers[listOf[g]] > 1) {
                    final int length = ends[g] - g;
                    final int shared = Math.max(common[k], k + 1 < size
                            ? common[k + 1]
                            : 0);
                    // Longer than it shares with its neighbours in order: its only place.
                    if (length >= least && length > shared) {
                        consider(best, length, new int[]{g});
                    }
                }
            }
            // Internal nodes: the intervals of the suffix array sharing a prefix (bottom-up, Abouelhoda et al.).
            final List<int[]> stack = new ArrayList<>();
            stack.add(new int[]{0, 0});
            for (int k = 1; k <= size; k++) {
                final int here = k < size
                        ? common[k]
                        : 0;
                int low = k - 1;
                while (here < stack.getLast()[0]) {
                    final int[] node = stack.removeLast();
                    final int parent = Math.max(here, stack.getLast()[0]);
                    considerNode(best, least, node[0], parent, suffixes, node[1], k - 1);
                    low = node[1];
                }
                if (here > stack.getLast()[0]) {
                    stack.add(new int[]{here, low});
                }
            }
            return best.choice;
        }

        // An internal node's run at its full length, and at each length along its edge two of its places in one
        // list are apart.
        private void considerNode(final Best best,
                                  final long least,
                                  final int length,
                                  final int parent,
                                  final int[] suffixes,
                                  final int low,
                                  final int high) {
            final int[] places = new int[high - low + 1];
            long writes = 0;
            for (int k = low; k <= high; k++) {
                places[k - low] = suffixes[k];
                writes += writers[listOf[suffixes[k]]];
            }
            if (length < least || (long) length * (writes - 1) < best.saving) {
                return;     // not even every place kept at its full length saves as much as the best
            }
            Arrays.sort(places);
            consider(best, length, places);
            final long shortest = Math.max(least, parent + 1L);
            for (int a = 0; a < places.length; a++) {
                for (int b = a + 1; b < places.length && listOf[places[b]] == listOf[places[a]]; b++) {
                    final int apart = places[b] - places[a];
                    if (apart >= length) {
                        break;
                    }
                    if (apart >= shortest) {
                        consider(best, apart, places);
                    }
                }
            }
        }

        // The run of this length at these places (ascending), kept as the best if it beats it, as the enumeration
        // compares them.
        private void consider(final Best best, final int length, final int[] places) {
            final List<Spot> spots = new ArrayList<>();
            int list = -1;
            int end = -1;
            long count = 0;
            for (final int g : places) {
                final int n = listOf[g];
                if (n != list) {
                    list = n;
                    end = -1;
                }
                final int start = g - offsets[n];
                if (start >= end) {
                    spots.add(new Spot(n, start));
                    end = start + length;
                    count += writers[n];
                }
            }
            final long saving = length * (count - 1);
            if (count > 1 && (saving > best.saving
                              || (saving == best.saving && length > best.length)
                              || (saving == best.saving && length == best.length && places[0] < best.first))) {
                best.saving = saving;
                best.length = length;
                best.first = places[0];
                best.choice = new Choice(length, List.copyOf(spots));
            }
        }

        // Where the free stretch holding each entry ends (its separator).
        private int[] segmentEnds() {
            final int[] ends = new int[taken.length];
            int end = taken.length;
            for (int g = taken.length - 1; g >= 0; g--) {
                if (taken[g]) {
                    end = g;
                }
                ends[g] = end;
            }
            return ends;
        }

        // The suffixes of the text in order, by prefix doubling.
        private static int[] suffixArray(final int[] text, final int symbols) {
            final int size = text.length;
            int[] rank = text.clone();
            final Integer[] order = new Integer[size];
            for (int g = 0; g < size; g++) {
                order[g] = g;
            }
            for (int step = 1; ; step *= 2) {
                final int[] ranks = rank;
                final int apart = step;
                final Comparator<Integer> byPair = (x, y) -> {
                    if (ranks[x] != ranks[y]) {
                        return Integer.compare(ranks[x], ranks[y]);
                    }
                    final int xNext = x + apart < size
                            ? ranks[x + apart]
                            : -1;
                    final int yNext = y + apart < size
                            ? ranks[y + apart]
                            : -1;
                    return Integer.compare(xNext, yNext);
                };
                Arrays.sort(order, byPair);
                final int[] next = new int[size];
                for (int k = 1; k < size; k++) {
                    next[order[k]] = next[order[k - 1]] + (byPair.compare(order[k - 1], order[k]) < 0
                            ? 1
                            : 0);
                }
                rank = next;
                if (size == 0 || next[order[size - 1]] == size - 1 || step >= size) {
                    break;
                }
            }
            final int[] suffixes = new int[size];
            for (int k = 0; k < size; k++) {
                suffixes[k] = order[k];
            }
            return suffixes;
        }

        // The length of the prefix each suffix shares with the one before it in order (Kasai et al.).
        private static int[] commonPrefixes(final int[] text, final int[] suffixes) {
            final int size = text.length;
            final int[] rankOf = new int[size];
            for (int k = 0; k < size; k++) {
                rankOf[suffixes[k]] = k;
            }
            final int[] common = new int[size];
            int shared = 0;
            for (int g = 0; g < size; g++) {
                if (rankOf[g] > 0) {
                    final int other = suffixes[rankOf[g] - 1];
                    while (g + shared < size && other + shared < size
                           && text[g + shared] == text[other + shared]) {
                        shared++;
                    }
                    common[rankOf[g]] = shared;
                    if (shared > 0) {
                        shared--;
                    }
                } else {
                    shared = 0;
                }
            }
            return common;
        }
    }

    // The best run found so far in a pass.
    private static final class Best {

        private long saving;
        private int length;
        private int first = Integer.MAX_VALUE;
        private Choice choice;
    }
}
