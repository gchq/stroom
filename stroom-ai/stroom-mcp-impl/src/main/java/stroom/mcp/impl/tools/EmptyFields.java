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

import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.indexing.TemplateCheck;
import stroom.ai.impl.tools.indexing.TemplateCheck.DocValue;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// The planned fields of an indexing pipeline that no document it wrote, as stepped, held a value for: seen in an
/// eval, step_sample of an indexing pipeline said "clean" while every document left each Data field empty (their
/// sources read Data where the Events didn't hold it), found only when the index template was checked later.
final class EmptyFields {

    private final List<PlannedField> fields;
    private final Set<String> filled = new HashSet<>();
    private int documents;

    private EmptyFields(final List<PlannedField> fields) {
        this.fields = fields;
    }

    /// @param plan The indexing pipeline's plan, or null.
    /// @return What counts its fields' values, or null with no plan.
    static EmptyFields of(final FieldPlan plan) {
        return plan == null
                ? null
                : new EmptyFields(plan.leafFields());
    }

    /// Counts the documents a record's output holds, and the fields each holds a value for.
    ///
    /// @param output A record's output at the indexing XSLT: `<array>` of `<map>`, or one `<map>`.
    void add(final String output) {
        if (NullSafe.isBlankString(output)) {
            return;
        }
        for (final Map<String, Object> document : TemplateCheck.jsonXmlDocuments(output)) {
            documents++;
            addFilled("", document);
        }
    }

    /// @return Each planned field no document held a value for, as `name <- source`, in the plan's order; none when
    /// no document was written.
    List<String> alwaysEmpty() {
        if (documents == 0) {
            return List.of();
        }
        final List<String> out = new ArrayList<>();
        for (final PlannedField field : fields) {
            // A flattened field holds an object: filled when any key below it is.
            final boolean keyFilled = field.isFlattened()
                                      && filled.stream().anyMatch(f -> f.startsWith(field.name() + "."));
            if (!filled.contains(field.name()) && !keyFilled) {
                out.add(field.name() + (NullSafe.isBlankString(field.source())
                        ? ""
                        : " <- " + field.source()));
            }
        }
        return out;
    }

    /// @return How many documents were counted.
    int documents() {
        return documents;
    }

    // Each name with a value, a map's keys under its own (`user.name`), as the plan names its fields.
    private void addFilled(final String prefix, final Object value) {
        if (value instanceof final Map<?, ?> map) {
            map.forEach((key, part) -> addFilled(prefix.isEmpty()
                    ? String.valueOf(key)
                    : prefix + "." + key, part));
        } else if (value instanceof final List<?> list) {
            list.forEach(item -> addFilled(prefix, item));
        } else if (value instanceof final DocValue docValue) {
            if (!prefix.isEmpty() && (docValue.text() == null || !docValue.text().isBlank())
                && !DocValue.OBJECT.equals(docValue)) {
                filled.add(prefix);
            }
        } else if (value != null && !prefix.isEmpty() && !String.valueOf(value).isBlank()) {
            filled.add(prefix);
        }
    }
}
