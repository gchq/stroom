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

package stroom.query.language.functions;

import stroom.util.shared.SerialisationTestConstructor;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// Parsed JSON, other than JSON's null, which is null. It is held as its text with no spaces, which two values that
/// are the same JSON with the same order of names share, and is shown as that text, other than JSON text, which is
/// shown without its quotes. JSON has no `=` or `<`: it is cast to the type that it holds to be compared.
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class ValJson implements Val {

    public static final Type TYPE = Type.JSON;

    // A number is read exactly, as a decimal would be, so 1.10 keeps its text and its value
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .setNodeFactory(JsonNodeFactory.withExactBigDecimals(true));

    private static final Comparator<Val> CASE_SENSITIVE_COMPARATOR = ValComparators.asGenericComparator(
            ValJson.class,
            (first, second) -> Compare.compareText(((ValJson) first).text, ((ValJson) second).text));
    private static final Comparator<Val> CASE_INSENSITIVE_COMPARATOR = ValComparators.asGenericComparator(
            ValJson.class,
            (first, second) -> String.CASE_INSENSITIVE_ORDER.compare(((ValJson) first).text,
                    ((ValJson) second).text));

    @JsonProperty
    private final String text;
    @JsonIgnore
    private final JsonNode node;

    @JsonCreator
    private ValJson(@JsonProperty("text") final String text) {
        this(read(Objects.requireNonNull(text, "Text is null")));
    }

    @SerialisationTestConstructor
    private ValJson() {
        this("{\"a\":[1,true]}");
    }

    private ValJson(final JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            throw new IllegalArgumentException("JSON's null is null, not a JSON value");
        }
        this.node = node;
        this.text = node.toString();
    }

    /// Parses JSON.
    ///
    /// @param text The text of the JSON.
    /// @return The JSON, or null if it is JSON's null.
    /// @throws IllegalArgumentException If the text isn't JSON.
    public static Val parse(final String text) {
        return create(read(text));
    }

    /// Makes a value of parsed JSON.
    ///
    /// @param node The JSON, which isn't changed after.
    /// @return The JSON, or null if it is JSON's null or none.
    public static Val create(final JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return ValNull.INSTANCE;
        }
        return new ValJson(node);
    }

    private static JsonNode read(final String text) {
        try {
            final JsonNode node = OBJECT_MAPPER.readTree(text);
            if (node == null || node.isMissingNode()) {
                throw new IllegalArgumentException("There is no JSON in the text");
            }
            return node;
        } catch (final JsonProcessingException e) {
            throw new IllegalArgumentException("The text isn't JSON: " + e.getOriginalMessage(), e);
        }
    }

    /// Gets the text of the JSON, with no spaces, as it is stored.
    ///
    /// @return The text.
    public String getText() {
        return text;
    }

    /// Gets the parsed JSON, which mustn't be changed.
    ///
    /// @return The JSON.
    JsonNode node() {
        return node;
    }

    /// Gives the JSON as plain Java values, for whatever writes it as JSON rather than as text: an object as a map
    /// in the order of its names, an array as a list, a number as it was read, text as a string, a boolean as one,
    /// and JSON's null as a Java null.
    ///
    /// @return The JSON as Java values, which may be changed.
    public Object toJavaValue() {
        return javaValueOf(node);
    }

    private static Object javaValueOf(final JsonNode json) {
        if (json.isObject()) {
            final Map<String, Object> map = new LinkedHashMap<>();
            for (final Map.Entry<String, JsonNode> entry : json.properties()) {
                map.put(entry.getKey(), javaValueOf(entry.getValue()));
            }
            return map;
        } else if (json.isArray()) {
            final List<Object> list = new ArrayList<>(json.size());
            for (final JsonNode value : json) {
                list.add(javaValueOf(value));
            }
            return list;
        } else if (json.isNumber()) {
            return json.numberValue();
        } else if (json.isBoolean()) {
            return json.booleanValue();
        } else if (json.isNull() || json.isMissingNode()) {
            return null;
        }
        return json.asText();
    }

    /// Gives the values of JSON that is a list, each as JSON, or null for JSON's null.
    ///
    /// @return The values, or `null` if the JSON isn't a list.
    public List<Val> listValues() {
        if (!node.isArray()) {
            return null;
        }
        final List<Val> values = new ArrayList<>(node.size());
        for (final JsonNode value : node) {
            values.add(create(value));
        }
        return values;
    }

    @Override
    public Integer toInteger() {
        return null;
    }

    @Override
    public Long toLong() {
        return null;
    }

    @Override
    public Float toFloat() {
        return null;
    }

    @Override
    public Double toDouble() {
        return null;
    }

    @Override
    public Boolean toBoolean() {
        return null;
    }

    /// Gives the JSON as it is shown: its text, or the text that it is without its quotes.
    ///
    /// @return The text.
    @Override
    public String toString() {
        return node.isTextual()
                ? node.textValue()
                : text;
    }

    @Override
    public void appendString(final StringBuilder sb) {
        // There is no literal of JSON, so it is written as a parse of its text.
        sb.append("parseJson(");
        ValString.create(text).appendString(sb);
        sb.append(')');
    }

    @Override
    public Object unwrap() {
        return text;
    }

    @Override
    public Type type() {
        return TYPE;
    }

    @Override
    public Comparator<Val> getDefaultComparator(final boolean isCaseSensitive) {
        return isCaseSensitive
                ? CASE_SENSITIVE_COMPARATOR
                : CASE_INSENSITIVE_COMPARATOR;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        return text.equals(((ValJson) o).text);
    }

    @Override
    public int hashCode() {
        return text.hashCode();
    }
}
