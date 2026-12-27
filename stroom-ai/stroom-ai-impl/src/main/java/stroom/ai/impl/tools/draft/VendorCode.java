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

import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.Way;
import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.generation.DataNames;
import stroom.ai.impl.tools.generation.DataNaming;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/// The vendor's code an event type's records carry: every `equals`/`one_of` field of a way of recognising the type
/// (not a `not`), except the build's source type field, written as Data of the action element named after the
/// field ([#dataName(String, DataNaming)]), so searching by the vendor's code still works. One definition, for the
/// draft that writes it ([CatalogueTranslation]) and the build check that it is still written.
public final class VendorCode {

    private VendorCode() {
        // Static only.
    }

    /// @param way       A way of recognising an event type.
    /// @param catalogue The catalogue it is of (its scope names the build's source type field), or null.
    /// @return The fields the way tests for a code, in order, each once.
    public static List<String> fields(final Way way, final Catalogue catalogue) {
        final String sourceTypeField = catalogue == null || catalogue.scope() == null
                ? null
                : catalogue.scope().sourceTypeField();
        final Set<String> out = new LinkedHashSet<>();
        for (final Condition condition : way.when()) {
            if (condition.field() != null && !condition.not() && condition.xpath() == null
                && (condition.equalTo() != null || condition.oneOf() != null)
                && !isSourceTypeField(condition.field(), sourceTypeField)) {
                out.add(condition.field());
            }
        }
        return new ArrayList<>(out);
    }

    /// @param fieldName A field's name, as conditions name it.
    /// @param naming    What the mapping's fields are: a key of JSON (the JSON input's, or JSON a field holds) is
    ///                  named by its path below the field holding the JSON, underscored.
    /// @return The Data name the vendor's code in it is written under, as every route writing a field as Data names
    /// it ([DataNames#itemName(String, DataNaming)]): a key of JSON by its path below
    /// the field holding the JSON (`event.logger_name` is `logger_name`, `event.user.type` is `user_type`); a path
    /// its last segment (`System/EventID` is `EventID`, `@id` is `id`). A Data Splitter's field is named as it is.
    public static String dataName(final String fieldName, final DataNaming naming) {
        if (naming.keysBelowHolder(fieldName) != null) {
            return DataNames.itemName(fieldName, naming);
        }
        if (fieldName.contains("[@") || fieldName.contains("//") || fieldName.contains("@*:")) {
            // A path into XML: the item it holds, never the path.
            return DataNames.itemName(fieldName);
        }
        String last = fieldName;
        final int slash = last.lastIndexOf('/');
        if (slash >= 0 && !last.contains("[")) {
            last = last.substring(slash + 1);
        }
        return last.startsWith("@")
                ? last.substring(1)
                : last;
    }

    /// @param fieldName A field's name, as conditions name it.
    /// @param catalogue The catalogue (its scope names the build's source type field), or null.
    /// @return True if it is the build's source type field.
    public static boolean isSourceTypeField(final String fieldName, final Catalogue catalogue) {
        return catalogue != null && catalogue.scope() != null
               && isSourceTypeField(fieldName, catalogue.scope().sourceTypeField());
    }

    // The build's source type field, as its reading names it (`event>log_type`) or as a field (`event.log_type`).
    private static boolean isSourceTypeField(final String fieldName, final String reading) {
        if (reading == null || reading.isBlank()) {
            return false;
        }
        return fieldName.equals(reading) || fieldName.equals(reading.replace('>', '.'))
               || fieldName.equals(reading.replace('>', '/'));
    }
}
