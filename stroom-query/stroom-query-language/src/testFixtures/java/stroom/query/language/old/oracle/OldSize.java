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

package stroom.query.language.old.oracle;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// An old size: a whole number of one unit, such as `7d`, as the size, advance and offset of a `window` clause were
/// written at commit `3d7f4ca611`. It is part of the test oracle of the old arithmetic, and is never used by main
/// code.
///
/// @param time The number of the unit.
/// @param unit The unit.
public record OldSize(long time, OldUnit unit) {

    // As SimpleDurationUtil had it.
    private static final Pattern SIMPLE_FORMAT_PATTERN = Pattern.compile("^(\\d+)(\\w+)$");

    /// Makes an old size.
    ///
    /// @param time The number of the unit.
    /// @param unit The unit.
    public OldSize {
        Objects.requireNonNull(unit, "Unit is null");
    }

    /// Reads an old size as a `window` clause read it, by `SimpleDurationUtil.parse()`: digits and then a unit,
    /// of which `d`, `w` and `y` were also taken in upper case, with spaces around the whole ignored.
    ///
    /// @param text The text, such as `7d`.
    /// @return The size.
    /// @throws IllegalArgumentException If the text was not read as a size.
    public static OldSize parse(final String text) {
        Objects.requireNonNull(text, "String is null");
        final String trimmed = text.trim();
        final Matcher matcher = SIMPLE_FORMAT_PATTERN.matcher(trimmed);
        if (!matcher.find()) {
            throw new IllegalArgumentException("Format of duration string is invalid: " + trimmed);
        }
        final long time;
        try {
            time = Long.parseLong(matcher.group(1));
        } catch (final NumberFormatException e) {
            throw new IllegalArgumentException("Format of duration string is invalid: " + trimmed, e);
        }
        final OldUnit unit = switch (matcher.group(2)) {
            case "ns" -> OldUnit.NANOSECONDS;
            case "ms" -> OldUnit.MILLISECONDS;
            case "s" -> OldUnit.SECONDS;
            case "m" -> OldUnit.MINUTES;
            case "h" -> OldUnit.HOURS;
            case "d", "D" -> OldUnit.DAYS;
            case "w", "W" -> OldUnit.WEEKS;
            case "M" -> OldUnit.MONTHS;
            case "y", "Y" -> OldUnit.YEARS;
            default -> throw new IllegalArgumentException("Format of duration string is invalid: " + trimmed);
        };
        return new OldSize(time, unit);
    }

    /// Gives the size as it was written, and as the old messages showed it.
    ///
    /// @return The number and the short form of the unit, such as `7d`.
    @Override
    public String toString() {
        return time + unit.shortForm();
    }
}
