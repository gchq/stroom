/*
 * Copyright 2024 Crown Copyright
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

package stroom.planb.impl;

import stroom.planb.impl.dao.histogram.HistogramFields;
import stroom.planb.impl.dao.metric.MetricFields;
import stroom.planb.impl.dao.rangestate.RangeStateFields;
import stroom.planb.impl.dao.session.SessionFields;
import stroom.planb.impl.dao.state.StateFields;
import stroom.planb.impl.dao.temporalrangestate.TemporalRangeStateFields;
import stroom.planb.impl.dao.temporalstate.TemporalStateFields;
import stroom.planb.impl.dao.trace.TraceFields;
import stroom.planb.shared.AbstractPlanBSettings;
import stroom.planb.shared.KeyType;
import stroom.planb.shared.MetricSettings;
import stroom.planb.shared.MetricValueSchema;
import stroom.planb.shared.PlanBDocument;
import stroom.planb.shared.RangeStateSettings;
import stroom.planb.shared.SessionSettings;
import stroom.planb.shared.StateKeySchema;
import stroom.planb.shared.StateSettings;
import stroom.planb.shared.StateValueSchema;
import stroom.planb.shared.StateValueType;
import stroom.planb.shared.TemporalRangeStateSettings;
import stroom.planb.shared.TemporalStateSettings;
import stroom.query.api.datasource.ConditionSet;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

public class StateFieldUtil {

    /// Gives the fields of a store, with the types of its keys and values as its schema declares them, so that
    /// expressions that use them are checked as the values are: a schema whose values can be of any type, as a
    /// variable one or a lookup table, declares them as [FieldType#ANY].
    ///
    /// @param doc The store.
    /// @return The fields.
    public static List<QueryField> getQueryableFields(final PlanBDocument doc) {
        final AbstractPlanBSettings settings = doc.getSettings();
        return switch (doc.getStateType()) {
            case STATE -> typed(StateFields.FIELDS,
                    keyType(settings instanceof final StateSettings state
                            ? state.getKeySchema()
                            : null),
                    valueType(settings instanceof final StateSettings state
                            ? state.getValueSchema()
                            : null));
            case TEMPORAL_STATE -> typed(TemporalStateFields.FIELDS,
                    null,
                    valueType(settings instanceof final TemporalStateSettings state
                            ? state.getValueSchema()
                            : null));
            case RANGED_STATE -> typed(RangeStateFields.FIELDS,
                    null,
                    valueType(settings instanceof final RangeStateSettings state
                            ? state.getValueSchema()
                            : null));
            case TEMPORAL_RANGED_STATE -> typed(TemporalRangeStateFields.FIELDS,
                    null,
                    valueType(settings instanceof final TemporalRangeStateSettings state
                            ? state.getValueSchema()
                            : null));
            case SESSION -> typed(SessionFields.FIELDS,
                    keyType(settings instanceof final SessionSettings session
                            ? session.getKeySchema()
                            : null),
                    null);
            case HISTOGRAM -> HistogramFields.FIELDS;
            case METRIC -> getMetricFields(doc);
            case TRACE -> TraceFields.FIELDS;
        };
    }

    private static List<QueryField> getMetricFields(final PlanBDocument doc) {
        if (doc != null) {
            final AbstractPlanBSettings settings = doc.getSettings();
            if (settings instanceof final MetricSettings metricSettings) {
                final MetricValueSchema valueSchema = NullSafe.getOrElse(
                        metricSettings,
                        MetricSettings::getValueSchema,
                        new MetricValueSchema.Builder().build());
                final List<QueryField> fields = new ArrayList<>(MetricFields.CORE_FIELDS);
                if (getBoolean(valueSchema.getStoreLatestValue())) {
                    fields.add(MetricFields.VALUE_FIELD);
                }
                if (getBoolean(valueSchema.getStoreMin())) {
                    fields.add(MetricFields.MIN_FIELD);
                }
                if (getBoolean(valueSchema.getStoreMax())) {
                    fields.add(MetricFields.MAX_FIELD);
                }
                if (getBoolean(valueSchema.getStoreCount())) {
                    fields.add(MetricFields.COUNT_FIELD);
                }
                if (getBoolean(valueSchema.getStoreSum())) {
                    fields.add(MetricFields.SUM_FIELD);
                }
                if (getBoolean(valueSchema.getStoreCount()) && getBoolean(valueSchema.getStoreSum())) {
                    fields.add(MetricFields.AVERAGE_FIELD);
                }
                return fields;
            }
        }

        return MetricFields.CORE_FIELDS;
    }

    private static boolean getBoolean(final Boolean b) {
        return b != null && b;
    }

    /// Gives the fields of a store by their names, as [#getQueryableFields] gives them.
    ///
    /// @param doc The store.
    /// @return The fields by their names.
    public static Map<String, QueryField> getFieldMap(final PlanBDocument doc) {
        return switch (doc.getStateType()) {
            case TRACE -> TraceFields.FIELD_MAP;
            default -> getQueryableFields(doc)
                    .stream()
                    .collect(Collectors.toMap(QueryField::getFldName, Function.identity()));
        };
    }

    // The fields with the key field and the value field of the types given, where they are given.
    private static List<QueryField> typed(final List<QueryField> fields,
                                          final FieldType keyType,
                                          final FieldType valueType) {
        final List<QueryField> typed = new ArrayList<>(fields.size());
        for (final QueryField field : fields) {
            if (keyType != null && StateFields.KEY.equals(field.getFldName())) {
                typed.add(retyped(field, keyType));
            } else if (valueType != null && StateFields.VALUE.equals(field.getFldName())) {
                typed.add(retyped(field, valueType));
            } else {
                typed.add(field);
            }
        }
        return typed;
    }

    private static QueryField retyped(final QueryField field, final FieldType type) {
        return QueryField.builder()
                .fldName(field.getFldName())
                .fldType(type)
                .conditionSet(ConditionSet.getDefault(type))
                .queryable(field.queryable())
                .build();
    }

    // The type of the values of keys of a schema. A key held in a lookup table, or of tags, or of a variable
    // schema, can be of any type.
    static FieldType keyType(final StateKeySchema schema) {
        final KeyType keyType = NullSafe.get(schema, StateKeySchema::getKeyType);
        if (keyType == null) {
            return FieldType.ANY;
        }
        return switch (keyType) {
            case BOOLEAN -> FieldType.BOOLEAN;
            case BYTE, SHORT, INT -> FieldType.INTEGER;
            case LONG -> FieldType.LONG;
            case FLOAT -> FieldType.FLOAT;
            case DOUBLE -> FieldType.DOUBLE;
            case STRING, TERMINATED_STRING -> FieldType.TEXT;
            case UID_LOOKUP, HASH_LOOKUP, VARIABLE, TAGS -> FieldType.ANY;
        };
    }

    // The type of the values of a schema. A value held in a lookup table, or of a variable schema, can be of any
    // type.
    static FieldType valueType(final StateValueSchema schema) {
        final StateValueType valueType = NullSafe.get(schema, StateValueSchema::getStateValueType);
        if (valueType == null) {
            return FieldType.ANY;
        }
        return switch (valueType) {
            case BOOLEAN -> FieldType.BOOLEAN;
            case BYTE, SHORT, INT -> FieldType.INTEGER;
            case LONG -> FieldType.LONG;
            case FLOAT -> FieldType.FLOAT;
            case DOUBLE -> FieldType.DOUBLE;
            case STRING -> FieldType.TEXT;
            case UID_LOOKUP, HASH_LOOKUP, VARIABLE -> FieldType.ANY;
        };
    }

    public static QueryField getTimeField(final PlanBDocument doc) {
        return switch (doc.getStateType()) {
            case STATE, RANGED_STATE -> null;
            case TEMPORAL_STATE -> TemporalStateFields.EFFECTIVE_TIME_FIELD;
            case TEMPORAL_RANGED_STATE -> TemporalRangeStateFields.EFFECTIVE_TIME_FIELD;
            case SESSION -> SessionFields.START_FIELD;
            case HISTOGRAM -> HistogramFields.TIME_FIELD;
            case METRIC -> MetricFields.TIME_FIELD;
            case TRACE -> TraceFields.START_TIME_FIELD;
        };
    }
}
