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

package stroom.query.language.filter;

import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.QueryField;
import stroom.query.language.filter.SimpleStringExpressionParser.FieldProvider;
import stroom.util.shared.NullSafe;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The inverse of {@link FilterReader#readQuickFilter}: renders an expression tree in the quick
 * filter surface syntax, so that a tree built in the Advanced Query dialog can be written back
 * into the filter box.
 * <p>
 * Contract, checked by {@code TestQuickFilterPrinter}: for every tree this can print,
 * {@code read(print(tree))} is {@code tree}; and for every text the reader accepts,
 * {@code print(read(text))} is a canonical spelling of {@code text}. Output is deterministic -
 * children in tree order, single spaces, no trailing space - so the history de-duplication sees
 * one spelling.
 * <p>
 * What it cannot print, it refuses to print, naming the reason, rather than emitting text that
 * would read as a different tree: disabled items (the syntax has no way to say "ignore this"),
 * conditions with no match type ({@code IN}, {@code BETWEEN}, the doc-ref and user-ref
 * conditions), and terms on fields the surface does not declare.
 * <p>
 * {@code NOT_EQUALS} prints as {@code !=}, which the reader reads back as {@code NOT(EQUALS)}, and
 * the regular expression that {@code ~abc} is read as prints as {@code ~abc}.
 */
public final class QuickFilterPrinter {

    /**
     * The conditions the surface syntax can spell, by their match type: the reader's own, so the
     * two cannot drift, plus contains, which is a term with none, and the two negated-equals
     * conditions, which are {@code !=} and {@code !==}.
     */
    private static final Map<Condition, String> SIGILS = Stream.of(Condition.values())
            .filter(condition -> FilterReader.matchTypeOf(condition).isPresent()
                                 || condition == Condition.CONTAINS
                                 || condition == Condition.NOT_EQUALS
                                 || condition == Condition.NOT_EQUALS_CASE_SENSITIVE)
            .collect(Collectors.toUnmodifiableMap(c -> c, c -> switch (c) {
                case CONTAINS -> "";
                case NOT_EQUALS -> "!=";
                case NOT_EQUALS_CASE_SENSITIVE -> "!==";
                default -> FilterReader.matchTypeOf(c).orElseThrow();
            }));

    /**
     * The match types the reader itself reads, longest first, as it tries them.
     */
    private static final List<String> PARSER_SIGILS = FilterReader.matchTypes();

    /**
     * Characters that would be read as a match type, negation or escape if a value started with
     * them, so such a value is quoted.
     */
    private static final String LEADING_SPECIALS = "!~\\=^$><?/";

    // The regular expression that `~abc` is read as: each character quoted, with anything between them
    private static final Pattern CHARACTERS_IN_ORDER = Pattern.compile(
            "\\\\Q(.+?)\\\\E(?:\\.\\*\\?\\\\Q(.+?)\\\\E)*");

    private QuickFilterPrinter() {
    }

    /**
     * @param expression    the tree; null or childless prints as the empty string
     * @param fieldProvider the same fields the text will be parsed against
     * @throws QuickFilterPrintException if any part of the tree has no textual form
     */
    public static String print(final ExpressionOperator expression, final FieldProvider fieldProvider) {
        if (expression == null || !expression.hasChildren()) {
            return "";
        }
        checkEnabled(expression);
        final Printer printer = new Printer(fieldProvider);
        // The parser wraps a top-level list of items in an AND, so an AND root prints without
        // brackets; any other root is a single item and prints as itself.
        return expression.op() == Op.AND
                ? printer.children(expression, " ")
                : printer.item(expression);
    }

    /**
     * True if the parser could read this condition back, i.e. it has a sigil or is a default.
     */
    public static boolean isPrintable(final Condition condition) {
        return SIGILS.containsKey(condition);
    }

    private static void checkEnabled(final ExpressionItem item) {
        if (!item.enabled()) {
            throw new QuickFilterPrintException(
                    "A disabled " + describe(item) + " has no filter text form. Delete it or enable it.");
        }
    }

    private static String describe(final ExpressionItem item) {
        return item instanceof final ExpressionTerm term
                ? "term on '" + term.getField() + "'"
                : "operator";
    }


    // --------------------------------------------------------------------------------


    private static final class Printer {

        private final FieldProvider fieldProvider;
        private final List<QueryField> defaultFields;

        Printer(final FieldProvider fieldProvider) {
            this.fieldProvider = fieldProvider;
            this.defaultFields = NullSafe.list(fieldProvider.getDefaultFields());
        }

        String children(final ExpressionOperator operator, final String separator) {
            return operator.getChildren()
                    .stream()
                    .map(child -> {
                        checkEnabled(child);
                        return child instanceof ExpressionOperator
                                ? bracketed((ExpressionOperator) child)
                                : item(child);
                    })
                    .collect(Collectors.joining(separator));
        }

        /**
         * A nested operator. The reader's precedence is {@code not}, then {@code or}, then
         * {@code and} and a space, so rather than reason about it every nested operator is
         * bracketed - except the two shapes that read back as a single item without brackets.
         */
        private String bracketed(final ExpressionOperator operator) {
            final Optional<String> collapsed = collapseDefaultFieldGroup(operator, false);
            if (collapsed.isPresent()) {
                return collapsed.get();
            }
            if (operator.op() == Op.NOT) {
                return item(operator);
            }
            return wrap(item(operator));
        }

        private static String wrap(final String inner) {
            return "(" + inner + ")";
        }

        String item(final ExpressionItem item) {
            checkEnabled(item);
            if (item instanceof final ExpressionTerm term) {
                return term(term, false);
            }
            final ExpressionOperator operator = (ExpressionOperator) item;
            final List<ExpressionItem> children = NullSafe.list(operator.getChildren());
            return switch (operator.op()) {
                case AND -> children(operator, " ");
                case OR -> collapseDefaultFieldGroup(operator, false)
                        .orElseGet(() -> children(operator, " or "));
                case NOT -> {
                    if (children.size() != 1) {
                        throw new QuickFilterPrintException(
                                "A NOT with " + children.size() + " children has no filter text form.");
                    }
                    final ExpressionItem child = children.getFirst();
                    checkEnabled(child);
                    // Fold the negation into the term where the syntax allows it - '!abc',
                    // 'name:!^abc' - and spell it out where it does not.
                    if (child instanceof final ExpressionTerm term) {
                        yield term(term, true);
                    }
                    final ExpressionOperator childOperator = (ExpressionOperator) child;
                    final Optional<String> collapsed = collapseDefaultFieldGroup(childOperator, true);
                    yield collapsed.orElseGet(() -> "not " + wrap(item(childOperator)));
                }
            };
        }

        /**
         * A bare term ORs across the default fields, each with its own default condition - or,
         * when written with a sigil, all with that condition. Recognise that exact shape and
         * print it back as the bare term; anything else is printed as what it is.
         */
        private Optional<String> collapseDefaultFieldGroup(final ExpressionOperator operator,
                                                           final boolean negated) {
            if (operator.op() != Op.OR || defaultFields.size() < 2) {
                return Optional.empty();
            }
            final List<ExpressionItem> children = NullSafe.list(operator.getChildren());
            if (children.size() != defaultFields.size()
                || !children.stream().allMatch(c -> c instanceof ExpressionTerm && c.enabled())) {
                return Optional.empty();
            }
            final List<ExpressionTerm> terms = children.stream().map(ExpressionTerm.class::cast).toList();
            final String value = terms.getFirst().getValue();
            if (value == null || !SIGILS.containsKey(terms.getFirst().getCondition())) {
                // Let the term path refuse it with a reason, rather than quietly printing the
                // bare form, which would read back as the default condition.
                return Optional.empty();
            }
            boolean allDefaultConditions = true;
            boolean allSameCondition = true;
            for (int i = 0; i < terms.size(); i++) {
                final ExpressionTerm term = terms.get(i);
                final QueryField field = defaultFields.get(i);
                if (!sameField(term.getField(), field) || !Objects.equals(term.getValue(), value)) {
                    return Optional.empty();
                }
                allDefaultConditions &= term.getCondition() == defaultCondition(field);
                allSameCondition &= term.getCondition() == terms.getFirst().getCondition();
            }
            if (allDefaultConditions) {
                return Optional.of(bare(null, negated, value));
            }
            if (allSameCondition) {
                return Optional.of(bare(sigil(terms.getFirst()), negated, value));
            }
            return Optional.empty();
        }

        private String term(final ExpressionTerm term, final boolean negated) {
            final String fieldName = term.getField();
            if (NullSafe.isBlankString(fieldName)) {
                throw new QuickFilterPrintException("A term with no field has no filter text form.");
            }
            final Condition condition = term.getCondition();
            if (condition == null) {
                throw new QuickFilterPrintException(
                        "The term on '" + fieldName + "' has no condition.");
            }
            if (!SIGILS.containsKey(condition)) {
                throw new QuickFilterPrintException("'" + condition.getDisplayValue()
                                                    + "' on '" + fieldName
                                                    + "' cannot be written as filter text.");
            }
            if (term.getValue() == null) {
                throw new QuickFilterPrintException(
                        "The term on '" + fieldName + "' has no value.");
            }

            // A term on the sole default field prints bare, as the user would type it; every
            // other term needs its qualifier.
            final boolean isBare = defaultFields.size() == 1 && sameField(fieldName, defaultFields.getFirst());
            final QueryField field = isBare
                    ? defaultFields.getFirst()
                    : fieldProvider.getQualifiedField(fieldName)
                            .orElseThrow(() -> new QuickFilterPrintException(
                                    defaultFields.stream().anyMatch(f -> sameField(fieldName, f))
                                            ? "'" + fieldName + "' is a default field here but has no "
                                              + "qualifier, so a term on it alone cannot be written."
                                            : "This filter has no field '" + fieldName + "'."));
            final String qualifier = isBare
                    ? ""
                    : field.getFldName() + ":";
            final Optional<String> inOrder = condition == Condition.MATCHES_REGEX
                    ? charactersInOrder(term.getValue())
                    : Optional.empty();
            if (inOrder.isPresent()) {
                return qualifier + prefix("~", negated) + value(inOrder.get(), "~", !isBare);
            }
            final String sigil = condition == defaultCondition(field)
                    ? null
                    : sigil(term);

            // A negation can't be folded into a '!=' match type, so it is spelled out.
            if (negated && sigil != null && sigil.startsWith("!")) {
                return "not " + qualifier + prefix(sigil, false) + value(term.getValue(), sigil, !isBare);
            }
            return qualifier + prefix(sigil, negated) + value(term.getValue(), sigil, !isBare);
        }

        // The characters of a regular expression that `~` was read as, or empty where it is any other
        private static Optional<String> charactersInOrder(final String regex) {
            if (!CHARACTERS_IN_ORDER.matcher(regex).matches()) {
                return Optional.empty();
            }
            final StringBuilder sb = new StringBuilder();
            for (final String part : regex.split("\\.\\*\\?", -1)) {
                final String character = part.substring(2, part.length() - 2);
                if (character.codePointCount(0, character.length()) != 1) {
                    return Optional.empty();
                }
                sb.append(character);
            }
            return Optional.of(sb.toString());
        }

        private String bare(final String sigil, final boolean negated, final String value) {
            final Optional<String> inOrder = "/".equals(sigil)
                    ? charactersInOrder(value)
                    : Optional.empty();
            if (inOrder.isPresent()) {
                return prefix("~", negated) + value(inOrder.get(), "~", false);
            }
            // As term(): '!' cannot be folded onto a '!=' match type.
            if (negated && sigil != null && sigil.startsWith("!")) {
                return "not " + prefix(sigil, false) + value(value, sigil, false);
            }
            return prefix(sigil, negated) + value(value, sigil, false);
        }

        private static String prefix(final String sigil, final boolean negated) {
            return (negated
                    ? "!"
                    : "") + (sigil == null
                    ? ""
                    : sigil);
        }

        /**
         * Quote the value wherever the reader would otherwise read part of it as structure, and
         * put {@code \\} before what the reader would otherwise read as an escape. A regular
         * expression is read as it is typed, so has its own escapes, and the value of {@code =}
         * keeps {@code \\} before a wildcard or another {@code \\}.
         */
        private String value(final String value, final String sigil, final boolean qualified) {
            final String matchType = stripNot(sigil);
            final boolean regex = "/".equals(matchType) || "=/".equals(matchType);
            final boolean wildcards = "=".equals(matchType) || "==".equals(matchType);
            final String escaped;
            if (regex) {
                escaped = value;
            } else if (wildcards) {
                escaped = escapeWildcards(value);
            } else {
                escaped = value.replace("\\", "\\\\");
            }
            if (!needsQuoting(value, escaped, sigil, qualified)) {
                return escaped;
            }
            if (regex) {
                // A regular expression is as typed in quotes too, so is put in a quote that it hasn't
                final char quote = value.indexOf('"') < 0
                        ? '"'
                        : '\'';
                if (value.indexOf(quote) >= 0) {
                    throw new QuickFilterPrintException("The regular expression '" + value + "' has both quotes "
                                                        + "and a space, so has no filter text form. Write the "
                                                        + "space as \\s.");
                }
                return quote + value + quote;
            }
            return "\"" + escaped.replace("\"", "\\\"") + "\"";
        }

        // A value of equals as it is typed: `\` before a wildcard or another `\` is kept, as the reader keeps
        // it, and any other `\` is written as `\\`, which equals reads as one
        private static String escapeWildcards(final String value) {
            final StringBuilder sb = new StringBuilder(value.length());
            for (int i = 0; i < value.length(); i++) {
                final char c = value.charAt(i);
                if (c == '\\' && i + 1 < value.length() && "*?\\".indexOf(value.charAt(i + 1)) >= 0) {
                    sb.append(c).append(value.charAt(++i));
                } else if (c == '\\') {
                    sb.append("\\\\");
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }

        private static String stripNot(final String sigil) {
            if (sigil == null) {
                return "";
            }
            return sigil.startsWith("!")
                    ? sigil.substring(1)
                    : sigil;
        }

        private boolean needsQuoting(final String value,
                                     final String escaped,
                                     final String sigil,
                                     final boolean qualified) {
            if (value.isEmpty()) {
                return true;
            }
            for (final char c : value.toCharArray()) {
                if (Character.isWhitespace(c)) {
                    return true;
                }
            }
            // A quote is only read as one at the start of a value
            if (value.charAt(0) == '"' || value.charAt(0) == '\'') {
                return true;
            }
            // Brackets after a term's first character are part of it where they close as many as
            // they open, in the text as it is written, and a term that starts with one is a group.
            if (!balanced(escaped) || (sigil == null && !qualified && value.charAt(0) == '(')) {
                return true;
            }
            if (sigil == null) {
                // Nothing precedes the value, so a leading special would be read as structure.
                if (LEADING_SPECIALS.indexOf(value.charAt(0)) >= 0) {
                    return true;
                }
            } else {
                // The parser takes the longest sigil the text starts with; if the value's first
                // characters extend ours into a longer one ('=' + '=abc' reads as '=='), quote.
                // A leading '!' is stripped by the parser before it looks, so look past it too.
                final String parserSigil = sigil.startsWith("!")
                        ? sigil.substring(1)
                        : sigil;
                final String composed = parserSigil + value;
                final String matched = PARSER_SIGILS.stream()
                        .filter(composed::startsWith)
                        .findFirst()
                        .orElse("");
                if (!matched.equals(parserSigil)) {
                    return true;
                }
            }
            // Keywords are only recognised as whole whitespace-delimited words.
            final String lower = value.toLowerCase(Locale.ROOT);
            if (lower.equals("and") || lower.equals("or") || lower.equals("not")) {
                return true;
            }
            // In a bare term, text before the first ':' that names a field is a qualifier.
            if (!qualified) {
                final int colon = value.indexOf(':');
                if (colon > 0 && fieldProvider.getQualifiedField(value.substring(0, colon)).isPresent()) {
                    return true;
                }
            }
            return false;
        }

        // Whether every bracket that a value opens is closed, after it is opened
        private static boolean balanced(final String value) {
            int depth = 0;
            for (int i = 0; i < value.length(); i++) {
                final char c = value.charAt(i);
                if (c == '\\') {
                    i++;
                } else if (c == '(') {
                    depth++;
                } else if (c == ')') {
                    depth--;
                    if (depth < 0) {
                        return false;
                    }
                }
            }
            return depth == 0;
        }

        private static String sigil(final ExpressionTerm term) {
            final String sigil = SIGILS.get(term.getCondition());
            if (sigil != null && sigil.isEmpty()) {
                throw new QuickFilterPrintException("'" + term.getCondition().getDisplayValue() + "' on '"
                                                    + term.getField() + "' cannot be written as filter text, "
                                                    + "as a term with no match type there is "
                                                    + Condition.EQUALS.getDisplayValue() + ".");
            }
            return sigil;
        }

        private static boolean sameField(final String name, final QueryField field) {
            return name != null && name.equalsIgnoreCase(field.getFldName());
        }

        /**
         * The condition of a term with no match type, as the reader has it.
         */
        private static Condition defaultCondition(final QueryField field) {
            return field.supportsCondition(Condition.CONTAINS)
                    ? Condition.CONTAINS
                    : Condition.EQUALS;
        }
    }
}
