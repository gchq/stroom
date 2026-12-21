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

package stroom.query.common.v2.format;

import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValString;

/// Formats each value of a list as a column's format says, keeping the list's own form, as
/// `[2026-01-01T00:00:00.000Z, null]`. Text, and a value the format can't show, are shown as the list shows them,
/// as `'abc'`. Any other value is formatted as it is.
public final class ListFormatter implements Formatter {

    private final Formatter single;

    private ListFormatter(final Formatter single) {
        this.single = single;
    }

    /// @param single The formatter of a single value.
    /// @return The formatter of a single value or a list.
    public static ListFormatter of(final Formatter single) {
        return new ListFormatter(single);
    }

    /// Gives the formatter of a single value, for whatever reads one value of a list at a time.
    ///
    /// @param formatter A formatter.
    /// @return The formatter it formats each value with, or itself if it isn't a list's.
    public static Formatter single(final Formatter formatter) {
        return formatter instanceof final ListFormatter listFormatter
                ? listFormatter.single
                : formatter;
    }

    @Override
    public String format(final Val value) {
        return value instanceof final ValList list
                ? list.toString(this::formatOfAList)
                : single.format(value);
    }

    // Text in a list is shown as the list shows it, quoted, as the formats of datetimes and durations show text that
    // they can't read as it is, which would be lost among the list's commas.
    private String formatOfAList(final Val value) {
        return value instanceof ValString
                ? null
                : single.format(value);
    }
}
