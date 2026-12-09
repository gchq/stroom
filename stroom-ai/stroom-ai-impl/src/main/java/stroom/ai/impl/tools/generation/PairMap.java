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

import stroom.ai.impl.tools.validation.XmlTrees;
import stroom.ai.impl.workspace.DeadlineCharSequence;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// A text's key/value pairs read in one pass, left to right, into a map of each key to its values in text order:
/// what a mapping's `pairs` entry reads, and a source type's held key=value reading (decided by the user
/// 2026-12-08). The XSLT reads them with the same regular expressions, run by Java's regex engine in both (Saxon's
/// `;j` flag), so what the tools read is what processing reads.
///
/// Each style's regex finds a pair (group 1 its key, group 2 the rest: its separator, value and closing quote or
/// bracket) where [PairScanner] would read it: its value as that style's [Pairs] regex reads it, the value's end
/// found by a lookahead, so the match stops at the value's end (or its own closing quote or bracket) and the next
/// key's start is left for the next match (`hop=a hop=b`). A value regex then takes the value from the rest. Every
/// group of the pair regex is one that always takes part and is never empty, as Saxon 9.9's `;j` analyze-string
/// fails on a group that matches nothing or takes no part where the regex holds `(?:` or a lookaround.
///
/// [#MIXED] reads the styles a text writes pairs in most often as alternatives, in one pass ([#MIXED_STYLES]).
///
/// Every value is read in time linear in the text: the values written with spaces are read a word at a time, their
/// ends tried at each gap between words, not at each character; a bracketed value can't hold a `[` (otherwise a
/// text of `k: [` with no `]` is read to its end from each one).
public final class PairMap {

    /// The style reading [#MIXED_STYLES] as alternatives in one pass: the default of a `pairs` entry, and how a held
    /// key=value text is read.
    public static final String MIXED = "mixed";
    /// The styles [#MIXED] reads, in the order tried where a key is written: quoted, single quoted, bracketed,
    /// spaced equals (`k = v`), colon (`k: v`), pairs joined by `&` or `|` (each only where the next such pair
    /// follows it), then equals.
    public static final List<String> MIXED_STYLES = List.of(Pairs.QUOTED, Pairs.SINGLE_QUOTED, Pairs.BRACKETED,
            Pairs.SPACED_EQUALS, Pairs.COLON, Pairs.JOINED.get('&'), Pairs.JOINED.get('|'), Pairs.EQUALS);
    /// The type of the XSLT's function reading a text's pairs ([#function(String, Collection)]).
    public static final String FUNCTION_TYPE = "map(xs:string, xs:string*)";
    /// Every style a `pairs` entry may name: [#MIXED], then [Pairs#STYLES].
    public static final List<String> STYLES;

    // A key read before =: a word, dotted or dashed.
    private static final String WORD = "[\\p{L}_][\\p{L}0-9_.-]*";
    // Where a key of words may start: as PairScanner reads one, at the text's start, after a separator, a quote or
    // a bracket, or after a spaced dash or colon, white space between (a key of words after a word is the word's
    // own: `user logged in Source IP: x` reads IP). Never just after an apostrophe after a letter, which is inside a
    // word (`Author's ID: x` after words reads ID, as the scanner does).
    private static final String STRONG_BEFORE = "(?<=^|^'|[^\\p{L}]'|[,;|&\\t?\"\\[\\](){}<>]"
                                                + "|[,;|&\\t?'\"\\[\\](){}<>][ \\t]{1,20}|^[ \\t]{1,20}"
                                                + "|[ \\t][-:][ \\t]{1,20})";
    // A key before `: ` (or a colon and a tab) or ` = `: words after a strong start, or a word.
    private static final String SPACED_KEY = "((?=\\p{L})" + STRONG_BEFORE + Pairs.WORDS + "(?=" + Pairs.COLON_MARK
                                             + "| = )|" + WORD + ")";
    // A dashed part's key: words before `: `, or a word (Group(s)) or two parted by a colon (username:domain).
    private static final String DASHED_KEY = "(" + Pairs.WORDS + "(?=: )|\\p{L}[\\p{L}0-9_()]*"
                                             + "(?::\\p{L}[\\p{L}0-9_]*)?)";
    // An unquoted value's end: white space, a separator, a quote, or a closing bracket followed by one of those,
    // another closing bracket or the end.
    private static final String UNQUOTED_END = "(?=[\\s,;\"]|[\\])}>](?:[\\s,;\"\\])}>]|$)|$)";
    // A value written with spaces, a word and a gap at a time, ending where Pairs' spaced end is (a separator, a
    // bracket, a quote, a comma, dash or colon before a key, the next key, the end): tried before each gap.
    private static final String SPACED_VALUE = "(?:[^;|\\[\\](){}<>\"\\s,]++|(?!" + Pairs.SPACED_END
                                               + ")(?:\\s++|,))*+";
    // Where a dashed part's key starts: the text's start, a dash and spaces, or a spaced colon (after a header). As
    // PairScanner reads them, a header is what comes before the first part's last spaced colon: so the text's start
    // is no key's where a spaced colon follows in the first part, nor is a spaced colon followed by another in it
    // (`ns01 0-PPE-1 : default LOGIN : Context a@b - User bea`).
    private static final String HEADER_COLON = "(?:(?!\\s-\\s).)*?\\s:\\s";
    private static final String DASH_START = "(?:^(?!" + HEADER_COLON + ")|-\\s+|\\s:\\s+(?!" + HEADER_COLON + "))";
    // A dashed part's value, on one line: to a spaced dash before the next part, or the end; a closing quote kept
    // out of it.
    private static final String DASHED_END = "\"?(?:\\s*-\\s+|\\s*$)";
    private static final String DASHED_VALUE = "(?:[^\\s\"\\-\\u0085\\u2028\\u2029]++|(?!" + DASHED_END
                                               + ")(?:[ \\t\\u000B\\f]++|[\"\\-]))*+";
    // The keys each kind of key group reads, whole.
    private static final Pattern WORD_KEYS = Pattern.compile(WORD);
    private static final Pattern SPACED_KEYS = Pattern.compile(Pairs.WORDS + "|" + WORD);
    private static final Pattern DASHED_KEYS = Pattern.compile(Pairs.WORDS
                                                               + "|\\p{L}[\\p{L}0-9_()]*(?::\\p{L}[\\p{L}0-9_]*)?");
    // Each style's rest, after its key, and the value regex reading the value from it (with DOTALL).
    private static final Map<String, Rest> RESTS;
    private static final Map<String, Pattern> PATTERNS = new LinkedHashMap<>();
    private static final Map<String, Pattern> VALUE_PATTERNS = new LinkedHashMap<>();

    static {
        final Map<String, Rest> rests = new LinkedHashMap<>();
        rests.put(Pairs.QUOTED, new Rest(Pairs.KEY_START + "(" + WORD + ")",
                "=\"[^\"\\\\]*+(?:\\\\.[^\"\\\\]*+)*+\"", "=\"(.*)\""));
        rests.put(Pairs.SINGLE_QUOTED, new Rest(Pairs.KEY_START + "(" + WORD + ")",
                "='[^'\\\\]*+(?:\\\\.[^'\\\\]*+)*+'", "='(.*)'"));
        rests.put(Pairs.BRACKETED, new Rest(Pairs.KEY_START + SPACED_KEY, Pairs.COLON_MARK + "\\[[^\\[\\]]*+\\]",
                Pairs.COLON_MARK + "\\[(.*)\\]"));
        rests.put(Pairs.SPACED_EQUALS, new Rest(Pairs.KEY_START + SPACED_KEY, " = \\s*+\"?" + SPACED_VALUE + "\"?",
                " = \\s*\"?(.*?)\"?"));
        rests.put(Pairs.COLON, new Rest(Pairs.KEY_START + SPACED_KEY, Pairs.COLON_MARK + "\\s*+\"?" + SPACED_VALUE
                                                                      + "\"?", Pairs.COLON_MARK + "\\s*\"?(.*?)\"?"));
        rests.put(Pairs.EQUALS, new Rest(Pairs.KEY_START + "(" + WORD + ")", "=[^\\s,;\"]*?" + UNQUOTED_END,
                "=(.*)"));
        rests.put(Pairs.LISTED, new Rest(Pairs.KEY_START + "(" + WORD + ")",
                "=[^\\s,;\"\\])}>]*+(?:[,;][^\\s,;\"=\\])}>]++)*(?=[\\s,;\\])}>]|$)", "=(.*)"));
        rests.put(Pairs.DASHED, new Rest(DASH_START + DASHED_KEY,
                ":?\\s+\"?" + DASHED_VALUE + "\"?", ":?\\s+\"?(.*?)\"?"));
        // A quoted value its closing quote ends the part of (spaces, then a dash or the end follow it), as
        // PairScanner tells one: a quote left open is read as a dashed value, not to the next part's quote.
        rests.put(Pairs.DASHED_QUOTED, new Rest(DASH_START + DASHED_KEY,
                ":?\\s+\"[^\"]*+\"(?=[ \\t]*+(?:-\\s|$))", ":?\\s+\"(.*)\""));
        for (final char separator : List.of(';', ',', '\t')) {
            final String escaped = separator == '\t'
                    ? "\\t"
                    : String.valueOf(separator);
            rests.put(Pairs.SEPARATED.get(separator), new Rest("(?:^|[" + escaped + "\\[({<])\\s*(" + WORD + ")",
                    "=\\s*+(?:[^" + escaped + "\\s]++|(?!\\s*+(?:" + escaped + "|$))[\\s&&[^" + escaped + "]]++)*+",
                    "=\\s*(.*)"));
        }
        for (final char separator : List.of('&', '|')) {
            final String escaped = separator == '|'
                    ? "\\|"
                    : "&";
            final String style = Pairs.JOINED.get(separator);
            rests.put(style, new Rest("(?:^|[" + escaped + "?\\s])(" + WORD + ")", "=[^" + escaped + "\\s]*+",
                    "=(.*)"));
            // Mixed: only where the next such pair follows (the last of them read as equals reads it).
            rests.put(MIXED + style, new Rest(Pairs.KEY_START + "(" + WORD + ")",
                    "=[^" + escaped + "=\\s]*+(?=" + escaped + WORD + "=)", "=(.*)"));
        }
        RESTS = Collections.unmodifiableMap(rests);
        final List<String> styles = new ArrayList<>();
        styles.add(MIXED);
        styles.addAll(Pairs.STYLES);
        STYLES = List.copyOf(styles);
        for (final String style : STYLES) {
            PATTERNS.put(style, Pattern.compile(regex(style)));
            VALUE_PATTERNS.put(style, Pattern.compile(valueRegex(style), Pattern.DOTALL));
        }
    }

    private PairMap() {
        // Static only.
    }

    /// @param style One of [#STYLES].
    /// @return The regex finding the style's pairs (Java's dialect, as Saxon's `;j` flag reads it too): group 1 a
    /// pair's key, group 2 the rest of it, which [#valueRegex(String)] reads the value from.
    public static String regex(final String style) {
        if (MIXED.equals(style)) {
            return mixedRegex(MIXED_STYLES);
        }
        final Rest rest = rest(style);
        return rest.start() + "(" + rest.rest() + ")";
    }

    // The regex reading the styles as alternatives: one key group (words where a key of words may start, else a
    // word: each style's own key, as the rest that follows it tells), then the styles' rests in order.
    static String mixedRegex(final List<String> styles) {
        final List<String> rests = styles.stream().map(each -> rest(MIXED + each).rest()).toList();
        return Pairs.KEY_START + SPACED_KEY + "(" + String.join("|", rests) + ")";
    }

    /// @param style One of [#STYLES].
    /// @return The regex reading a pair's value from its rest (group 2 of [#regex(String)]), with the `s` flag: the
    /// value is its groups' text joined ([#valueReplacement(String)]), only one of which takes part.
    public static String valueRegex(final String style) {
        if (MIXED.equals(style)) {
            return mixedValueRegex(MIXED_STYLES);
        }
        return "^" + rest(style).value() + "\\z";
    }

    // The value regex of the styles as alternatives, each value shape once, in order.
    static String mixedValueRegex(final List<String> styles) {
        final List<String> values = new ArrayList<>();
        for (final String each : styles) {
            final String value = rest(MIXED + each).value();
            if (!values.contains(value)) {
                values.add(value);
            }
        }
        return "^(?:" + String.join("|", values) + ")\\z";
    }

    /// @param style One of [#STYLES].
    /// @return The replacement giving a value from [#valueRegex(String)]: each of its groups, `$1$2...`.
    public static String valueReplacement(final String style) {
        final int groups = VALUE_PATTERNS.get(style).matcher("").groupCount();
        final StringBuilder out = new StringBuilder();
        for (int group = 1; group <= groups; group++) {
            out.append('$').append(group);
        }
        return out.toString();
    }

    /// Reads a text's pairs, as the XSLT reads them ([#function(String, Collection)]), the text read through a
    /// [DeadlineCharSequence] so a tool call's time limit stops it.
    ///
    /// @param text  A text, or null.
    /// @param style One of [#STYLES].
    /// @return Each key read, in the order first read, and its values in text order; empty for null.
    public static Map<String, List<String>> read(final String text, final String style) {
        final Map<String, List<String>> out = new LinkedHashMap<>();
        for (final Found pair : found(text, style)) {
            out.computeIfAbsent(pair.key(), ignored -> new ArrayList<>()).add(pair.value());
        }
        return out;
    }

    /// @param text  A text, or null.
    /// @param style One of [#STYLES].
    /// @return The pairs read, in text order, each with where it is.
    public static List<Found> found(final String text, final String style) {
        final Pattern pattern = PATTERNS.get(style);
        if (pattern == null) {
            throw new IllegalArgumentException("No pairs style " + style);
        }
        final List<Found> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        final Pattern valuePattern = VALUE_PATTERNS.get(style);
        final Matcher pair = pattern.matcher(new DeadlineCharSequence(text));
        while (pair.find()) {
            final String rest = pair.group(2);
            final Matcher value = valuePattern.matcher(rest);
            String read = rest;
            if (value.matches()) {
                final StringBuilder joined = new StringBuilder();
                for (int group = 1; group <= value.groupCount(); group++) {
                    if (value.group(group) != null) {
                        joined.append(value.group(group));
                    }
                }
                read = joined.toString();
            }
            out.add(new Found(pair.group(1), read, pair.start(1), pair.end()));
        }
        return out;
    }

    /// @param style One of [#STYLES].
    /// @param key   A key, as a text writes it.
    /// @return Whether the style reads such a key: a word for `=` (dotted or dashed), up to four words before `: ` or
    /// ` = ` (`Source IP`), a dashed part's word (`Group(s)`).
    public static boolean readsKey(final String style, final String key) {
        final Rest rest = MIXED.equals(style)
                ? rest(MIXED + Pairs.COLON)
                : rest(style);
        return key != null && rest.keys().matcher(key).matches();
    }

    /// @param values     A text's pairs, as [#read(String, String)] reads them.
    /// @param key        A key, as the text writes it.
    /// @param occurrence Which time it is given, from 1.
    /// @return The value the key is given that time, or null where it isn't given that often.
    public static String value(final Map<String, List<String>> values, final String key, final int occurrence) {
        final List<String> given = values.get(key);
        return given == null || given.size() < occurrence
                ? null
                : given.get(occurrence - 1);
    }

    /// The XSLT's function reading a text's pairs into a map, each key to its values in text order: `name(text,
    /// style)`, as [#read(String, String)] reads them.
    ///
    /// @param name   The function's name, with its prefix (`mcp:pairs`).
    /// @param styles The styles it is called with (of [#STYLES]), at least one.
    /// @return The `xsl:function` element.
    public static XmlElement function(final String name, final Collection<String> styles) {
        final XmlElement function = XmlElement.create(XmlTrees.XSL, "function", "name", name, "as", FUNCTION_TYPE);
        function.append(new XmlComment(XsltComments.comment("A text's key/value pairs in one pass, left to right: "
                                                            + "each key to its values in text order. Its regular "
                                                            + "expressions are Java's (the ;j flag), as the tools "
                                                            + "read them")));
        function.addElement(XmlTrees.XSL, "param", "name", "text", "as", "item()*");
        function.addElement(XmlTrees.XSL, "param", "name", "style", "as", "xs:string");
        // Each style's regex finding its pairs, the regex reading a value from a pair's rest, and its replacement:
        // chosen by the style with if (the tools' XPath reader reads no map constructor).
        final StringBuilder chosen = new StringBuilder();
        for (final String style : new LinkedHashSet<>(styles)) {
            chosen.append("if ($style eq ").append(XPathText.literal(style)).append(") then (")
                    .append(XPathText.literal(regex(style))).append(", ").append(XPathText.literal(valueRegex(style)))
                    .append(", ").append(XPathText.literal(valueReplacement(style))).append(") else ");
        }
        chosen.append("()");
        function.addElement(XmlTrees.XSL, "variable", "name", "read", "select", chosen.toString());
        final XmlElement entries = function.addElement(XmlTrees.XSL, "map");
        final XmlElement each = entries.addElement(XmlTrees.XSL, "for-each-group", "select",
                "analyze-string(string($text[1]), $read[1], ';j')/*:match", "group-by", "string(*:group[@nr = 1])");
        each.addElement(XmlTrees.XSL, "map-entry", "key", "current-grouping-key()", "select",
                "for $pair in current-group() return replace(string($pair/*:group[@nr = 2]), $read[2], $read[3], "
                + "'s;j')");
        return function;
    }

    /// @param name  The function's name, with its prefix (`mcp:pairs`).
    /// @param text  The text, an XPath expression.
    /// @param style One of [#STYLES].
    /// @return The call reading the text's pairs into a map.
    public static String call(final String name, final String text, final String style) {
        return name + "(" + text + ", " + XPathText.literal(style) + ")";
    }

    /// @param map        A map of pairs (a variable holding [#call(String, String, String)]'s), as XPath.
    /// @param key        A key, as the text writes it.
    /// @param occurrence Which time it is given, from 1.
    /// @return The value the key is given that time, as XPath: nothing where it isn't given that often.
    public static String lookup(final String map, final String key, final int occurrence) {
        return map + "(" + XPathText.literal(key) + ")[" + occurrence + "]";
    }

    private static Rest rest(final String style) {
        final Rest rest = RESTS.get(style);
        if (rest != null) {
            return rest;
        }
        final Rest plain = RESTS.get(style.startsWith(MIXED)
                ? style.substring(MIXED.length())
                : style);
        if (plain == null) {
            throw new IllegalArgumentException("No pairs style " + style);
        }
        return plain;
    }


    // --------------------------------------------------------------------------------


    /// A pair read from a text.
    ///
    /// @param key   Its key, as the text writes it.
    /// @param value Its value.
    /// @param start Where its key starts.
    /// @param end   Where it ends: its value's end, or after its closing quote or bracket.
    public record Found(String key, String value, int start, int end) {

    }


    // --------------------------------------------------------------------------------


    // A style's pair: where its key starts and the key (group 1), its rest after the key, and the regex reading
    // the value from the rest (group 1, or one of several groups).
    private record Rest(String start, String rest, String value) {

        // The keys it reads: a word, words before `: ` or ` = `, or a dashed part's key.
        private Pattern keys() {
            if (start.endsWith(SPACED_KEY)) {
                return SPACED_KEYS;
            }
            return start.endsWith(DASHED_KEY)
                    ? DASHED_KEYS
                    : WORD_KEYS;
        }
    }
}
