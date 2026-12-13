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

package stroom.ai.impl.tools.draft;

import stroom.ai.impl.tools.generation.EventRule;
import stroom.ai.impl.tools.generation.FieldMapping;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/// How full each rule of a drafted mapping leaves the fields it writes, over the sample records it takes (decided by
/// the user, 2026-12-11: seen in a colleague's onboarding test of a positional feed, the draft gave no per-rule fill
/// or example values, so which of a rule's columns were empty for its records was found only after processing, while
/// the catalogue's `typing` says it per event type). One line a rule, in the mapping's order: the records it takes,
/// then each entry read from a record field, as `path <- field filled/taken` and up to [#EXAMPLES] short example
/// values. Positional columns (`col15`) are fields like any other. Entries of a constant, an xpath, a lookup, a
/// group or a list pair are left out (their values aren't a field's), as is a mapping read per item (`for_each`).
public final class RuleFill {

    /// The result's key for the lines.
    public static final String KEY = "rule_fill";
    /// The most example values of an entry.
    static final int EXAMPLES = 2;
    /// The most characters the lines run to in all: past it the examples are left out, then the last rules.
    static final int MOST_CHARS = 6_000;
    // The most characters of one example value.
    private static final int EXAMPLE_CHARS = 24;
    // The rule the common entries are said under.
    private static final String COMMON = "(common)";

    private RuleFill() {
        // Static only.
    }

    /// @param checked The sample's records, as the mapping reads them.
    /// @return A line a rule (and one for the common entries), within [#MOST_CHARS]; none for a mapping read per item
    /// or with no record.
    public static List<String> lines(final CheckedRecords checked) {
        final TranslationMapping mapping = checked.mapping();
        if (LocalCheck.hasText(mapping.forEach()) || checked.size() == 0) {
            return List.of();
        }
        final List<Rule> rules = new ArrayList<>();
        final List<Integer> translated = translated(checked);
        if (!readFromFields(mapping.common()).isEmpty()) {
            rules.add(rule(checked, COMMON, mapping.common(), translated));
        }
        for (final EventRule rule : mapping.events()) {
            if (rule.drop()) {
                continue;
            }
            final List<Integer> taken = translated.stream()
                    .filter(n -> rule.name().equals(checked.ruleOf(n)))
                    .toList();
            rules.add(rule(checked, rule.name(), rule.fields(), taken));
        }
        return fitted(rules);
    }

    /// Each translated sample record's value of a record field, as the common entries read it (decided by the user
    /// 2026-12-13: the draft's EventSource form asks a required element's fallback where the sample shows its source
    /// isn't always filled).
    ///
    /// @param checked The sample's records, as the mapping reads them.
    /// @param field   A record field.
    /// @return The field's first value in each record a rule translates, in the records' order, null where it has
    /// none (a nil value is none); empty where a record's value can't be told here (an extraction not run), or for a
    /// mapping read per item.
    public static Optional<List<String>> values(final CheckedRecords checked, final String field) {
        if (LocalCheck.hasText(checked.mapping().forEach())) {
            return Optional.empty();
        }
        final List<String> inputs = List.of(field);
        final List<String> out = new ArrayList<>();
        for (final int n : translated(checked)) {
            if (untold(checked, inputs, n)) {
                return Optional.empty();
            }
            out.add(firstValue(checked, checked.mapping(), inputs, n));
        }
        return Optional.of(Collections.unmodifiableList(out));
    }

    // The records a rule translates (not dropped), by their index.
    private static List<Integer> translated(final CheckedRecords checked) {
        final Set<String> dropped = new LinkedHashSet<>();
        checked.mapping().events().stream().filter(EventRule::drop).forEach(rule -> dropped.add(rule.name()));
        final List<Integer> translated = new ArrayList<>();
        for (int n = 0; n < checked.size(); n++) {
            final String rule = checked.ruleOf(n);
            if (LocalCheck.hasText(rule) && !rule.startsWith(LocalCheck.DROP) && !dropped.contains(rule)) {
                translated.add(n);
            }
        }
        return translated;
    }

    /// @param lines The lines [#lines] gave.
    /// @return They without their example values: a result still too large says the fill alone.
    public static List<String> withoutExamples(final List<String> lines) {
        return lines.stream().map(line -> line.replaceAll(" e\\.g\\. '(?:[^'\\\\]|\\\\.)*'(?:, '(?:[^'\\\\]|\\\\.)*')?",
                "")).toList();
    }

    // The lines with examples, else without, else the first rules that fit and how many more.
    private static List<String> fitted(final List<Rule> rules) {
        final List<String> with = rules.stream().map(rule -> rule.line(true)).toList();
        if (length(with) <= MOST_CHARS) {
            return with;
        }
        final List<String> without = rules.stream().map(rule -> rule.line(false)).toList();
        if (length(without) <= MOST_CHARS) {
            return without;
        }
        final List<String> out = new ArrayList<>();
        int chars = 0;
        for (final String line : without) {
            if (chars + line.length() > MOST_CHARS) {
                break;
            }
            out.add(line);
            chars += line.length();
        }
        out.add((without.size() - out.size()) + " more rules");
        return out;
    }

    private static int length(final List<String> lines) {
        return lines.stream().mapToInt(String::length).sum();
    }

    // One rule's entries read from fields, counted over the records it takes.
    private static Rule rule(final CheckedRecords checked,
                             final String name,
                             final List<FieldMapping> entries,
                             final List<Integer> taken) {
        final TranslationMapping mapping = checked.mapping();
        final List<Entry> counted = new ArrayList<>();
        for (final FieldMapping entry : readFromFields(entries)) {
            final List<String> inputs = inputs(entry);
            int filled = 0;
            boolean told = true;
            final Set<String> examples = new LinkedHashSet<>();
            for (final int n : taken) {
                final String value = firstValue(checked, mapping, inputs, n);
                if (value == null) {
                    told = told && !untold(checked, inputs, n);
                    continue;
                }
                filled++;
                if (examples.size() < EXAMPLES) {
                    examples.add(value);
                }
            }
            counted.add(new Entry(label(entry), String.join("|", inputs), told
                    ? filled
                    : -1, List.copyOf(examples)));
        }
        return new Rule(name, taken.size(), counted);
    }

    // The entries whose values are read from record fields.
    private static List<FieldMapping> readFromFields(final List<FieldMapping> entries) {
        return entries.stream()
                .filter(entry -> !inputs(entry).isEmpty() && entry.value() == null
                                 && !LocalCheck.hasText(entry.xpath()) && entry.lookup() == null
                                 && !LocalCheck.hasText(entry.dictionary()) && entry.group() == null
                                 && entry.pair() == null && entry.change() == null
                                 && entry.fillTemplate() == null)
                .toList();
    }

    private static List<String> inputs(final FieldMapping entry) {
        final List<String> inputs = new ArrayList<>();
        if (LocalCheck.hasText(entry.field())) {
            inputs.add(entry.field());
        }
        NullSafe.list(entry.anyOf()).stream().filter(LocalCheck::hasText).forEach(inputs::add);
        return inputs;
    }

    // The first of the inputs holding a value in the record (a nil value is none), or null.
    private static String firstValue(final CheckedRecords checked,
                                     final TranslationMapping mapping,
                                     final List<String> inputs,
                                     final int n) {
        for (final String input : inputs) {
            final List<String> values = checked.conditions().conditionValues(input, checked.record(n),
                    checked.extracted(n));
            if (values == null) {
                continue;
            }
            for (final String value : values) {
                if (LocalCheck.hasText(value) && !mapping.nilValues().contains(value.strip())) {
                    return value.strip();
                }
            }
        }
        return null;
    }

    // True where an input's values can't be told here (an extraction not run).
    private static boolean untold(final CheckedRecords checked, final List<String> inputs, final int n) {
        return inputs.stream().anyMatch(input -> checked.conditions().conditionValues(input, checked.record(n),
                checked.extracted(n)) == null);
    }

    // Where an entry writes: its path, a Data entry by its name.
    private static String label(final FieldMapping entry) {
        final String path = NullSafe.string(entry.strippedPath());
        if (LocalCheck.hasText(entry.dataName()) && (path.isEmpty() || path.endsWith("Data"))) {
            return (path.isEmpty()
                    ? ""
                    : path + " ") + "'" + entry.dataName() + "'";
        }
        return path;
    }

    private static String quoted(final String value) {
        final String flat = String.join(" ", value.split("\\s+"));
        final String cut = flat.length() <= EXAMPLE_CHARS
                ? flat
                : flat.substring(0, EXAMPLE_CHARS) + "…";
        return "'" + cut.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }


    // --------------------------------------------------------------------------------


    // A rule's entries counted: filled is -1 where it can't be told.
    private record Entry(String path, String field, int filled, List<String> examples) {

    }

    private record Rule(String name, int taken, List<Entry> entries) {

        private String line(final boolean withExamples) {
            final StringBuilder line = new StringBuilder(name).append(" (").append(taken).append(" records)");
            if (taken == 0) {
                return line.append(": no sample record").toString();
            }
            if (entries.isEmpty()) {
                return line.append(": no field read").toString();
            }
            final List<String> said = new ArrayList<>();
            for (final Entry entry : entries) {
                final StringBuilder one = new StringBuilder(entry.path()).append(" <- ").append(entry.field())
                        .append(' ');
                one.append(entry.filled() < 0
                        ? "?"
                        : entry.filled() + "/" + taken);
                if (withExamples && !entry.examples().isEmpty()) {
                    one.append(" e.g. ").append(String.join(", ", entry.examples().stream()
                            .map(RuleFill::quoted)
                            .toList()));
                }
                said.add(one.toString());
            }
            return line.append(": ").append(String.join("; ", said)).toString();
        }
    }
}
