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

/// A unit of an old size, as Stroom had them at commit `3d7f4ca611`, before the rules of dates, datetimes,
/// durations and periods. It is part of the test oracle of the old arithmetic, and is never used by main code.
public enum OldUnit {
    /// Nanoseconds, `ns`, which no window took.
    NANOSECONDS("ns"),
    /// Milliseconds, `ms`.
    MILLISECONDS("ms"),
    /// Seconds, `s`.
    SECONDS("s"),
    /// Minutes, `m`.
    MINUTES("m"),
    /// Hours, `h`.
    HOURS("h"),
    /// Days, `d`.
    DAYS("d"),
    /// Weeks, `w`.
    WEEKS("w"),
    /// Months, `M`.
    MONTHS("M"),
    /// Years, `y`.
    YEARS("y");

    private final String shortForm;

    OldUnit(final String shortForm) {
        this.shortForm = shortForm;
    }

    /// Gets the letters that the unit was written with after its number.
    ///
    /// @return The short form, such as `ms`.
    public String shortForm() {
        return shortForm;
    }
}
