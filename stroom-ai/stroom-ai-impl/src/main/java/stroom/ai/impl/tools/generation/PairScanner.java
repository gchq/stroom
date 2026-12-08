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

import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.workspace.DeadlineCharSequence;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The one reader of the key/value pairs a text writes (decided 2026-12-01, root cause B: some twelve readers
/// disagreed), for the draft, the sample check and the catalogue; each pair it finds is read by one of [Pairs]'
/// regexes, which the generator writes, so what the tools read is what processing reads.
///
/// A text is read as spans: a key (one word; one to four words after the text's start, a separator or a bracket)
/// then `=`, ` = ` or `: `, then its value: quoted (escaped quotes kept in it), `[bracketed]` after a colon, or to its
/// style's end ([Pairs]). Items are parted by white space, `,` `;` `|` `&`, a tab, ` - ` or ` : `; a text whose
/// `key=` pairs are parted by one separator (`a=Nov 20 2026;b=x`) has each value read to it. `[..]`, `(..)`, `{..}`
/// and `<..>` enclose pairs (`[Remote ip = 10.0.0.1]`, `{a=1,b=2}`); an enclosure holding none is a tag
/// (`[TECHSUPPORT]`). A text of two or more parts between spaced dashes, more of them `Key value` than `Key: value`,
/// is read a part a pair (`Context x - User y`), what comes before a spaced colon its header. Markup (`<a href="x">`)
/// and JSON objects are no pairs. A quoted `key=` value holding two or more pairs of its own has them read too
/// ([Pair#nested]).
///
/// Left to the model, the tools saying what is left ([Scan#leftover]): a run-on unquoted value (`msg=a b c` reads
/// `a`), `=>` and `->`, `k:v` with no space, JSON in the middle of words, deeper nesting.
public final class PairScanner {

    // The characters parting items.
    private static final String SEPARATORS = ",;|&";
    private static final String OPENING = "[({<";
    private static final String CLOSING = "])}>";
    // A key read before = (a word, dotted or dashed).
    private static final Pattern WORD = Pattern.compile("[A-Za-z_][A-Za-z0-9_.-]*");
    // A key of one to four words before ': ' or ' = '.
    private static final Pattern WORDS = Pattern.compile("(" + Pairs.WORDS + ")(?=: | = )");
    // A dashed part's key: a word (Group(s)), or two parted by a colon (username:domainname).
    private static final Pattern DASHED_KEY = Pattern.compile("[A-Za-z][A-Za-z0-9_()]*(?::[A-Za-z][A-Za-z0-9_]*)?");
    // A colon after a word and before a space: a `key: value`.
    private static final Pattern COLON_AFTER_WORD = Pattern.compile("[A-Za-z0-9_]: ");
    // A key= in a text (group 1), for which separator parts the text's pairs. Tried only where a run of a key's
    // characters starts, its digits, dots and dashes before the key passed over, and each run taken whole
    // (possessive): otherwise a long run with no = after it (a 250,000-character URL) is scanned to its end from
    // every position in it (lane 2b, 2026-12-02). It finds the keys the plain regex finds.
    private static final Pattern EQUALS_KEY = Pattern.compile(
            "(?<![A-Za-z0-9_.-])[0-9.-]*+([A-Za-z_][A-Za-z0-9_.-]*+)=(?![=>])");
    // The separators a list of pairs is parted by, each value read to it, spaces and all.
    private static final String LIST_SEPARATORS = ";,\t";
    // Pairs joined by & or | with no white space (a query string): values holding no = or white space.
    private static final Map<Character, Pattern> JOINED = Map.of(
            '&', Pattern.compile("[A-Za-z_][A-Za-z0-9_.-]*=[^&=\\s]*(?:&[A-Za-z_][A-Za-z0-9_.-]*=[^&=\\s]*)+"),
            '|', Pattern.compile("[A-Za-z_][A-Za-z0-9_.-]*=[^|=\\s]*(?:\\|[A-Za-z_][A-Za-z0-9_.-]*=[^|=\\s]*)+"));
    // Markup: a start, end or empty element tag.
    private static final Pattern MARKUP = Pattern.compile("</?[A-Za-z_][\\w:.-]*(?:\\s+[^<>]*)?/?>");
    // Two words of letters, one with a small letter: words a person wrote.
    private static final Pattern PROSE = Pattern.compile("(?<![\\w.])[A-Za-z]{2,} [A-Za-z]{2,}(?![\\w.])");
    private static final Pattern LOWER = Pattern.compile("[a-z]");
    // The most bodies compiled; past it each is compiled when used.
    private static final int MAX_BODIES = 5_000;
    private static final Map<String, Pattern> BODIES = new ConcurrentHashMap<>();
    // The fewest pairs a quoted value holds for its pairs to be read too.
    private static final int NESTED_PAIRS = 2;
    // The most pairs read from one text.
    private static final int MAX_PAIRS = 500;

    private final String text;
    // The text as the regexes read it: through the guard, so the chat's Stop and the call's time limit are seen as
    // they read (seen 2026-12-08: regexes over sample values ran deaf to the Stop).
    private final DeadlineCharSequence guarded;
    private final List<Pair> pairs = new ArrayList<>();
    private final BitSet covered = new BitSet();
    private final BitSet structure = new BitSet();

    private PairScanner(final String text) {
        this.text = text;
        this.guarded = new DeadlineCharSequence(text);
    }

    /// @param text A text, or null.
    /// @return Its pairs and what they leave unread.
    public static Scan scan(final String text) {
        final PairScanner scanner = new PairScanner(text == null
                ? ""
                : text);
        scanner.items(0, scanner.text.length(), false);
        return new Scan(scanner.text, List.copyOf(scanner.pairs), scanner.covered, scanner.structure);
    }

    /// @param text  A text.
    /// @param style One of [Pairs#STYLES].
    /// @param key   A key of the text.
    /// @return The value the style's regex reads from the text (its first match anywhere, as the XSLT reads it),
    /// or null where it reads none.
    public static String regexValue(final String text, final String style, final String key) {
        final Matcher matcher = compiled(Pairs.pairRegex(style, key)).matcher(new DeadlineCharSequence(text));
        return matcher.find()
                ? matcher.group(1)
                : null;
    }

    /// @param text       A text.
    /// @param style      One of [Pairs#STYLES].
    /// @param key        A key of the text.
    /// @param occurrence Which time the key is given, from 1.
    /// @return The value [Pairs#occurrenceRegex(String, String, int)] reads from the text, as the XSLT reads it, or
    /// null where it reads none.
    public static String regexValue(final String text, final String style, final String key, final int occurrence) {
        // Seen 2026-12-08: a key given dozens of times whose later times can't be read backtracked here for over an
        // hour, deaf to the chat's Stop; read through the guard, the Stop and the call's time limit end it.
        final Matcher matcher = compiled(Pairs.occurrenceRegex(style, key, occurrence))
                .matcher(new DeadlineCharSequence(text));
        return matcher.find()
                ? matcher.group(1)
                : null;
    }

    // --- reading ---

    // Reads the items between from and to: an enclosure's inside, or the whole text.
    private void items(final int from, final int to, final boolean enclosed) {
        if (dashed(from, to)) {
            dashedParts(from, to);
            return;
        }
        final char separator = separator(from, to);
        int p = from;
        boolean strong = true;
        while (p < to && pairs.size() < MAX_PAIRS) {
            final char c = text.charAt(p);
            if (c == '\t' || c == '?' || SEPARATORS.indexOf(c) >= 0 || spaced(p, '-') || spaced(p, ':')) {
                structure.set(p);
                p++;
                strong = true;
                continue;
            }
            if (Character.isWhitespace(c)) {
                p++;
                continue;
            }
            final int skipped = skipped(p, to);
            if (skipped > p) {
                p = skipped;
                strong = false;
                continue;
            }
            if (OPENING.indexOf(c) >= 0) {
                final int close = closing(p, to);
                if (close > p) {
                    structure.set(p);
                    structure.set(close);
                    items(p + 1, close, true);
                    p = close + 1;
                    strong = true;
                    continue;
                }
            }
            final int joined = joined(p, to);
            if (joined > p) {
                p = joined;
                strong = false;
                continue;
            }
            final Pair pair = pairAt(p, to, strong, separator, enclosed);
            if (pair != null) {
                add(pair);
                p = pair.end();
                // After a closing bracket or quote, a key may be words again ("Action: [Login] By User: x").
                final char last = text.charAt(p - 1);
                strong = CLOSING.indexOf(last) >= 0 || last == '"' || last == '\'';
                continue;
            }
            p = tokenEnd(p, to);
            strong = false;
        }
    }

    // Where markup or a JSON object starting at p ends (neither is read for pairs), else p.
    private int skipped(final int p, final int to) {
        final char c = text.charAt(p);
        if (c == '<') {
            final Matcher tag = MARKUP.matcher(guarded).region(p, to);
            if (tag.lookingAt()) {
                return tag.end();
            }
        }
        if (c == '{') {
            try {
                final ToolJson.Decoded decoded = ToolJson.rawDecode(text, p);
                if (decoded.value() instanceof Map<?, ?> && decoded.end() <= to) {
                    return decoded.end();
                }
            } catch (final RuntimeException e) {
                // Not JSON: braces enclosing pairs, or text.
            }
        }
        return p;
    }

    // Reads the pairs joined by & or | with no white space starting at p (a query string), returning where they end;
    // p where none start there.
    private int joined(final int p, final int to) {
        for (final Map.Entry<Character, Pattern> joining : JOINED.entrySet()) {
            final Matcher run = joining.getValue().matcher(guarded).region(p, to);
            if (run.lookingAt()) {
                int q = p;
                while (q < run.end()) {
                    final Matcher word = WORD.matcher(guarded).region(q, run.end());
                    if (word.lookingAt()) {
                        final Pair pair = read(q, to, word.group(), Pairs.JOINED.get(joining.getKey()), true);
                        if (pair != null) {
                            add(pair);
                            q = pair.end();
                        }
                    }
                    final int next = text.indexOf(joining.getKey(), q);
                    if (next < 0 || next >= run.end()) {
                        break;
                    }
                    structure.set(next);
                    q = next + 1;
                }
                return run.end();
            }
        }
        return p;
    }

    // The pair whose key starts at p, or null.
    private Pair pairAt(final int p, final int to, final boolean strong, final char separator,
                        final boolean enclosed) {
        final Matcher word = WORD.matcher(guarded).region(p, to);
        if (!word.lookingAt()) {
            return null;
        }
        final int w = word.end();
        final String key = word.group();
        final boolean equals = w < to && text.charAt(w) == '='
                               && (w + 1 >= to || (text.charAt(w + 1) != '=' && text.charAt(w + 1) != '>'));
        if (equals) {
            return equalsPair(p, to, key, w + 1, separator, strong || enclosed);
        }
        if (text.startsWith(": ", w)) {
            return valuePair(p, to, key, w + 2, strong || enclosed);
        }
        if (text.startsWith(" = ", w)) {
            return read(p, to, key, Pairs.SPACED_EQUALS, strong || enclosed);
        }
        if (strong) {
            final Matcher words = WORDS.matcher(guarded).region(p, to);
            if (words.lookingAt() && words.group(1).indexOf(' ') > 0) {
                final String multi = words.group(1);
                return text.startsWith(": ", words.end())
                        ? valuePair(p, to, multi, words.end() + 2, true)
                        : read(p, to, multi, Pairs.SPACED_EQUALS, true);
            }
        }
        return null;
    }

    // A key: value, the value bracketed or not.
    private Pair valuePair(final int p, final int to, final String key, final int value, final boolean strong) {
        int v = value;
        while (v < to && text.charAt(v) == ' ') {
            v++;
        }
        return read(p, to, key, v < to && text.charAt(v) == '['
                ? Pairs.BRACKETED
                : Pairs.COLON, strong);
    }

    // A key=value: quoted, a list, or to the text's separator.
    private Pair equalsPair(final int p,
                            final int to,
                            final String key,
                            final int value,
                            final char separator,
                            final boolean strong) {
        if (value < to && (text.charAt(value) == '"' || text.charAt(value) == '\'')) {
            final Pair quoted = read(p, to, key, text.charAt(value) == '"'
                    ? Pairs.QUOTED
                    : Pairs.SINGLE_QUOTED, true);
            if (quoted != null) {
                nested(quoted, value + 1);
                return quoted;
            }
        }
        final Pair plain = read(p, to, key, Pairs.EQUALS, true);
        if (separator != ' ') {
            final Pair separated = read(p, to, key, Pairs.SEPARATED.get(separator), true);
            if (separated != null && (plain == null || !plain.value().equals(separated.value()))) {
                return separated;
            }
        }
        final Pair listed = read(p, to, key, Pairs.LISTED, true);
        if (listed != null && (listed.value().indexOf(',') >= 0 || listed.value().indexOf(';') >= 0)) {
            return listed;
        }
        return plain;
    }

    // The pairs a quoted value holds, where two or more: read too, as the format's nesting.
    private void nested(final Pair quoted, final int from) {
        final int to = from + quoted.value().length();
        final PairScanner inner = new PairScanner(text);
        inner.items(from, to, true);
        if (inner.pairs.stream().filter(Pair::strong).count() >= NESTED_PAIRS) {
            inner.pairs.forEach(pair -> pairs.add(pair.nestedIn(quoted.key())));
        }
    }

    // The pair the style's regex reads where its key starts at p, or null where it reads none.
    private Pair read(final int p, final int to, final String key, final String style, final boolean strong) {
        final Matcher body = compiled(Pairs.bodyRegex(style, key)).matcher(guarded).region(p, to);
        if (!body.lookingAt()) {
            return null;
        }
        int end = body.end(1);
        if (end < to && closes(style, text.charAt(end))) {
            end++;
        }
        final boolean spaced = Pairs.COLON.equals(style) || Pairs.SPACED_EQUALS.equals(style);
        return new Pair(key, body.group(1), style, p, Math.max(end, body.start(1)), strong && (!spaced
                                                                                              || endsItem(end, to)),
                null);
    }

    // Whether an item ends at p: the end, a separator, a closing bracket or quote, a spaced dash or colon, after
    // spaces. A value written with spaces that runs on to the next key is a weak pair's (`SET a = 1 WHERE b = 2`).
    private boolean endsItem(final int p, final int to) {
        int q = p;
        while (q < to && text.charAt(q) == ' ') {
            q++;
        }
        if (q >= to) {
            return true;
        }
        final char c = text.charAt(q);
        return c == '\t' || SEPARATORS.indexOf(c) >= 0 || CLOSING.indexOf(c) >= 0 || OPENING.indexOf(c) >= 0
               || c == '"'
               || ((c == '-' || c == ':') && q > p && q + 1 < to && text.charAt(q + 1) == ' ');
    }

    // Whether the character just after a value is its closing quote or bracket.
    private static boolean closes(final String style, final char c) {
        return switch (style) {
            case Pairs.QUOTED, Pairs.DASHED_QUOTED -> c == '"';
            case Pairs.SINGLE_QUOTED -> c == '\'';
            case Pairs.BRACKETED -> c == ']';
            case Pairs.SPACED_EQUALS, Pairs.COLON, Pairs.DASHED -> c == '"';
            default -> false;
        };
    }

    private void add(final Pair pair) {
        pairs.add(pair);
        covered.set(pair.start(), pair.end());
    }

    // The separator a list of key= pairs between from and to is parted by (; , or a tab), where the list starts the
    // text and that separator parts more of its pairs than white space alone: ' ' otherwise, each value then read
    // to white space.
    private char separator(final int from, final int to) {
        final Matcher key = EQUALS_KEY.matcher(guarded).region(from, to);
        if (!key.find() || !text.substring(from, key.start(1)).isBlank()) {
            return ' ';
        }
        final int[] counts = new int[LIST_SEPARATORS.length()];
        int spaced = 0;
        while (key.find()) {
            int before = key.start(1) - 1;
            while (before >= from && text.charAt(before) == ' ') {
                before--;
            }
            final int at = before < from
                    ? -1
                    : LIST_SEPARATORS.indexOf(text.charAt(before));
            if (at >= 0) {
                counts[at]++;
            } else if (before < key.start(1) - 1) {
                spaced++;
            }
        }
        int most = -1;
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] > spaced && (most < 0 || counts[i] > counts[most])) {
                most = i;
            }
        }
        return most < 0
                ? ' '
                : LIST_SEPARATORS.charAt(most);
    }

    // --- dashed parts ---

    // Whether the text between from and to is parts between spaced dashes: two or more spaced dashes, and more
    // `Key value` parts than `Key: value` ones (a colon-pairs text may hold a dash in a value: Secret Server's
    // "Secret: Firewall - Edge Admin").
    private boolean dashed(final int from, final int to) {
        final List<int[]> parts = dashParts(from, to);
        if (parts.size() < 3) {
            return false;
        }
        int keyValue = 0;
        int colon = 0;
        for (final int[] part : parts) {
            int start = part[0];
            while (start < part[1] && text.charAt(start) == ' ') {
                start++;
            }
            final Matcher key = DASHED_KEY.matcher(guarded).region(start, part[1]);
            if (WORDS.matcher(guarded).region(start, part[1]).lookingAt()) {
                // A colon key's first word is no `Key value` part ("Source IP: 10.0.0.1").
                colon++;
            } else if (key.lookingAt()) {
                if (text.startsWith(": ", key.end())) {
                    colon++;
                } else if (key.end() < part[1] && text.charAt(key.end()) == ' ') {
                    keyValue++;
                }
            }
        }
        // Every `key: ` of the text counts, not only those starting a part (Secret Server's "...; Secret: Firewall -
        // Edge Admin; Secret Id: 10005" is colon pairs, a dash in a value).
        final Matcher colons = COLON_AFTER_WORD.matcher(guarded).region(from, to);
        int allColons = 0;
        while (colons.find()) {
            allColons++;
        }
        return keyValue >= 2 && keyValue > Math.max(colon, allColons);
    }

    // The parts between spaced dashes (and before a spaced colon, the header's), each [start, end): a quote closing
    // at its part's end is the part's, a dash inside it kept.
    private List<int[]> dashParts(final int from, final int to) {
        final List<int[]> parts = new ArrayList<>();
        int spacedDashes = 0;
        int start = from;
        int p = from;
        while (p < to) {
            final char c = text.charAt(p);
            if (c == '"' && (p == from || text.charAt(p - 1) == ' ')) {
                final int close = text.indexOf('"', p + 1);
                if (close > 0 && close < to && endsPart(close + 1, to)) {
                    p = close + 1;
                    continue;
                }
            }
            if (c == '-' && p + 1 < to && text.charAt(p + 1) == ' ' && p > from) {
                final boolean spacedDash = text.charAt(p - 1) == ' ';
                if (spacedDash || dashedKeyAfter(p + 1, to)) {
                    spacedDashes += spacedDash
                            ? 1
                            : 0;
                    parts.add(new int[]{start, p});
                    start = p + 1;
                }
            }
            p++;
        }
        parts.add(new int[]{start, to});
        return spacedDashes >= 2
                ? parts
                : List.of();
    }

    // Whether a part's end follows: white space then a dash and a space, or the end.
    private boolean endsPart(final int p, final int to) {
        int q = p;
        while (q < to && text.charAt(q) == ' ') {
            q++;
        }
        return q >= to || (text.charAt(q) == '-' && q + 1 < to && text.charAt(q + 1) == ' ');
    }

    // Whether a dashed part's key, then a space, follows the spaces at p ("SessionId: 8- User x").
    private boolean dashedKeyAfter(final int p, final int to) {
        int q = p;
        while (q < to && text.charAt(q) == ' ') {
            q++;
        }
        final Matcher key = DASHED_KEY.matcher(guarded).region(q, to);
        return key.lookingAt() && (text.startsWith(" ", key.end()) || text.startsWith(": ", key.end()));
    }

    // Reads each dashed part as a pair, the header before a spaced colon in the first left unread.
    private void dashedParts(final int from, final int to) {
        final List<int[]> parts = dashParts(from, to);
        for (int i = 0; i < parts.size() && pairs.size() < MAX_PAIRS; i++) {
            int start = parts.get(i)[0];
            final int end = parts.get(i)[1];
            if (i == 0) {
                final int header = text.lastIndexOf(" : ", end - 3);
                if (header >= start) {
                    structure.set(header + 1);
                    start = header + 3;
                }
            }
            if (start > from) {
                structure.set(start - 1);
            }
            while (start < end && text.charAt(start) == ' ') {
                start++;
            }
            final Matcher words = WORDS.matcher(guarded).region(start, end);
            final Matcher key = DASHED_KEY.matcher(guarded).region(start, end);
            final String named;
            final int keyEnd;
            if (words.lookingAt() && text.startsWith(": ", words.end())) {
                // A colon key of words ("Source IP: 10.0.0.1"), read to the next dash as the others.
                named = words.group(1);
                keyEnd = words.end();
            } else if (key.lookingAt()) {
                named = key.group();
                keyEnd = key.end();
            } else {
                continue;
            }
            final int after = keyEnd + (text.startsWith(":", keyEnd)
                    ? 1
                    : 0);
            int v = after;
            while (v < end && text.charAt(v) == ' ') {
                v++;
            }
            if (v == after) {
                continue;
            }
            final boolean quoted = v < end && text.charAt(v) == '"' && endsPart(text.indexOf('"', v + 1) + 1, to)
                                   && text.indexOf('"', v + 1) > 0;
            final Pair pair = read(start, to, named, quoted
                    ? Pairs.DASHED_QUOTED
                    : Pairs.DASHED, true);
            if (pair != null) {
                add(pair);
            }
        }
    }

    // --- structure ---

    // Whether a spaced mark (` - `, ` : `) is at p.
    private boolean spaced(final int p, final char mark) {
        return text.charAt(p) == mark && p > 0 && p + 1 < text.length() && text.charAt(p - 1) == ' '
               && text.charAt(p + 1) == ' ';
    }

    // The bracket closing the one opening at p, nested ones of its kind and double-quoted text passed over; -1 if
    // none closes before to.
    private int closing(final int p, final int to) {
        final char open = text.charAt(p);
        final char close = CLOSING.charAt(OPENING.indexOf(open));
        int depth = 0;
        for (int q = p; q < to; q++) {
            final char c = text.charAt(q);
            if (c == '"') {
                final int quote = text.indexOf('"', q + 1);
                if (quote > 0 && quote < to) {
                    q = quote;
                    continue;
                }
            }
            if (c == open) {
                depth++;
            } else if (c == close) {
                depth--;
                if (depth == 0) {
                    return q;
                }
            }
        }
        return -1;
    }

    // Where the word starting at p ends: white space, a separator or a bracket.
    private int tokenEnd(final int p, final int to) {
        int q = p + 1;
        while (q < to) {
            final char c = text.charAt(q);
            if (Character.isWhitespace(c) || c == '?' || ",;|".indexOf(c) >= 0 || OPENING.indexOf(c) >= 0
                || CLOSING.indexOf(c) >= 0) {
                break;
            }
            q++;
        }
        return q;
    }

    private static Pattern compiled(final String regex) {
        final Pattern found = BODIES.get(regex);
        if (found != null) {
            return found;
        }
        final Pattern pattern = Pattern.compile(regex);
        if (BODIES.size() < MAX_BODIES) {
            BODIES.put(regex, pattern);
        }
        return pattern;
    }


    // --------------------------------------------------------------------------------


    /// A pair read from a text.
    ///
    /// @param key    The key, as the text writes it.
    /// @param value  The value, as the style's regex reads it (a quoted value without its quotes, escapes kept).
    /// @param style  The style whose regex reads it ([Pairs#STYLES]).
    /// @param start  Where its key starts.
    /// @param end    Where its value ends (after a closing quote or bracket).
    /// @param strong Whether its shape says it is a pair: written with `=` and no spaces, quoted, bracketed,
    ///               enclosed, dashed, or after the text's start or a separator. A `key: value` or `key = value`
    ///               between words is weak (`SET a = 1 WHERE b = 2`).
    /// @param nested The key of the quoted value holding it, or null.
    public record Pair(String key, String value, String style, int start, int end, boolean strong, String nested) {

        private Pair nestedIn(final String holder) {
            return new Pair(key, value, style, start, end, strong, holder);
        }
    }

    /// The pairs read from a text, and what they leave unread.
    ///
    /// @param text      The text.
    /// @param pairs     Its pairs, in order (a quoted value's own pairs after it).
    /// @param covered   The characters the pairs read: keys, separators and values.
    /// @param structure The separators and brackets parting them.
    public record Scan(String text, List<Pair> pairs, BitSet covered, BitSet structure) {

        /// @return How many of its pairs are strong ([Pair#strong]), its quoted values' own pairs aside.
        public long strongPairs() {
            return pairs.stream().filter(pair -> pair.strong() && pair.nested() == null).count();
        }

        /// @return The share of the text's characters that say something (not white space, separators or brackets)
        /// its pairs read: 1 for a text of pairs alone, or an empty one.
        public double coverage() {
            return coverage(covered);
        }

        /// @param read The characters read (by regexes run over the text, say).
        /// @return The share of the text's characters that say something that are read.
        public double coverage(final BitSet read) {
            int said = 0;
            int readSaid = 0;
            for (int i = 0; i < text.length(); i++) {
                if (says(i)) {
                    said++;
                    if (read.get(i)) {
                        readSaid++;
                    }
                }
            }
            return said == 0
                    ? 1
                    : (double) readSaid / said;
        }

        /// @return The text's parts its pairs leave unread, each trimmed (a tag such as `[TECHSUPPORT]` one part).
        public List<String> leftover() {
            return leftover(covered);
        }

        /// @param read The characters read.
        /// @return The text's parts left unread, each trimmed: runs of characters not read, parted by the
        /// separators and brackets between pairs.
        public List<String> leftover(final BitSet read) {
            final List<String> out = new ArrayList<>();
            int start = -1;
            for (int i = 0; i <= text.length(); i++) {
                final boolean unread = i < text.length() && !read.get(i) && !structure.get(i);
                if (unread && start < 0) {
                    start = i;
                } else if (!unread && start >= 0) {
                    final String part = strip(text.substring(start, i));
                    if (!part.isEmpty()) {
                        out.add(part);
                    }
                    start = -1;
                }
            }
            return out;
        }

        /// @return The leftover parts that are prose ([#isProse]).
        public List<String> prose() {
            return leftover().stream().filter(Scan::isProse).toList();
        }

        /// @param part A part of a text.
        /// @return Whether it reads as words a person wrote: two words of letters together, one with a small letter
        /// (`Session launched`, not `TECHSUPPORT` or `ns_vpn_csg.c:880`).
        public static boolean isProse(final String part) {
            final Matcher words = PROSE.matcher(part);
            while (words.find()) {
                if (LOWER.matcher(words.group()).find()) {
                    return true;
                }
            }
            return false;
        }

        // Whether the character says something: not white space, a separator, a bracket or a quote.
        private boolean says(final int i) {
            final char c = text.charAt(i);
            return !Character.isWhitespace(c) && SEPARATORS.indexOf(c) < 0 && OPENING.indexOf(c) < 0
                   && CLOSING.indexOf(c) < 0 && c != '"' && c != '\'' && c != '=' && c != ':' && c != '-';
        }

        private static String strip(final String part) {
            int start = 0;
            int end = part.length();
            while (start < end && trimmed(part.charAt(start))) {
                start++;
            }
            while (end > start && trimmed(part.charAt(end - 1))) {
                end--;
            }
            return part.substring(start, end);
        }

        private static boolean trimmed(final char c) {
            return Character.isWhitespace(c) || SEPARATORS.indexOf(c) >= 0 || c == '-' || c == ':';
        }
    }
}
