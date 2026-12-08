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
import java.util.Optional;
import java.util.regex.Pattern;

/// Key/value pairs in a text field: the regex that reads one key's value, for each way a text writes its pairs.
///
/// A mapping's pairs entry ([KeyValuePairs]) names a text field, its style and its keys; it stands for an extract
/// entry a key, with these regexes (as the draft writes them, and as the XSLT folds them into one function called
/// with the key). Seen in testing: a Fortigate body's 60 keys as 60 extract entries were a third of a 50 KB mapping
/// the agent had to send whole.
public final class Pairs {

    // One reader of pairs (PairScanner, decided 2026-12-01: root cause B) and these regexes, which read what it reads.
    // A key follows the text's start, white space, an item separator (, ; | &), a quote or a bracket, opening or
    // closing (`][Username = user0]`); a colon key of one to four words follows the text's start or a separator. A
    // value runs to its style's separator; a closing bracket ends an unquoted value where white space, a separator,
    // another closing bracket or the text's end follows it (`{type=ica}`, `[ICAUUID=abc]`), so `audit(1:2):` and
    // `/a[1]/b` stay whole. No lookahead: the XSLT's regexes have none. Seen in production: Secret Server's audit
    // text in a Windows event's Data, "... Event: [User] Action: [Login] By User: domain.com\priya.patel (Item Id:
    // 219); Source IP: 192.0.2.45", its pairs parted by ;, | or ' - ' from record to record.
    /// Where a key starts: the text's start, white space, an item separator, a quote or a bracket.
    public static final String KEY_START = "(?:^|[\\s,;|&'\"\\[\\](){}<>])";
    /// A key of one to four words.
    public static final String WORDS = "[A-Za-z][A-Za-z0-9_-]*(?: [A-Za-z][A-Za-z0-9_-]*){0,3}";
    /// The next pair's key and separator, where a value written with spaces stops before it.
    public static final String NEXT_KEY = "[A-Za-z_][A-Za-z0-9_.-]*(?: = |=|: )";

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
    /// Each style's regex, with `{key}` where the key goes: [#KEY_START] or the style's own start, then the body
    /// ([#BODIES]).
    public static final Map<String, String> PAIR_REGEX;
    /// Each style's regex from the key on, as [PairScanner] reads a pair where it found its key.
    public static final Map<String, String> BODIES;
    /// The styles, in order: `colon`, `bracketed`, `equals`, `quoted`, `single_quoted`, `dashed`, `dashed_quoted`,
    /// `listed`, `spaced_equals`, `semicolons`, `commas`, `tabs`, `ampersands`, `pipes`.
    public static final List<String> STYLES;

    /// A value's end where it is written with spaces: a separator, a bracket, a quote, a spaced dash or colon before
    /// a key, a comma before a key, or the next key.
    public static final String SPACED_END = "(?:\\s*[;|\\[\\](){}<>\"]|\\s*,\\s*" + WORDS + "(?: = |=|: )|\\s+-\\s+"
                                             + "(?:\\[|" + WORDS + "(?: = |: ))|\\s+:\\s|\\s+" + NEXT_KEY + "|\\s*$)";
    // An unquoted value's characters and its end: white space, a separator, a quote, or a closing bracket followed
    // by one of those, another closing bracket or the end.
    private static final String UNQUOTED = "([^\\s,;\"]*?)(?:[\\s,;\"]|[\\])}>](?:[\\s,;\"\\])}>]|$)|$)";
    // The start of a dashed part: the text's start, a dash and spaces, or a spaced colon (after a header).
    private static final String DASH_START = "(?:^|-\\s+|\\s:\\s+)";
    // Any text between one time a key is given and the next (any character, line ends too, with no flag).
    private static final String BETWEEN = "[\\s\\S]*?";
    private static final Pattern NOT_NAME = Pattern.compile("[^A-Za-z0-9_]+");
    private static final Pattern KEY = Pattern.compile("[A-Za-z_][A-Za-z0-9_. ():-]*");
    // A regex's special characters, escaped in a key (Group(s)) so it is read as written.
    private static final Pattern SPECIAL = Pattern.compile("([\\\\^$.|?*+()\\[\\]{}])");
    private static final Pattern ESCAPED = Pattern.compile("\\\\([\\\\^$.|?*+()\\[\\]{}])");
    private static final Pattern NOT_URL_ENCODED_PATTERN = Pattern.compile(NOT_URL_ENCODED);
    // A time a key is given, after its #: 1 or more.
    private static final Pattern TIME = Pattern.compile("[1-9][0-9]{0,5}");

    static {
        final Map<String, String> starts = new LinkedHashMap<>();
        final Map<String, String> bodies = new LinkedHashMap<>();
        starts.put(COLON, KEY_START);
        bodies.put(COLON, "{key}: \\s*\"?([^;|\\[\\](){}<>\"]*?)" + SPACED_END);
        starts.put(BRACKETED, KEY_START);
        bodies.put(BRACKETED, "{key}: \\[([^\\]]*)\\]");
        starts.put(EQUALS, KEY_START);
        bodies.put(EQUALS, "{key}=" + UNQUOTED);
        // A quoted value's characters a run at a time, then each escape and the run after it ("unrolled"): the same
        // values as (?:[^"\\]|\\.)*, which Java's regex repeats with a recursion a character, overflowing its stack
        // on a long value (lane 2b, 2026-12-02: a 10,000-character value read for a source type).
        starts.put(QUOTED, KEY_START);
        bodies.put(QUOTED, "{key}=\"([^\"\\\\]*(?:\\\\.[^\"\\\\]*)*)\"");
        starts.put(SINGLE_QUOTED, KEY_START);
        bodies.put(SINGLE_QUOTED, "{key}='([^'\\\\]*(?:\\\\.[^'\\\\]*)*)'");
        // A key (a colon after it or not) and its value after the text's start or a dash, the value (its quotes off)
        // to the next dash before a part: "Context grace@203.0.113.9 - User grace - Nat_ip \"Mapped Ip\"" (seen in
        // chat 163: a gateway's bodies so written, read by some 25 extract entries the agent wrote by hand), and
        // "SessionId: 8- User x", no space before its dash (eval case 140).
        starts.put(DASHED, DASH_START);
        bodies.put(DASHED, "{key}:?\\s+\"?(.*?)\"?(?:\\s*-\\s+|\\s*$)");
        // The same, a key whose value is quoted: to its closing quote, so a spaced dash inside it is kept
        // (`Group(s) "Staff - North"`).
        starts.put(DASHED_QUOTED, DASH_START);
        bodies.put(DASHED_QUOTED, "{key}:?\\s+\"([^\"]*)\"");
        // As equals, a value that is a list (`rcpt=a@example.com,b@example.com;c@example.com`): its items to the next
        // white space, an item holding no = (`a=1,b=2` is two pairs). An item followed by = is given back by the end
        // the match needs.
        starts.put(LISTED, KEY_START);
        bodies.put(LISTED, "{key}=([^\\s,;\"\\])}>]*(?:[,;][^\\s,;\"=\\])}>]+)*)(?:[\\s,;\\])}>]|$)");
        // A key = value with spaces round the '=', its value to a separator, a bracket or the next key (asked for by
        // the user: seen in chat 171, NetScaler's SNMP traps' "(cpu = 99, threshold = 90)" read into no field; a
        // trace's "[Remote ip = ..][Username = ..] Message = Launch requested {..}", eval case 136).
        starts.put(SPACED_EQUALS, KEY_START);
        bodies.put(SPACED_EQUALS, "{key} = \\s*\"?([^;|\\[\\](){}<>\"]*?)" + SPACED_END);
        for (final char separator : List.of(';', ',', '\t')) {
            final String escaped = escaped(separator);
            starts.put(SEPARATED.get(separator), "(?:^|[" + escaped + "\\[({<])\\s*");
            bodies.put(SEPARATED.get(separator), "{key}=\\s*([^" + escaped + "]*?)\\s*(?:" + escaped + "|$)");
        }
        for (final char separator : List.of('&', '|')) {
            final String escaped = escaped(separator);
            starts.put(JOINED.get(separator), "(?:^|[" + escaped + "?\\s])");
            bodies.put(JOINED.get(separator), "{key}=([^" + escaped + "\\s]*)");
        }
        final Map<String, String> regexes = new LinkedHashMap<>();
        bodies.forEach((style, body) -> regexes.put(style, starts.get(style) + body));
        PAIR_REGEX = Collections.unmodifiableMap(regexes);
        BODIES = Collections.unmodifiableMap(bodies);
        STYLES = List.copyOf(PAIR_REGEX.keySet());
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

    /// @param style One of [#STYLES].
    /// @param key   A key, as the text writes it.
    /// @return The regex reading the key's value, its first group the value.
    public static String pairRegex(final String style, final String key) {
        return PAIR_REGEX.get(style).replace("{key}", SPECIAL.matcher(key).replaceAll("\\\\$1"));
    }

    /// The regex reading the value a key gives the nth time in one text (decided by the user 2026-12-02: eval case
    /// 136's `user gus.pereira(uid=1106) by (uid=0)`, whose second uid was lost): the key where it starts a pair
    /// n - 1 times, any text after each, then the style's regex, its value captured. The first time is
    /// [#pairRegex(String, String)] itself.
    ///
    /// @param style      One of [#STYLES].
    /// @param key        A key, as the text writes it.
    /// @param occurrence Which time it is given, from 1.
    /// @return The regex, its first group the value given that time.
    public static String occurrenceRegex(final String style, final String key, final int occurrence) {
        final String pair = pairRegex(style, key);
        if (occurrence <= 1) {
            return pair;
        }
        final String earlier = beforeCapture(pair);
        return (earlier + BETWEEN).repeat(occurrence - 1) + pair;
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

    /// @param regex An extract entry's regex.
    /// @return The style, key and time it reads, if [#occurrenceRegex(String, String, int)] writes it for a second
    /// or later time.
    public static Optional<Occurrence> occurrenceOf(final String regex) {
        final int last = regex.lastIndexOf(BETWEEN);
        if (last < 0) {
            return Optional.empty();
        }
        return pairOf(regex.substring(last + BETWEEN.length()))
                .map(found -> new Occurrence(found.style(), found.key(), regex.split(Pattern.quote(BETWEEN),
                        -1).length))
                .filter(found -> occurrenceRegex(found.style(), found.key(), found.occurrence()).equals(regex));
    }

    // A pair regex up to its value's group: the key where it starts a pair, to find each earlier time it is given.
    // Its value and the end after it are left to the text between, so an end that takes the character before the
    // next key (equals' white space) leaves it for that key's start (`hop=a hop=b`).
    private static String beforeCapture(final String regex) {
        boolean inClass = false;
        for (int i = 0; i < regex.length(); i++) {
            final char c = regex.charAt(i);
            if (c == '\\') {
                i++;
            } else if (inClass) {
                inClass = c != ']';
            } else if (c == '[') {
                inClass = true;
            } else if (c == '(' && (i + 1 >= regex.length() || regex.charAt(i + 1) != '?')) {
                return regex.substring(0, i);
            }
        }
        return regex;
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

    /// @param regex An extract entry's regex.
    /// @return True if it reads a key's value of pairs joined by `&` ([#JOINED]), the first time it is given or a
    /// later time.
    public static boolean readsAmpersands(final String regex) {
        if (regex == null) {
            return false;
        }
        final String style = pairOf(regex).map(StyleAndKey::style)
                .or(() -> occurrenceOf(regex).map(Occurrence::style))
                .orElse(null);
        return JOINED.get('&').equals(style);
    }

    /// @param regex An extract entry's regex.
    /// @return The style and key it reads, if [#pairRegex(String, String)] writes it.
    public static Optional<StyleAndKey> pairOf(final String regex) {
        for (final Map.Entry<String, String> entry : PAIR_REGEX.entrySet()) {
            final String template = entry.getValue();
            final int at = template.indexOf("{key}");
            final String before = template.substring(0, at);
            final String after = template.substring(at + "{key}".length());
            if (regex.startsWith(before) && regex.endsWith(after)
                && regex.length() > before.length() + after.length()) {
                final String key = ESCAPED.matcher(regex.substring(before.length(), regex.length() - after.length()))
                        .replaceAll("$1");
                if (pairRegex(entry.getKey(), key).equals(regex) && KEY.matcher(key).matches()) {
                    return Optional.of(new StyleAndKey(entry.getKey(), key));
                }
            }
        }
        return Optional.empty();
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


    /// What a regex reading a key's value given a second or later time in a text reads.
    ///
    /// @param style      The style, one of [#STYLES].
    /// @param key        The key, as the text writes it.
    /// @param occurrence Which time, 2 or more.
    public record Occurrence(String style, String key, int occurrence) {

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


    // --------------------------------------------------------------------------------


    /// What a pairs regex reads.
    ///
    /// @param style The style, one of [#STYLES].
    /// @param key   The key, as the text writes it.
    public record StyleAndKey(String style, String key) {

    }
}
