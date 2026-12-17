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

package stroom.ai.impl.tools.sample;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/// The parts' headers (their meta attributes, [SourceTypeMeta]) that could be an aggregated feed's source type field,
/// offered beside the records' own fields only where format-backed (decided by the user 2026-12-18: a feed may take
/// several kinds of log, each in its own format, told apart only by a part's header): the parts of each of its values
/// share one record format, and the formats differ between values. A header each of whose values carries a mix of
/// formats (a collector's host), one constant over the parts, or one whose values are each a part's own (a receipt
/// id, a time) is never offered. Judged by values and formats alone, never by a header's name.
public final class SourceTypeHeaders {

    /// The most headers offered.
    static final int MOST_OFFERED = 2;
    // The values an evidence line names; the rest said as "+N more".
    private static final int VALUES_SAID = 4;

    private SourceTypeHeaders() {
        // Static only.
    }

    /// The headers worth reading the parts' formats for: carried by most parts, of a few values each held by
    /// several parts, the values short names. Read before the formats, so a feed with no such header costs no read
    /// of its parts' records.
    ///
    /// @param attributes Each part's meta attributes.
    /// @return The headers, as the parts spell them; none when no header could be format-backed.
    public static List<String> worthReading(final List<Map<String, String>> attributes) {
        return byHeader(attributes.stream().map(each -> new Part(each, null)).toList()).values().stream()
                .filter(header -> possible(header, attributes.size()))
                .map(Header::attribute)
                .toList();
    }

    /// @param parts The parts read: each one's meta attributes and its records' format (null where unread).
    /// @return The format-backed headers, at most [#MOST_OFFERED], those telling apart more formats first; none
    /// when there are none.
    public static List<Header> formatBacked(final List<Part> parts) {
        final List<Part> read = parts.stream().filter(part -> part.format() != null).toList();
        return byHeader(read).values().stream()
                .filter(header -> possible(header, read.size()) && header.formatBacked())
                .sorted(Comparator.comparingInt((Header header) -> header.formatsTold()).reversed()
                        .thenComparingInt(header -> header.values().size()))
                .limit(MOST_OFFERED)
                .toList();
    }

    /// A header the agent named, as the parts carry it, whether format-backed or not: for the user to see what its
    /// values' parts hold.
    ///
    /// @param parts     The parts read.
    /// @param attribute The header, as the parts spell it.
    /// @return It; empty when no part read carries it.
    public static Optional<Header> described(final List<Part> parts, final String attribute) {
        return Optional.ofNullable(byHeader(parts.stream().filter(part -> part.format() != null).toList())
                .get(attribute));
    }

    // Whether a header could be the source type field, its formats aside: carried by most parts, of two values or
    // more, each value held by two parts on average, the values short names (not addresses, times or sentences).
    private static boolean possible(final Header header, final int parts) {
        final int carried = header.carried();
        final int values = header.values().size();
        return parts > 0 && carried >= SourceTypeFields.PRESENT * parts && values >= 2
               && values <= SourceTypeFields.MAX_VALUES && values * 2L <= carried
               && SourceTypeFields.namesLike(header.counts().keySet());
    }

    // Each header carried, by its spelling (any case alike, the first spelling met kept), with its values.
    private static Map<String, Header> byHeader(final List<Part> parts) {
        final Map<String, Map<String, Integer>> counts = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        final Map<String, Map<String, Set<String>>> formats = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        final Map<String, String> spelt = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (final Part part : parts) {
            part.attributes().forEach((name, value) -> {
                if (value == null || value.isBlank()) {
                    return;
                }
                final String text = value.strip();
                spelt.putIfAbsent(name, name);
                counts.computeIfAbsent(name, k -> new LinkedHashMap<>()).merge(text, 1, Integer::sum);
                if (part.format() != null) {
                    formats.computeIfAbsent(name, k -> new LinkedHashMap<>())
                            .computeIfAbsent(text, k -> new LinkedHashSet<>()).add(part.format());
                }
            });
        }
        final Map<String, Header> out = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        counts.forEach((name, byValue) -> {
            final Map<String, Integer> ordered = new LinkedHashMap<>();
            byValue.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                    .forEach(entry -> ordered.put(entry.getKey(), entry.getValue()));
            final Map<String, List<String>> held = new LinkedHashMap<>();
            ordered.keySet().forEach(value -> held.put(value, List.copyOf(formats.getOrDefault(name, Map.of())
                    .getOrDefault(value, Set.of()))));
            out.put(name, new Header(spelt.get(name), ordered, held, parts.size()));
        });
        return out;
    }


    // --------------------------------------------------------------------------------


    /// A part read for its header.
    ///
    /// @param attributes Its meta attributes.
    /// @param format     Its records' format, as the survey splits them (`json lines`, `cef`, `key=value`...), or
    ///                   null where it wasn't read.
    public record Part(Map<String, String> attributes, String format) {

    }

    /// A header of the parts, its values and the formats of each value's parts.
    ///
    /// @param attribute The header, as the parts spell it.
    /// @param counts    The parts holding each value, commonest first.
    /// @param formats   The formats of each value's parts, in the order met.
    /// @param parts     The parts read.
    public record Header(String attribute,
                         Map<String, Integer> counts,
                         Map<String, List<String>> formats,
                         int parts) {

        /// @return The source type field reading it: `meta:<attribute>`.
        public String field() {
            return SourceTypeMeta.field(attribute);
        }

        /// @return Its values, commonest first.
        public List<String> values() {
            return List.copyOf(counts.keySet());
        }

        /// @return The parts carrying it.
        public int carried() {
            return counts.values().stream().mapToInt(Integer::intValue).sum();
        }

        /// @return True if each value's parts share one format and the formats differ between values.
        public boolean formatBacked() {
            return formats.values().stream().allMatch(each -> each.size() == 1) && formatsTold() >= 2;
        }

        /// @return How many formats its values' parts hold, all together.
        public int formatsTold() {
            final Set<String> all = new LinkedHashSet<>();
            formats.values().forEach(all::addAll);
            return all.size();
        }

        /// @return It as a source type field candidate, its counts the parts holding each value.
        public SourceTypeFields.Candidate candidate() {
            return new SourceTypeFields.Candidate(field(), values(), counts, carried(), formatBacked()
                    ? 1.0
                    : 0.0, true, Map.of(), parts - carried());
        }

        /// @return Its values with the parts holding each, e.g. `firewall 6 parts, dns 4 parts`.
        public String valuesSaid() {
            final List<String> said = new ArrayList<>();
            counts.entrySet().stream().limit(VALUES_SAID).forEach(entry -> said.add(entry.getKey() + " "
                                                                                    + plural(entry.getValue())));
            if (counts.size() > VALUES_SAID) {
                said.add("+" + (counts.size() - VALUES_SAID) + " more");
            }
            return String.join(", ", said);
        }

        /// @return What its values' parts hold, e.g. `Parts with LogType = firewall: all cef; = dns: all key=value`,
        /// or for a value whose parts differ `= host-a: cef, key=value, json lines`.
        public String evidence() {
            final List<String> said = new ArrayList<>();
            formats.entrySet().stream().limit(VALUES_SAID).forEach(entry -> said.add("= " + entry.getKey() + ": "
                                                                                     + (entry.getValue().size() == 1
                    ? "all " + entry.getValue().getFirst()
                    : String.join(", ", entry.getValue()))));
            if (formats.size() > VALUES_SAID) {
                said.add("+" + (formats.size() - VALUES_SAID) + " more");
            }
            return "Parts with " + attribute + " " + String.join("; ", said);
        }

        private static String plural(final int count) {
            return count + (count == 1
                    ? " part"
                    : " parts");
        }
    }
}
