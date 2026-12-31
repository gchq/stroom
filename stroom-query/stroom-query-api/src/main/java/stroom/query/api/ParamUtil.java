/*
 * Copyright 2020 Crown Copyright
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


import stroom.query.api.token.BasicTokeniser;
import stroom.query.api.token.Token;
import stroom.query.api.token.TokenType;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ParamUtil {

    private static final String PARAM_START = "${";
    private static final String PARAM_END = "}";
    private static final String DEFAULT_VALUE_SEPARATOR = ":-";

    private ParamUtil() {
        // Utility class.
    }

    public static String create(final String key) {
        return PARAM_START + key + PARAM_END;
    }

    public static List<Param> parse(final String string) {
        // Create a parameter map.
        if (string == null) {
            return Collections.emptyList();
        }

        final String trimmed = string.trim();
        if (trimmed.isEmpty()) {
            return Collections.emptyList();
        }

        final List<Param> list = new ArrayList<>();
        final char[] chars = trimmed.toCharArray();

        boolean quot = false;
        final StringBuilder sb = new StringBuilder();

        String key = null;

        for (int i = 0; i < chars.length; i++) {
            switch (chars[i]) {
                case '\\':
                    if (quot) {
                        sb.append(chars[i]);
                    } else {
                        if (i + 1 < chars.length) {
                            i++;
                            sb.append(chars[i]);
                        } else {
                            sb.append(chars[i]);
                        }
                    }
                    break;
                case '"':
                    if (i + 1 < chars.length && chars[i + 1] == '"') {
                        i++;
                        sb.append(chars[i]);
                    } else {
                        quot = !quot;
                    }
                    break;
                case '=':
                    if (quot) {
                        sb.append(chars[i]);
                    } else {
                        final String text = sb.toString();

                        final int index = text.lastIndexOf(' ');
                        if (index != -1) {
                            if (key != null && !key.isEmpty()) {
                                final String value = text.substring(0, index).trim();
                                list.add(new Param(key, value));
                            }

                            key = text.substring(index + 1).trim();
                        } else {
                            key = text.trim();
                        }

                        sb.setLength(0);
                    }
                    break;
                default:
                    sb.append(chars[i]);
            }
        }

        if (key != null && !key.isEmpty()) {
            final String value = sb.toString().trim();
            list.add(new Param(key, value));
        }

        return list;
    }

    /// Replaces each parameter, as `${x}` or `${x:-default}`, in an expression of StroomQL, such as that of a
    /// table's column, by its value, written as StroomQL would read it if it were written there (see
    /// [StroomQLLiterals#ofParameter]): `3` stays a number, and `prod` is the text `'prod'`, not the name of a field.
    /// A parameter that has no value and no default is kept as it is, as it may be the name of a field.
    ///
    /// @param expression  The expression.
    /// @param paramValues The parameters' values.
    /// @return The expression with the parameters replaced.
    public static String replaceExpressionParameters(final String expression,
                                                     final ParamValues paramValues) {
        if (NullSafe.isBlankString(expression)) {
            return expression;
        }
        final StringBuilder sb = new StringBuilder();
        for (final Token token : BasicTokeniser.parse(expression)) {
            if (TokenType.PARAM.equals(token.getTokenType())) {
                String key = token.getUnescapedText();
                String defaultValue = null;
                final int defaultValueIndex = key.indexOf(DEFAULT_VALUE_SEPARATOR);
                if (defaultValueIndex != -1) {
                    defaultValue = key.substring(defaultValueIndex + 2);
                    key = key.substring(0, defaultValueIndex);
                }
                final String paramValue = paramValues.getParamValue(key);
                if (paramValue != null) {
                    sb.append(StroomQLLiterals.ofParameter(paramValue));
                } else if (defaultValue != null) {
                    sb.append(StroomQLLiterals.ofParameter(defaultValue));
                } else {
                    sb.append(token.getText());
                }
            } else {
                sb.append(token.getText());
            }
        }
        return sb.toString();
    }

    public static String replaceParameters(final String value,
                                           final ParamValues paramValues) {
        return replaceParameters(value, paramValues, false);
    }

    /**
     * Replace parameters in expressions but not in query term values.
     * Query term values should use the <code>replaceExpressionValueParameters</code> method instead as it doesn't add
     * quotes to expression parameters.
     *
     * @param value         The string value to replace parameters in.
     * @param paramValues   The parameter values to use as replacements.
     * @param keepUnmatched If we don't find a parameter should we still keep the parameter placeholder?
     * @return The supplied string with parameters replaced.
     */
    public static String replaceParameters(final String value,
                                           final ParamValues paramValues,
                                           final boolean keepUnmatched) {
        if (NullSafe.isBlankString(value)) {
            return value;
        }

        final StringBuilder sb = new StringBuilder();
        final List<Token> tokens = BasicTokeniser.parse(value);
        for (final Token token : tokens) {
            if (TokenType.PARAM.equals(token.getTokenType())) {
                String key = token.getUnescapedText();
                String defaultValue = null;
                final int defaultValueIndex = key.indexOf(DEFAULT_VALUE_SEPARATOR);
                if (defaultValueIndex != -1) {
                    defaultValue = key.substring(defaultValueIndex + 2);
                    key = key.substring(0, defaultValueIndex);
                }

                final String paramValue = paramValues.getParamValue(key);
                if (paramValue != null) {
                    if (containsWhitespace(paramValue)) {
                        sb.append("'");
                        sb.append(paramValue);
                        sb.append("'");
                    } else {
                        sb.append(paramValue);
                    }
                } else if (defaultValue != null) {
                    sb.append(defaultValue);
                } else if (keepUnmatched) {
                    sb.append(token.getText());
                }
            } else {
                sb.append(token.getText());
            }
        }


//
//
//        int paramStart = -1;
//        char[] chars = value.toCharArray();
//        for (int i = 0; i < chars.length; i++) {
//            switch (chars[i]) {
//                case '$':
//                    if (paramStart == -1) {
//                        int dollarCount = 0;
//                        int bracketCount = 0;
//                        for (int j = i; j < chars.length; j++) {
//                            if (chars[j] == '$') {
//                                dollarCount++;
//                            } else if (chars[j] == '{') {
//                                bracketCount++;
//                                break;
//                            } else {
//                                break;
//                            }
//                        }
//
//                        i += dollarCount - 1;
//                        if (bracketCount == 1) {
//                            final int size = dollarCount / 2;
//                            for (int j = 0; j < size; j++) {
//                                sb.append("$");
//                            }
//
//                            if (dollarCount % 2 != 0) {
//                                paramStart = i;
//                            }
//                        } else {
//                            final int size = dollarCount;
//                            for (int j = 0; j < size; j++) {
//                                sb.append("$");
//                            }
//                        }
//                    }
//
//                    break;
//                case '}':
//                    if (paramStart != -1) {
//                        final String key = value.substring(paramStart + 2, i);
//                        String replacement = paramValues.get(key);
//                        if (replacement != null) {
//                            sb.append(replacement);
//                        }
//
//                        paramStart = -1;
//                    } else {
//                        sb.append(chars[i]);
//                    }
//
//                    break;
//
//                default:
//                    if (paramStart == -1) {
//                        sb.append(chars[i]);
//                    }
//            }
//        }

        return sb.toString();
    }

    /**
     * Replace parameters in query term values only.
     * This method will replace parameters but will not add additional quotes.
     *
     * @param value         The term value to replace parameters in.
     * @param paramValues   The parameter values to use as replacements.
     * @param keepUnmatched If we don't find a parameter should we still keep the parameter placeholder?
     * @return The supplied value with parameters replaced.
     */
    /// Gives the name of a parameter without its default, as `x` of `x:-5`.
    ///
    /// @param key The key of a parameter, as it is written between `${` and `}`.
    /// @return The name.
    public static String withoutDefault(final String key) {
        final int defaultValueIndex = key.indexOf(DEFAULT_VALUE_SEPARATOR);
        return defaultValueIndex == -1
                ? key
                : key.substring(0, defaultValueIndex);
    }

    public static String replaceTermValueParameters(final String value,
                                                    final ParamValues paramValues,
                                                    final boolean keepUnmatched) {
        if (NullSafe.isBlankString(value)) {
            return value;
        }

        final StringBuilder sb = new StringBuilder();
        final List<Token> tokens = BasicTokeniser.parse(value);
        for (final Token token : tokens) {
            if (TokenType.PARAM.equals(token.getTokenType())) {
                String key = token.getUnescapedText();
                String defaultValue = null;
                final int defaultValueIndex = key.indexOf(DEFAULT_VALUE_SEPARATOR);
                if (defaultValueIndex != -1) {
                    defaultValue = key.substring(defaultValueIndex + 2);
                    key = key.substring(0, defaultValueIndex);
                }

                final String paramValue = paramValues.getParamValue(key);
                if (paramValue != null) {
                    // gh-5100 WE DO NOT WANT TO AUTOMATICALLY QUOTE REPLACED PARAMS, QUOTES SHOULD BE ADDED TO QUERIES
                    // IF NEEDED
//                    if (containsWhitespace(paramValue)) {
//                        sb.append("'");
//                        sb.append(paramValue);
//                        sb.append("'");
//                    } else {
                    sb.append(paramValue);
//                    }
                } else if (defaultValue != null) {
                    sb.append(defaultValue);
                } else if (keepUnmatched) {
                    sb.append(token.getText());
                }
            } else {
                sb.append(token.getText());
            }
        }

        return sb.toString();
    }

    /// Writes each parameter in a StroomQL query as a call of `param()`, as in `param('feed')` for `${feed}`, so
    /// that its value is a value however it is written, and is never read as part of the query. A parameter that has
    /// no value is written as its default, in quotes, as `'Events'` for `${feed:-Events}`, so that each use has its
    /// own default. One with neither is left as it is written, as it is the name of a field, as in `${Event Time}`.
    /// A parameter with a value is always written as `param()`, even where a field of the same name is meant, so a
    /// field whose name is that of a parameter is written with `${…}` only on a dashboard that doesn't give it.
    ///
    /// @param query       The text of the query.
    /// @param paramValues The values of the parameters.
    /// @param used        Is given the value of each parameter that is written as `param()`, by name, to be sent
    ///                    with the query.
    /// @return The text of the query, with the parameters that have values written as `param()`.
    public static String replaceQueryParameters(final String query,
                                                final ParamValues paramValues,
                                                final Map<String, String> used) {
        if (NullSafe.isBlankString(query)) {
            return query;
        }
        final StringBuilder sb = new StringBuilder();
        for (final Token token : BasicTokeniser.parse(query)) {
            if (TokenType.PARAM.equals(token.getTokenType())) {
                String key = token.getUnescapedText();
                String defaultValue = null;
                final int defaultValueIndex = key.indexOf(DEFAULT_VALUE_SEPARATOR);
                if (defaultValueIndex != -1) {
                    defaultValue = key.substring(defaultValueIndex + 2);
                    key = key.substring(0, defaultValueIndex);
                }
                final String paramValue = paramValues.getParamValue(key);
                if (paramValue != null) {
                    used.put(key, paramValue);
                    sb.append("param(").append(StroomQLLiterals.quote(key)).append(")");
                } else if (defaultValue != null) {
                    sb.append(StroomQLLiterals.quote(defaultValue));
                } else {
                    sb.append(token.getText());
                }
            } else {
                sb.append(token.getText());
            }
        }
        return sb.toString();
    }

    /// Gives the parameters with the values that were used for them, as by [#replaceQueryParameters], in place
    /// of those of the same names, and after them those that the parameters didn't have.
    ///
    /// @param params The parameters.
    /// @param values The values to give, by name.
    /// @return The parameters with the values.
    public static List<Param> withValues(final List<Param> params, final Map<String, String> values) {
        final List<Param> result = new ArrayList<>();
        final Map<String, String> remaining = new LinkedHashMap<>(values);
        for (final Param param : NullSafe.list(params)) {
            final String value = remaining.remove(param.getKey());
            result.add(value == null
                    ? param
                    : new Param(param.getKey(), value));
        }
        remaining.forEach((key, value) -> result.add(new Param(key, value)));
        return result;
    }

    public static boolean containsWhitespace(final String value) {
        if (value != null) {
            final char[] chars = value.toCharArray();
            for (final char c : chars) {
                if (Character.isWhitespace(c)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static List<String> getKeys(final String value) {
        if (NullSafe.isBlankString(value)) {
            return Collections.emptyList();
        }

        final List<String> keys = new ArrayList<>();
        final List<Token> tokens = BasicTokeniser.parse(value);
        for (final Token token : tokens) {
            if (TokenType.PARAM.equals(token.getTokenType())) {
                final String key = token.getUnescapedText();
                keys.add(key);
            }
        }

//
//
//        int paramStart = -1;
//        char[] chars = value.toCharArray();
//        for (int i = 0; i < chars.length; i++) {
//            switch (chars[i]) {
//                case '$':
//                    if (paramStart == -1) {
//                        int dollarCount = 0;
//                        int bracketCount = 0;
//                        for (int j = i; j < chars.length; j++) {
//                            if (chars[j] == '$') {
//                                dollarCount++;
//                            } else if (chars[j] == '{') {
//                                bracketCount++;
//                                break;
//                            } else {
//                                break;
//                            }
//                        }
//
//                        i += dollarCount - 1;
//                        if (bracketCount == 1) {
//                            if (dollarCount % 2 != 0) {
//                                paramStart = i;
//                            }
//                        }
//                    }
//
//                    break;
//                case '}':
//                    if (paramStart != -1) {
//                        final String key = value.substring(paramStart + 2, i);
//                        keys.add(key);
//
//                        paramStart = -1;
//                    }
//                    break;
//            }
//        }

        return keys;
    }


    public static Map<String, String> createParamMap(final List<Param> params) {
        // Create a parameter map.
        final Map<String, String> paramMap;
        if (params != null) {
            paramMap = new HashMap<>();
            for (final Param param : params) {
                if (param.getKey() != null && param.getValue() != null) {
                    paramMap.put(param.getKey(), param.getValue());
                }
            }
        } else {
            paramMap = Collections.emptyMap();
        }
        return paramMap;
    }

    public static ParamValues createParamValueFunction(final List<Param> params) {
        final Map<String, String> paramMap = createParamMap(params);
        return paramMap::get;
    }
}
