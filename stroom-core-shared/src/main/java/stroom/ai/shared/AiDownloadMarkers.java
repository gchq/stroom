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

package stroom.ai.shared;

import java.util.List;
import java.util.function.Function;

/// The markers Stroom AI's chat shows files offered for download at: `offer_downloads` records an offer of files
/// from the chat's `/outputs/` with its result (the TOOL_RESULT message's `downloads`) and gives the model a short
/// marker, `[downloads:<id>]`, to put on a line of its own in its answer, where the chat shows a card per file with
/// a download button (decided by the user 2026-12-04).
///
/// [#replace] puts something in place of each marker: the chat's cards, or, where Markdown is copied or a chat's
/// history downloaded, a plain list of the files' names ([#asList]). Plain Java with no regular expressions, as it
/// runs in the browser too (GWT).
public final class AiDownloadMarkers {

    /// How a marker starts.
    public static final String PREFIX = "[downloads:";
    /// How a marker ends.
    public static final String SUFFIX = "]";
    /// What a marker whose offer isn't known is shown as.
    public static final String NOT_AVAILABLE = "_(Downloads not available.)_";
    /// The most characters of a marker's id.
    static final int MAX_ID_LENGTH = 64;

    private AiDownloadMarkers() {
        // Static only.
    }

    /// @param id An offer's id: letters, digits, `-` and `_` only.
    /// @return The marker the model puts in its answer to show the offer there.
    public static String marker(final String id) {
        return PREFIX + id + SUFFIX;
    }

    /// @param text An answer's Markdown, or null.
    /// @return True if it may hold a marker.
    public static boolean hasMarker(final String text) {
        return text != null && text.contains(PREFIX);
    }

    /// @param markdown      An answer's Markdown, or null.
    /// @param replacementOf What to put in place of an offer's marker, given its id; null for [#NOT_AVAILABLE].
    /// @return The Markdown with each marker replaced; anything else as it was. A marker the model wrote as code
    /// (`` `[downloads:id]` ``) is replaced, backticks and all.
    public static String replace(final String markdown, final Function<String, String> replacementOf) {
        if (!hasMarker(markdown)) {
            return markdown;
        }
        final StringBuilder sb = new StringBuilder();
        int from = 0;
        int at = markdown.indexOf(PREFIX);
        while (at >= 0) {
            final int idStart = at + PREFIX.length();
            final int idEnd = idEnd(markdown, idStart);
            if (idEnd > idStart && markdown.startsWith(SUFFIX, idEnd)) {
                final String id = markdown.substring(idStart, idEnd);
                int start = at;
                int end = idEnd + SUFFIX.length();
                if (start > 0 && markdown.charAt(start - 1) == '`'
                    && end < markdown.length() && markdown.charAt(end) == '`') {
                    start--;
                    end++;
                }
                final String replacement = replacementOf.apply(id);
                sb.append(markdown, from, start).append(replacement == null
                        ? NOT_AVAILABLE
                        : replacement);
                from = end;
                at = markdown.indexOf(PREFIX, end);
            } else {
                at = markdown.indexOf(PREFIX, idStart);
            }
        }
        return sb.append(markdown.substring(from)).toString();
    }

    /// @param names The names of the files offered, as they download (with their extensions).
    /// @return The offer as plain Markdown text, on lines of its own: a line saying files were offered, then a
    /// bullet per file; or null if there are none.
    public static String asList(final List<String> names) {
        if (names == null || names.isEmpty()) {
            return null;
        }
        final StringBuilder sb = new StringBuilder("\n\nFiles offered for download:\n\n");
        for (final String name : names) {
            sb.append("- ").append(name).append('\n');
        }
        return sb.append('\n').toString();
    }

    // The end of a marker's id: its last letter, digit, '-' or '_', up to the most an id has.
    private static int idEnd(final String text, final int start) {
        int i = start;
        while (i < text.length() && i - start < MAX_ID_LENGTH && isIdChar(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static boolean isIdChar(final char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_';
    }
}
