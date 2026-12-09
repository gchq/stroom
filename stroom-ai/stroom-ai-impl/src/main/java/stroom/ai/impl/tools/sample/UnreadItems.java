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

package stroom.ai.impl.tools.sample;

import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.generation.PairScanner;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// The text fields whose values list `word:value` items with no white space after the colon (`ViewedBy:a@b,
/// CaseID:T-1`), which no pairs reading reads ([PairScanner.Scan#unreadItems]): said, so the model knows they went
/// unread (decided by the user 2026-12-09, seen in a case management feed's audit messages, `Case is Viewed:
/// ViewedBy:a@b, CaseID:T-1, CaseType:x`, read as one pair and held as plain text, the items never said). A fact
/// only: nothing reads them for it.
public final class UnreadItems {

    /// The name a record that isn't a JSON object is said by: its text is its one field.
    public static final String RECORD_TEXT = "(the record's text)";

    // The most values of a field looked at.
    private static final int MAX_VALUES = 500;
    // The characters of the example shown.
    private static final int EXAMPLE = 120;

    private UnreadItems() {
        // Static only.
    }

    /// @param field  A field's name.
    /// @param values Its values (nulls passed over).
    /// @return What is said of the items its values list unread, or empty where none does.
    public static Optional<String> note(final String field, final List<String> values) {
        int with = 0;
        int looked = 0;
        String example = null;
        for (final String value : values) {
            if (value == null) {
                continue;
            }
            if (looked++ >= MAX_VALUES) {
                break;
            }
            if (!mayList(value)) {
                continue;
            }
            final List<String> items = PairScanner.scan(HeldText.pairsText(value)).unreadItems();
            if (!items.isEmpty()) {
                with++;
                if (example == null) {
                    example = ToolText.head(items.getFirst(), EXAMPLE);
                }
            }
        }
        if (with == 0) {
            return Optional.empty();
        }
        return Optional.of("'" + field + "' holds items written word:value, no space after the colon, in " + with
                           + " of " + looked + " values (e.g. '" + example + "'): no pairs reading reads such an item "
                           + "(a time or an address is written so too), so they stay in its text.");
    }

    /// @param records Records, flattened (each field's name to its value), the fields inside held values among them.
    /// @return What is said of each text field whose values list items unread, in the order first seen; a field
    /// holding JSON or XML is not looked at as text.
    public static List<String> notes(final List<Map<String, Object>> records) {
        return notes(records, false);
    }

    // As notes(records), the held structured data's names (HeldText#expand) added where asked.
    private static List<String> notes(final List<Map<String, Object>> records, final boolean expand) {
        final Map<String, List<String>> values = new LinkedHashMap<>();
        for (final Map<String, Object> record : records) {
            record.forEach((name, value) -> add(values, name, value));
            if (expand) {
                HeldText.expand(record).values().forEach((name, value) -> add(values, name, value));
            }
        }
        final List<String> out = new ArrayList<>();
        values.forEach((field, held) -> note(field, held).ifPresent(out::add));
        return out;
    }

    /// @param texts Records' texts: a JSON object each, or any other text.
    /// @return [#notes(List)] of the records, a JSON object flattened, any other text the field [#RECORD_TEXT];
    /// the names in structured data held in a field ([HeldText#expand]: `event>message`) looked at too.
    public static List<String> notesOfTexts(final List<String> texts) {
        final List<Map<String, Object>> records = new ArrayList<>();
        for (final String text : texts) {
            if (text == null) {
                continue;
            }
            Object parsed = null;
            if (text.stripLeading().startsWith("{")) {
                try {
                    parsed = ToolJson.loads(text);
                } catch (final ToolJson.JsonDecodeException e) {
                    // Not JSON: its text is the record.
                }
            }
            records.add(parsed instanceof Map
                    ? SampleProfiler.flatten(parsed)
                    : Map.of(RECORD_TEXT, text));
        }
        return notes(records, true);
    }

    private static void add(final Map<String, List<String>> values, final String name, final Object value) {
        if (!(value instanceof final String text)) {
            return;
        }
        if (mayList(text)) {
            final String format = HeldText.parse(text).format();
            if (HeldText.JSON.equals(format) || HeldText.XML.equals(format)) {
                return;
            }
        }
        values.computeIfAbsent(name, k -> new ArrayList<>()).add(text);
    }

    // Whether a text may list items at all: a colon, and a comma or semicolon.
    private static boolean mayList(final String text) {
        return text.indexOf(':') >= 0 && (text.indexOf(',') >= 0 || text.indexOf(';') >= 0);
    }
}
