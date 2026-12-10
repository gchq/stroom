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

package stroom.ai.impl.tools.query;

import stroom.util.shared.NullSafe;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// What `esql_query` adds to Elasticsearch's own refusal of a query: the text its `line L:C` points at, found in
/// the query as Elasticsearch was sent it (which the calling model can't map well: `FROM` is written for it, and
/// each stage is on its own line), and a hint for the slips that are easy to make coming from another query
/// language, matched on Elasticsearch's wording (as Elasticsearch 9.5.3 gives it; seen in chat 205).
final class EsqlRefusals {

    /// The most characters of the query around the place a refusal points at that are quoted.
    static final int EXCERPT_LENGTH = 40;
    // Of those, about how many come before the place (to the start of a word).
    private static final int BEFORE = 15;
    private static final Pattern POSITION = Pattern.compile("\\bline (\\d+):(\\d+)");
    // '| EVAL x = SPLIT(a, "@")[1]': ES|QL has no indexing.
    private static final Pattern INDEXING = Pattern.compile("mismatched input '\\['");
    static final String INDEXING_HINT = "ES|QL has no indexing ([n]): take a value of a multi-valued expression "
                                        + "with MV_FIRST(...), MV_LAST(...) or MV_SLICE(..., from, to) (from 0), "
                                        + "e.g. MV_FIRST(SPLIT(x, \"@\")) or MV_SLICE(SPLIT(x, \"@\"), 1).";
    // '| WHERE user.name == 'sam.taylor'': ES|QL strings take double quotes.
    private static final Pattern SINGLE_QUOTE = Pattern.compile("token recognition error at: '''");
    static final String SINGLE_QUOTE_HINT = "ES|QL strings take double quotes (\"sam\"), not single ones; "
                                            + "backquotes (`a.b`) are for names.";
    private static final Pattern UNKNOWN_FUNCTION = Pattern.compile("Unknown function \\[(\\w+)]");
    static final String FUNCTION_LIST_HINT = "See ES|QL's function list for the name it has there.";
    // '| WHERE ip == "10.0.0.0/8"': a range isn't an IP.
    private static final Pattern CIDR_AS_IP = Pattern.compile(
            "Cannot convert string \\[([0-9A-Fa-f.:]+/\\d+)] to \\[IP]");
    // '| EVAL k = CONCAT(StreamId, ":", EventId)': CONCAT takes strings.
    private static final Pattern CONCAT_NOT_STRING = Pattern.compile(
            "argument of \\[CONCAT\\(.*?\\)] must be \\[string], found value \\[([^\\]]+)] type \\[(\\w+)]");
    // Other query languages' names for what ES|QL names otherwise, each checked unknown to Elasticsearch 9.5.3 and
    // its replacement known.
    private static final Map<String, String> OTHER_NAMES = otherNames();

    private EsqlRefusals() {
        // Static only.
    }

    /// Where Elasticsearch's refusal points, quoted from the query it was sent.
    ///
    /// @param message Elasticsearch's refusal, holding `line L:C` (1-based, as Elasticsearch counts them).
    /// @param query   The query as Elasticsearch was sent it; null if not known.
    /// @return E.g. "Line 4:64 is at `[`, in `COUNT_DISTINCT(user.name) BY dest[2]`."; empty where the message has
    /// no position, it is past the query, or on its first line (the `FROM` written for the caller).
    static Optional<String> excerpt(final String message, final String query) {
        if (NullSafe.isBlankString(message) || NullSafe.isBlankString(query)) {
            return Optional.empty();
        }
        final Matcher matcher = POSITION.matcher(message);
        if (!matcher.find()) {
            return Optional.empty();
        }
        final int line;
        final int column;
        try {
            line = Integer.parseInt(matcher.group(1));
            column = Integer.parseInt(matcher.group(2));
        } catch (final NumberFormatException e) {
            return Optional.empty();
        }
        final String[] lines = query.split("\n", -1);
        if (line < 2 || line > lines.length || column < 1) {
            return Optional.empty();
        }
        final String text = lines[line - 1].endsWith("\r")
                ? lines[line - 1].substring(0, lines[line - 1].length() - 1)
                : lines[line - 1];
        // Elasticsearch counts the column in code points.
        if (column - 1 >= text.codePointCount(0, text.length())) {
            return Optional.empty();
        }
        final int at = text.offsetByCodePoints(0, column - 1);
        final int tokenEnd = tokenEnd(text, at);
        final String token = text.substring(at, tokenEnd);
        int from = Math.max(0, at - BEFORE);
        // Not from inside a word: from its start.
        while (from > 0 && isWordChar(text.charAt(from - 1)) && isWordChar(text.charAt(from))) {
            from--;
        }
        // Nor from the stage's pipe, written for the caller.
        if (from == 0 && text.startsWith("|") && at > 0) {
            from = 1;
        }
        while (from < at && Character.isWhitespace(text.charAt(from))) {
            from++;
        }
        int to = Math.min(text.length(), Math.max(tokenEnd, from + EXCERPT_LENGTH));
        // Nor to inside one.
        while (to > tokenEnd && to < text.length() && isWordChar(text.charAt(to - 1))
               && isWordChar(text.charAt(to))) {
            to--;
        }
        final String around = text.substring(from, to).strip();
        final String said = "Line " + line + ":" + column + " is at " + code(token);
        return Optional.of(around.equals(token)
                ? said + "."
                : said + ", in " + code(around) + ".");
    }

    /// A hint for a slip Elasticsearch's refusal shows, from its wording.
    ///
    /// @param message Elasticsearch's refusal.
    /// @return The hint, or empty if none applies.
    static Optional<String> hint(final String message) {
        final String text = NullSafe.string(message);
        if (INDEXING.matcher(text).find()) {
            return Optional.of(INDEXING_HINT);
        }
        if (SINGLE_QUOTE.matcher(text).find()) {
            return Optional.of(SINGLE_QUOTE_HINT);
        }
        final Matcher unknown = UNKNOWN_FUNCTION.matcher(text);
        if (unknown.find()) {
            final String name = unknown.group(1).toUpperCase(Locale.ROOT);
            final String instead = OTHER_NAMES.get(name);
            if (instead != null) {
                return Optional.of("ES|QL has no " + name + ": use " + instead + ".");
            }
            // Elasticsearch names the likely ones itself where it can.
            return text.contains("did you mean")
                    ? Optional.empty()
                    : Optional.of(FUNCTION_LIST_HINT);
        }
        final Matcher cidr = CIDR_AS_IP.matcher(text);
        if (cidr.find()) {
            return Optional.of("A range in CIDR notation isn't an IP, so == can't compare with it: test it with "
                               + "CIDR_MATCH(field, \"" + cidr.group(1) + "\") (several ranges may follow).");
        }
        final Matcher concat = CONCAT_NOT_STRING.matcher(text);
        if (concat.find()) {
            return Optional.of("CONCAT takes strings: make the " + concat.group(2) + " one a string with "
                               + "TO_STRING(" + concat.group(1) + ").");
        }
        return Optional.empty();
    }

    // Where the token starting at the place ends: a word (a name, a number, a dotted field), a "..." string or a
    // `...` quoted name whole, else the one character.
    private static int tokenEnd(final String text, final int at) {
        final char first = text.charAt(at);
        if (isWordChar(first)) {
            int end = at + 1;
            while (end < text.length() && isWordChar(text.charAt(end))) {
                end++;
            }
            return end;
        }
        if (first == '"' || first == '`') {
            final String quote = first == '"' && text.startsWith("\"\"\"", at)
                    ? "\"\"\""
                    : String.valueOf(first);
            final int close = text.indexOf(quote, at + quote.length());
            return close < 0
                    ? text.length()
                    : close + quote.length();
        }
        return at + 1;
    }

    private static boolean isWordChar(final char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '.' || c == '@';
    }

    // The text as Markdown code, in enough backquotes that one inside it doesn't end it.
    private static String code(final String text) {
        return text.contains("`")
                ? "`` " + text + " ``"
                : "`" + text + "`";
    }

    private static Map<String, String> otherNames() {
        final Map<String, String> out = new LinkedHashMap<>();
        final String locate = "LOCATE(string, substring), the substring's position from 1 (0 if it isn't there): "
                              + "the string first";
        for (final String name : List.of("POSITION", "INSTR", "CHARINDEX", "STRPOS")) {
            out.put(name, locate);
        }
        out.put("SUBSTR", "SUBSTRING(string, start, length), start from 1");
        for (final String name : List.of("LEN", "CHAR_LENGTH", "CHARACTER_LENGTH")) {
            out.put(name, "LENGTH(string)");
        }
        out.put("LOWER", "TO_LOWER(string)");
        out.put("UPPER", "TO_UPPER(string)");
        for (final String name : List.of("IFNULL", "NVL", "ISNULL")) {
            out.put(name, "COALESCE(value, default) (or `value IS NULL` for a test)");
        }
        out.put("DATEDIFF", "DATE_DIFF(unit, start, end)");
        out.put("REGEXP_REPLACE", "REPLACE(string, regex, replacement)");
        out.put("SPLIT_PART", "MV_SLICE(SPLIT(string, delimiter), n), n from 0");
        for (final String name : List.of("CARDINALITY", "ARRAY_LENGTH")) {
            out.put(name, "MV_COUNT(values)");
        }
        for (final String name : List.of("GROUP_CONCAT", "STRING_AGG", "LISTAGG", "ARRAY_AGG", "COLLECT_SET")) {
            out.put(name, "VALUES(field) in STATS, and MV_CONCAT(values, separator) to join them");
        }
        out.put("STARTSWITH", "STARTS_WITH(string, prefix)");
        out.put("ENDSWITH", "ENDS_WITH(string, suffix)");
        return Map.copyOf(out);
    }
}
