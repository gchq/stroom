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
import stroom.pipeline.reader.Xml10Chars;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/// Text as the build's pipeline reads it: the characters XML 1.0 doesn't allow (control characters other than tab,
/// new line and carriage return) are taken out by Stroom's parser (`CombinedParser`, `InvalidXmlCharFilter`), whatever
/// the source, so a value next to one runs into the next. Where one SEPARATES the fields of a line (in most lines, a
/// steady count per line, fields on either side; seen: an ERP feed's NUL-delimited fields), it is read as a sentinel
/// no value holds, as the FindReplaceFilter the tools advise before the parser (create_pipeline `readers`) writes it,
/// and the rest of the tools read the text so. Elsewhere (noise, or a separator in only some lines: auditd's ENRICHED
/// format puts a group separator, `\x1d`, before its translated fields in some of its lines) they are taken out, as
/// Stroom does; where one stands between fields, a space in its place reads them.
public final class StroomInput {

    /// The Unicode block a sentinel is taken from: Control Pictures, printable, XML 1.0-valid, in the BMP and no
    /// Private Use Area character (U+E001 was blanked on its way through Stroom, seen 2026-12-02).
    static final int PICTURES_START = 0x2400;
    static final int PICTURES_END = 0x243F;
    /// The share of lines that "most lines" means, and of those lines that must agree.
    static final double MOST = 0.8;

    private static final Xml10Chars XML_10 = new Xml10Chars();
    private static final int MOST_NAMED = 5;
    private static final int DELETE = 0x7F;
    private static final int DELETE_PICTURE = 0x2421;
    private static final String NOISE_CLASS = "[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f]";

    private StroomInput() {
        // Static only.
    }

    /// @param text Text.
    /// @return The text as the build's pipeline parses it: each field separator ([#separators]) read as its sentinel,
    /// and the other characters Stroom's parser takes out taken out.
    public static String asParsed(final String text) {
        if (text == null || text.codePoints().allMatch(XML_10::isValidLiteral)) {
            return text;
        }
        final String read = asRead(text);
        final StringBuilder out = new StringBuilder(read.length());
        read.codePoints().filter(XML_10::isValidLiteral).forEach(out::appendCodePoint);
        return out.toString();
    }

    /// @param text Text.
    /// @return The text as the readers the tools advise give it to the parser: each field separator replaced by its
    /// sentinel, nothing else changed (Stroom's parser still takes the other characters out).
    public static String asRead(final String text) {
        if (text == null || text.codePoints().allMatch(XML_10::isValidLiteral)) {
            return text;
        }
        return separators(List.of(text)).applyTo(text);
    }

    /// @param text Text.
    /// @return The text as a Data Splitter reads it: as [#asParsed] reads it, without any carriage return either,
    /// which the Data Splitter's reader (`DS3Reader`) takes out too, wherever it is (seen: a `\r` inside a value,
    /// which Stroom's records didn't hold).
    public static String asSplit(final String text) {
        final String parsed = asParsed(text);
        return parsed == null || parsed.indexOf('\r') < 0
                ? parsed
                : parsed.replace("\r", "");
    }

    /// Tells, by shape, which of the characters Stroom's parser takes out separate fields: in most lines, a steady
    /// count per line, with fields on either side. Each gets a sentinel absent from every text: the Control Picture
    /// of the character first (␀ for NUL, ␟ for US), then the block's others.
    ///
    /// @param texts Sample texts.
    /// @return The separators, those with no free sentinel, and the other characters taken out (noise).
    public static Separators separators(final List<String> texts) {
        final Map<Integer, Integer> removed = new TreeMap<>();
        final List<String> lines = new ArrayList<>();
        for (final String text : texts) {
            if (text == null) {
                continue;
            }
            text.codePoints().filter(c -> !XML_10.isValidLiteral(c)).forEach(c -> removed.merge(c, 1, Integer::sum));
            for (final String line : text.split("\n", -1)) {
                if (line.codePoints().anyMatch(c -> XML_10.isValidLiteral(c) && !Character.isWhitespace(c))) {
                    lines.add(line);
                }
            }
        }
        final List<Separator> found = new ArrayList<>();
        final List<Integer> unresolved = new ArrayList<>();
        final Map<Integer, Integer> noise = new TreeMap<>();
        final Set<Integer> taken = new HashSet<>();
        for (final Map.Entry<Integer, Integer> entry : removed.entrySet()) {
            final int c = entry.getKey();
            final Shape shape = shape(lines, c);
            if (!shape.separates()) {
                noise.put(c, entry.getValue());
                continue;
            }
            final Optional<Integer> sentinel = sentinel(c, texts, taken);
            if (sentinel.isEmpty()) {
                unresolved.add(c);
                continue;
            }
            taken.add(sentinel.get());
            found.add(new Separator(c, entry.getValue(), shape.lines(), shape.perLine(), sentinel.get()));
        }
        return new Separators(List.copyOf(found), List.copyOf(unresolved), noise);
    }

    /// @param texts Sample texts.
    /// @return The readers to pass to create_pipeline (or update_pipeline) for the text's field separators, each a
    /// FindReplaceFilter writing its sentinel; empty when none.
    public static List<Map<String, Object>> readers(final List<String> texts) {
        return separators(texts).readers();
    }

    /// @param texts Sample texts.
    /// @return What Stroom's parser would take out of them, and what to do about it: the readers for the separators,
    /// or a space where noise stands between fields; empty when nothing.
    public static Optional<String> removedNote(final List<String> texts) {
        final Separators separators = separators(texts);
        if (separators.isEmpty()) {
            return Optional.empty();
        }
        final StringBuilder note = new StringBuilder();
        if (!separators.found().isEmpty()) {
            final List<String> each = separators.found().stream()
                    .map(found -> named(found.codePoint()) + " separates the fields of " + found.lines()
                                  + " lines (" + found.perLine() + " a line), read as " + found.shownSentinel()
                                  + ", which no value holds")
                    .toList();
            note.append(String.join("; ", each)).append(". Stroom's parser would take it out and run the fields "
                                                         + "together: create_pipeline readers= (the readers given "
                                                         + "here) puts that FindReplaceFilter before the parser, and "
                                                         + "the rest of this result reads the text as it then reads. Not a space in its place, "
                                                         + "nor the CombinedParser's fixInvalidChars (which takes it "
                                                         + "out too) nor an InvalidXMLCharFilterReader (which makes "
                                                         + "every such character the same \uFFFD): values hold "
                                                         + "spaces, so the fields could not be told apart.");
        }
        if (!separators.unresolved().isEmpty()) {
            note.append(note.isEmpty()
                    ? ""
                    : " ").append(ToolText.list(separators.unresolved().stream().map(StroomInput::named).toList()))
                    .append(" separates fields, but every Control Picture (U+2400-U+243F) is already in the sample, "
                            + "so no sentinel is free: ask the user for a printable character no value holds (not a "
                            + "Private Use Area one), and give it as the FindReplaceFilter's replacement in readers=.");
        }
        if (!separators.noise().isEmpty()) {
            final StringBuilder named = new StringBuilder();
            separators.noise().entrySet().stream().limit(MOST_NAMED).forEach(entry -> named.append(named.isEmpty()
                    ? ""
                    : ", ").append(named(entry.getKey())).append(" x").append(entry.getValue()));
            note.append(note.isEmpty()
                    ? ""
                    : " ").append("The sample also holds characters XML doesn't allow (").append(named)
                    .append("), in too few lines or too unevenly to be its field separator: Stroom's parser takes "
                            + "them out before the Data Splitter reads the text, and so does the dry run. Where one "
                            + "stands between fields (a value would run into the next), a space reads them: "
                            + "create_pipeline readers=[{type: 'FindReplaceFilter', find: '" + NOISE_CLASS + "', "
                            + "regex: true, replacement: ' ', why: ...}], and build the splitter from the sample "
                            + "as it then reads.");
        }
        return Optional.of(note.toString());
    }

    // How a character sits in the text's lines.
    private static Shape shape(final List<String> lines, final int c) {
        final Map<Integer, Integer> counts = new LinkedHashMap<>();
        int holding = 0;
        int flanked = 0;
        for (final String line : lines) {
            final int count = (int) line.codePoints().filter(cp -> cp == c).count();
            if (count == 0) {
                continue;
            }
            holding++;
            counts.merge(count, 1, Integer::sum);
            final String asText = new String(Character.toChars(c));
            final String before = line.substring(0, line.indexOf(asText));
            final String after = line.substring(line.lastIndexOf(asText) + asText.length());
            if (holdsField(before) && holdsField(after)) {
                flanked++;
            }
        }
        if (holding == 0) {
            return new Shape(false, 0, 0);
        }
        int perLine = 0;
        int steady = 0;
        for (final Map.Entry<Integer, Integer> count : counts.entrySet()) {
            if (count.getValue() > steady) {
                steady = count.getValue();
                perLine = count.getKey();
            }
        }
        final boolean separates = holding >= MOST * lines.size()
                                  && steady >= MOST * holding
                                  && flanked >= MOST * holding;
        return new Shape(separates, holding, perLine);
    }

    // Whether text holds a field's character: one XML allows that isn't white space.
    private static boolean holdsField(final String text) {
        return text.codePoints().anyMatch(cp -> XML_10.isValidLiteral(cp) && !Character.isWhitespace(cp));
    }

    // The first free sentinel for a character: its own Control Picture, then the block's others, each absent from
    // every text and not taken by another separator.
    private static Optional<Integer> sentinel(final int c, final List<String> texts, final Set<Integer> taken) {
        final List<Integer> candidates = new ArrayList<>();
        if (c < 0x20) {
            candidates.add(PICTURES_START + c);
        } else if (c == DELETE) {
            candidates.add(DELETE_PICTURE);
        }
        for (int candidate = PICTURES_START; candidate <= PICTURES_END; candidate++) {
            if (Character.isDefined(candidate) && !candidates.contains(candidate)) {
                candidates.add(candidate);
            }
        }
        return candidates.stream()
                .filter(candidate -> !taken.contains(candidate))
                .filter(StroomInput::usable)
                .filter(candidate -> texts.stream().noneMatch(text -> text != null
                                                                       && text.codePoints()
                                                                               .anyMatch(cp -> cp == candidate)))
                .findFirst();
    }

    /// @param c A code point.
    /// @return Whether it may be a sentinel: XML 1.0-valid, printable, in the BMP and no Private Use Area character.
    static boolean usable(final int c) {
        return XML_10.isValidLiteral(c)
               && Character.isBmpCodePoint(c)
               && Character.getType(c) != Character.PRIVATE_USE
               && Character.isDefined(c)
               && !Character.isISOControl(c)
               && !Character.isWhitespace(c);
    }

    /// @param c A code point.
    /// @return It as Java escapes it, e.g. `\u0000`, which a FindReplaceFilter unescapes (its escapeFind and
    /// escapeReplacement are true by default).
    public static String escaped(final int c) {
        return String.format("\\u%04x", c);
    }

    // A character as the notes name it, e.g. \x00.
    private static String named(final int c) {
        return c <= 0xFF
                ? String.format("\\x%02x", c)
                : String.format("U+%04X", c);
    }


    // --------------------------------------------------------------------------------


    /// A character that separates the fields of a text's lines, and the sentinel read in its place.
    ///
    /// @param codePoint The character.
    /// @param count     How many there are.
    /// @param lines     How many lines hold it.
    /// @param perLine   How many a line holds, most often.
    /// @param sentinel  The sentinel read in its place.
    public record Separator(int codePoint, int count, int lines, int perLine, int sentinel) {

        /// @return The sentinel as shown to people: the character and its code point, e.g. `␀ (U+2400)`.
        public String shownSentinel() {
            return new String(Character.toChars(sentinel)) + String.format(" (U+%04X)", sentinel);
        }

        /// @return The FindReplaceFilter reader writing the sentinel in its place, as create_pipeline takes it.
        public Map<String, Object> reader() {
            final Map<String, Object> reader = new LinkedHashMap<>();
            reader.put("type", "FindReplaceFilter");
            reader.put("find", escaped(codePoint));
            reader.put("replacement", escaped(sentinel));
            reader.put("why", named(codePoint) + " separates the fields; Stroom's parser would take it out, so it is "
                              + "read as " + shownSentinel() + ", which no value holds");
            return reader;
        }
    }

    /// The characters Stroom's parser takes out of a text, by what they do.
    ///
    /// @param found      Those that separate fields, each with its sentinel.
    /// @param unresolved Those that separate fields with no free sentinel.
    /// @param noise      The others (in too few lines, or too unevenly), with how many of each.
    public record Separators(List<Separator> found, List<Integer> unresolved, Map<Integer, Integer> noise) {

        /// @return True if the text holds nothing Stroom's parser takes out.
        public boolean isEmpty() {
            return found.isEmpty() && unresolved.isEmpty() && noise.isEmpty();
        }

        /// @param text Text.
        /// @return It with each separator replaced by its sentinel.
        public String applyTo(final String text) {
            if (text == null || found.isEmpty()) {
                return text;
            }
            final Map<Integer, Integer> swaps = new LinkedHashMap<>();
            found.forEach(separator -> swaps.put(separator.codePoint(), separator.sentinel()));
            final StringBuilder out = new StringBuilder(text.length());
            text.codePoints().forEach(c -> out.appendCodePoint(swaps.getOrDefault(c, c)));
            return out.toString();
        }

        /// @return The readers for the separators, each a FindReplaceFilter writing its sentinel.
        public List<Map<String, Object>> readers() {
            return found.stream().map(Separator::reader).toList();
        }
    }

    // How a character sits in a text's lines.
    private record Shape(boolean separates, int lines, int perLine) {

    }
}
