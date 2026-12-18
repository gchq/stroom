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

package stroom.planb.impl.dao;

import stroom.entity.shared.ExpressionCriteria;
import stroom.planb.impl.dao.state.StateDb;
import stroom.planb.impl.dao.state.StateFields;
import stroom.planb.impl.dao.temporalstate.TemporalStateDb;
import stroom.planb.impl.dao.temporalstate.TemporalStateFields;
import stroom.planb.impl.data.value.State;
import stroom.planb.impl.data.value.TemporalState;
import stroom.planb.impl.serde.keyprefix.KeyPrefix;
import stroom.planb.impl.serde.keyprefix.Tag;
import stroom.planb.impl.serde.temporalkey.TemporalKey;
import stroom.planb.shared.KeyType;
import stroom.planb.shared.PlanBDoc;
import stroom.planb.shared.StateKeySchema;
import stroom.planb.shared.StateSettings;
import stroom.planb.shared.StateType;
import stroom.planb.shared.TemporalStateKeySchema;
import stroom.planb.shared.TemporalStateSettings;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValInteger;
import stroom.query.language.functions.ValString;
import stroom.util.io.ByteSize;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TestPlanBSearchHelper {

    private static final ExpressionPredicateFactory FACTORY = new ExpressionPredicateFactory();
    private static final DateTimeSettings DATE_TIME_SETTINGS = DateTimeSettings.builder().build();
    private static final String LONG_KEY = "a-key-long-enough-to-be-held-in-a-lookup-table-by-variable-keys";
    private static final int KEYS = 50;

    @Test
    void testGetKeyValues_term() {
        assertThat(keyValues(keyTerm(Condition.EQUALS_CASE_SENSITIVE, "key-1")))
                .contains(Set.of("key-1"));
    }

    @Test
    void testGetKeyValues_otherField() {
        assertThat(keyValues(ExpressionOperator.builder()
                .addTextTerm(StateFields.VALUE_FIELD, Condition.EQUALS_CASE_SENSITIVE, "value-1")
                .build()))
                .isEmpty();
    }

    @Test
    void testGetKeyValues_andTakesTheNarrowingChild() {
        assertThat(keyValues(ExpressionOperator.builder()
                .addTextTerm(StateFields.VALUE_FIELD, Condition.EQUALS, "value-1")
                .addOperator(ExpressionOperator.builder()
                        .addTerm(keyTermItem(Condition.EQUALS_CASE_SENSITIVE, "key-1"))
                        .build())
                .build()))
                .contains(Set.of("key-1"));
    }

    @Test
    void testGetKeyValues_orNeedsEveryBranch() {
        assertThat(keyValues(ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(keyTermItem(Condition.EQUALS_CASE_SENSITIVE, "key-1"))
                .addTerm(keyTermItem(Condition.IN, "key-2 key-3"))
                .build()))
                .contains(Set.of("key-1", "key-2", "key-3"));
        assertThat(keyValues(ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(keyTermItem(Condition.EQUALS_CASE_SENSITIVE, "key-1"))
                .addTextTerm(StateFields.VALUE_FIELD, Condition.EQUALS, "value-2")
                .build()))
                .isEmpty();
    }

    @Test
    void testGetKeyValues_notNeverNarrows() {
        assertThat(keyValues(ExpressionOperator.builder()
                .op(Op.NOT)
                .addTerm(keyTermItem(Condition.EQUALS_CASE_SENSITIVE, "key-1"))
                .build()))
                .isEmpty();
    }

    @Test
    void testGetKeyValues_disabledItemsAreIgnored() {
        final ExpressionTerm disabled = ExpressionTerm.builder()
                .field(StateFields.KEY)
                .condition(Condition.EQUALS_CASE_SENSITIVE)
                .value("key-1")
                .enabled(false)
                .build();
        assertThat(keyValues(ExpressionOperator.builder().addTerm(disabled).build()))
                .isEmpty();
        assertThat(keyValues(ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(disabled)
                .addTerm(keyTermItem(Condition.EQUALS_CASE_SENSITIVE, "key-2"))
                .build()))
                .contains(Set.of("key-2"));
    }

    @Test
    void testGetKeyValues_caseInsensitiveEqualsScans() {
        assertThat(keyValues(keyTerm(Condition.EQUALS, "key-1")))
                .isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = KeyType.class, names = {
            "STRING", "VARIABLE", "UID_LOOKUP", "HASH_LOOKUP", "INT", "TAGS"})
    void testSearchByKeyMatchesScan(final KeyType keyType, @TempDir final Path tempDir) {
        final PlanBDoc doc = stateDoc(keyType);
        final boolean stringKeys = keyType != KeyType.INT && keyType != KeyType.TAGS;
        try (final StateDb db = StateDb.create(tempDir, doc, false)) {
            db.write(writer -> {
                if (stringKeys) {
                    for (int i = 0; i < KEYS; i++) {
                        db.insert(writer, new State(KeyPrefix.create("key-" + i), ValString.create("value-" + i)));
                    }
                    db.insert(writer, new State(KeyPrefix.create("Key-1"), ValString.create("upper")));
                    db.insert(writer, new State(KeyPrefix.create(LONG_KEY), ValString.create("long")));
                } else if (keyType == KeyType.INT) {
                    for (int i = 0; i < KEYS; i++) {
                        db.insert(writer, new State(KeyPrefix.create(
                                ValInteger.create(i)),
                                ValString.create("value-" + i)));
                    }
                } else {
                    for (int i = 0; i < KEYS; i++) {
                        db.insert(writer, new State(KeyPrefix.create(List.of(
                                new Tag("k", ValString.create("key-" + i)))),
                                ValString.create("value-" + i)));
                    }
                }
            });
        }

        final List<ExpressionOperator> expressions = List.of(
                keyTerm(Condition.EQUALS_CASE_SENSITIVE, "key-7"),
                keyTerm(Condition.EQUALS_CASE_SENSITIVE, "KEY-7"),
                keyTerm(Condition.EQUALS_CASE_SENSITIVE, "missing"),
                keyTerm(Condition.EQUALS_CASE_SENSITIVE, LONG_KEY),
                keyTerm(Condition.EQUALS_CASE_SENSITIVE, "key-1*"),
                keyTerm(Condition.EQUALS_CASE_SENSITIVE, "7"),
                keyTerm(Condition.EQUALS_CASE_SENSITIVE, "k=key-7"),
                keyTerm(Condition.IN, "key-30, key-2 missing key-2 Key-1"),
                keyTerm(Condition.IN, "7 8"),
                keyTerm(Condition.EQUALS, "key-7"),
                ExpressionOperator.builder()
                        .op(Op.OR)
                        .addTerm(keyTermItem(Condition.EQUALS_CASE_SENSITIVE, "key-1"))
                        .addTerm(keyTermItem(Condition.EQUALS_CASE_SENSITIVE, "Key-1"))
                        .build(),
                ExpressionOperator.builder()
                        .addTerm(keyTermItem(Condition.EQUALS_CASE_SENSITIVE, "key-3"))
                        .addTextTerm(StateFields.VALUE_FIELD, Condition.EQUALS, "value-3")
                        .build(),
                ExpressionOperator.builder()
                        .addTerm(keyTermItem(Condition.EQUALS_CASE_SENSITIVE, "key-3"))
                        .addTextTerm(StateFields.VALUE_FIELD, Condition.EQUALS, "nope")
                        .build());

        try (final StateDb db = StateDb.create(tempDir, doc, true)) {
            for (final ExpressionOperator expression : expressions) {
                // Not(not(expression)) matches the same rows but never narrows, so it scans.
                final ExpressionOperator scanned = ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addOperator(ExpressionOperator.builder()
                                .op(Op.NOT)
                                .addOperator(expression)
                                .build())
                        .build();
                assertThat(search(db, expression))
                        .as("%s %s", keyType, expression)
                        .isEqualTo(search(db, scanned));
            }
            if (stringKeys) {
                assertThat(search(db, keyTerm(Condition.EQUALS_CASE_SENSITIVE, "key-7")))
                        .containsExactly(List.of("key-7", "value-7"));
                assertThat(search(db, keyTerm(Condition.EQUALS_CASE_SENSITIVE, LONG_KEY)))
                        .containsExactly(List.of(LONG_KEY, "long"));
                assertThat(search(db, keyTerm(Condition.IN, "key-30, key-2 missing key-2 Key-1")))
                        .hasSize(3);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = KeyType.class, names = {
            "STRING", "TERMINATED_STRING", "VARIABLE", "UID_LOOKUP", "HASH_LOOKUP", "INT"})
    void testTemporalSearchByKeyMatchesScan(final KeyType keyType, @TempDir final Path tempDir) {
        final PlanBDoc doc = PlanBDoc.builder()
                .uuid(UUID.randomUUID().toString())
                .name("temporal")
                .stateType(StateType.TEMPORAL_STATE)
                .settings(new TemporalStateSettings.Builder()
                        .maxStoreSize(ByteSize.ofMebibytes(100).getBytes())
                        .keySchema(new TemporalStateKeySchema.Builder().keyType(keyType).build())
                        .build())
                .build();
        final boolean stringKeys = keyType != KeyType.INT;
        try (final TemporalStateDb db = TemporalStateDb.create(tempDir, doc, false)) {
            db.write(writer -> {
                // Several times for each key, and keys that start with other keys, e.g. key-1 and key-10.
                for (int time = 0; time < 3; time++) {
                    final Instant instant = Instant.ofEpochSecond(1_000_000L + time * 60L);
                    for (int i = 0; i < KEYS; i++) {
                        final KeyPrefix key = stringKeys
                                ? KeyPrefix.create("key-" + i)
                                : KeyPrefix.create(ValInteger.create(i));
                        db.insert(writer, new TemporalState(new TemporalKey(key, instant),
                                ValString.create("value-" + i + "-" + time)));
                    }
                    if (stringKeys) {
                        db.insert(writer, new TemporalState(new TemporalKey(KeyPrefix.create(LONG_KEY), instant),
                                ValString.create("long-" + time)));
                    }
                }
            });
        }

        final List<ExpressionOperator> expressions = List.of(
                keyTerm(Condition.EQUALS_CASE_SENSITIVE, "key-1"),
                keyTerm(Condition.EQUALS_CASE_SENSITIVE, "key-10"),
                keyTerm(Condition.EQUALS_CASE_SENSITIVE, "missing"),
                keyTerm(Condition.EQUALS_CASE_SENSITIVE, LONG_KEY),
                keyTerm(Condition.EQUALS_CASE_SENSITIVE, "7"),
                keyTerm(Condition.IN, "key-10 key-1 key-11 key-1 missing"),
                ExpressionOperator.builder()
                        .addTerm(keyTermItem(Condition.EQUALS_CASE_SENSITIVE, "key-3"))
                        .addTextTerm(TemporalStateFields.VALUE_FIELD, Condition.EQUALS, "value-3-1")
                        .build());

        try (final TemporalStateDb db = TemporalStateDb.create(tempDir, doc, true)) {
            for (final ExpressionOperator expression : expressions) {
                final ExpressionOperator scanned = ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addOperator(ExpressionOperator.builder()
                                .op(Op.NOT)
                                .addOperator(expression)
                                .build())
                        .build();
                assertThat(searchTemporal(db, expression))
                        .as("%s %s", keyType, expression)
                        .isEqualTo(searchTemporal(db, scanned));
            }
            if (stringKeys) {
                assertThat(searchTemporal(db, keyTerm(Condition.EQUALS_CASE_SENSITIVE, "key-1")))
                        .extracting(List::getFirst)
                        .containsExactly("key-1", "key-1", "key-1");
                assertThat(searchTemporal(db, keyTerm(Condition.IN, "key-10 key-1 key-11 key-1 missing")))
                        .hasSize(9);
                assertThat(searchTemporal(db, keyTerm(Condition.EQUALS_CASE_SENSITIVE, LONG_KEY)))
                        .hasSize(3);
            }
        }
    }

    private static List<List<String>> searchTemporal(final TemporalStateDb db,
                                                     final ExpressionOperator expression) {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create(TemporalStateFields.KEY);
        fieldIndex.create(TemporalStateFields.EFFECTIVE_TIME);
        fieldIndex.create(TemporalStateFields.VALUE);
        final List<List<String>> rows = new ArrayList<>();
        db.search(new ExpressionCriteria(expression),
                fieldIndex,
                DATE_TIME_SETTINGS,
                FACTORY,
                values -> rows.add(Arrays.stream(values).map(Val::toString).toList()));
        return rows;
    }

    private static List<List<String>> search(final StateDb db, final ExpressionOperator expression) {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create(StateFields.KEY);
        fieldIndex.create(StateFields.VALUE);
        final List<List<String>> rows = new ArrayList<>();
        db.search(new ExpressionCriteria(expression),
                fieldIndex,
                DATE_TIME_SETTINGS,
                FACTORY,
                values -> rows.add(Arrays.stream(values).map(Val::toString).toList()));
        return rows;
    }

    private static Optional<Set<String>> keyValues(final ExpressionOperator expression) {
        return PlanBSearchHelper.getKeyValues(expression, StateFields.KEY, FACTORY, DATE_TIME_SETTINGS);
    }

    private static ExpressionOperator keyTerm(final Condition condition, final String value) {
        return ExpressionOperator.builder().addTerm(keyTermItem(condition, value)).build();
    }

    private static ExpressionTerm keyTermItem(final Condition condition, final String value) {
        return ExpressionTerm.builder()
                .field(StateFields.KEY)
                .condition(condition)
                .value(value)
                .build();
    }

    private static PlanBDoc stateDoc(final KeyType keyType) {
        return PlanBDoc.builder()
                .uuid(UUID.randomUUID().toString())
                .name("state")
                .stateType(StateType.STATE)
                .settings(new StateSettings.Builder()
                        .maxStoreSize(ByteSize.ofMebibytes(100).getBytes())
                        .keySchema(new StateKeySchema.Builder().keyType(keyType).build())
                        .build())
                .build();
    }
}
