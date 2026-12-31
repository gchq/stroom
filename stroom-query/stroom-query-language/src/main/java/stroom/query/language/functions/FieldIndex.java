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

import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

public class FieldIndex {

    public static final String DEFAULT_TIME_FIELD_NAME = "__time__";
    public static final String DEFAULT_STREAM_ID_FIELD_NAME = "__stream_id__";
    public static final String DEFAULT_EVENT_ID_FIELD_NAME = "__event_id__";
    public static final String FALLBACK_TIME_FIELD_NAME = "EventTime";
    public static final String FALLBACK_STREAM_ID_FIELD_NAME = "StreamId";
    public static final String FALLBACK_EVENT_ID_FIELD_NAME = "EventId";

    private final Map<String, Integer> fieldToPos = new ConcurrentHashMap<>();

    private final Map<String, Type> fieldTypes = new ConcurrentHashMap<>();

    private final List<String> fieldList = new ArrayList<>();
    private volatile String[] posToField = new String[0];

    private Integer timeFieldIndex;
    private Integer streamIdFieldIndex;
    private Integer eventIdFieldIndex;

    public int create(final String fieldName) {
        return fieldToPos.computeIfAbsent(fieldName, k -> addField(fieldName));
    }

    private synchronized int addField(final String fieldName) {
        fieldList.add(fieldName);
        posToField = fieldList.toArray(new String[0]);
        return posToField.length - 1;
    }

    /// Says the type that a data source declares for a field, so that an expression that uses it is checked when it
    /// is compiled. A field whose type isn't said is `any`.
    ///
    /// @param fieldName The name of the field.
    /// @param fieldType The type that the data source declares, or `null` for none.
    public void setFieldType(final String fieldName, final FieldType fieldType) {
        final Type type = StaticTypes.ofField(fieldType);
        if (fieldName != null && type != null) {
            fieldTypes.put(fieldName, type);
        }
    }

    /// Says the types that a data source declares for its fields, as [#setFieldType] does for each. A field that a
    /// row can have more than one value of is a list.
    ///
    /// @param fields The fields, of which those with names are used.
    public void setFieldTypes(final Collection<QueryField> fields) {
        setFieldTypes("", fields);
    }

    /// Says the types that a data source declares for its fields, as [#setFieldTypes(Collection)] does, for the
    /// fields named with a prefix, as a joined source's are by its alias and a dot.
    ///
    /// @param prefix The text before each field's name, as `a.` for a joined source of alias `a`.
    /// @param fields The fields, of which those with names are used.
    public void setFieldTypes(final String prefix, final Collection<QueryField> fields) {
        if (fields != null) {
            for (final QueryField field : fields) {
                if (field != null && field.manyValues() && field.getFldName() != null) {
                    fieldTypes.put(prefix + field.getFldName(), Type.LIST);
                } else if (field != null && field.getFldName() != null) {
                    setFieldType(prefix + field.getFldName(), field.getFldType());
                }
            }
        }
    }

    /// Gives the type of the values of a field, as the data source declares it.
    ///
    /// @param fieldName The name of the field.
    /// @return The type, or `null` for `any`.
    public Type getType(final String fieldName) {
        return fieldName == null
                ? null
                : fieldTypes.get(fieldName);
    }

    /// Makes an index with no fields that has the types that this one has, for rows that are made from rows of
    /// this one's fields.
    ///
    /// @return The new index.
    public FieldIndex withTypesOnly() {
        final FieldIndex copy = new FieldIndex();
        copy.fieldTypes.putAll(fieldTypes);
        return copy;
    }

    public Integer getPos(final String fieldName) {
        return fieldToPos.get(fieldName);
    }

    public String getField(final int pos) {
        final String[] arr = posToField;
        if (pos >= 0 && pos < arr.length) {
            return arr[pos];
        }
        return null;
    }

    public String[] getFields() {
        return posToField;
    }

    public int size() {
        return fieldToPos.size();
    }

    public Stream<Entry<String, Integer>> stream() {
        return fieldToPos.entrySet().stream();
    }

    public int getTimeFieldIndex() {
        if (timeFieldIndex == null) {
            timeFieldIndex =
                    Optional.ofNullable(getPos(DEFAULT_TIME_FIELD_NAME))
                            .or(() -> Optional.ofNullable(getPos(FALLBACK_TIME_FIELD_NAME)))
                            .orElse(-1);
        }
        return timeFieldIndex;
    }

    /**
     * @return True if fieldName matches the special Stream ID field.
     */
    public static boolean isStreamIdFieldName(final String fieldName) {
        return Objects.equals(DEFAULT_STREAM_ID_FIELD_NAME, fieldName)
                || Objects.equals(FALLBACK_STREAM_ID_FIELD_NAME, fieldName);
    }

    public int getStreamIdFieldIndex() {
        if (streamIdFieldIndex == null) {
            streamIdFieldIndex =
                    Optional.ofNullable(getPos(DEFAULT_STREAM_ID_FIELD_NAME))
                            .or(() -> Optional.ofNullable(
                                    getPos(FALLBACK_STREAM_ID_FIELD_NAME)))
                            .or(() -> {
                                create(FALLBACK_STREAM_ID_FIELD_NAME);
                                return Optional.ofNullable(
                                        getPos(FALLBACK_STREAM_ID_FIELD_NAME));
                            })
                            .orElse(-1);
        }
        return streamIdFieldIndex;
    }

    /**
     * @return True if fieldName matches the special Event ID field.
     */
    public static boolean isEventIdFieldName(final String fieldName) {
        return Objects.equals(DEFAULT_EVENT_ID_FIELD_NAME, fieldName)
                || Objects.equals(FALLBACK_EVENT_ID_FIELD_NAME, fieldName);
    }

    public int getEventIdFieldIndex() {
        if (eventIdFieldIndex == null) {
            eventIdFieldIndex =
                    Optional.ofNullable(getPos(DEFAULT_EVENT_ID_FIELD_NAME))
                            .or(() -> Optional.ofNullable(
                                    getPos(FALLBACK_EVENT_ID_FIELD_NAME)))
                            .or(() -> {
                                create(FALLBACK_EVENT_ID_FIELD_NAME);
                                return Optional.ofNullable(
                                        getPos(FALLBACK_EVENT_ID_FIELD_NAME));
                            }).orElse(-1);
        }
        return eventIdFieldIndex;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final FieldIndex that = (FieldIndex) o;
        return fieldToPos.equals(that.fieldToPos);
    }

    @Override
    public int hashCode() {
        return Objects.hash(fieldToPos);
    }
}
