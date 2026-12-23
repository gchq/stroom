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

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/// The kind of a manual's section, as the outline guesses it from its headings, tables and examples.
public enum SectionKind {

    /// Describes event types: a table or run of headings of codes, or an example record.
    EVENT_REFERENCE,
    /// Describes the records' fields (a field reference by labels, a record layout).
    FIELD_REFERENCE,
    /// Defines terms and conventions (time formats, how variable data is written).
    GLOSSARY,
    /// Anything else: installing, configuring, an API, error messages.
    OTHER;

    /// @return The kind's id as the outline's JSON writes it, e.g. `event_reference`.
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /// @param id A kind's id, as [#id()] writes it (case ignored).
    /// @return The kind, or empty for an id no kind has.
    public static Optional<SectionKind> fromId(final String id) {
        return Arrays.stream(values())
                .filter(kind -> kind.id().equalsIgnoreCase(String.valueOf(id).strip()))
                .findFirst();
    }
}
