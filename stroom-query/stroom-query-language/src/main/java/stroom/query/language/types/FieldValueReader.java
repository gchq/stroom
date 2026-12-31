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

package stroom.query.language.types;

import stroom.query.api.datasource.FieldType;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValDecimal;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValIp;
import stroom.util.shared.NullSafe;

/// Reads the text of a value of a field of these types of "What a source declares" in `types-and-comparisons.md`: a
/// duration, a decimal, a day and an IP address. Each is read by [TextReader], the one reader of its type, so a value
/// is read as a cast of it is.
public final class FieldValueReader {

    private FieldValueReader() {
        // Only static.
    }

    /// Says whether a type of field is one that this reads.
    ///
    /// @param fieldType The type of the field.
    /// @return True if it is a duration, a decimal, a day or an IP address.
    public static boolean reads(final FieldType fieldType) {
        return fieldType == FieldType.DURATION
               || fieldType == FieldType.DECIMAL
               || fieldType == FieldType.DAY
               || fieldType == FieldType.IPV4_ADDRESS;
    }

    /// Reads the text of a value of a field.
    ///
    /// @param fieldType The type of the field, which is one that [#reads] says this reads.
    /// @param text      The text, which may be null.
    /// @return The value, or null if there is no text or it can't be read as the type.
    /// @throws IllegalArgumentException If the type is not one that this reads.
    public static Val read(final FieldType fieldType, final String text) {
        return switch (fieldType) {
            case DURATION -> NullSafe.get(TextReader.readDuration(text), ValDuration::create);
            case DECIMAL -> NullSafe.get(TextReader.readDecimal(text), ValDecimal::create);
            case DAY -> NullSafe.get(TextReader.readDate(text), ValDate::create);
            case IPV4_ADDRESS -> NullSafe.get(TextReader.readIp(text), ValIp::create);
            case null, default -> throw new IllegalArgumentException("Values of " + fieldType + " aren't read here");
        };
    }
}
