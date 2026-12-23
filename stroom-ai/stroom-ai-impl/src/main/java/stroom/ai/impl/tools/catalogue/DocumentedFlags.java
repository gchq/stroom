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

import stroom.ai.impl.tools.generation.Condition;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Why a documented event type is kept unverified, read from the catalogue alone: a value other documented event
/// types share, with no field given that tells them apart ([#sharedValues]), and the likely errors of the
/// documentation's own values ([#documentationErrors]). Values are compared as [DocumentedReconcile#normalised] has
/// them: full stops, spaces and case aside.
public final class DocumentedFlags {

    // The share of a field's other documented values without a space above which a value with spaces is said to have
    // spaces inside it, and the fewest other values that takes.
    private static final double MOSTLY = 0.8;
    private static final int FEWEST_SIBLINGS = 4;

    private DocumentedFlags() {
        // Static only.
    }

    /// @param way A way of recognising an event type's records.
    /// @return True if it tests one field for a value (equals, or one of) and nothing else: no field of it tells
    /// apart two event types documented with the same value.
    public static boolean valueAlone(final Way way) {
        final List<Condition> when = NullSafe.list(way == null
                ? null
                : way.when());
        if (when.size() != 1) {
            return false;
        }
        final Condition condition = when.getFirst();
        return condition.field() != null && !condition.not()
               && (condition.equalTo() != null || !NullSafe.list(condition.oneOf()).isEmpty());
    }

    /// The documented event types that share a value: each recognised by a value alone ([#valueAlone]) that another
    /// of them is recognised by alone in the same field, any spelling. Such types are kept but unverified, and never
    /// translated by the shared value alone: the user, or later data, gives the field that tells them apart.
    ///
    /// @param documented The documented event types (`basis: documentation` or `user_named`), in the catalogue's
    ///                   order.
    /// @return For each type sharing a value, the TypeIds of the others sharing it, in the catalogue's order.
    public static Map<String, List<String>> sharedValues(final List<EventType> documented) {
        // Each field and normalised value, with the types recognised by it alone.
        final Map<String, Set<String>> byValue = new LinkedHashMap<>();
        for (final EventType type : NullSafe.list(documented)) {
            for (final Way way : NullSafe.list(type.recognisedBy())) {
                if (!valueAlone(way)) {
                    continue;
                }
                final Condition condition = way.when().getFirst();
                for (final String value : values(condition)) {
                    final String plain = DocumentedReconcile.normalised(value);
                    if (!plain.isEmpty()) {
                        byValue.computeIfAbsent(condition.field() + "\n" + plain, key -> new LinkedHashSet<>())
                                .add(type.typeId());
                    }
                }
            }
        }
        final Map<String, List<String>> out = new LinkedHashMap<>();
        for (final EventType type : NullSafe.list(documented)) {
            final Set<String> others = new LinkedHashSet<>();
            byValue.values().stream()
                    .filter(typeIds -> typeIds.size() > 1 && typeIds.contains(type.typeId()))
                    .forEach(others::addAll);
            others.remove(type.typeId());
            if (!others.isEmpty()) {
                out.put(type.typeId(), List.copyOf(others));
            }
        }
        return out;
    }

    /// The likely errors of a documented type's own values, as a note each: a value starting or ending in
    /// punctuation (`NewGroup.`), or with spaces inside it where the field's other documented values mostly have
    /// none (`Add Member` among `AddMember`-like names). Kept, unverified, checked once data arrives.
    ///
    /// @param type       A documented event type.
    /// @param documented Every documented event type, for the field's other values.
    /// @return Its notes, in its ways' order; empty for none.
    public static List<String> documentationErrors(final EventType type, final List<EventType> documented) {
        final List<String> out = new ArrayList<>();
        for (final Way way : NullSafe.list(type.recognisedBy())) {
            if (!valueAlone(way)) {
                continue;
            }
            final Condition condition = way.when().getFirst();
            for (final String value : values(condition)) {
                final String trimmed = value.strip();
                if (trimmed.isEmpty()) {
                    continue;
                }
                if (!Character.isLetterOrDigit(trimmed.codePointAt(trimmed.length() - 1))
                    && !isClosing(trimmed.charAt(trimmed.length() - 1))
                    || !Character.isLetterOrDigit(trimmed.codePointAt(0)) && !isOpening(trimmed.charAt(0))) {
                    out.add("its documented value '" + value + "' starts or ends in punctuation the records may "
                            + "not write");
                } else if (trimmed.contains(" ") && mostlyWithoutSpaces(condition.field(), type, documented)) {
                    out.add("its documented value '" + value + "' has spaces inside it where the field's other "
                            + "documented values have none");
                }
            }
        }
        return out;
    }

    // True if most of the field's other documented values (enough of them) have no space.
    private static boolean mostlyWithoutSpaces(final String field,
                                               final EventType type,
                                               final List<EventType> documented) {
        int all = 0;
        int without = 0;
        for (final EventType other : NullSafe.list(documented)) {
            if (other.typeId().equals(type.typeId())) {
                continue;
            }
            for (final Way way : NullSafe.list(other.recognisedBy())) {
                if (!valueAlone(way) || !field.equals(way.when().getFirst().field())) {
                    continue;
                }
                for (final String value : values(way.when().getFirst())) {
                    all++;
                    if (!value.strip().contains(" ")) {
                        without++;
                    }
                }
            }
        }
        return all >= FEWEST_SIBLINGS && without >= MOSTLY * all;
    }

    private static List<String> values(final Condition condition) {
        return condition.equalTo() != null
                ? List.of(condition.equalTo())
                : NullSafe.list(condition.oneOf());
    }

    private static boolean isClosing(final char c) {
        return c == ')' || c == ']' || c == '}' || c == '"' || c == '\'';
    }

    private static boolean isOpening(final char c) {
        return c == '(' || c == '[' || c == '{' || c == '"' || c == '\'' || c == '%' || c == '$' || c == '&';
    }
}
