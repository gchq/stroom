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

import stroom.ai.impl.tools.draft.CheckedRecords;
import stroom.ai.impl.tools.draft.LocalCheck;
import stroom.ai.impl.tools.generation.EventRule;
import stroom.ai.impl.tools.generation.FieldMapping;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/// The field-name notes ([FieldNameNotes]) on the Data fields a translation's rules write, at its save (decided by
/// the user, 2026-12-02): worth a look only, never refused, for the agent. Catches a field added after the
/// catalogue was confirmed. A field an event type of the catalogue keeps as Data with a reason (`kept_as_data`) is
/// accounted for, and passed over; so is a field whose values the rule's sample records hold are only numbers or
/// true/false, or that they don't hold at all; and so is one the confirmed catalogue's check already noted (decided
/// by the user, 2026-12-14): a field the sample's records hold themselves, written under the action element of a
/// confirmed event type, whose records the check read for these notes.
///
/// A rule's fields named with one other action element are one note, and rules given the same note are one line
/// (`rules 'a', 'b': ...`).
public final class WrittenFieldNameNotes {

    private static final String EVENT_DETAIL = "EventDetail/";
    private static final String DATA = "Data";
    private static final Pattern NUMBER = Pattern.compile("-?\\d+(\\.\\d+)?");

    private WrittenFieldNameNotes() {
        // Static only.
    }

    /// @param mapping   The mapping saved.
    /// @param schema    The event-logging schema the element names are read from, or null (no notes).
    /// @param checked   The sample's records as the save's check read them, or null (no notes).
    /// @param catalogue The build's catalogue, or null.
    /// @return Each note, prefixed by its rules; none when nothing is worth a look.
    public static List<String> notes(final TranslationMapping mapping,
                                     final EventSchema schema,
                                     final CheckedRecords checked,
                                     final Catalogue catalogue) {
        if (mapping == null || schema == null || checked == null) {
            return List.of();
        }
        final Set<String> kept = new HashSet<>();
        // The action elements of the confirmed event types: their records' Data fields the check noted.
        final Set<String> noted = new HashSet<>();
        if (catalogue != null) {
            catalogue.eventTypes().forEach(type -> kept.addAll(type.keptAsData().keySet()));
            catalogue.eventTypes().stream()
                    .filter(EventType::confirmed)
                    .map(EventType::eventDetail)
                    .filter(NullSafe::isNonBlankString)
                    .forEach(detail -> noted.add(detail.split("/")[0]));
        }
        final FieldNameNotes names = new FieldNameNotes(schema);
        // Each note, with the rules it is said of.
        final Map<String, List<String>> rulesByNote = new LinkedHashMap<>();
        for (final EventRule rule : NullSafe.list(mapping.events())) {
            if (rule.drop()) {
                continue;
            }
            // The Data fields the rule writes, by the action element they are written under.
            final Map<String, Set<String>> byDetail = new LinkedHashMap<>();
            for (final FieldMapping entry : rule.fields()) {
                final String path = entry.strippedPath();
                final String[] steps = path.split("/");
                if (path.startsWith(EVENT_DETAIL) && steps.length >= 3 && DATA.equals(steps[steps.length - 1])
                    && NullSafe.isNonBlankString(entry.field()) && !kept.contains(entry.field())
                    && !(noted.contains(steps[1]) && heldByRecords(checked, entry.field()))) {
                    byDetail.computeIfAbsent(steps[1], ignored -> new LinkedHashSet<>()).add(entry.field());
                }
            }
            byDetail.forEach((detail, fields) -> names.dataFieldNotes(detail, fields,
                            field -> wordy(checked, rule.name(), field))
                    .forEach(note -> rulesByNote.computeIfAbsent(note, ignored -> new ArrayList<>())
                            .add(rule.name())));
        }
        final List<String> out = new ArrayList<>();
        rulesByNote.forEach((note, rules) -> out.add((rules.size() == 1
                ? "rule '" + rules.getFirst() + "'"
                : "rules '" + String.join("', '", rules) + "'") + ": " + note));
        return out;
    }

    // Whether the sample's records hold a field themselves (not only as an extraction gives it).
    private static boolean heldByRecords(final CheckedRecords checked, final String field) {
        for (int n = 0; n < checked.size(); n++) {
            if (LocalCheck.valueOf(checked.record(n), field) != null) {
                return true;
            }
        }
        return false;
    }

    // Whether the values of a field in the records the rule takes hold words: not only numbers or true/false.
    private static boolean wordy(final CheckedRecords checked, final String rule, final String field) {
        for (int n = 0; n < checked.size(); n++) {
            if (!rule.equals(checked.ruleOf(n))) {
                continue;
            }
            String value = LocalCheck.valueOf(checked.record(n), field);
            if (value == null && checked.extracted(n) != null) {
                value = checked.extracted(n).get(field);
            }
            if (value != null && !value.isBlank() && !NUMBER.matcher(value.strip()).matches()
                && !"true".equalsIgnoreCase(value.strip()) && !"false".equalsIgnoreCase(value.strip())) {
                return true;
            }
        }
        return false;
    }
}
