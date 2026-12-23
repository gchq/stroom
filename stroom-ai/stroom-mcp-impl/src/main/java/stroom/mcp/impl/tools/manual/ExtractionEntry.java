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

import stroom.ai.impl.tools.JsonValues;
import stroom.util.shared.NullSafe;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// One documented event type as extracted from one section of a manual (by the agent, or a side call in the chat):
/// what the vendor says of it, never how it maps to the event-logging schema.
///
/// @param section            The id of the section it was extracted from ([ManualSection#id()]).
/// @param value              The documented value that tells its records (a code, message id or operation) as the
///                           vendor writes it.
/// @param title              Its title as the vendor gives it.
/// @param description        What the vendor says it records; empty when the section says nothing more.
/// @param recognisedBy       How its records are told, in the catalogue's `recognised_by` shape (each way as
///                           `EventType.Way#toJson` writes it); empty when the section doesn't say which field the
///                           value is in.
/// @param labels             The field labels the section gives this type (per-type labels), empty for the
///                           feed-wide lookup alone.
/// @param examples           Its example records, by pointer.
/// @param sharedValue        True if other documented types share the value and nothing given tells them apart: kept,
///                           but unverified until the user or later data gives the distinguishing field.
/// @param documentationError A note of a likely error in the documentation (a trailing full stop, spaces inside a
///                           name, two names run together, a swapped description), or empty for none: kept,
///                           unverified, checked once data arrives.
public record ExtractionEntry(String section,
                              String value,
                              String title,
                              String description,
                              List<Map<String, Object>> recognisedBy,
                              List<String> labels,
                              List<ExamplePointer> examples,
                              boolean sharedValue,
                              String documentationError) {

    /// @param section            The section's id.
    /// @param value              The documented value.
    /// @param title              Its title.
    /// @param description        What it records.
    /// @param recognisedBy       How its records are told.
    /// @param labels             Its per-type labels.
    /// @param examples           Its examples, by pointer.
    /// @param sharedValue        True if other types share the value.
    /// @param documentationError A note of a likely documentation error, or empty.
    public ExtractionEntry {
        if (NullSafe.isBlankString(section) || NullSafe.isBlankString(value)) {
            throw new IllegalArgumentException("An extracted event type needs its section and value");
        }
        title = NullSafe.string(title);
        description = NullSafe.string(description);
        recognisedBy = List.copyOf(NullSafe.list(recognisedBy));
        labels = List.copyOf(NullSafe.list(labels));
        examples = List.copyOf(NullSafe.list(examples));
        documentationError = NullSafe.string(documentationError);
    }

    /// @return True if it is kept unverified: its value shared with other types, or a likely documentation error.
    public boolean unverified() {
        return sharedValue || !documentationError.isBlank();
    }

    /// @return The entry as the cache's JSON keeps it, its defaults (empty lists, no flags) left out.
    public Map<String, Object> toJson() {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("section", section);
        out.put("value", value);
        out.put("title", title);
        if (!description.isEmpty()) {
            out.put("description", description);
        }
        if (!recognisedBy.isEmpty()) {
            out.put("recognised_by", recognisedBy);
        }
        if (!labels.isEmpty()) {
            out.put("labels", labels);
        }
        if (!examples.isEmpty()) {
            out.put("examples", examples.stream().map(ExamplePointer::toJson).toList());
        }
        if (sharedValue) {
            out.put("shared_value", true);
        }
        if (!documentationError.isEmpty()) {
            out.put("documentation_error", documentationError);
        }
        return out;
    }

    /// @param json An entry as [#toJson()] writes it.
    /// @return The entry.
    public static ExtractionEntry fromJson(final Map<?, ?> json) {
        return new ExtractionEntry(JsonValues.text(json.get("section")),
                JsonValues.text(json.get("value")),
                JsonValues.text(json.get("title")),
                JsonValues.text(json.get("description")),
                JsonValues.maps(json.get("recognised_by")),
                JsonValues.strings(json.get("labels")),
                JsonValues.maps(json.get("examples")).stream().map(ExamplePointer::fromJson).toList(),
                JsonValues.truthy(json.get("shared_value")),
                JsonValues.text(json.get("documentation_error")));
    }
}
