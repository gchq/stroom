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

package stroom.mcp.impl.tools.manual;

import stroom.ai.impl.tools.catalogue.DocumentedReconcile;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/// Event types two or more sections of a manual describe differently: the same documented value (case, spacing and
/// punctuation aside), told by the same conditions, its title, description or labels differing between the sections.
/// Such a type is kept once and its texts put to the user in one table. A value other documented types share
/// ([ExtractionEntry#sharedValue()]), or told apart by different conditions, is several types, not a conflict.
public final class SectionConflicts {

    private SectionConflicts() {
        // Static only.
    }

    /// @param manual The manual.
    /// @return Its conflicts, in the order their values are first extracted; each section's first entry for the
    /// value only.
    public static List<Conflict> of(final DocumentedManual manual) {
        final Map<String, Map<String, ExtractionEntry>> byValue = new LinkedHashMap<>();
        for (final ExtractionEntry entry : NullSafe.list(manual == null
                ? null
                : manual.entries())) {
            if (entry.sharedValue()) {
                continue;
            }
            final String value = DocumentedReconcile.normalised(entry.value());
            if (value.isEmpty()) {
                continue;
            }
            byValue.computeIfAbsent(value, ignored -> new LinkedHashMap<>()).putIfAbsent(entry.section(), entry);
        }
        final List<Conflict> out = new ArrayList<>();
        byValue.values().forEach(bySection -> {
            final List<ExtractionEntry> entries = List.copyOf(bySection.values());
            if (entries.size() > 1 && sameConditions(entries) && texts(entries) > 1) {
                out.add(new Conflict(entries.getFirst().value(), entries));
            }
        });
        return out;
    }

    // True if every entry is told by the same conditions (or all say none).
    private static boolean sameConditions(final List<ExtractionEntry> entries) {
        return entries.stream().map(ExtractionEntry::recognisedBy).distinct().count() == 1;
    }

    // How many different texts the entries give: title, description and labels, case, spacing and punctuation aside.
    private static int texts(final List<ExtractionEntry> entries) {
        final Set<String> texts = new LinkedHashSet<>();
        entries.forEach(entry -> {
            final Set<String> labels = new TreeSet<>();
            entry.labels().forEach(label -> labels.add(DocumentedReconcile.normalised(label)));
            texts.add(DocumentedReconcile.normalised(entry.title()) + "|"
                      + DocumentedReconcile.normalised(entry.description()) + "|" + labels);
        });
        return texts.size();
    }


    // --------------------------------------------------------------------------------


    /// One event type described differently by sections.
    ///
    /// @param value   Its documented value, as the first section writes it.
    /// @param entries Each section's entry for it, in the order extracted.
    public record Conflict(String value, List<ExtractionEntry> entries) {

        /// @param value   Its documented value.
        /// @param entries Each section's entry.
        public Conflict {
            entries = List.copyOf(NullSafe.list(entries));
        }
    }
}
