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
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;

/// Text as the build's pipeline reads it: the characters XML 1.0 doesn't allow (control characters other than tab,
/// new line and carriage return) are taken out by Stroom's parser (`CombinedParser`, `InvalidXmlCharFilter`), whatever
/// the source, so a value next to one runs into the next. Where one SEPARATES the fields of a line (in most lines, a
/// steady count per line, fields on either side; seen: an ERP feed's NUL-delimited fields), it is read as a sentinel
/// no value holds, as the FindReplaceFilter the tools advise before the parser (create_pipeline `readers`) writes it,
/// and the rest of the tools read the text so. Elsewhere (noise, or a separator in only some lines: auditd's ENRICHED
/// format puts a group separator, `\x1d`, before its translated fields in some of its lines) they are taken out, as
/// Stroom does; where one stands between fields, a space in its place reads them.
///
/// Within a build, one sentinel serves every text ([#within]): the one the build recorded for the separator, else
/// the first chosen in the work in hand, as the pipeline's one reader writes it for every stream; and it is read so in
/// every text that holds the separator, however short ([#together] judges texts read as one sample over all their
/// lines).
public final class StroomInput {

    /// The Unicode block a sentinel is taken from: Control Pictures, printable, XML 1.0-valid, in the BMP and no
    /// Private Use Area character (U+E001 was blanked on its way through Stroom, seen 2026-12-02).
    static final int PICTURES_START = 0x2400;
    static final int PICTURES_END = 0x243F;
    /// The share of lines that "most lines" means, and of those lines that must agree.
    static final double MOST = 0.8;

    private static final Xml10Chars XML_10 = new Xml10Chars();
    private static final int MOST_NAMED = 5;
    // The records the profile confirming a separator reads.
    private static final int CONFIRMING_RECORDS = 50;
    private static final int KNOWN_MAX = 8;
    // The last texts' separators, as the tools read one sample many times (asParsed); keyed by the texts and the
    // sentinels in force.
    private static final Map<Known, Separators> KNOWN = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(final Map.Entry<Known, Separators> eldest) {
            return size() > KNOWN_MAX;
        }
    };
    // The sentinels in force for the work in hand on this thread (a tool's call for a build), if any.
    private static final ThreadLocal<Sentinels> IN_FORCE = new ThreadLocal<>();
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

    /// @return The sentinels in force for the work in hand on this thread, or null: to put in force for work it hands
    /// to another thread ([#within]).
    public static Sentinels inForce() {
        return IN_FORCE.get();
    }

    /// Does work with sentinels in force: every text read in it reads a separator as the sentinel they hold for it,
    /// and a separator they hold none for is read as the first sentinel chosen for it in the work, which they then
    /// hold ([Sentinels#chosen]). A text whose values hold a sentinel in force still reads as it (said by
    /// [#sentinelsInValues]): a new one would need the pipeline's reader and the Data Splitter changed together.
    ///
    /// @param sentinels The sentinels in force (a build's, as it recorded them).
    /// @param work      The work.
    /// @param <T>       The type of the result.
    /// @return The work's result.
    public static <T> T within(final Sentinels sentinels, final Supplier<T> work) {
        final Sentinels before = IN_FORCE.get();
        IN_FORCE.set(sentinels);
        try {
            return work.get();
        } finally {
            if (before == null) {
                IN_FORCE.remove();
            } else {
                IN_FORCE.set(before);
            }
        }
    }

    /// Does work reading texts as one sample: which characters separate fields is judged over all their lines
    /// together, not text by text, so a text too short to tell on its own (a part of one record) reads its separators
    /// as the rest do, as the pipeline's one reader writes the sentinel for every stream. Within sentinels in force
    /// ([#within]), those serve; else the work has its own.
    ///
    /// @param texts The texts the work reads.
    /// @param work  The work.
    /// @param <T>   The type of the result.
    /// @return The work's result.
    public static <T> T together(final List<String> texts, final Supplier<T> work) {
        final Sentinels sentinels = IN_FORCE.get() == null
                ? new Sentinels(Map.of())
                : IN_FORCE.get();
        return within(sentinels, () -> {
            separators(texts);
            return work.get();
        });
    }

    /// Tells, by shape, which of the characters Stroom's parser takes out separate fields: in most lines, a steady
    /// count per line, with fields on either side. Each gets a sentinel absent from every text: the Control Picture
    /// of the character first (␀ for NUL, ␟ for US), then the block's others; within sentinels in force ([#within]),
    /// the one they hold for it.
    ///
    /// @param texts Sample texts.
    /// @return The separators, those with no free sentinel, and the other characters taken out (noise).
    public static Separators separators(final List<String> texts) {
        final Sentinels sentinels = IN_FORCE.get();
        final Map<Integer, Integer> pinned = sentinels == null
                ? Map.of()
                : sentinels.inForce();
        final Known key = new Known(texts, pinned);
        Separators found;
        synchronized (KNOWN) {
            found = KNOWN.get(key);
        }
        if (found == null) {
            found = findSeparators(texts, pinned);
            synchronized (KNOWN) {
                KNOWN.put(new Known(new ArrayList<>(texts), pinned), found);
            }
        }
        if (sentinels != null) {
            found.found().forEach(separator -> sentinels.choose(separator.codePoint(), separator.sentinel()));
        }
        return found;
    }

    /// @param named Texts, by name (e.g. `stream 7`).
    /// @return A warning for each text whose values hold the sentinel in force for one of its separators
    /// ([#within]), naming the text; none outside sentinels in force.
    public static List<String> sentinelsInValues(final Map<String, String> named) {
        if (IN_FORCE.get() == null) {
            return List.of();
        }
        final List<String> warnings = new ArrayList<>();
        named.forEach((name, text) -> {
            if (text != null && !text.codePoints().allMatch(XML_10::isValidLiteral)) {
                separators(List.of(text)).found().stream()
                        .filter(Separator::inValues)
                        .forEach(separator -> warnings.add(name + ": its values hold " + separator.shownSentinel()
                                                           + ", the sentinel this build reads "
                                                           + named(separator.codePoint()) + " as, so where one does "
                                                           + "the fields can't be told apart. The sentinel is kept: "
                                                           + "ask the user. A new one would need the pipeline's "
                                                           + "FindReplaceFilter reader and the Data Splitter changed "
                                                           + "together."));
            }
        });
        return warnings;
    }

    // As separators, worked out, with the sentinels in force for some separators.
    private static Separators findSeparators(final List<String> texts, final Map<Integer, Integer> pinned) {
        final Map<Integer, Integer> removed = new TreeMap<>();
        final List<String> lines = new ArrayList<>();
        for (final String text : texts) {
            if (text == null) {
                continue;
            }
            text.codePoints().filter(c -> !XML_10.isValidLiteral(c)).forEach(c -> removed.merge(c, 1, Integer::sum));
            lines.addAll(linesOf(List.of(text)));
        }
        final List<Separator> found = new ArrayList<>();
        final List<Integer> unresolved = new ArrayList<>();
        final Map<Integer, Integer> noise = new TreeMap<>();
        // A sentinel in force for one separator is never chosen for another.
        final Set<Integer> taken = new HashSet<>(pinned.values());
        for (final Map.Entry<Integer, Integer> entry : removed.entrySet()) {
            final int c = entry.getKey();
            final Integer inForce = pinned.get(c);
            if (inForce != null) {
                // The pipeline's reader writes the sentinel for every one, whatever this text's shape: a part of a
                // record or two can't show a separator on its own (seen 2026-12-04: its fields ran together). Kept
                // even where the values hold it: said, not changed.
                final Shape shape = shape(lines, c);
                found.add(new Separator(c, entry.getValue(), shape.lines(), shape.perLine(), inForce,
                        holds(texts, inForce)));
                continue;
            }
            final Optional<Integer> sentinel = sentinel(c, texts, taken);
            Shape shape = shape(lines, c);
            // Confirmed by the profile: read with the sentinel in its place, the text is delimited by it. A
            // character inside values (a backspace in a key=value message, an ANSI colour code) leaves the lines'
            // own structure as it was.
            if (!shape.separates() || !delimits(texts, c, sentinel.orElseGet(() -> absent(texts)))) {
                // Else a separator of the parts that hold it, each of them alone, the rest holding none: a feed's
                // parts in different envelopes (decided 2026-12-04: a format per source type), its NUL-separated
                // lines in under the most of all the lines read beside its JSON lines.
                final Optional<Shape> ofParts = separatesItsParts(texts, c, sentinel.orElseGet(() -> absent(texts)));
                if (ofParts.isEmpty()) {
                    noise.put(c, entry.getValue());
                    continue;
                }
                shape = ofParts.get();
            }
            if (sentinel.isEmpty()) {
                unresolved.add(c);
                continue;
            }
            taken.add(sentinel.get());
            found.add(new Separator(c, entry.getValue(), shape.lines(), shape.perLine(), sentinel.get(), false));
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
                                  + (found.inValues()
                                          ? ", the build's sentinel for it, though values here hold it too: "
                                            + "kept, not changed, so ask the user"
                                          : ", which no value holds"))
                    .toList();
            note.append(String.join("; ", each)).append(". Stroom's parser would take it out and run the fields "
                                                         + "together: create_pipeline readers= (the readers given "
                                                         + "here) puts that FindReplaceFilter before the parser, and "
                                                         + "the rest of this result reads the text as it then reads. "
                                                         + "Not a space in its place, "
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
                            + "regex: true, escapeFind: false, replacement: ' ', why: ...}] (escapeFind false: "
                            + "with it true, Stroom unescapes the regex first and \\x00 becomes x00), and build "
                            + "the splitter from the sample as it then reads.");
        }
        return Optional.of(note.toString());
    }

    // Whether the character is what tells the fields apart: read with it as the sentinel (the other characters
    // Stroom takes out taken out), the texts profile as delimited by the sentinel, and read as Stroom reads them
    // (all taken out) they have no structure of their own, or fewer columns. A character inside values (a backspace
    // in a key=value message, ANSI colour codes) leaves the lines key=value either way. The texts profiled hold no
    // character Stroom takes out, so the profile reads them as they are.
    private static boolean delimits(final List<String> texts, final int c, final int sentinel) {
        try {
            final Map<String, Object> withSentinel = SampleProfiler.profile(read(texts, c, sentinel),
                    CONFIRMING_RECORDS);
            if (!new String(Character.toChars(sentinel)).equals(withSentinel.get("delimiter"))) {
                return false;
            }
            final Map<String, Object> asStroom = SampleProfiler.profile(read(texts, c, -1), CONFIRMING_RECORDS);
            final Object format = asStroom.get("format");
            if (SampleProfiler.UNKNOWN_TEXT.equals(format) || SampleProfiler.MULTI_LINE.equals(format)) {
                return true;
            }
            return SampleProfiler.DELIMITED.equals(format)
                   && columns(asStroom) < columns(withSentinel);
        } catch (final RuntimeException e) {
            return false;
        }
    }

    // The character's shape over the texts that hold it, where some hold none and each that does is delimited by it
    // alone; empty otherwise.
    private static Optional<Shape> separatesItsParts(final List<String> texts, final int c, final int sentinel) {
        final List<String> holding = texts.stream()
                .filter(text -> text != null && text.codePoints().anyMatch(cp -> cp == c))
                .toList();
        if (holding.isEmpty() || holding.size() == texts.stream().filter(Objects::nonNull).count()) {
            return Optional.empty();
        }
        for (final String text : holding) {
            if (!shape(linesOf(List.of(text)), c).separates() || !delimits(List.of(text), c, sentinel)) {
                return Optional.empty();
            }
        }
        return Optional.of(shape(linesOf(holding), c));
    }

    // The texts' lines that hold a character of a field.
    private static List<String> linesOf(final List<String> texts) {
        final List<String> lines = new ArrayList<>();
        for (final String text : texts) {
            for (final String line : text.split("\n", -1)) {
                if (line.codePoints().anyMatch(c -> XML_10.isValidLiteral(c) && !Character.isWhitespace(c))) {
                    lines.add(line);
                }
            }
        }
        return lines;
    }

    // The texts with the character replaced (by nothing, for -1) and the others Stroom takes out taken out.
    private static String read(final List<String> texts, final int c, final int replacement) {
        final StringBuilder read = new StringBuilder();
        for (final String text : texts) {
            if (text == null) {
                continue;
            }
            text.codePoints().forEach(cp -> {
                if (cp == c) {
                    if (replacement >= 0) {
                        read.appendCodePoint(replacement);
                    }
                } else if (XML_10.isValidLiteral(cp)) {
                    read.appendCodePoint(cp);
                }
            });
            read.append('\n');
        }
        return read.toString();
    }

    private static int columns(final Map<String, Object> profile) {
        return profile.get("columns") instanceof final List<?> columns
                ? columns.size()
                : 0;
    }

    // Whether any text holds the character.
    private static boolean holds(final List<String> texts, final int c) {
        return texts.stream().anyMatch(text -> text != null && text.codePoints().anyMatch(cp -> cp == c));
    }

    // A character no text holds, past the Control Pictures, to confirm a separator by when no sentinel is free.
    private static int absent(final List<String> texts) {
        for (int candidate = PICTURES_END + 1; ; candidate++) {
            final int c = candidate;
            if (usable(c) && texts.stream().noneMatch(text -> text != null && text.indexOf(c) >= 0)) {
                return c;
            }
        }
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
    /// @return It as Java escapes it, e.g. `\\u0000`, which a FindReplaceFilter unescapes (its escapeFind and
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
    /// @param inValues  Whether the text's values hold the sentinel too: only ever a sentinel in force
    ///                  ([StroomInput#within]), which is kept rather than changed.
    public record Separator(int codePoint, int count, int lines, int perLine, int sentinel, boolean inValues) {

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
                              + "read as " + shownSentinel() + (inValues
                    ? ", the build's sentinel for it"
                    : ", which no value holds"));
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

    /// The sentinels in force for some work ([StroomInput#within]): those a build recorded for its separators, and
    /// those first chosen in the work for the others.
    public static final class Sentinels {

        private final Map<Integer, Integer> recorded;
        private final Map<Integer, Integer> chosen = new LinkedHashMap<>();

        /// @param recorded The sentinels recorded, by the separator each is read in place of.
        public Sentinels(final Map<Integer, Integer> recorded) {
            this.recorded = Map.copyOf(recorded);
        }

        /// @return The sentinels first chosen in the work, by separator, in the order chosen: those to record.
        public synchronized Map<Integer, Integer> chosen() {
            return new LinkedHashMap<>(chosen);
        }

        /// @return The sentinels in force, recorded and chosen, by separator.
        public synchronized Map<Integer, Integer> held() {
            return inForce();
        }

        /// The sentinels in force now, as recorded ones, for work on another thread that must read texts as they
        /// would be read here now: what it chooses is in its own [#chosen()], for this work to [#adopt] if it may.
        ///
        /// @return A copy holding the sentinels in force, none chosen.
        public synchronized Sentinels snapshot() {
            return new Sentinels(inForce());
        }

        /// Keeps sentinels chosen in other work (a [#snapshot()]'s), each unless one is in force for its separator.
        ///
        /// @param chosen The sentinels chosen, by separator, in the order chosen.
        public synchronized void adopt(final Map<Integer, Integer> chosen) {
            chosen.forEach(this::choose);
        }

        // Those recorded and those chosen, by separator.
        private synchronized Map<Integer, Integer> inForce() {
            final Map<Integer, Integer> all = new TreeMap<>(recorded);
            all.putAll(chosen);
            return Map.copyOf(all);
        }

        // A separator's sentinel, kept if it has none in force.
        private synchronized void choose(final int separator, final int sentinel) {
            if (!recorded.containsKey(separator)) {
                chosen.putIfAbsent(separator, sentinel);
            }
        }
    }

    // How a character sits in a text's lines.
    private record Shape(boolean separates, int lines, int perLine) {

    }

    // The key of a text's separators: the texts, and the sentinels in force.
    private record Known(List<String> texts, Map<Integer, Integer> inForce) {

    }
}
