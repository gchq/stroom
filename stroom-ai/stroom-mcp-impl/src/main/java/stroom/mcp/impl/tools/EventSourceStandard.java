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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/// EventSource values standardised (decided by the user 2026-12-17, seen in chat 234): where sources write one
/// value in several ways (`Contoso Ltd`, `Contoso Limited`), the agent proposes the groups of variants and the value
/// each group is written as ([#ARG]); each variant is checked against the values the sample's header or record field
/// for the element holds, and refused where never seen. The user confirms in the same EventSource forms: a row's
/// option reading such a source is offered standardised (`..., standardised`, what it writes said in the table
/// shown before the form: `'Contoso Limited' written as 'Contoso Ltd'`) and as read (`..., as read`); an optional
/// value's table says what it is written as. Values the map doesn't list are
/// written as read. Only a header or a few-valued record field is standardised ([#MOST_VALUES]), never one read with
/// another (a field else a header).
final class EventSourceStandard {

    /// The agent's proposal: each element to the value written and the variants written as it.
    static final String ARG = "event_source_standard";
    /// The most distinct values a header or record field may hold in the sample to be standardised (decided by the
    /// user 2026-12-17): an organisation, environment or product name takes a handful of spellings; a source with
    /// more (host names, addresses, ids) is high-cardinality, where variants are real values, not spellings of one.
    static final int MOST_VALUES = 5;
    /// How the option reading a standardised source as it is written ends.
    static final String AS_READ = ", as read";
    /// What a standardised option's label ends with, beside its [#AS_READ] twin; what it changes is said in the
    /// table shown before the form ([EventSourceForm#sourcesTable]).
    static final String STANDARDISED = ", standardised";

    private EventSourceStandard() {
        // Static only.
    }

    /// Reads the agent's proposal: each element to an object of each value written to the variants written as it,
    /// e.g. `{"System/Organisation": {"Contoso Ltd": ["Contoso Limited"]}}`.
    ///
    /// @param given      The argument, or null.
    /// @param candidates The EventSource elements a header or field can fill ([EventSourceForm#candidates]).
    /// @return Each element's variants, each to the value it is written as; empty for none. A variant the same as its
    /// own value is left out.
    /// @throws ToolRefusal where it isn't of that shape, names an element that isn't a candidate, gives a value no
    /// variant, or a variant in two groups.
    static Map<String, Map<String, String>> read(final Object given, final List<String> candidates) {
        final Map<String, Map<String, String>> out = new LinkedHashMap<>();
        if (given == null) {
            return out;
        }
        if (!(given instanceof final Map<?, ?> byElement)) {
            throw shape();
        }
        for (final Map.Entry<?, ?> one : byElement.entrySet()) {
            final String element = EventSourceForm.element(String.valueOf(one.getKey()));
            if (!candidates.contains(element)) {
                throw new ToolRefusal(ARG + " names '" + one.getKey() + "', which is not an EventSource element a "
                                      + "header or record field fills");
            }
            if (!(one.getValue() instanceof final Map<?, ?> groups) || groups.isEmpty()) {
                throw shape();
            }
            final Map<String, String> variants = new LinkedHashMap<>();
            for (final Map.Entry<?, ?> group : groups.entrySet()) {
                final String value = NullSafe.trim(String.valueOf(group.getKey()));
                final List<String> listed = group.getValue() instanceof final List<?> list
                        ? list.stream().map(JsonValues::text).map(NullSafe::trim).distinct().toList()
                        : List.of();
                final List<String> others = listed.stream().filter(variant -> !variant.equals(value)).toList();
                if (value.isEmpty() || others.isEmpty() || others.stream().anyMatch(String::isEmpty)) {
                    throw new ToolRefusal(ARG + " for " + element + ": '" + value + "' needs a list of the other "
                                          + "values read that are written as it");
                }
                for (final String variant : others) {
                    if (addsWords(variant, value)) {
                        throw new ToolRefusal(ARG + " for " + element + ": '" + variant + "' holds every word of '"
                                              + value + "' and more, so writing it as '" + value + "' would lose "
                                              + "those words (a marking's qualifier, say); leave it as read");
                    }
                    final String before = variants.put(variant, value);
                    if (before != null || groups.containsKey(variant)) {
                        throw new ToolRefusal(ARG + " for " + element + ": '" + variant + "' is in two groups; "
                                              + "each value read is written as one value");
                    }
                }
            }
            out.put(element, variants);
        }
        return out;
    }

    /// The rows and optional values with the proposal offered: an option reading a standardised source becomes two,
    /// written as proposed and as read; an optional value's proposal is standardised.
    ///
    /// @param standard Each element's variants ([#read]).
    /// @param rows     The rows asked.
    /// @param optional The optional values.
    /// @param headers  The sample parts' headers.
    /// @param fill     What the sample's records hold in each record field.
    /// @param checked  True to refuse a variant no source of its element holds in the sample, a source holding more
    ///                 than [#MOST_VALUES] values, and an element with no header or field to confirm it in; false
    ///                 to offer what holds (a proposal kept from an earlier call, checked then).
    /// @return The rows and optional values as offered.
    /// @throws ToolRefusal where checked and the proposal doesn't hold.
    static Offered offer(final Map<String, Map<String, String>> standard,
                         final List<EventSourceForm.Row> rows,
                         final List<EventSourceForm.Extra> optional,
                         final EventSourceHeaders.Headers headers,
                         final EventSourceForm.SampleFill fill,
                         final boolean checked) {
        if (standard.isEmpty()) {
            return new Offered(rows, optional);
        }
        if (checked) {
            standard.forEach((element, variants) -> check(element, variants, rows, optional, headers, fill));
        }
        final List<EventSourceForm.Row> offeredRows = rows.stream()
                .map(row -> EventSourceForm.isPerType(row)
                        ? row
                        : row.withOptions(options(row, standard, headers, fill)))
                .toList();
        final List<EventSourceForm.Extra> offeredOptional = optional.stream()
                .map(extra -> {
                    final Map<String, String> written = writtenFor(extra.proposed(),
                            standard.get(extra.element()), headers, fill);
                    return written.isEmpty()
                            ? extra
                            : new EventSourceForm.Extra(extra.element(), withWritten(extra.proposed(), written),
                                    extra.fromRecords());
                })
                .toList();
        return new Offered(offeredRows, offeredOptional);
    }

    // A row's options, each reading a standardised source offered written as proposed, then as read.
    private static List<EventSourceForm.Option> options(final EventSourceForm.Row row,
                                                        final Map<String, Map<String, String>> standard,
                                                        final EventSourceHeaders.Headers headers,
                                                        final EventSourceForm.SampleFill fill) {
        final List<EventSourceForm.Option> out = new ArrayList<>();
        for (final EventSourceForm.Option option : row.options()) {
            final Map<String, String> written = writtenFor(option.answer(), standard.get(elementOf(row, option)),
                    headers, fill);
            if (written.isEmpty()) {
                out.add(option);
            } else {
                // The label short, what it changes said in the table shown before the form (decided by the user
                // 2026-12-17).
                out.add(new EventSourceForm.Option(option.label() + STANDARDISED,
                        withWritten(option.answer(), written), option.element(), option.why(), option.suggested(),
                        option.lacking(), option.label() + STANDARDISED + ": "
                                          + EventSourceForm.writtenSaid(written)));
                out.add(new EventSourceForm.Option(option.label() + AS_READ, option.answer(), option.element(),
                        option.why(), option.suggested(), option.lacking(), option.detail()));
            }
        }
        return out;
    }

    // The variants of an answer's source the sample holds, each to its value: none where it reads no single
    // few-valued source holding one.
    private static Map<String, String> writtenFor(final EventSourceForm.Answer answer,
                                                  final Map<String, String> variants,
                                                  final EventSourceHeaders.Headers headers,
                                                  final EventSourceForm.SampleFill fill) {
        if (variants == null || answer == null) {
            return Map.of();
        }
        final Optional<Set<String>> held = valuesOf(answer, headers, fill)
                .filter(values -> values.size() <= MOST_VALUES);
        if (held.isEmpty()) {
            return Map.of();
        }
        final Map<String, String> out = new LinkedHashMap<>();
        variants.forEach((variant, value) -> {
            if (held.get().contains(variant)) {
                out.put(variant, value);
            }
        });
        return out;
    }

    // The distinct values the sample holds in an answer's one source (a header alone, or a record field alone);
    // empty where it reads none, or more than one, or the values can't be told.
    private static Optional<Set<String>> valuesOf(final EventSourceForm.Answer answer,
                                                  final EventSourceHeaders.Headers headers,
                                                  final EventSourceForm.SampleFill fill) {
        if (!answer.orFields().isEmpty()) {
            return Optional.empty();
        }
        if (answer.header() != null && answer.field() == null) {
            return headers.named(answer.header()).map(header -> new LinkedHashSet<>(header.values().keySet()));
        }
        if (answer.field() != null && answer.header() == null) {
            return fill.values(answer.field()).map(values -> values.stream()
                    .filter(Objects::nonNull)
                    .filter(value -> !value.isBlank())
                    .collect(Collectors.toCollection(LinkedHashSet::new)));
        }
        return Optional.empty();
    }

    // Refuses an element's variants where no header or field of it is asked, or a variant the sample's sources of it
    // never hold, or hold only in a source with more than MOST_VALUES values.
    private static void check(final String element,
                              final Map<String, String> variants,
                              final List<EventSourceForm.Row> rows,
                              final List<EventSourceForm.Extra> optional,
                              final EventSourceHeaders.Headers headers,
                              final EventSourceForm.SampleFill fill) {
        final List<EventSourceForm.Answer> sources = new ArrayList<>();
        rows.stream().filter(row -> !EventSourceForm.isPerType(row)).forEach(row -> row.options().stream()
                .filter(option -> element.equals(elementOf(row, option)) && option.answer() != null)
                .forEach(option -> sources.add(option.answer())));
        optional.stream().filter(extra -> element.equals(extra.element()))
                .forEach(extra -> sources.add(extra.proposed()));
        final Set<String> seen = new LinkedHashSet<>();
        final Set<String> fewValued = new LinkedHashSet<>();
        for (final EventSourceForm.Answer source : sources) {
            valuesOf(source, headers, fill).ifPresent(values -> {
                seen.addAll(values);
                if (values.size() <= MOST_VALUES) {
                    fewValued.addAll(values);
                }
            });
        }
        if (seen.isEmpty()) {
            throw new ToolRefusal(ARG + " for " + element + ": no header or record field of it is asked in this "
                                  + "draft's EventSource forms, so its values can't be standardised");
        }
        for (final String variant : variants.keySet()) {
            if (!seen.contains(variant)) {
                throw new ToolRefusal(ARG + " for " + element + ": '" + variant + "' is not a value the sample holds "
                                      + "for it (it holds " + String.join(", ", seen.stream().limit(MOST_VALUES)
                        .map(value -> "'" + value + "'").toList()) + "); list only values seen");
            }
            if (!fewValued.contains(variant)) {
                throw new ToolRefusal(ARG + " for " + element + ": '" + variant + "' is read from a source holding "
                                      + "more than " + MOST_VALUES + " values in the sample; only few-valued values "
                                      + "are standardised");
            }
        }
    }

    // The element an option fills: its own (a set's child), else its row's.
    private static String elementOf(final EventSourceForm.Row row, final EventSourceForm.Option option) {
        return option.element() != null
                ? option.element()
                : row.element();
    }

    private static EventSourceForm.Answer withWritten(final EventSourceForm.Answer answer,
                                                      final Map<String, String> written) {
        return new EventSourceForm.Answer(answer.field(), answer.header(), answer.value(), answer.orFields(),
                written);
    }

    // Whether a value read holds every word of the value it would be written as, and more (decided by the user
    // 2026-12-17, lest a qualifier be lost, e.g. 'OFFICIAL: Sensitive' written as 'OFFICIAL'). Words are runs of
    // letters and digits, in any case.
    static boolean addsWords(final String variant, final String value) {
        final Set<String> read = words(variant);
        final Set<String> written = words(value);
        return read.containsAll(written) && read.size() > written.size();
    }

    private static Set<String> words(final String text) {
        final Set<String> out = new LinkedHashSet<>();
        for (final String word : NullSafe.string(text).toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (!word.isEmpty()) {
                out.add(word);
            }
        }
        return out;
    }

    private static ToolRefusal shape() {
        return new ToolRefusal(ARG + " is an object of each element to the value written and the values read "
                               + "written as it, e.g. {\"System/Organisation\": {\"Contoso Ltd\": "
                               + "[\"Contoso Limited\"]}}");
    }


    // --------------------------------------------------------------------------------


    /// The rows and optional values as offered.
    ///
    /// @param rows     The rows, each standardised source's option offered written as proposed and as read.
    /// @param optional The optional values, a standardised source's proposal written as proposed.
    record Offered(List<EventSourceForm.Row> rows, List<EventSourceForm.Extra> optional) {

    }
}
