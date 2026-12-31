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

/// What a reader of text made of a piece of text: a value, nothing, as the text was blank, or the reason that the
/// text can't be read, in words fit to show the author of a query.
///
/// @param value  The value, or `null` if the text is blank or can't be read.
/// @param reason Why the text can't be read, with what to write where there is such a thing, or `null` if it was
///               read or is blank.
/// @param note   Something to tell the author about text that was read, as that its reading of a clock is one that
///               the clocks skip, or `null` if there is nothing to tell.
/// @param <T>    The type of the value.
public record TextReading<T>(T value, String reason, String note) {

    private static final TextReading<?> BLANK = new TextReading<>(null, null, null);

    /// Makes the reading of text that was read.
    ///
    /// @param value The value.
    /// @param <T>   The type of the value.
    /// @return The reading.
    public static <T> TextReading<T> of(final T value) {
        return new TextReading<>(value, null, null);
    }

    /// Makes the reading of text that was read, with something to tell its author.
    ///
    /// @param value The value.
    /// @param note  What to tell, or `null`.
    /// @param <T>   The type of the value.
    /// @return The reading.
    public static <T> TextReading<T> of(final T value, final String note) {
        return new TextReading<>(value, null, note);
    }

    /// Makes the reading of blank text, which is null and is not bad text.
    ///
    /// @param <T> The type of the value.
    /// @return The reading.
    @SuppressWarnings("unchecked")
    public static <T> TextReading<T> blank() {
        return (TextReading<T>) BLANK;
    }

    /// Makes the reading of bad text.
    ///
    /// @param reason Why the text can't be read.
    /// @param <T>    The type of the value.
    /// @return The reading.
    public static <T> TextReading<T> bad(final String reason) {
        return new TextReading<>(null, reason, null);
    }

    /// Tells whether the text is bad text: text that isn't blank and can't be read.
    ///
    /// @return True if it is.
    public boolean isBad() {
        return reason != null;
    }
}
