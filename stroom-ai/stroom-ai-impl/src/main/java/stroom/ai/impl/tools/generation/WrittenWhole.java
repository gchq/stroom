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

import stroom.ai.impl.tools.ToolText;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// A text written whole into an event beside parts of it the mapping reads out (decided by the user 2026-12-01: a
/// body's Description is the prose its parts leave over, never the whole body). Seen in chat (user note 3, a
/// NetScaler message of words then JSON): the agent read the JSON's keys out with extract and the message was still
/// written whole to Description, the values said twice. A warning, never a problem.
///
/// A text's parts are the names its extractions give (and theirs, in turn), and the keys of those held as JSON or
/// XML (json_fields, xml_fields); two or more of them written by the rule (or the mapping's common entries) beside
/// the text itself is warned of.
public final class WrittenWhole {

    // The fewest parts written beside a text for it to be warned of.
    private static final int FEWEST_PARTS = 2;
    // The most parts named in a warning.
    private static final int PARTS_SHOWN = 4;

    private WrittenWhole() {
        // Static only.
    }

    /// @param mapping The mapping.
    /// @param rule    One of its rules.
    /// @return A warning for each text the rule (or the common entries) writes whole beside two or more of its parts.
    public static List<String> warnings(final TranslationMapping mapping, final EventRule rule) {
        final Map<String, String> written = new LinkedHashMap<>();
        for (final FieldMapping entry : FieldGroup.everyEntry(mapping.common())) {
            reads(entry).forEach(field -> written.putIfAbsent(field, entry.path()));
        }
        // The common entries are written in every rule's events: what they alone write is said once, as common's.
        final Set<String> common = new LinkedHashSet<>(written.keySet());
        for (final FieldMapping entry : FieldGroup.everyEntry(rule.fields())) {
            reads(entry).forEach(field -> written.putIfAbsent(field, entry.path()));
        }
        rule.data().forEach(field -> written.putIfAbsent(field, "Data"));
        final List<String> out = new ArrayList<>();
        for (final Map.Entry<String, String> text : written.entrySet()) {
            final Set<String> parts = parts(mapping, text.getKey());
            final List<String> alsoWritten = written.keySet().stream()
                    .filter(field -> !field.equals(text.getKey()) && isPart(mapping, parts, text.getKey(), field))
                    .toList();
            if (alsoWritten.size() >= FEWEST_PARTS) {
                final boolean byCommon = common.contains(text.getKey()) && common.containsAll(alsoWritten);
                out.add("[" + (byCommon
                        ? "common"
                        : rule.name()) + "] writes '" + text.getKey() + "' whole (" + text.getValue()
                        + ") beside " + alsoWritten.size() + " of its parts read out of it ("
                        + ToolText.list(alsoWritten.subList(0, Math.min(PARTS_SHOWN, alsoWritten.size())))
                        + (alsoWritten.size() > PARTS_SHOWN
                        ? ", ..."
                        : "") + "): the event says them twice. Write only what the parts leave over (the prose, "
                        + "read out by an extract group), or leave the text out.");
            }
        }
        return out;
    }

    // The fields an entry reads as they are.
    private static List<String> reads(final FieldMapping entry) {
        final List<String> out = new ArrayList<>();
        if (entry.field() != null && !entry.field().isEmpty()) {
            out.add(entry.field());
        }
        if (entry.anyOf() != null) {
            out.addAll(entry.anyOf());
        }
        return out;
    }

    // The names a text's extractions give, and theirs in turn.
    private static Set<String> parts(final TranslationMapping mapping, final String text) {
        final Set<String> parts = new LinkedHashSet<>();
        final List<String> sources = new ArrayList<>(List.of(text));
        for (int n = 0; n < sources.size(); n++) {
            final String source = sources.get(n);
            for (final Extraction ex : mapping.extract()) {
                if (source.equals(ex.field()) && ex.xpath() == null) {
                    ex.names().stream().filter(name -> !name.isEmpty() && parts.add(name)).forEach(sources::add);
                }
            }
        }
        return parts;
    }

    // Whether a field is one of a text's parts: a name an extraction gives, or a key of one held as JSON or XML.
    private static boolean isPart(final TranslationMapping mapping,
                                  final Set<String> parts,
                                  final String text,
                                  final String field) {
        if (parts.contains(field)) {
            return true;
        }
        final Set<String> held = new LinkedHashSet<>(parts);
        held.add(text);
        for (final String part : held) {
            if ((mapping.jsonFields().contains(part) && field.startsWith(part + "."))
                || (mapping.xmlFields().contains(part) && field.startsWith(part + "/"))) {
                return true;
            }
        }
        return false;
    }
}
