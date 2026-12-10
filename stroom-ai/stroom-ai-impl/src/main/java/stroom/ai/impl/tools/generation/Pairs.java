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

package stroom.ai.impl.tools.generation;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/// Key/value pairs in a text field: the ways a text writes its pairs (styles), each style's regex reading a pair
/// where [PairScanner] finds its key, and how a pairs entry ([KeyValuePairs]) names its keys and their fields.
/// [PairMap] reads a text's pairs in one pass, each style's value as these regexes read it.
public final class Pairs {

    // One reader of pairs (PairScanner, decided 2026-12-01: root cause B) and these regexes, which read what it reads.
    // A key follows the text's start, white space, an item separator (, ; | &), a quote or a bracket, opening or
    // closing (`][Username = user0]`); a colon key of one to four words follows the text's start or a separator. A
    // value runs to its style's separator; a closing bracket ends an unquoted value where white space, a separator,
    // another closing bracket or the text's end follows it (`{type=ica}`, `[ICAUUID=abc]`), so `audit(1:2):` and
    // `/a[1]/b` stay whole. Seen in production: Secret Server's audit
    // text in a Windows event's Data, "... Event: [User] Action: [Login] By User: domain.com\priya.patel (Item Id:
    // 219); Source IP: 192.0.2.45", its pairs parted by ;, | or ' - ' from record to record.
    // A key's letters are any language's (`Größe`, `Nom d'hôte`), and a word of a key of words may hold an
    // apostrophe between letters (`Author's ID`), never at its start or end, so a quoted value is read as before
    // (decided by the user 2026-12-09).
    /// Where a key starts: the text's start, white space, an item separator, a quote or a bracket; never an
    /// apostrophe after a letter, which is inside a word (`Author's`).
    public static final String KEY_START = "(?:^|[\\s,;|&\"\\[\\](){}<>]|(?<!\\p{L})')";
    /// A colon and the white space after it that make a `key: value`: a space or a tab (Windows' event messages,
    /// `Account Name:\t\tSYSTEM`). Never a colon with no white space after it (`k:v`, a time's `12:30`).
    public static final String COLON_MARK = ":[ \\t]";
    /// A word of a key of words: letters, digits, `_` and `-`, starting with a letter, an apostrophe only between
    /// letters.
    public static final String WORD_OF_KEY = "\\p{L}[\\p{L}0-9_-]*(?:'\\p{L}[\\p{L}0-9_-]*)*";
    /// A key of one to four words.
    public static final String WORDS = WORD_OF_KEY + "(?: " + WORD_OF_KEY + "){0,3}";
    /// The next pair's key and separator, where a value written with spaces stops before it.
    public static final String NEXT_KEY = "[\\p{L}_][\\p{L}0-9_.-]*(?:'\\p{L}[\\p{L}0-9_.-]*)*(?: = |=|"
                                          + COLON_MARK + ")";

    /// The style of a key = value with spaces round the '=': `(cpu = 99, threshold = 90)`, `[Remote ip = ..]`.
    public static final String SPACED_EQUALS = "spaced_equals";
    /// The style of a key: value.
    public static final String COLON = "colon";
    /// The style of a key: [value].
    public static final String BRACKETED = "bracketed";
    /// The style of a key=value, the value to white space or a separator.
    public static final String EQUALS = "equals";
    /// The style of a key="value", escaped quotes kept in it.
    public static final String QUOTED = "quoted";
    /// The style of a key='value'.
    public static final String SINGLE_QUOTED = "single_quoted";
    /// The style of a `Key value` part between spaced dashes.
    public static final String DASHED = "dashed";
    /// The style of a `Key "value"` part between spaced dashes, read to its closing quote.
    public static final String DASHED_QUOTED = "dashed_quoted";
    /// The style of a key=value whose value is a list (`a@x,b@x`).
    public static final String LISTED = "listed";
    /// The styles of a list of key=value pairs parted by one separator, each value read to it, spaces and all
    /// (`a=Nov 20 2026 07:55:11 GMT;b=x`), by the separator.
    public static final Map<Character, String> SEPARATED = Map.of(';', "semicolons", ',', "commas", '\t', "tabs");
    /// The styles of key=value pairs joined by `&` or `|` with no white space (a query string, `q=a+b&page=2`),
    /// each value read to the next of them or white space, by the separator.
    public static final Map<Character, String> JOINED = Map.of('&', "ampersands", '|', "pipes");
    /// The mark between a key and the time it is given, in a `pairs` entry's keys: `uid#2`.
    public static final char OCCURRENCE = '#';
    /// The transform reading a value of pairs joined by `&` as a form or query string encodes it: `%XX` as its byte,
    /// `+` as a space (decided by the user 2026-12-03: the draft gives each such pair's entries it by default).
    public static final String URL_DECODE = "url_decode";
    /// A value [#URL_DECODE] leaves as written: a `%` not followed by two hexadecimal digits, which Stroom's
    /// `decode-url` (Java's URLDecoder) can't read. XPath's dialect too, with no repetition of a group (Java's and
    /// Saxon's regexes recurse a repetition, overflowing on a long value).
    public static final String NOT_URL_ENCODED = "%([^0-9A-Fa-f]|[0-9A-Fa-f]([^0-9A-Fa-f]|$)|$)";
    /// Each style's regex from the key on, as [PairScanner] reads a pair where it found its key.
    public static final Map<String, String> BODIES;
    /// The styles, in order: `colon`, `bracketed`, `equals`, `quoted`, `single_quoted`, `dashed`, `dashed_quoted`,
    /// `listed`, `spaced_equals`, `semicolons`, `commas`, `tabs`, `ampersands`, `pipes`.
    public static final List<String> STYLES;

    /// A value's end where it is written with spaces: a separator, a tab, a bracket, a quote, a spaced dash or colon
    /// before a key, a comma before a key, or the next key.
    public static final String SPACED_END = "(?:\\s*[;|\\[\\](){}<>\"\\t]|\\s*,\\s*" + WORDS + "(?: = |=|"
                                             + COLON_MARK + ")|\\s+-\\s+(?:\\[|" + WORDS + "(?: = |: ))|\\s+:\\s|\\s+"
                                             + NEXT_KEY + "|\\s*$)";
    /// What a key a text writes may be: letters, digits and `_ . ( ) : ' -`, spaces between words. Never a `#`
    /// ([#OCCURRENCE] parts a key from its time).
    static final Pattern KEY = Pattern.compile("[\\p{L}_][\\p{L}0-9_. ():'-]*");
    // An unquoted value's characters and its end: white space, a separator, a quote, or a closing bracket followed
    // by one of those, another closing bracket or the end.
    private static final String UNQUOTED = "([^\\s,;\"]*?)(?:[\\s,;\"]|[\\])}>](?:[\\s,;\"\\])}>]|$)|$)";
    private static final Pattern NOT_NAME = Pattern.compile("[^\\p{L}0-9_]+");
    // A regex's special characters, escaped in a key (Group(s)) so it is read as written.
    private static final Pattern SPECIAL = Pattern.compile("([\\\\^$.|?*+()\\[\\]{}])");
    private static final Pattern NOT_URL_ENCODED_PATTERN = Pattern.compile(NOT_URL_ENCODED);
    // A time a key is given, after its #: 1 or more.
    private static final Pattern TIME = Pattern.compile("[1-9][0-9]{0,5}");

    static {
        final Map<String, String> bodies = new LinkedHashMap<>();
        bodies.put(COLON, "{key}" + COLON_MARK + "\\s*+\"?([^;|\\[\\](){}<>\"]*?)" + SPACED_END);
        bodies.put(BRACKETED, "{key}" + COLON_MARK + "\\[([^\\]]*)\\]");
        bodies.put(EQUALS, "{key}=" + UNQUOTED);
        // A quoted value's characters a run at a time, then each escape and the run after it ("unrolled"): the same
        // values as (?:[^"\\]|\\.)*, which Java's regex repeats with a recursion a character, overflowing its stack
        // on a long value (lane 2b, 2026-12-02: a 10,000-character value read for a source type).
        bodies.put(QUOTED, "{key}=\"([^\"\\\\]*(?:\\\\.[^\"\\\\]*)*)\"");
        bodies.put(SINGLE_QUOTED, "{key}='([^'\\\\]*(?:\\\\.[^'\\\\]*)*)'");
        // A key (a colon after it or not) and its value after the text's start or a dash, the value (its quotes off)
        // to the next dash before a part: "Context grace@203.0.113.9 - User grace - Nat_ip \"Mapped Ip\"" (seen in
        // chat 163: a gateway's bodies so written, read by some 25 extract entries the agent wrote by hand), and
        // "SessionId: 8- User x", no space before its dash (eval case 140).
        bodies.put(DASHED, "{key}:?\\s+\"?(.*?)\"?(?:\\s*-\\s+|\\s*$)");
        // The same, a key whose value is quoted: to its closing quote, so a spaced dash inside it is kept
        // (`Group(s) "Staff - North"`).
        bodies.put(DASHED_QUOTED, "{key}:?\\s+\"([^\"]*)\"");
        // As equals, a value that is a list (`rcpt=a@example.com,b@example.com;c@example.com`): its items to the next
        // white space, an item holding no = (`a=1,b=2` is two pairs). An item followed by = is given back by the end
        // the match needs.
        bodies.put(LISTED, "{key}=([^\\s,;\"\\])}>]*(?:[,;][^\\s,;\"=\\])}>]+)*)(?:[\\s,;\\])}>]|$)");
        // A key = value with spaces round the '=', its value to a separator, a bracket or the next key (asked for by
        // the user: seen in chat 171, NetScaler's SNMP traps' "(cpu = 99, threshold = 90)" read into no field; a
        // trace's "[Remote ip = ..][Username = ..] Message = Launch requested {..}", eval case 136).
        bodies.put(SPACED_EQUALS, "{key} = \\s*+\"?([^;|\\[\\](){}<>\"]*?)" + SPACED_END);
        for (final char separator : List.of(';', ',', '\t')) {
            final String escaped = escaped(separator);
            bodies.put(SEPARATED.get(separator), "{key}=\\s*([^" + escaped + "]*?)\\s*(?:" + escaped + "|$)");
        }
        for (final char separator : List.of('&', '|')) {
            final String escaped = escaped(separator);
            bodies.put(JOINED.get(separator), "{key}=([^" + escaped + "\\s]*)");
        }
        BODIES = Collections.unmodifiableMap(bodies);
        STYLES = List.copyOf(BODIES.keySet());
    }

    private Pairs() {
        // Static only.
    }

    // A separator as XPath's regexes write it: they escape only their own special characters (not ; , or &).
    private static String escaped(final char separator) {
        return separator == '\t'
                ? "\\t"
                : separator == '|'
                        ? "\\|"
                        : String.valueOf(separator);
    }

    /// @param key A key, as the text writes it.
    /// @return It as a regex reads it as written, in Java's dialect and XPath's: its special characters escaped.
    public static String literal(final String key) {
        return SPECIAL.matcher(key).replaceAll("\\\\$1");
    }

    /// @param written A key as a `pairs` entry lists it: the key as the text writes it, or `key#n` for the value it
    ///                is given the nth time (decided by the user 2026-12-08: `uid#2`).
    /// @return The key and the time; null where it isn't one: blank, or holding a `#` that isn't before a time of
    /// 1 or more (no key holds a `#`: [#KEY] can't read one, nor can [PairMap]).
    public static PairKey pairKey(final String written) {
        if (written == null || written.isBlank()) {
            return null;
        }
        final int mark = written.indexOf(OCCURRENCE);
        if (mark < 0) {
            return new PairKey(written, 1);
        }
        final String time = written.substring(mark + 1);
        if (mark == 0 || !TIME.matcher(time).matches()) {
            return null;
        }
        return new PairKey(written.substring(0, mark), Integer.parseInt(time));
    }

    /// @param key        A key, as the text writes it.
    /// @param occurrence Which time it is given, from 1.
    /// @return It as a `pairs` entry lists it: the key, or `key#n` for a later time.
    public static String writtenKey(final String key, final int occurrence) {
        return occurrence <= 1
                ? key
                : key + OCCURRENCE + occurrence;
    }

    /// @param key        A key, as the text writes it.
    /// @param occurrence Which time it is given, from 1.
    /// @return The field the value given that time is, by default: [#keyName(String)], then `_2`, `_3`... for the
    /// second and later times.
    public static String occurrenceName(final String key, final int occurrence) {
        return occurrence <= 1
                ? keyName(key)
                : keyName(key) + "_" + occurrence;
    }

    /// @param key A key, as the text writes it.
    /// @return The field its value is, by default: the key as the text spells it (decided by the user 2026-12-01:
    /// `SHA256`, `Browser_type`, never lower-cased), each run of characters a name can't hold one `_` (`Source IP`
    /// -> `Source_IP`, `Group(s)` -> `Group_s`), with no `_` at either end (`_type` -> `type`: Stroom's Elasticsearch
    /// indexing drops a key starting with `_`, 2026-12-02); [DataNames#UNNAMED] for a key of underscores only.
    public static String keyName(final String key) {
        final String joined = strip(NOT_NAME.matcher(key).replaceAll("_"), '_');
        return joined.isEmpty()
                ? DataNames.UNNAMED
                : joined;
    }

    /// @param style One of [#STYLES].
    /// @param key   A key, as the text writes it.
    /// @return The regex reading the key's value from where the key starts, its first group the value.
    public static String bodyRegex(final String style, final String key) {
        return BODIES.get(style).replace("{key}", SPECIAL.matcher(key).replaceAll("\\\\$1"));
    }

    /// @param value A value, or null.
    /// @return It as [#URL_DECODE] reads it, as the XSLT reads it with Stroom's `decode-url`: `%XX` as its byte (as
    /// UTF-8), `+` as a space; as written where a `%` isn't followed by two hexadecimal digits ([#NOT_URL_ENCODED]);
    /// null for null.
    public static String urlDecoded(final String value) {
        if (value == null || NOT_URL_ENCODED_PATTERN.matcher(value).find()) {
            return value;
        }
        // As Java's URL decoder decodes (which Stroom's decode-url calls): each run of %XX the bytes of UTF-8 text,
        // each + a space, anything else as it is.
        final StringBuilder out = new StringBuilder(value.length());
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int i = 0;
        while (i < value.length()) {
            final char c = value.charAt(i);
            if (c == '%') {
                bytes.reset();
                while (i + 2 < value.length() && value.charAt(i) == '%') {
                    bytes.write(Integer.parseInt(value.substring(i + 1, i + 3), 16));
                    i += 3;
                }
                out.append(bytes.toString(StandardCharsets.UTF_8));
            } else {
                out.append(c == '+'
                        ? ' '
                        : c);
                i++;
            }
        }
        return out.toString();
    }

    /// @param text Text.
    /// @param ch   A character.
    /// @return The text without it at either end.
    static String strip(final String text, final char ch) {
        int start = 0;
        int end = text.length();
        while (start < end && text.charAt(start) == ch) {
            start++;
        }
        while (end > start && text.charAt(end - 1) == ch) {
            end--;
        }
        return text.substring(start, end);
    }


    // --------------------------------------------------------------------------------


    /// A key of a `pairs` entry and the time it is read.
    ///
    /// @param key        The key, as the text writes it.
    /// @param occurrence Which time it is given, from 1.
    public record PairKey(String key, int occurrence) {

        /// @return It as a `pairs` entry lists it ([Pairs#writtenKey(String, int)]).
        public String written() {
            return writtenKey(key, occurrence);
        }
    }
}
