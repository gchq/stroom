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

package stroom.ai.impl.tools.catalogue;

import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.query.FieldMatches;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/// Notes on an event type whose words name an element of the schema other than the one its records are written as
/// (decided by the user 2026-12-01, decision 5): worth a look only, never refused, and read from the schema's own
/// element names, word for word (no synonyms):
///
/// * a word of a Data field's own name that is another action element's name (user note 5: a `SearchString` field
///   on an event type written as View: is it a Search?);
/// * a word (or run of words) of a Data field's own name that names a child element of its own action element that
///   few action elements have (`QueryText` on a Search: `Search/Query`), elements most action elements share (User,
///   File, Outcome) passed over as saying nothing;
/// * a word of a condition's value, or its TypeId's verb, that is another action element's name (a `deny` written
///   as `Network/Permit`), a nested action element's siblings among them (`Network/Deny`).
///
/// A field whose values are all numbers or true/false is passed over: its name counts or flags something
/// (`SendBytes`, `DeleteFlag`, `ProcessId`), it doesn't say what happened.
final class FieldNameNotes {

    // Where a field's own name starts: after its last separator of a path or a key.
    private static final Pattern LAST_STEP = Pattern.compile(".*[./@\\[\\]'\"]");
    private static final String DATA = "Data";
    private static final String EVENT_DETAIL = "EventDetail";
    // A child element of an action element that this many action elements, or fewer, have says something of the
    // action (Search's Query, Process's Command); one most of them have (User, File, Outcome) says nothing.
    private static final int FEW_ACTIONS = 2;

    private final EventSchema schema;
    private final List<String> actions;
    // Each action element's children's names, lower case, by the action element.
    private final Map<String, Set<String>> children = new HashMap<>();
    // How many action elements have a child of each name, lower case.
    private final Map<String, Integer> sharedBy = new HashMap<>();

    /// @param schema The event-logging schema the element names are read from.
    FieldNameNotes(final EventSchema schema) {
        this.schema = schema;
        this.actions = CatalogueCheck.actionElements(schema);
        for (final String action : actions) {
            final Set<String> names = childNames(EVENT_DETAIL + "/" + action);
            children.put(action, names);
            names.forEach(name -> sharedBy.merge(name, 1, Integer::sum));
        }
    }

    /// @param type       The event type.
    /// @param detail     Its action element as the translation writes it (`View`, `Network/Permit`).
    /// @param dataFields Its Data fields not yet accounted for.
    /// @param wordy      Whether a field's values hold words (not only numbers or true/false).
    /// @return Each note, in words; none when nothing is worth a look.
    List<String> notes(final EventType type,
                       final String detail,
                       final Collection<String> dataFields,
                       final Predicate<String> wordy) {
        final List<String> steps = ToolText.split(ToolText.strip(detail, "/"), "/");
        final Map<String, String> others = otherActions(steps);
        final Set<String> out = new LinkedHashSet<>(dataFieldNotes(detail, dataFields, wordy));
        for (final Way way : type.recognisedBy()) {
            for (final Condition condition : way.when()) {
                for (final String value : values(condition)) {
                    FieldMatches.words(value).stream()
                            .map(others::get)
                            .filter(Objects::nonNull)
                            .findFirst()
                            .ifPresent(other -> out.add("its condition on " + NullSafe.string(condition.field())
                                                        + " tests '" + value + "', named with " + other + ", an "
                                                        + "action element of its own, but its records are written "
                                                        + "as " + detail + ": worth a look"));
                }
            }
        }
        return List.copyOf(out);
    }

    /// The notes on Data fields alone: a word of a field's name that is another action element's name, or that
    /// names a child of its own action element few action elements have.
    ///
    /// @param detail     The action element the fields are written under (`View`, `Network/Permit`).
    /// @param dataFields The Data fields.
    /// @param wordy      Whether a field's values hold words (not only numbers or true/false).
    /// @return Each note, in words; none when nothing is worth a look.
    List<String> dataFieldNotes(final String detail,
                                final Collection<String> dataFields,
                                final Predicate<String> wordy) {
        final List<String> steps = ToolText.split(ToolText.strip(detail, "/"), "/");
        final Map<String, String> others = otherActions(steps);
        final Set<String> out = new LinkedHashSet<>();
        for (final String field : dataFields) {
            if (!wordy.test(field)) {
                continue;
            }
            final List<String> words = FieldMatches.words(LAST_STEP.matcher(field).replaceFirst(""));
            words.stream()
                    .map(others::get)
                    .filter(Objects::nonNull)
                    .findFirst()
                    .ifPresent(other -> out.add("its Data field " + field + " is named with " + other + ", an "
                                                + "action element of its own, but its records are written as "
                                                + detail + ": worth a look whether they are " + other + " events"));
            childNamed(steps, words).ifPresent(child -> out.add("its Data field " + field + " is named like "
                                                                + detail + "/" + child + ": worth a look whether "
                                                                + "that element means it"));
        }
        return List.copyOf(out);
    }

    /// @param detail An action element as the translation writes it (`Update`, `Network/Permit`).
    /// @return The action elements other than it, by their names in lower case: EventDetail's, and for one nested
    /// in another (`Network/Permit`) its siblings (`Deny`); the steps of its own path and Data left out.
    Map<String, String> otherActions(final String detail) {
        return otherActions(ToolText.split(ToolText.strip(detail, "/"), "/"));
    }

    private Map<String, String> otherActions(final List<String> steps) {
        final Map<String, String> out = new LinkedHashMap<>();
        actions.forEach(action -> out.put(lower(action), action));
        if (steps.size() > 1) {
            final String parent = EVENT_DETAIL + "/" + String.join("/", steps.subList(0, steps.size() - 1));
            childList(parent).forEach(sibling -> out.put(lower(sibling), sibling));
        }
        steps.forEach(step -> out.remove(lower(step)));
        out.remove(lower(DATA));
        return out;
    }

    // The child of its action element (the first step) few action elements have that a run of the field's words
    // names, longest first; empty for none.
    private Optional<String> childNamed(final List<String> steps, final List<String> words) {
        if (steps.isEmpty()) {
            return Optional.empty();
        }
        final Set<String> own = children.getOrDefault(steps.getFirst(), Set.of());
        final List<String> runs = new ArrayList<>();
        for (int from = 0; from < words.size(); from++) {
            final StringBuilder run = new StringBuilder();
            for (int to = from; to < words.size(); to++) {
                run.append(words.get(to));
                runs.add(run.toString());
            }
        }
        return runs.stream()
                .filter(run -> own.contains(run) && sharedBy.getOrDefault(run, 0) <= FEW_ACTIONS)
                .max(Comparator.comparingInt(String::length))
                .flatMap(run -> childList(EVENT_DETAIL + "/" + steps.getFirst()).stream()
                        .filter(child -> lower(child).equals(run))
                        .findFirst());
    }

    // The values a condition tests by: equals, one_of, starts_with and contains.
    private static List<String> values(final Condition condition) {
        final List<String> out = new ArrayList<>();
        if (condition.equalTo() != null) {
            out.add(condition.equalTo());
        }
        out.addAll(NullSafe.list(condition.oneOf()));
        if (condition.startsWith() != null) {
            out.add(condition.startsWith());
        }
        if (condition.contains() != null) {
            out.add(condition.contains());
        }
        return out;
    }

    // The names of an element's children, lower case, Data left out.
    private Set<String> childNames(final String path) {
        final Set<String> out = new LinkedHashSet<>();
        childList(path).forEach(name -> out.add(lower(name)));
        return out;
    }

    // The names of an element's children, as the schema spells them, Data left out; none for an element the schema
    // hasn't.
    private List<String> childList(final String path) {
        try {
            final List<EventSchema.Child> chain = schema.resolve(path);
            if (chain.isEmpty()) {
                return List.of();
            }
            return schema.children(chain.getLast().decl()).stream()
                    .map(EventSchema.Child::name)
                    .filter(name -> !DATA.equals(name))
                    .toList();
        } catch (final RuntimeException e) {
            return List.of();
        }
    }

    private static String lower(final String text) {
        return text.toLowerCase(Locale.ROOT);
    }
}
