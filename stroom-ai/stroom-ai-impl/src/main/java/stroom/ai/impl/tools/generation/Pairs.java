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
    /// Each style's regex, with `{key}` where the key goes: [#KEY_START] or the style's own start, then the body
    /// ([#BODIES]).
    public static final Map<String, String> PAIR_REGEX;
    /// Each style's regex from the key on, as [PairScanner] reads a pair where it found its key.
    public static final Map<String, String> BODIES;
    /// The styles, in order: `colon`, `bracketed`, `equals`, `quoted`, `single_quoted`, `dashed`, `dashed_quoted`,
    /// `listed`, `spaced_equals`, `semicolons`, `commas`, `tabs`, `ampersands`, `pipes`.
    public static final List<String> STYLES;

    // A value's end where it is written with spaces: a separator, a bracket, a quote, a spaced dash or colon before
    // a key, a comma before a key, or the next key.
    private static final String SPACED_END = "(?:\\s*[;|\\[\\](){}<>\"]|\\s*,\\s*" + WORDS + "(?: = |=|: )|\\s+-\\s+"
                                             + "(?:\\[|" + WORDS + "(?: = |: ))|\\s+:\\s|\\s+" + NEXT_KEY + "|\\s*$)";
    // An unquoted value's characters and its end: white space, a separator, a quote, or a closing bracket followed
    // by one of those, another closing bracket or the end.
    private static final String UNQUOTED = "([^\\s,;\"]*?)(?:[\\s,;\"]|[\\])}>](?:[\\s,;\"\\])}>]|$)|$)";
    // The start of a dashed part: the text's start, a dash and spaces, or a spaced colon (after a header).
    private static final String DASH_START = "(?:^|-\\s+|\\s:\\s+)";
    private static final Pattern NOT_NAME = Pattern.compile("[^A-Za-z0-9_]+");
    private static final Pattern KEY = Pattern.compile("[A-Za-z_][A-Za-z0-9_. ():-]*");
    // A regex's special characters, escaped in a key (Group(s)) so it is read as written.
    private static final Pattern SPECIAL = Pattern.compile("([\\\\^$.|?*+()\\[\\]{}])");
    private static final Pattern ESCAPED = Pattern.compile("\\\\([\\\\^$.|?*+()\\[\\]{}])");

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

    /// @param key A key, as the text writes it.
    /// @return The field its value is, by default: the key as the text spells it (decided by the user 2026-12-01:
    /// `SHA256`, `Browser_type`, never lower-cased), each run of characters a name can't hold one `_` (`Source IP`
    /// -> `Source_IP`, `Group(s)` -> `Group_s`).
    public static String keyName(final String key) {
        final String joined = NOT_NAME.matcher(key).replaceAll("_");
        return strip(joined, '_');
    }

    /// @param style One of [#STYLES].
    /// @param key   A key, as the text writes it.
    /// @return The regex reading the key's value from where the key starts, its first group the value.
    public static String bodyRegex(final String style, final String key) {
        return BODIES.get(style).replace("{key}", SPECIAL.matcher(key).replaceAll("\\\\$1"));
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


    /// What a pairs regex reads.
    ///
    /// @param style The style, one of [#STYLES].
    /// @param key   The key, as the text writes it.
    public record StyleAndKey(String style, String key) {

    }
}
