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
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Way;
import stroom.ai.impl.tools.generation.Condition;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// The manual a build's documented event types come from, as the documented step pages and reconciles them: its
/// outline and the event types extracted from its sections. A build whose manual Stroom holds no outline of has
/// [#NONE], and its documented step pages by count alone.
public final class DocumentedManual {

    /// No manual: no outline, nothing extracted.
    public static final DocumentedManual NONE = new DocumentedManual(List.of(), List.of());

    private final List<ManualSection> sections;
    private final List<ExtractionEntry> entries;
    private final Map<String, ManualSection> byId = new LinkedHashMap<>();
    // The section each documented value (normalised) is first extracted from, and each title likewise.
    private final Map<String, String> sectionByValue = new LinkedHashMap<>();
    private final Map<String, String> sectionByTitle = new LinkedHashMap<>();

    /// @param sections The manual's outline, in the manual's order; empty where it has none.
    /// @param entries  The event types extracted from its sections; empty where none are.
    public DocumentedManual(final List<ManualSection> sections, final List<ExtractionEntry> entries) {
        this.sections = List.copyOf(NullSafe.list(sections));
        this.entries = List.copyOf(NullSafe.list(entries));
        this.sections.forEach(section -> byId.putIfAbsent(section.id(), section));
        this.entries.forEach(entry -> {
            sectionByValue.putIfAbsent(DocumentedReconcile.normalised(entry.value()), entry.section());
            final String title = DocumentedReconcile.normalised(entry.title());
            if (!title.isEmpty()) {
                sectionByTitle.putIfAbsent(title, entry.section());
            }
        });
    }

    /// @return The outline's sections, in the manual's order.
    public List<ManualSection> sections() {
        return sections;
    }

    /// @return The extracted event types.
    public List<ExtractionEntry> entries() {
        return entries;
    }

    /// @return True if Stroom holds an outline of the manual.
    public boolean hasOutline() {
        return !sections.isEmpty();
    }

    /// @param id A section's id.
    /// @return The section of the outline with that id, if any.
    public Optional<ManualSection> section(final String id) {
        return Optional.ofNullable(byId.get(id));
    }

    /// The section an event type is documented in: the first whose extracted value is one its conditions test for
    /// (case, spacing and punctuation aside, as [DocumentedReconcile#normalised] has it), else the first whose
    /// extracted title is its title.
    ///
    /// @param type An event type of the catalogue.
    /// @return The id of the outline's section it is documented in; empty where none is known.
    public Optional<String> sectionOf(final EventType type) {
        for (final String value : values(type)) {
            final String section = sectionByValue.get(DocumentedReconcile.normalised(value));
            if (section != null && byId.containsKey(section)) {
                return Optional.of(section);
            }
        }
        final String section = sectionByTitle.get(DocumentedReconcile.normalised(type.title()));
        return section != null && byId.containsKey(section)
                ? Optional.of(section)
                : Optional.empty();
    }

    /// @param type  An event type of the catalogue.
    /// @param value A documented value.
    /// @return True if one of the type's conditions tests for the value, case, spacing and punctuation aside.
    public static boolean testsFor(final EventType type, final String value) {
        final String plain = DocumentedReconcile.normalised(value);
        return !plain.isEmpty() && values(type).stream()
                .anyMatch(tested -> DocumentedReconcile.normalised(tested).equals(plain));
    }

    // The values an event type's conditions test a field for (equals, one of), not negated, in order.
    private static List<String> values(final EventType type) {
        final List<String> out = new ArrayList<>();
        for (final Way way : NullSafe.list(type.recognisedBy())) {
            for (final Condition condition : NullSafe.list(way.when())) {
                if (condition.field() == null || condition.not()) {
                    continue;
                }
                if (condition.equalTo() != null) {
                    out.add(condition.equalTo());
                }
                out.addAll(NullSafe.list(condition.oneOf()));
            }
        }
        return out;
    }
}
