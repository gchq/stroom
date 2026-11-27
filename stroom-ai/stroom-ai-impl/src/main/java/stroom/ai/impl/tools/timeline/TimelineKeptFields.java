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

import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.instructions.InstructionRules.KeepFieldsRule;
import stroom.ai.impl.tools.timeline.TimelineReader.Source;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// The fields an activity timeline keeps with its events (decided by the user 2026-11-27): those an AGENTS doc's or
/// the skill's `## Fields to keep` lines name (`- <index>: <field>, <field>`, or `- *:` for every source) and the
/// call's `keepFields` (every source), fetched with the events and written as columns of `events.csv`, so a measure
/// per span or activity is a `table` step over the membership columns and the timeline holds no measure logic of its
/// own. Applied in code, as `## Exclusions` are: a field the source's index doesn't have is left out and said (the
/// call's refused, where no source has it), and at most [InstructionRules#MAX_KEPT_FIELDS] are kept a source. An
/// object or array of objects named (not a leaf) is kept whole, as the source holds it, in `events.jsonl`
/// ([TimelineWholeFields]).
final class TimelineKeptFields {

    /// Where the call's `keepFields` came from, in what the result says.
    static final String FROM_CALL = "the call's keepFields";
    /// What joins a multi-valued field's values in its cell of `events.csv`.
    static final String VALUE_JOIN = " | ";
    /// The suffix of the column counting a multi-valued field's values, e.g. `Recipients.Name_count`.
    static final String COUNT_SUFFIX = "_count";

    private TimelineKeptFields() {
        // Static only.
    }

    /// Works out the fields kept of each source.
    ///
    /// @param sources Each source as the timeline reads it: its index, its fields and the lines that may apply to it.
    /// @param columns The columns `events.csv` has of its own, which a kept field may not be named as.
    /// @return The fields kept of each source, in the sources' order, and what was left out.
    static Kept choose(final List<SourceFields> sources, final List<String> columns) {
        final List<List<String>> bySource = new ArrayList<>();
        final List<List<String>> wholeBySource = new ArrayList<>();
        final List<String> notes = new ArrayList<>();
        final Set<String> anyHas = new LinkedHashSet<>();
        sources.forEach(source -> anyHas.addAll(source.fields()));
        // A field asked of every source that none has, by where it was asked.
        final Map<String, String> noneHas = new LinkedHashMap<>();
        final Set<String> clashing = new LinkedHashSet<>();
        sources.forEach(source -> anyHas.addAll(source.containers()));
        for (final SourceFields source : sources) {
            final List<String> kept = new ArrayList<>();
            final List<String> whole = new ArrayList<>();
            final List<String> past = new ArrayList<>();
            for (final Asked asked : source.asked()) {
                if (!asked.rule().appliesTo(source.index(), source.uuid())) {
                    continue;
                }
                final boolean every = InstructionRules.ANY_SOURCE.equals(asked.rule().source());
                for (final String field : asked.rule().fields()) {
                    if (kept.contains(field) || whole.contains(field) || past.contains(field)) {
                        continue;
                    }
                    if (source.containers().contains(field)) {
                        // An object or array of objects: written whole, as the source holds it, to events.jsonl.
                        if (kept.size() + whole.size() < InstructionRules.MAX_KEPT_FIELDS) {
                            whole.add(field);
                        } else {
                            past.add(field);
                        }
                    } else if (columns.contains(field)) {
                        clashing.add(field);
                    } else if (!source.fields().contains(field)) {
                        if (!every) {
                            notes.add(field + " (" + asked.from() + "): " + source.index() + " has no such field, so "
                                      + "it isn't kept.");
                        } else if (!anyHas.contains(field)) {
                            noneHas.putIfAbsent(field, asked.from());
                        }
                    } else if (kept.size() + whole.size() < InstructionRules.MAX_KEPT_FIELDS) {
                        kept.add(field);
                    } else {
                        past.add(field);
                    }
                }
            }
            if (!past.isEmpty()) {
                notes.add(source.index() + ": at most " + InstructionRules.MAX_KEPT_FIELDS + " fields are kept of a "
                          + "source, so " + String.join(", ", past) + " aren't.");
            }
            bySource.add(List.copyOf(kept));
            wholeBySource.add(List.copyOf(whole));
        }
        noneHas.forEach((field, from) -> notes.add(field + " (" + from + "): no source has such a field, so it "
                                                   + "isn't kept."));
        clashing.forEach(field -> notes.add(field + ": events.csv has a column of its own of that name, so the field "
                                            + "isn't kept as one."));
        return new Kept(bySource, notes, wholeBySource);
    }

    /// @param sources The sources as planned.
    /// @param kept    The fields kept of each.
    /// @return Each source also fetching its kept fields.
    static List<Source> applied(final List<Source> sources, final Kept kept) {
        final List<Source> out = new ArrayList<>();
        for (int i = 0; i < sources.size(); i++) {
            out.add(sources.get(i).withMoreFields(kept.of(i)));
        }
        return out;
    }

    /// @param called   The call's `keepFields`.
    /// @param sources  Each source's index fields.
    /// @return The fields the call names that no source has.
    static List<String> unknownOfCall(final List<String> called, final List<SourceFields> sources) {
        final Set<String> anyHas = new LinkedHashSet<>();
        sources.forEach(source -> {
            anyHas.addAll(source.fields());
            anyHas.addAll(source.containers());
        });
        return NullSafe.list(called).stream().filter(field -> !anyHas.contains(field)).toList();
    }

    /// A `## Fields to keep` line, or the call's `keepFields`, and where it came from.
    ///
    /// @param rule The line.
    /// @param from Where it came from, e.g. `the skill 'leaver-review'`.
    record Asked(KeepFieldsRule rule, String from) {

    }

    /// A source as its fields are kept.
    ///
    /// @param index  Its index's name.
    /// @param uuid   Its index's uuid.
    /// @param fields Its index's fields.
    /// @param asked  The lines that may apply to it, in order: the AGENTS docs', the skill's, the call's.
    /// @param containers Its index's objects and arrays of objects (`Email.Recipients` of `Email.Recipients.Name`),
    ///                   which are kept whole.
    record SourceFields(String index, String uuid, Set<String> fields, List<Asked> asked, Set<String> containers) {

        /// Copies the collections.
        SourceFields {
            fields = Set.copyOf(NullSafe.set(fields));
            asked = List.copyOf(NullSafe.list(asked));
            containers = Set.copyOf(NullSafe.set(containers));
        }

        /// A source with no object fields.
        ///
        /// @param index  Its index's name.
        /// @param uuid   Its index's uuid.
        /// @param fields Its index's fields.
        /// @param asked  The lines that may apply to it.
        SourceFields(final String index, final String uuid, final Set<String> fields, final List<Asked> asked) {
            this(index, uuid, fields, asked, Set.of());
        }
    }

    /// The fields kept.
    ///
    /// @param bySource The fields kept of each source, in the sources' order.
    /// @param notes    What was asked and not kept, and why.
    /// @param whole    The objects and arrays of objects kept whole of each source, in `events.jsonl`.
    /// @param wholeSaid What the result says of `events.jsonl`: how many events, and what was left out.
    record Kept(List<List<String>> bySource, List<String> notes, List<List<String>> whole, List<String> wholeSaid) {

        /// Nothing asked.
        static final Kept NONE = new Kept(List.of(), List.of());

        /// Copies the lists.
        Kept {
            bySource = NullSafe.list(bySource).stream().map(List::copyOf).toList();
            notes = List.copyOf(NullSafe.list(notes));
            whole = NullSafe.list(whole).stream().map(List::copyOf).toList();
            wholeSaid = List.copyOf(NullSafe.list(wholeSaid));
        }

        /// Fields kept, before `events.jsonl` is written.
        ///
        /// @param bySource The fields kept of each source.
        /// @param notes    What was asked and not kept.
        /// @param whole    The objects kept whole of each source.
        Kept(final List<List<String>> bySource, final List<String> notes, final List<List<String>> whole) {
            this(bySource, notes, whole, List.of());
        }

        /// Fields kept as columns only.
        ///
        /// @param bySource The fields kept of each source.
        /// @param notes    What was asked and not kept.
        Kept(final List<List<String>> bySource, final List<String> notes) {
            this(bySource, notes, List.of(), List.of());
        }

        /// @param source A source's index in the run.
        /// @return The objects and arrays of objects kept whole of it.
        List<String> wholeOf(final int source) {
            return source >= 0 && source < whole.size()
                    ? whole.get(source)
                    : List.of();
        }

        /// @return Every object or array of objects kept whole, once each, in order.
        List<String> wholeFields() {
            final Set<String> out = new LinkedHashSet<>();
            whole.forEach(out::addAll);
            return List.copyOf(out);
        }

        /// @param said What the result says of `events.jsonl`.
        /// @return It saying that.
        Kept withWholeSaid(final List<String> said) {
            return new Kept(bySource, notes, whole, said);
        }

        /// @param source A source's index in the run.
        /// @return The fields kept of it.
        List<String> of(final int source) {
            return source >= 0 && source < bySource.size()
                    ? bySource.get(source)
                    : List.of();
        }

        /// @return Every field kept, once each, in order: `events.csv`'s columns for them.
        List<String> columns() {
            final Set<String> out = new LinkedHashSet<>();
            bySource.forEach(out::addAll);
            return List.copyOf(out);
        }

        /// @return True if nothing was kept or said.
        boolean isEmpty() {
            return columns().isEmpty() && notes.isEmpty() && wholeFields().isEmpty();
        }
    }
}
