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

package stroom.ai.impl.tools;

import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The heading of what is shown to the user in the chat ahead of a form (a table, a confirmation's details): always a
/// real Markdown heading at one level ([#LEVEL]), never a bold line or a sentence ending in a colon standing in for
/// one, so every table above a form says what it is for in the same way.
public final class ShownHeadings {

    /// The level of the heading shown content starts with.
    public static final int LEVEL = 3;

    // A Markdown heading line: its hashes, then its text.
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");
    // A line wholly bold, standing in for a heading: its text, without a trailing colon.
    private static final Pattern BOLD_LINE = Pattern.compile("^\\*\\*([^*]+?):?\\*\\*:?$");
    // A sentence ending in a colon, leading in to what follows it: its text, without the colon. Not a list item, a
    // table row, a quote or code.
    private static final Pattern LEAD_IN = Pattern.compile("^([^-*+|>`#\\s][^|]*?)\\s*:$");
    // The longest lead-in taken for a heading.
    private static final int MAX_LEAD_IN = 200;
    // The deepest Markdown heading.
    private static final int MAX_LEVEL = 6;

    private ShownHeadings() {
        // Static only.
    }

    /// @param title    What the content is for, e.g. a form's title `Split user domains`, or null.
    /// @param markdown Content shown above a form.
    /// @return The content starting with a heading at [#LEVEL]: its own heading moved to that level (its other
    /// headings with it, so they stay under it), or its bold first line made that heading, or else the title as that
    /// heading above it (a first line ending in a colon, e.g. `Users' Ids that carry a domain:`, stays as the
    /// sentence it is). Without a title, a first line ending in a colon with a blank line after it is made the
    /// heading, without the colon (otherwise a table shown above a form is headed by a sentence); other content with
    /// no heading of its own as it is.
    public static String headed(final String title, final String markdown) {
        if (NullSafe.isBlankString(markdown)) {
            return markdown;
        }
        final String content = markdown.strip();
        final String first = content.lines().findFirst().orElse("").strip();
        final Matcher heading = HEADING.matcher(first);
        if (heading.matches()) {
            return shifted(content, LEVEL - heading.group(1).length());
        }
        final Matcher bold = BOLD_LINE.matcher(first);
        if (bold.matches()) {
            final String rest = content.substring(content.indexOf('\n') < 0
                    ? content.length()
                    : content.indexOf('\n')).stripLeading();
            return prefix() + bold.group(1).strip() + (rest.isEmpty()
                    ? ""
                    : "\n\n" + shifted(rest, LEVEL + 1 - topLevel(rest)));
        }
        if (NullSafe.isBlankString(title)) {
            return leadInHeaded(content, first);
        }
        return prefix() + title.strip() + "\n\n" + shifted(content, LEVEL + 1 - topLevel(content));
    }

    // The content with its first line, a lead-in ending in a colon followed by a blank line, made the heading; the
    // content as it is where its first line is no such lead-in.
    private static String leadInHeaded(final String content, final String first) {
        final Matcher leadIn = LEAD_IN.matcher(first);
        final int end = content.indexOf('\n');
        final String rest = end < 0
                ? ""
                : content.substring(end + 1);
        if (!leadIn.matches() || first.length() > MAX_LEAD_IN || !(rest.isEmpty() || rest.startsWith("\n")
                                                                     || rest.startsWith("\r\n"))) {
            return content;
        }
        final String body = rest.strip();
        return prefix() + leadIn.group(1).strip() + (body.isEmpty()
                ? ""
                : "\n\n" + shifted(body, LEVEL + 1 - topLevel(body)));
    }

    // The heading's hashes and space, at LEVEL.
    private static String prefix() {
        return "#".repeat(LEVEL) + " ";
    }

    // The level of the content's highest heading outside code blocks, or one below LEVEL where it has none (so no
    // heading is moved).
    private static int topLevel(final String content) {
        int top = LEVEL + 1;
        boolean fenced = false;
        for (final String line : content.lines().toList()) {
            if (line.strip().startsWith("```")) {
                fenced = !fenced;
            } else if (!fenced) {
                final Matcher matcher = HEADING.matcher(line.strip());
                if (matcher.matches()) {
                    top = Math.min(top, matcher.group(1).length());
                }
            }
        }
        return top;
    }

    // The content with each heading outside code blocks moved by the shift given, kept between 1 and 6, and never
    // above LEVEL.
    private static String shifted(final String content, final int shift) {
        if (shift == 0) {
            return content;
        }
        final List<String> out = new ArrayList<>();
        boolean fenced = false;
        for (final String line : content.lines().toList()) {
            if (line.strip().startsWith("```")) {
                fenced = !fenced;
                out.add(line);
                continue;
            }
            final Matcher matcher = HEADING.matcher(line);
            if (fenced || !matcher.matches()) {
                out.add(line);
                continue;
            }
            final int level = Math.clamp(matcher.group(1).length() + shift, LEVEL, MAX_LEVEL);
            out.add("#".repeat(level) + " " + matcher.group(2));
        }
        return String.join("\n", out);
    }
}
