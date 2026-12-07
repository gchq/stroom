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

package stroom.query.api;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/// The literals of StroomQL that the value of a term is saved as, as `'text'`, `10`, `2024-01-01T00:00:00Z`, `1h`,
/// `now() - 1d`, or a list of them in brackets, as `('a', 'b')` for `in`. This only splits and unquotes them, for
/// what reads the value as plain text, in the browser as well as on the server; the grammar of StroomQL reads them.
public final class StroomQLLiterals {

    private static final String TRIPLE_QUOTE = "\"\"\"";

    private StroomQLLiterals() {
        // Utility class.
    }

    /// Writes text as a literal, in single quotes.
    ///
    /// @param text The text.
    /// @return The literal.
    public static String quote(final String text) {
        final StringBuilder sb = new StringBuilder("'");
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '\'' -> sb.append("\\'");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.append('\'').toString();
    }

    /// Writes values as a list, in brackets, as `('a', 'b')`.
    ///
    /// @param literals The literals of the values.
    /// @return The list.
    public static String list(final List<String> literals) {
        return "(" + String.join(", ", literals) + ")";
    }

    /// Gives the values of a literal: each of a list, or the one value.
    ///
    /// @param literal The literal.
    /// @return The literals of the values.
    public static List<String> values(final String literal) {
        final String trimmed = literal.trim();
        if (!trimmed.startsWith("(") || !trimmed.endsWith(")")) {
            return List.of(trimmed);
        }
        final List<String> values = new ArrayList<>();
        final String inner = trimmed.substring(1, trimmed.length() - 1);
        int depth = 0;
        char quote = 0;
        int start = 0;
        for (int i = 0; i < inner.length(); i++) {
            final char c = inner.charAt(i);
            if (quote != 0) {
                if (c == '\\') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (c == ',' && depth == 0) {
                values.add(inner.substring(start, i).trim());
                start = i + 1;
            }
        }
        final String last = inner.substring(start).trim();
        if (!last.isEmpty() || !values.isEmpty()) {
            values.add(last);
        }
        return values;
    }

    /// Whether a literal of one value is text, in quotes.
    ///
    /// @param literal The literal of one value.
    /// @return Whether it is text.
    public static boolean isText(final String literal) {
        final String trimmed = literal.trim();
        return trimmed.length() >= 2
               && (trimmed.charAt(0) == '\'' || trimmed.charAt(0) == '"')
               && trimmed.charAt(trimmed.length() - 1) == trimmed.charAt(0);
    }

    /// Gives a literal with each of its values changed: one value, or each of a list. A value can become more than
    /// one, or none, in which case the literal is a list.
    ///
    /// @param literal The literal.
    /// @param change  Gives the literals that a value, as a literal, becomes.
    /// @return The changed literal.
    public static String mapValues(final String literal, final Function<String, List<String>> change) {
        final String trimmed = literal.trim();
        final boolean isList = trimmed.startsWith("(") && trimmed.endsWith(")");
        final List<String> changed = new ArrayList<>();
        for (final String value : values(trimmed)) {
            changed.addAll(change.apply(value));
        }
        return !isList && changed.size() == 1
                ? changed.get(0)
                : list(changed);
    }

    /// Gives the plain text of a literal: text without its quotes, and anything else as it is written. Text in
    /// triple quotes is as it is written, and an escape that isn't one is kept as it is written.
    ///
    /// @param literal The literal of one value.
    /// @return The plain text.
    public static String text(final String literal) {
        final String trimmed = literal.trim();
        if (trimmed.startsWith(TRIPLE_QUOTE) && trimmed.length() >= 6) {
            // Quotes straight after the closing three are part of the text, as the grammar reads it.
            final int close = trimmed.indexOf(TRIPLE_QUOTE, 3);
            if (close != -1) {
                return trimmed.substring(3, close) + trimmed.substring(close + 3);
            }
        }
        if (trimmed.length() < 2) {
            return trimmed;
        }
        final char first = trimmed.charAt(0);
        if ((first != '\'' && first != '"') || trimmed.charAt(trimmed.length() - 1) != first) {
            return trimmed;
        }
        final StringBuilder sb = new StringBuilder();
        for (int i = 1; i < trimmed.length() - 1; i++) {
            final char c = trimmed.charAt(i);
            if (c == '\\' && i + 1 < trimmed.length() - 1) {
                i++;
                final char escaped = trimmed.charAt(i);
                switch (escaped) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        final int code = hex(trimmed, i + 1, trimmed.length() - 1);
                        if (code == -1) {
                            sb.append('\\').append(escaped);
                        } else {
                            sb.append((char) code);
                            i += 4;
                        }
                    }
                    default -> sb.append(escaped);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    // The value of the four hex digits at a place in text, before an end, or -1 if there aren't four.
    private static int hex(final String text, final int start, final int end) {
        if (start + 4 > end) {
            return -1;
        }
        int code = 0;
        for (int i = start; i < start + 4; i++) {
            final int digit = Character.digit(text.charAt(i), 16);
            if (digit == -1) {
                return -1;
            }
            code = code * 16 + digit;
        }
        return code;
    }
}
