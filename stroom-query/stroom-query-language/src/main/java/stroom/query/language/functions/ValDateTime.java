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

package stroom.query.language.functions;

import stroom.util.concurrent.LazyValue;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.Comparator;
import java.util.Objects;

@JsonInclude(JsonInclude.Include.NON_NULL)
public final class ValDateTime implements ValNumber {

    private static final Comparator<Val> COMPARATOR = ValComparators.asGenericComparator(
            ValDateTime.class, ValComparators.AS_LONG_COMPARATOR);

    public static final Type TYPE = Type.DATETIME;
    @JsonProperty
    private final long epochMs;
    @JsonIgnore
    private final transient LazyValue<String> lazyStringValue;

    @JsonCreator
    private ValDateTime(@JsonProperty("epochMs") final Long epochMs) {
        this.epochMs = Objects.requireNonNullElse(epochMs, 0L);
        this.lazyStringValue = LazyValue.initialisedBy(this::deriveStringValue);
    }

    public static ValDateTime create(final long value) {
        return new ValDateTime(value);
    }

    public static ValDateTime create(final String date) {
        return new ValDateTime(DateUtil.parseNormalDateTimeString(date));
    }

    public static ValDateTime create(final Instant instant) {
        return new ValDateTime(Objects.requireNonNull(instant).toEpochMilli());
    }

    @Override
    public Integer toInteger() {
        return (int) epochMs;
    }

    @Override
    public Long toLong() {
        return epochMs;
    }

    @Override
    public Float toFloat() {
        return (float) epochMs;
    }

    @Override
    public Double toDouble() {
        return (double) epochMs;
    }

    @Override
    public Boolean toBoolean() {
        return epochMs != 0;
    }

    @Override
    public String toString() {
        return lazyStringValue.getValueWithoutLocks();
    }

    @Override
    public Number toNumber() {
        return epochMs;
    }

    private String deriveStringValue() {
        try {
            return DateUtil.createNormalDateTimeString(epochMs);
        } catch (final RuntimeException e) {
            return null;
        }
    }

    @Override
    public void appendString(final StringBuilder sb) {
        sb.append(this);
    }

    @Override
    public Type type() {
        return TYPE;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final ValDateTime valDate = (ValDateTime) o;
        return epochMs == valDate.epochMs;
    }

    @Override
    public int hashCode() {
        return Objects.hash(epochMs);
    }

    @Override
    public Comparator<Val> getDefaultComparator(final boolean isCaseSensitive) {
        return COMPARATOR;
    }

    @Override
    public Object unwrap() {
        return epochMs;
    }
}
