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
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/// A list of values, in order, any of which may be null, as `['a', 'b']`, and none of which is an error. Its type of
/// values is the one kind that the values that aren't null are, a byte, short or integer being held as a long and a
/// float as a double, or `any` where they are of more than one kind or there are none, so two lists of the same
/// values are the same, however they were made.
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class ValList implements Val {

    public static final Type TYPE = Type.LIST;

    private static final Comparator<Val> CASE_SENSITIVE_COMPARATOR = byValues(true);
    private static final Comparator<Val> CASE_INSENSITIVE_COMPARATOR = byValues(false);

    @JsonProperty
    private final Type elementType;
    @JsonProperty
    private final List<Val> values;

    @JsonCreator
    private ValList(@JsonProperty("elementType") final Type elementType,
                    @JsonProperty("values") final List<Val> values) {
        final List<Val> copy = new ArrayList<>(Objects.requireNonNull(values, "Values are null").size());
        for (final Val value : values) {
            copy.add(check(elementType, value));
        }
        this.values = Collections.unmodifiableList(copy);
        this.elementType = typeOf(this.values);
    }

    @SerialisationTestConstructor
    private ValList() {
        this(Type.STRING, List.of(ValString.create("a"), ValNull.INSTANCE));
    }

    /// Creates a list of values of a type.
    ///
    /// @param elementType The type that the values must be, or `null` for `any`, where they may be of any type. A
    ///                    byte, short or integer is a long, and a float a double.
    /// @param values      The values, each of the type or null.
    /// @return The list.
    /// @throws IllegalArgumentException If a value is of another type or an error.
    public static ValList create(final Type elementType, final List<Val> values) {
        return new ValList(StaticTypes.kind(elementType), values);
    }

    /// Creates a list of values of `any` type.
    ///
    /// @param values The values, none of which is an error.
    /// @return The list.
    /// @throws IllegalArgumentException If a value is an error.
    public static ValList ofAny(final List<Val> values) {
        return new ValList(null, values);
    }

    // A value of the list as it is held, null for a Java null, a long for a byte, short or integer and a double for a
    // float, and refused if it is an error or not of the type that the values must be
    private static Val check(final Type elementType, final Val value) {
        if (value == null || value.type().isNull()) {
            return ValNull.INSTANCE;
        } else if (value.type().isError()) {
            throw new IllegalArgumentException("A list can't hold an error: " + value);
        } else if (elementType != null && StaticTypes.kind(value.type()) != elementType) {
            throw new IllegalArgumentException("A list of " + TypeOf.name(elementType) + " can't hold "
                                               + Casts.lowerArticle(value.type()));
        }
        return switch (value) {
            case final ValByte ignored -> ValLong.create(value.toLong());
            case final ValShort ignored -> ValLong.create(value.toLong());
            case final ValInteger ignored -> ValLong.create(value.toLong());
            case final ValFloat ignored -> Casts.toDouble(value);
            default -> value;
        };
    }

    // The one kind of the values that aren't null, or null for any
    private static Type typeOf(final List<Val> values) {
        Type type = null;
        for (final Val value : values) {
            if (!value.type().isNull()) {
                if (type == null) {
                    type = value.type();
                } else if (type != value.type()) {
                    return null;
                }
            }
        }
        return type;
    }

    /// Gets the one kind of the values that aren't null.
    ///
    /// @return The type, or `null` for `any`, where they are of more than one kind or there are none.
    public Type getElementType() {
        return elementType;
    }

    /// Gets the values.
    ///
    /// @return The values, in order, which can't be changed.
    public List<Val> getValues() {
        return values;
    }

    /// Gets the number of values.
    ///
    /// @return The number, nulls included.
    public int size() {
        return values.size();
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

    /// Gives the list as it is shown: `['a', 'b']`, with text in quotes, JSON as its JSON text and other values as
    /// they are shown.
    ///
    /// @return The text.
    @Override
    public String toString() {
        return toString(value -> null);
    }

    /// Shows the list with each value as given, as a column's format shows it, in the list's own form.
    ///
    /// @param shown Gives the text of a value that isn't null, or null or empty for the list's own text of it.
    /// @return The list's text.
    public String toString(final Function<Val, String> shown) {
        final StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            final Val value = values.get(i);
            final String text = value.type().isNull()
                    ? null
                    : shown.apply(value);
            if (text != null && !text.isEmpty()) {
                sb.append(text);
            } else if (value.type().isNull()) {
                sb.append("null");
            } else if (value instanceof ValString) {
                value.appendString(sb);
            } else if (value instanceof final ValJson json) {
                sb.append(json.getText());
            } else {
                sb.append(value);
            }
        }
        return sb.append(']').toString();
    }

    @Override
    public void appendString(final StringBuilder sb) {
        sb.append('[');
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            values.get(i).appendString(sb);
        }
        sb.append(']');
    }

    @Override
    public Object unwrap() {
        final List<Object> unwrapped = new ArrayList<>(values.size());
        for (final Val value : values) {
            unwrapped.add(value.unwrap());
        }
        return unwrapped;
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

    // Lists in order of their values, one by one, and a list that is the start of another first
    private static Comparator<Val> byValues(final boolean isCaseSensitive) {
        final Comparator<Val> valueComparator = ValComparators.getComparator(isCaseSensitive);
        return ValComparators.asGenericComparator(ValList.class, (first, second) -> {
            final List<Val> a = ((ValList) first).values;
            final List<Val> b = ((ValList) second).values;
            for (int i = 0; i < a.size() && i < b.size(); i++) {
                final int compare = valueComparator.compare(a.get(i), b.get(i));
                if (compare != 0) {
                    return compare;
                }
            }
            return Integer.compare(a.size(), b.size());
        });
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final ValList valList = (ValList) o;
        return elementType == valList.elementType && values.equals(valList.values);
    }

    @Override
    public int hashCode() {
        return Objects.hash(elementType, values);
    }
}
