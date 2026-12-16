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
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.api.token.TokenException;
import stroom.query.api.token.TokenType;
import stroom.query.language.filter.SimpleStringExpressionParser.FieldProvider;
import stroom.query.language.grammar.FilterLexer;
import stroom.query.language.grammar.FilterParser;
import stroom.query.language.grammar.FilterParser.DisjunctionContext;
import stroom.query.language.grammar.FilterParser.ExpressionContext;
import stroom.query.language.grammar.FilterParser.NegationContext;
import stroom.query.language.grammar.FilterParser.PrimaryContext;
import stroom.query.language.types.TextReader;
import stroom.util.shared.NullSafe;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;

/// Reads a quick filter or a column filter, as stroom-query-language/docs/types-and-comparisons.md has them under
/// "Quick filters" and "Column filters", into an expression of terms. A mistake is a [TokenException] at its place in
/// the text, in words of the record.
///
/// A term may name a field, `name:abc`, where the name is one of the list's, ignoring case; any other name is part of
/// the value, so `12:30` and `http://host` need nothing more. Then `!`, which negates it, and a match type, and its
/// value, which is in quotes where it has a space. A term with no name looks in each of the list's default fields, and
/// is found if any of them matches. A column filter is of its one column, and has no names.
public final class FilterReader {

    // The match types and their conditions, longest first, so that `==` is found before `=`. `~` is apart, as its
    // value is made into a regular expression.
    private static final List<MatchType> MATCH_TYPES = List.of(
            new MatchType("==", Condition.EQUALS_CASE_SENSITIVE),
            new MatchType("=+", Condition.CONTAINS_CASE_SENSITIVE),
            new MatchType("=^", Condition.STARTS_WITH_CASE_SENSITIVE),
            new MatchType("=$", Condition.ENDS_WITH_CASE_SENSITIVE),
            new MatchType("=/", Condition.MATCHES_REGEX_CASE_SENSITIVE),
            new MatchType(">=", Condition.GREATER_THAN_OR_EQUAL_TO),
            new MatchType("<=", Condition.LESS_THAN_OR_EQUAL_TO),
            new MatchType("=", Condition.EQUALS),
            new MatchType("^", Condition.STARTS_WITH),
            new MatchType("$", Condition.ENDS_WITH),
            new MatchType("/", Condition.MATCHES_REGEX),
            new MatchType("~", Condition.MATCHES_REGEX),
            new MatchType("?", Condition.WORD_BOUNDARY),
            new MatchType(">", Condition.GREATER_THAN),
            new MatchType("<", Condition.LESS_THAN));

    // The conditions that compare values, rather than look at text
    private static final Set<Condition> COMPARES_VALUES = EnumSet.of(
            Condition.EQUALS,
            Condition.EQUALS_CASE_SENSITIVE,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO);

    private final String text;
    private final char[] chars;
    private final FieldProvider fieldProvider;

    private FilterReader(final String text, final FieldProvider fieldProvider) {
        this.text = text;
        this.chars = text.toCharArray();
        this.fieldProvider = fieldProvider;
    }

    /// Reads a quick filter.
    ///
    /// @param text          What is typed in the box.
    /// @param fieldProvider The list's fields: those that a term with no name looks in, and those it can name.
    /// @return The expression of the filter, or empty where nothing is typed.
    /// @throws TokenException At the first mistake.
    public static Optional<ExpressionOperator> readQuickFilter(final String text, final FieldProvider fieldProvider) {
        if (NullSafe.isBlankString(text)) {
            return Optional.empty();
        }
        final FilterReader reader = new FilterReader(text, fieldProvider);
        return Optional.of(whole(reader.read(reader.parser().quickFilter().expression())));
    }

    /// Reads a column filter, which has no names of fields.
    ///
    /// @param text   What is typed in the box below the column's heading.
    /// @param column The column, as a field.
    /// @return The expression of the filter, or empty where nothing is typed.
    /// @throws TokenException At the first mistake.
    public static Optional<ExpressionOperator> readColumnFilter(final String text, final QueryField column) {
        if (NullSafe.isBlankString(text)) {
            return Optional.empty();
        }
        // A provider of one field, which has no names
        final FilterReader reader = new FilterReader(text, new SingleFieldProvider(column));
        return Optional.of(whole(reader.read(reader.parser().columnFilter().expression())));
    }

    /// The match type that is typed for a condition, which for a regular expression is `/` rather than `~`.
    ///
    /// @param condition The condition.
    /// @return What is typed for it, or empty where no match type has it, as `contains`, which has none.
    public static Optional<String> matchTypeOf(final Condition condition) {
        return MATCH_TYPES.stream()
                .filter(matchType -> matchType.condition() == condition)
                .map(MatchType::typed)
                .findFirst();
    }

    /// Every match type, as it is typed, longest first, as a term is read with the longest one that it starts with.
    ///
    /// @return The match types.
    public static List<String> matchTypes() {
        return MATCH_TYPES.stream().map(MatchType::typed).toList();
    }

    private FilterParser parser() {
        final FilterLexer lexer = new FilterLexer(CharStreams.fromString(text));
        lexer.removeErrorListeners();
        final CommonTokenStream tokens = new CommonTokenStream(lexer);
        tokens.fill();
        checkSpaceAfterQuotes(tokens.getTokens());
        final FilterParser parser = new FilterParser(tokens);
        parser.removeErrorListeners();
        parser.addErrorListener(new ErrorListener(tokens.getTokens()));
        return parser;
    }

    // A whole filter, as an operator, as a lone term is the one item of `and`, and nothing is `and` of nothing, which
    // matches everything
    private static ExpressionOperator whole(final ExpressionItem item) {
        if (item == null) {
            return ExpressionOperator.builder().op(Op.AND).build();
        }
        return item instanceof final ExpressionOperator operator
                ? operator
                : ExpressionOperator.builder().op(Op.AND).children(List.of(item)).build();
    }

    // An expression's terms that must all match. An expression of one item is that item.
    private ExpressionItem read(final ExpressionContext ctx) {
        final List<ExpressionItem> items = new ArrayList<>();
        for (final DisjunctionContext disjunction : ctx.disjunction()) {
            NullSafe.consume(read(disjunction), items::add);
        }
        return combine(Op.AND, items);
    }

    private ExpressionItem read(final DisjunctionContext ctx) {
        final List<ExpressionItem> items = new ArrayList<>();
        for (final NegationContext negation : ctx.negation()) {
            NullSafe.consume(read(negation), items::add);
        }
        return combine(Op.OR, items);
    }

    private ExpressionItem read(final NegationContext ctx) {
        if (ctx.NOT() != null) {
            return not(read(ctx.negation()));
        }
        return read(ctx.primary());
    }

    // Items under an operator: one item is itself, and none is nothing
    private static ExpressionItem combine(final Op op, final List<ExpressionItem> items) {
        if (items.isEmpty()) {
            return null;
        }
        if (items.size() == 1) {
            return items.getFirst();
        }
        return ExpressionOperator.builder().op(op).children(items).build();
    }

    private ExpressionItem read(final PrimaryContext ctx) {
        if (ctx.expression() != null) {
            return read(ctx.expression());
        }
        return readTerm(ctx.TERM().getSymbol());
    }

    // A term: its name, `!`, its match type and its value, as terms of each field that it looks in, or nothing where
    // the list has no field for it to look in
    private ExpressionItem readTerm(final Token token) {
        String rest = token.getText();
        final int start = charIndex(token.getStartIndex());
        int offset = 0;

        // A name, if it is one of the list's
        List<QueryField> fields = NullSafe.list(fieldProvider.getDefaultFields());
        boolean named = false;
        final int colon = unescapedColon(rest);
        if (colon > 0) {
            final String name = unescapeFor(rest.substring(0, colon), null);
            final Optional<QueryField> namedField = fieldProvider.getQualifiedField(name);
            if (namedField.isPresent()) {
                fields = List.of(namedField.get());
                named = true;
                rest = rest.substring(colon + 1);
                offset = colon + 1;
            }
        }

        // `!`, where something follows it, as `!` alone is a value
        boolean negated = false;
        if (rest.length() > 1 && rest.charAt(0) == '!') {
            negated = true;
            rest = rest.substring(1);
            offset++;
        }

        // The match type
        MatchType matchType = null;
        for (final MatchType candidate : MATCH_TYPES) {
            if (rest.startsWith(candidate.typed())) {
                matchType = candidate;
                rest = rest.substring(candidate.typed().length());
                offset += candidate.typed().length();
                break;
            }
        }

        final stroom.query.api.token.Token at = new stroom.query.api.token.Token(
                TokenType.STRING, chars, start, endCharIndex(token.getStopIndex()));
        final String typed = unquote(rest, start + offset);
        // A match type needs a value, other than equals, whose empty value is a value with no characters
        if (typed.isEmpty()
            && matchType != null
            && matchType.condition() != Condition.EQUALS
            && matchType.condition() != Condition.EQUALS_CASE_SENSITIVE) {
            throw new TokenException(at, "'" + matchType.typed() + "' needs a value after it.");
        }

        final List<ExpressionItem> terms = new ArrayList<>();
        for (final QueryField field : fields) {
            NullSafe.consume(term(field, matchType, typed, at, named), terms::add);
        }
        if (terms.isEmpty() && !fields.isEmpty()) {
            // A value that none of the fields that it looks in can read as their types
            throw new TokenException(at, "'" + unescapeFor(typed, null) + "' can't be read as "
                                         + fields.stream()
                                                 .map(field -> "'" + field.getFldName() + "', which is "
                                                               + typeName(field))
                                                 .collect(Collectors.joining(", or "))
                                         + ".");
        }
        final ExpressionItem item = combine(Op.OR, terms);
        return negated
                ? not(item)
                : item;
    }

    // A value as typed, with its `\` escapes, without the quotes that it starts with, if it does
    private String unquote(final String typed, final int start) {
        if (typed.isEmpty() || (typed.charAt(0) != '"' && typed.charAt(0) != '\'')) {
            return typed;
        }
        final char quote = typed.charAt(0);
        int close = -1;
        for (int i = 1; i < typed.length(); i++) {
            final char c = typed.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == quote) {
                close = i;
                break;
            }
        }
        if (close == -1) {
            throw new TokenException(
                    new stroom.query.api.token.Token(TokenType.STRING, chars, start, start + typed.length() - 1),
                    "The quote isn't closed. Put \\ before a quote that is part of the value.");
        }
        if (close < typed.length() - 1) {
            throw new TokenException(
                    new stroom.query.api.token.Token(TokenType.STRING, chars, start + close + 1,
                            start + typed.length() - 1),
                    "Put a space after the closing quote.");
        }
        return typed.substring(1, close);
    }

    // A term of a field, with the condition of its match type or, with none, contains, or equals where the field
    // can't contain, and its value as that condition reads it. Equals and order compare values, so a field that isn't
    // text reads the value as its type, as it is written, and one that can't is a mistake where the field is named,
    // and otherwise isn't looked in, so null.
    private static ExpressionTerm term(final QueryField field,
                                       final MatchType matchType,
                                       final String typed,
                                       final stroom.query.api.token.Token at,
                                       final boolean named) {
        final Condition condition;
        if (matchType != null) {
            condition = matchType.condition();
        } else if (field.supportsCondition(Condition.CONTAINS)) {
            condition = Condition.CONTAINS;
        } else {
            condition = Condition.EQUALS;
        }
        if (!field.supportsCondition(condition)) {
            throw new TokenException(at, "'" + field.getFldName() + "' can't be matched by '"
                                         + condition.getDisplayValue() + "'. It can be matched by: "
                                         + field.getConditionSet() + ".");
        }
        final boolean charactersInOrder = matchType != null && "~".equals(matchType.typed());
        final String value = charactersInOrder
                // `~` finds the characters in order, with anything between them
                ? charactersInOrder(unescapeFor(typed, null))
                : unescapeFor(typed, condition);
        if (condition == Condition.MATCHES_REGEX || condition == Condition.MATCHES_REGEX_CASE_SENSITIVE) {
            // A regular expression that can't be read is said at the box, as nothing could match it
            try {
                Pattern.compile(value);
            } catch (final PatternSyntaxException e) {
                throw new TokenException(at, "'" + value + "' isn't a regular expression: " + e.getDescription()
                                             + ".");
            }
        }
        if (!COMPARES_VALUES.contains(condition)) {
            return ExpressionTerm.builder().field(field.getFldName()).condition(condition).value(value).build();
        }
        final Optional<String> read = readAs(field, value);
        if (read.isEmpty()) {
            if (named) {
                throw new TokenException(at, "'" + value + "' can't be read as '" + field.getFldName()
                                             + "', which is " + typeName(field) + ".");
            }
            return null;
        }
        return ExpressionTerm.builder().field(field.getFldName()).condition(condition).value(read.get()).build();
    }

    // A value as a field's type reads it and writes it, as text for any type that isn't one of a number or a
    // boolean, or empty where it can't be read
    private static Optional<String> readAs(final QueryField field, final String value) {
        final FieldType type = field.getFldType();
        if (type == null) {
            return Optional.of(value);
        }
        return switch (type) {
            case BOOLEAN -> Optional.ofNullable(TextReader.readBoolean(value)).map(String::valueOf);
            case ID, INTEGER, LONG -> Optional.ofNullable(TextReader.readLong(value))
                    .filter(number -> type != FieldType.INTEGER
                                      || (number >= Integer.MIN_VALUE && number <= Integer.MAX_VALUE))
                    .map(String::valueOf);
            case FLOAT, DOUBLE -> Optional.ofNullable(TextReader.readDouble(value)).map(String::valueOf);
            case DECIMAL -> Optional.ofNullable(TextReader.readDecimal(value)).map(BigDecimal::toPlainString);
            default -> Optional.of(value);
        };
    }

    // A field's type, in words, after "which is"
    private static String typeName(final QueryField field) {
        final FieldType type = field.getFldType();
        if (type == null) {
            return "text";
        }
        return switch (type) {
            case BOOLEAN -> "true or false";
            case ID, INTEGER, LONG -> "a whole number";
            case FLOAT, DOUBLE, DECIMAL -> "a number";
            default -> type.getDisplayValue().toLowerCase(Locale.ROOT);
        };
    }

    // Not an item, or nothing where it is nothing
    private static ExpressionOperator not(final ExpressionItem item) {
        if (item == null) {
            return null;
        }
        return ExpressionOperator.builder().op(Op.NOT).children(List.of(item)).build();
    }

    // The regular expression that finds the characters of a value in order, with anything between them
    private static String charactersInOrder(final String value) {
        final StringBuilder sb = new StringBuilder();
        value.codePoints().forEach(codePoint -> {
            if (!sb.isEmpty()) {
                sb.append(".*?");
            }
            sb.append(Pattern.quote(new String(Character.toChars(codePoint))));
        });
        return sb.toString();
    }

    // A value as the condition reads it. A regular expression has its own escapes, so is as typed. A wildcard of
    // equals keeps the `\` that makes `*` and `?` the characters, and of a backslash. Otherwise `\` makes the next
    // character part of the value.
    private static String unescapeFor(final String typed, final Condition condition) {
        if (condition == Condition.MATCHES_REGEX || condition == Condition.MATCHES_REGEX_CASE_SENSITIVE) {
            return typed;
        }
        final boolean wildcards = condition == Condition.EQUALS || condition == Condition.EQUALS_CASE_SENSITIVE;
        final StringBuilder sb = new StringBuilder(typed.length());
        for (int i = 0; i < typed.length(); i++) {
            final char c = typed.charAt(i);
            if (c == '\\' && i + 1 < typed.length()) {
                final char next = typed.charAt(++i);
                if (wildcards && (next == '*' || next == '?' || next == '\\')) {
                    sb.append('\\');
                }
                sb.append(next);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    // Where the first `:` is that no `\` is before, or -1
    private static int unescapedColon(final String typed) {
        for (int i = 0; i < typed.length(); i++) {
            final char c = typed.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == ':') {
                return i;
            } else if (c == '"' || c == '\'') {
                // A name has no quotes
                return -1;
            }
        }
        return -1;
    }

    // A term with a quoted value that a term, a word or a bracket comes straight after, as in `"a b"c` or `"a b"or`,
    // would be two
    private void checkSpaceAfterQuotes(final List<Token> tokens) {
        for (int i = 1; i < tokens.size(); i++) {
            final Token previous = tokens.get(i - 1);
            final Token token = tokens.get(i);
            if (previous.getType() == FilterLexer.TERM
                && (previous.getText().endsWith("\"") || previous.getText().endsWith("'"))
                && (token.getType() == FilterLexer.TERM
                    || token.getType() == FilterLexer.AND
                    || token.getType() == FilterLexer.OR
                    || token.getType() == FilterLexer.NOT
                    || token.getType() == FilterLexer.OPEN)
                && token.getStartIndex() == previous.getStopIndex() + 1) {
                throw new TokenException(toToken(token), "Put a space after the closing quote.");
            }
        }
    }

    // The index in the text of an index of ANTLR's, which counts code points
    private int charIndex(final int codePointIndex) {
        return text.offsetByCodePoints(0, codePointIndex);
    }

    // The index in the text of the last char of a character at an index of ANTLR's, which is two chars where the
    // character isn't in the basic plane
    private int endCharIndex(final int codePointIndex) {
        return text.offsetByCodePoints(0, codePointIndex + 1) - 1;
    }

    private stroom.query.api.token.Token toToken(final Token token) {
        if (token.getType() == Token.EOF) {
            final int end = Math.max(0, chars.length - 1);
            return new stroom.query.api.token.Token(TokenType.UNKNOWN, chars, end, end);
        }
        return new stroom.query.api.token.Token(TokenType.UNKNOWN, chars,
                charIndex(token.getStartIndex()), endCharIndex(token.getStopIndex()));
    }


    // --------------------------------------------------------------------------------


    // Says the first mistake in words of the record, from where it is, rather than in those of ANTLR
    private final class ErrorListener extends BaseErrorListener {

        private final List<Token> tokens;

        private ErrorListener(final List<Token> tokens) {
            this.tokens = tokens;
        }

        @Override
        public void syntaxError(final Recognizer<?, ?> recognizer,
                                final Object offendingSymbol,
                                final int line,
                                final int charPositionInLine,
                                final String msg,
                                final RecognitionException e) {
            final Token offending = (Token) offendingSymbol;
            final Token previous = previous(offending);
            final String message;
            if (offending.getType() == Token.EOF) {
                if (previous != null && isWord(previous)) {
                    throw new TokenException(toToken(previous), needsAfter(previous));
                }
                message = "The bracket isn't closed.";
                throw new TokenException(toToken(openBracket()), message);
            } else if (offending.getType() == FilterLexer.AND || offending.getType() == FilterLexer.OR) {
                if (previous != null && isWord(previous)) {
                    message = needsAfter(previous);
                    throw new TokenException(toToken(previous), message);
                }
                message = "'" + offending.getText() + "' needs a term before it.";
            } else if (offending.getType() == FilterLexer.CLOSE) {
                if (previous != null && previous.getType() == FilterLexer.OPEN) {
                    message = "Brackets need a term between them.";
                } else if (previous != null && isWord(previous)) {
                    throw new TokenException(toToken(previous), needsAfter(previous));
                } else {
                    message = "There is no bracket for this one to close.";
                }
            } else {
                message = "This can't be read here.";
            }
            throw new TokenException(toToken(offending), message);
        }

        private Token previous(final Token token) {
            final int index = token.getTokenIndex();
            return index > 0
                    ? tokens.get(index - 1)
                    : null;
        }

        // The last bracket that is open
        private Token openBracket() {
            final List<Token> open = new ArrayList<>();
            for (final Token token : tokens) {
                if (token.getType() == FilterLexer.OPEN) {
                    open.add(token);
                } else if (token.getType() == FilterLexer.CLOSE && !open.isEmpty()) {
                    open.removeLast();
                }
            }
            return open.isEmpty()
                    ? tokens.getLast()
                    : open.getLast();
        }

        private static boolean isWord(final Token token) {
            return token.getType() == FilterLexer.AND
                   || token.getType() == FilterLexer.OR
                   || token.getType() == FilterLexer.NOT;
        }

        private static String needsAfter(final Token word) {
            return "'" + word.getText() + "' needs a term after it. To find '" + word.getText()
                   + "' itself, put it in quotes.";
        }
    }


    // --------------------------------------------------------------------------------


    // What is typed for a match type, and the condition of its terms
    private record MatchType(String typed, Condition condition) {

    }
}
