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

import stroom.ai.impl.tools.JsonValues;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/// A stream of a build's sample a call's time cut short (decided by the user, 2026-12-04): still to read, and read
/// again by a later call, only while calls make progress on it (read more of its parts, records or windows than the
/// call before). After [#CALLS_WITHOUT_PROGRESS] calls in a row with none it is read as far as a call can: its depth
/// is recorded and said, and it no longer holds the sample's gate (or the source type census) shut.
final class CutShort {

    /// The calls in a row that may read no further of a cut stream before it is read as far as a call can.
    static final int CALLS_WITHOUT_PROGRESS = 2;
    /// How many of a stream's parts were read.
    static final String PARTS = "parts";
    /// How many of its records were read.
    static final String RECORDS = "records";
    /// How many windows further into its parts were read.
    static final String WINDOWS = "windows";
    /// The calls in a row since one last read further of it.
    static final String STALLS = "stalls";

    private CutShort() {
        // Static methods only.
    }

    /// @param parts   The stream's parts read.
    /// @param records Its records read.
    /// @param windows The windows read further into its parts.
    /// @return How far a call read a stream, as the state keeps it.
    static Map<String, Object> depth(final int parts, final long records, final int windows) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(PARTS, parts);
        out.put(RECORDS, records);
        out.put(WINDOWS, windows);
        return out;
    }

    /// Judges a stream a call's time cut short against how far the calls before read it.
    ///
    /// @param before How far it was read when last cut short (with its [#STALLS]), or null when it wasn't.
    /// @param now    How far this call read it ([#depth]).
    /// @return It with its stalls counted, and whether it is now read as far as a call can.
    static Judged judge(final Map<String, Object> before, final Map<String, Object> now) {
        final int stalls = before == null || further(before, now)
                ? 0
                : (int) number(before.get(STALLS)) + 1;
        final Map<String, Object> entry = new LinkedHashMap<>(now);
        if (stalls >= CALLS_WITHOUT_PROGRESS) {
            return new Judged(entry, true);
        }
        entry.put(STALLS, stalls);
        return new Judged(entry, false);
    }

    /// @param depth How far a stream was read ([#depth]).
    /// @return It in words, e.g. `2 part(s), 1,000 record(s), 3 window(s)`.
    static String said(final Map<String, Object> depth) {
        return String.format(Locale.ROOT, "%,d part(s), %,d record(s), %,d window(s)", number(depth.get(PARTS)),
                number(depth.get(RECORDS)), number(depth.get(WINDOWS)));
    }

    // Whether a call read further of a stream than the one before: more of its parts, records or windows.
    private static boolean further(final Map<String, Object> before, final Map<String, Object> now) {
        return number(now.get(PARTS)) > number(before.get(PARTS))
               || number(now.get(RECORDS)) > number(before.get(RECORDS))
               || number(now.get(WINDOWS)) > number(before.get(WINDOWS));
    }

    private static long number(final Object value) {
        return value instanceof final Number number
                ? number.longValue()
                : 0;
    }

    /// @param entry A state's entry for a stream, or null.
    /// @return It as a map, or null when it is none.
    static Map<String, Object> entry(final Object entry) {
        return entry instanceof Map<?, ?>
                ? JsonValues.mapOrEmpty(entry)
                : null;
    }


    // --------------------------------------------------------------------------------


    /// A cut stream judged.
    ///
    /// @param entry     How far it was read, with its stalls while it is still to read.
    /// @param asFarAsCan True when it is read as far as a call can: calls in a row read no further of it.
    record Judged(Map<String, Object> entry, boolean asFarAsCan) {

    }
}
