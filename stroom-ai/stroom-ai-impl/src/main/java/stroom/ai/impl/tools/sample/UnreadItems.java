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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The text fields whose values list `word:value` items with no white space after the colon (`ViewedBy:a@b,
/// CaseID:T-1`), which no pairs reading reads ([PairScanner.Scan#unreadItems]): said, so the model knows they went
/// unread (decided by the user 2026-12-09, seen in a case management feed's audit messages, `Case is Viewed:
/// ViewedBy:a@b, CaseID:T-1, CaseType:x`, read as one pair and held as plain text, the items never said). A fact
/// only: nothing reads them for it.
public final class UnreadItems {

    /// The name a record that isn't a JSON object is said by: its text is its one field.
    public static final String RECORD_TEXT = "(the record's text)";

    /// The most values of a field looked at.
    public static final int MAX_VALUES = 500;
    // The characters of the example shown.
    private static final int EXAMPLE = 120;
    // A letter, a colon and no white space, slash, backslash, colon or quote after it: how a word:value item starts
    // its value (`ViewedBy:a`), and never a JSON name (`"a":`), a time (`12:30`) or a URL (`https://`).
    private static final Pattern ITEM_COLON = Pattern.compile("\\p{L}:[^\\s/\\\\:\"]");

    private UnreadItems() {
        // Static only.
    }

    /// @param field  A field's name.
    /// @param values Its values (nulls passed over).
    /// @return What is said of the items its values list unread, or empty where none does.
    public static Optional<String> note(final String field, final List<String> values) {
        return note(field, values, false);
    }

    // As note(field, values); where the values were chosen as likely to list items (notesOfChosenTexts), how many of
    // them did is no share of the field's values, so is said alone.
    private static Optional<String> note(final String field, final List<String> values, final boolean chosen) {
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
        final String among = chosen
                ? "at least " + with + " values read"
                : with + " of " + looked + " values";
        return Optional.of("'" + field + "' holds items written word:value, no space after the colon, in " + among
                           + " (e.g. '" + example + "'): no pairs reading reads such an item (a time or an address "
                           + "is written so too), so they stay in its text.");
    }

    /// @param records Records, flattened (each field's name to its value), the fields inside held values among them.
    /// @return What is said of each text field whose values list items unread, in the order first seen; a field
    /// holding JSON or XML is not looked at as text.
    public static List<String> notes(final List<Map<String, Object>> records) {
        return notes(records, false, false);
    }

    // As notes(records), the held structured data's names (HeldText#expand) added where asked, each said as of values
    // chosen (note(field, values, chosen)) where they were.
    private static List<String> notes(final List<Map<String, Object>> records,
                                      final boolean expand,
                                      final boolean chosen) {
        final Map<String, List<String>> values = new LinkedHashMap<>();
        for (final Map<String, Object> record : records) {
            record.forEach((name, value) -> add(values, name, value));
            if (expand) {
                HeldText.expand(record).values().forEach((name, value) -> add(values, name, value));
            }
        }
        final List<String> out = new ArrayList<>();
        values.forEach((field, held) -> note(field, held, chosen).ifPresent(out::add));
        return out;
    }

    /// @param texts Records' texts: a JSON object each, or any other text.
    /// @return [#notes(List)] of the records, a JSON object flattened, any other text the field [#RECORD_TEXT];
    /// the names in structured data held in a field ([HeldText#expand]: `event>message`) looked at too.
    public static List<String> notesOfTexts(final List<String> texts) {
        return notes(records(texts), true, false);
    }

    /// As [#notesOfTexts], of records chosen as likely to list items ([#mayListItems]) from more read (survey_feed's
    /// records read): how many values list them is said as "at least N values read", no share of the values looked
    /// at, which the choosing makes far more than the records read hold (seen 2026-12-09: "5 of 7" said of 5 audit
    /// messages in 10,000 records).
    ///
    /// @param texts Records' texts, so chosen: a JSON object each, or any other text.
    /// @return What is said of each text field whose values list items unread, in the order first seen.
    public static List<String> notesOfChosenTexts(final List<String> texts) {
        return notes(records(texts), true, true);
    }

    // Records' texts read as records: a JSON object flattened, any other text the field RECORD_TEXT.
    private static List<Map<String, Object>> records(final List<String> texts) {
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
        return records;
    }

    /// A record's text that may list word:value items: a comma or semicolon, and two colons each after a letter and
    /// before a value (`ViewedBy:a, CaseID:b`). Cheap, and wider than [PairScanner.Scan#unreadItems]: it chooses the
    /// records [#notesOfTexts] looks at, which says whether they do.
    ///
    /// @param text A record's text, or null.
    /// @return True if it may list such items.
    public static boolean mayListItems(final String text) {
        if (text == null || !mayList(text)) {
            return false;
        }
        final Matcher matcher = ITEM_COLON.matcher(text);
        return matcher.find() && matcher.find();
    }

    /// Records' texts taken a group at a time, so a small group isn't crowded out by a big one: the first of each
    /// group, then the second of each, and so on, until every group's are taken or [#MAX_VALUES] are.
    ///
    /// @param groups Groups of records' texts (each a survey's shape's), the group to come first in each round
    ///               first.
    /// @return The texts taken, in the order taken.
    public static List<String> takeInTurn(final List<List<String>> groups) {
        final List<String> out = new ArrayList<>();
        for (int round = 0; out.size() < MAX_VALUES; round++) {
            boolean any = false;
            for (final List<String> group : groups) {
                if (round < group.size()) {
                    any = true;
                    out.add(group.get(round));
                    if (out.size() == MAX_VALUES) {
                        break;
                    }
                }
            }
            if (!any) {
                break;
            }
        }
        return out;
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
