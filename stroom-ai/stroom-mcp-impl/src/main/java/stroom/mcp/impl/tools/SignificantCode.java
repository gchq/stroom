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

package stroom.mcp.impl.tools;

import stroom.util.shared.NullSafe;

/// XSLT and Data Splitter code as it bears on what a pipeline writes: the code with what can't change its output
/// left out, so a save that only adds a comment or re-indents the code is no change ([EventsFreshness]).
///
/// Left out: the XML declaration, comments, the version history comment earlier versions of the tools put in an
/// XSLT ([XsltCode#strip]), whitespace outside the root element, and text between tags that is only whitespace.
/// Kept as written: CDATA sections, processing instructions, a DOCTYPE, every tag with its attributes (a Data
/// Splitter's regex is an attribute, and `<` can't be in an attribute value, so no comment can be either), and any
/// text with something other than whitespace in it.
///
/// Whitespace-only text is kept where it can be output:
///
/// * Inside an element named `text` (an XSLT's `xsl:text`, whose whitespace is output as written).
/// * Anywhere in a document that names `xml:space` (an `xml:space="preserve"` element keeps its whitespace-only
///   text nodes, which an XSLT otherwise strips from a literal result element: the whitespace dropped elsewhere is
///   what XSLT strips from the stylesheet itself).
/// * In a CDATA section.
final class SignificantCode {

    private static final String COMMENT_START = "<!--";
    private static final String COMMENT_END = "-->";
    private static final String CDATA_START = "<![CDATA[";
    private static final String CDATA_END = "]]>";
    private static final String PI_START = "<?";
    private static final String PI_END = "?>";
    private static final String DECLARATION_START = "<?xml";
    private static final String XML_SPACE = "xml:space";
    private static final String TEXT_ELEMENT = "text";

    private SignificantCode() {
        // Static methods only.
    }

    /// @param code An XSLT's or a Data Splitter's code, or null.
    /// @return It with what can't change its output left out (see the class description).
    static String of(final String code) {
        return new Scanner(XsltCode.strip(code)).scan();
    }

    // --------------------------------------------------------------------------------


    // Reads XML code token by token, writing what bears on its output.
    private static final class Scanner {

        private final String code;
        private final boolean keepWhitespace;
        private final StringBuilder out = new StringBuilder();
        // Text since the last tag, comments left out, so text either side of a comment is one text.
        private final StringBuilder text = new StringBuilder();
        private boolean textHasCdata;
        // How many elements named `text` the scan is in.
        private int textDepth;
        private int at;

        private Scanner(final String code) {
            this.code = NullSafe.string(code);
            this.keepWhitespace = this.code.contains(XML_SPACE);
        }

        private String scan() {
            while (at < code.length()) {
                if (code.charAt(at) != '<') {
                    text.append(code.charAt(at));
                    at++;
                } else if (code.startsWith(COMMENT_START, at)) {
                    final int end = code.indexOf(COMMENT_END, at + COMMENT_START.length());
                    if (end < 0) {
                        // Not well formed: kept as written.
                        text.append(code, at, code.length());
                        at = code.length();
                    } else {
                        at = end + COMMENT_END.length();
                    }
                } else if (code.startsWith(CDATA_START, at)) {
                    final int end = endOf(code.indexOf(CDATA_END, at + CDATA_START.length()), CDATA_END);
                    text.append(code, at, end);
                    textHasCdata = true;
                    at = end;
                } else if (code.startsWith(PI_START, at)) {
                    final int end = endOf(code.indexOf(PI_END, at + PI_START.length()), PI_END);
                    final boolean declaration = code.startsWith(DECLARATION_START, at)
                                                && end > at + DECLARATION_START.length()
                                                && Character.isWhitespace(code.charAt(at
                                                                                      + DECLARATION_START.length()));
                    flushText();
                    if (!declaration || !out.isEmpty()) {
                        out.append(code, at, end);
                    }
                    at = end;
                } else if (code.startsWith("<!", at)) {
                    // A DOCTYPE, with any internal subset.
                    final int end = tagEnd(true);
                    flushText();
                    out.append(code, at, end);
                    at = end;
                } else {
                    final int end = tagEnd(false);
                    flushText();
                    final String tag = code.substring(at, end);
                    out.append(tag);
                    countTextElement(tag);
                    at = end;
                }
            }
            flushText();
            return out.toString().strip();
        }

        // The index past a closing marker found at `index`, or the end of the code if there is none.
        private int endOf(final int index, final String marker) {
            return index < 0
                    ? code.length()
                    : index + marker.length();
        }

        // The index past the `>` that ends the tag at `at`, past any `>` in a quoted attribute value (and, for a
        // DOCTYPE, in its internal subset).
        private int tagEnd(final boolean doctype) {
            char quote = 0;
            int brackets = 0;
            for (int i = at + 1; i < code.length(); i++) {
                final char c = code.charAt(i);
                if (quote != 0) {
                    if (c == quote) {
                        quote = 0;
                    }
                } else if (c == '"' || c == '\'') {
                    quote = c;
                } else if (doctype && c == '[') {
                    brackets++;
                } else if (doctype && c == ']') {
                    brackets--;
                } else if (c == '>' && brackets <= 0) {
                    return i + 1;
                }
            }
            return code.length();
        }

        // Keeps count of the elements named `text` the scan is in.
        private void countTextElement(final String tag) {
            final boolean endTag = tag.startsWith("</");
            int start = endTag
                    ? 2
                    : 1;
            int end = start;
            while (end < tag.length() && !Character.isWhitespace(tag.charAt(end)) && tag.charAt(end) != '/'
                   && tag.charAt(end) != '>') {
                end++;
            }
            final String name = tag.substring(start, end);
            final int colon = name.indexOf(':');
            start = colon + 1;
            if (!TEXT_ELEMENT.equals(name.substring(start))) {
                return;
            }
            if (endTag) {
                textDepth = Math.max(0, textDepth - 1);
            } else if (!tag.endsWith("/>")) {
                textDepth++;
            }
        }

        // Writes the text since the last tag, unless it is whitespace that can't be output.
        private void flushText() {
            if (text.isEmpty()) {
                return;
            }
            final boolean droppable = !keepWhitespace && textDepth == 0 && !textHasCdata && text.toString().isBlank();
            if (!droppable) {
                out.append(text);
            }
            text.setLength(0);
            textHasCdata = false;
        }
    }
}
