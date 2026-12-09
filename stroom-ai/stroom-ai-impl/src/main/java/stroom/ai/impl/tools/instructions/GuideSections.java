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

package stroom.ai.impl.tools.instructions;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// A working guide's Markdown text by its sections, so a large guide can be read a section at a time
/// (`get_instructions guide= section=`). A section is its heading and what follows it up to the next heading of the
/// same or a higher level, so it holds the sections below it; the guide's title (a level 1 heading on its first
/// line) is the exception: its section is the guide's introduction, up to the first heading below it, as the whole
/// guide is what reading by sections avoids. Lines in fenced code blocks are never headings.
final class GuideSections {

    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*?)\\s*#*\\s*$");
    private static final Pattern FENCE = Pattern.compile("^\\s*(```|~~~)");
    private static final Pattern HASHES = Pattern.compile("^[#\\s]+");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    private final String text;
    private final List<Section> sections;

    private GuideSections(final String text, final List<Section> sections) {
        this.text = text;
        this.sections = sections;
    }

    /// @param text A guide's text (Markdown).
    /// @return Its sections.
    static GuideSections of(final String text) {
        final List<Heading> headings = headings(text);
        final List<Section> sections = new ArrayList<>();
        for (int i = 0; i < headings.size(); i++) {
            final Heading heading = headings.get(i);
            final boolean title = i == 0 && heading.level() == 1 && heading.start() == 0;
            int end = text.length();
            for (int j = i + 1; j < headings.size(); j++) {
                if (title || headings.get(j).level() <= heading.level()) {
                    end = headings.get(j).start();
                    break;
                }
            }
            sections.add(new Section(heading.level(), heading.title(), heading.start(), end, title));
        }
        return new GuideSections(text, List.copyOf(sections));
    }

    /// @return The sections, in the order they are in the guide.
    List<Section> sections() {
        return sections;
    }

    /// @param section A section, one of [#sections()].
    /// @return Its text: its heading and what follows it, without trailing blank lines.
    String text(final Section section) {
        return text.substring(section.start(), section.end()).stripTrailing();
    }

    /// Finds a section by its heading, as a model writes it: in any case, with or without the heading's `#`s, its
    /// white space collapsed. A heading that is written so is taken first; else the one heading holding what was
    /// given.
    ///
    /// @param given The heading asked for.
    /// @return The sections it names: one, none, or several where it is part of several headings and is none whole.
    List<Section> find(final String given) {
        final String wanted = normalised(given);
        if (wanted.isEmpty()) {
            return List.of();
        }
        final List<Section> exact = sections.stream()
                .filter(section -> normalised(section.title()).equals(wanted))
                .toList();
        if (!exact.isEmpty()) {
            return exact.subList(0, 1);
        }
        return sections.stream()
                .filter(section -> normalised(section.title()).contains(wanted))
                .toList();
    }

    /// @param limit The most characters to give.
    /// @return The guide's introduction and its first section below the title, while together they are no longer
    /// than `limit`; else the introduction alone, if it is; else empty. A guide with no title: what comes before its
    /// first heading and its first section, if no longer than `limit`.
    Optional<String> start(final int limit) {
        if (sections.isEmpty()) {
            return Optional.empty();
        }
        final Section first = sections.getFirst();
        if (!first.guideTitle()) {
            // Any text before the first heading, and the first section.
            final String withFirst = text.substring(0, first.end()).stripTrailing();
            return withFirst.length() <= limit
                    ? Optional.of(withFirst)
                    : Optional.empty();
        }
        final String introduction = text.substring(0, first.end()).stripTrailing();
        if (introduction.length() > limit) {
            return Optional.empty();
        }
        if (sections.size() > 1) {
            final String withFirst = text.substring(0, sections.get(1).end()).stripTrailing();
            if (withFirst.length() <= limit) {
                return Optional.of(withFirst);
            }
        }
        return Optional.of(introduction);
    }

    private static List<Heading> headings(final String text) {
        final List<Heading> headings = new ArrayList<>();
        boolean fenced = false;
        int offset = 0;
        for (final String line : text.split("\n", -1)) {
            if (FENCE.matcher(line).find()) {
                fenced = !fenced;
            } else if (!fenced) {
                final Matcher matcher = HEADING.matcher(line);
                if (matcher.matches() && !matcher.group(2).isEmpty()) {
                    headings.add(new Heading(matcher.group(1).length(), matcher.group(2), offset));
                }
            }
            offset += line.length() + 1;
        }
        return headings;
    }

    private static String normalised(final String heading) {
        final String stripped = HASHES.matcher(heading.strip()).replaceFirst("")
                .replaceAll("^['\"`]+|['\"`]+$", "");
        return SPACES.matcher(stripped.strip()).replaceAll(" ").toLowerCase(Locale.ROOT);
    }

    /// A section of a guide.
    ///
    /// @param level Its heading's level, 1 for `#`.
    /// @param title Its heading, without the `#`s.
    /// @param start Where its heading starts in the guide's text.
    /// @param end   Where it ends: the start of the next heading of the same or a higher level, or the text's end.
    /// @param guideTitle True for the guide's title, whose section is the introduction.
    record Section(int level, String title, int start, int end, boolean guideTitle) {

        /// @return Its length in characters.
        int length() {
            return end - start;
        }
    }

    private record Heading(int level, String title, int start) {

    }
}
