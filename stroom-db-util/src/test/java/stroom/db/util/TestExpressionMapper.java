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

package stroom.db.util;

import stroom.config.common.CommonDbConfig;
import stroom.query.api.ExpressionOperator;
import stroom.query.common.v2.DateExpressionParser;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.common.v2.IndexSearchPlan;
import stroom.query.common.v2.WhereCheck;
import stroom.query.language.cases.SourceCases;
import stroom.query.language.cases.SourceCases.SourceCase;
import stroom.query.language.cases.SourceCases.SourceRow;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.test.common.util.db.DbTestUtil;

import org.assertj.core.api.Assumptions;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Table;
import org.jooq.impl.DSL;
import org.jooq.impl.SQLDataType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import javax.sql.DataSource;

/// Runs the table of cases of data sources, `sources.md`, against the SQL that Stroom's own stores, as the Meta
/// Store, search by, in a table whose text has MySQL's collation, which ignores case and accents. A typed term is
/// searched exactly all the same, and Stroom checks each row for what SQL doesn't search, as a search of a store
/// does, so each case finds just its rows.
class TestExpressionMapper {

    private static final String MODULE_NAME = "test-expression-mapper-cases";
    private static final Table<?> ROWS = DSL.table("source_rows");
    private static final Field<Integer> ROW = DSL.field("row_id", SQLDataType.INTEGER);
    private static final Field<String> NAME = DSL.field("name", SQLDataType.VARCHAR(255));
    private static final Field<Long> COUNT = DSL.field("count", SQLDataType.BIGINT);
    private static final Field<Double> SIZE = DSL.field("size", SQLDataType.DOUBLE);
    private static final Field<Long> TIME = DSL.field("time_ms", SQLDataType.BIGINT);

    private static DataSource dataSource;

    @BeforeAll
    static void createRows() throws SQLException {
        // Not shared, so it is a database of its own.
        dataSource = DbTestUtil.createTestDataSource(new CommonDbConfig(), MODULE_NAME, true, false);
        try (final Connection connection = dataSource.getConnection()) {
            final DSLContext context = JooqUtil.createContext(connection);
            context.execute("""
                    CREATE TABLE source_rows (
                      row_id INT NOT NULL PRIMARY KEY,
                      name VARCHAR(255) COLLATE utf8mb4_0900_ai_ci,
                      count BIGINT,
                      size DOUBLE,
                      time_ms BIGINT
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci""");
            for (final SourceRow row : SourceCases.rows()) {
                final Object time = row.plain(SourceCases.TIME);
                context.insertInto(ROWS, ROW, NAME, COUNT, SIZE, TIME)
                        .values(row.number(),
                                (String) row.plain(SourceCases.NAME),
                                (Long) row.plain(SourceCases.COUNT),
                                (Double) row.plain(SourceCases.SIZE),
                                (Long) time)
                        .execute();
            }
        }
    }

    @AfterAll
    static void dropRows() throws Exception {
        // The pool is the test's own, so it is closed before its database goes.
        if (dataSource instanceof final AutoCloseable closeable) {
            closeable.close();
        }
        DbTestUtil.dropThreadTestDatabase(false);
    }

    /// Each case finds just its rows.
    ///
    /// @return A test for each case.
    @TestFactory
    Stream<DynamicTest> sources() {
        return SourceCases.cases()
                .stream()
                .map(sourceCase -> DynamicTest.dynamicTest(sourceCase.name(), () -> test(sourceCase)));
    }

    private static void test(final SourceCase sourceCase) throws SQLException {
        Assumptions.assumeThat(sourceCase.isDue()).as("Holds from stage %s", sourceCase.c().stage()).isTrue();
        final ExpressionMapper mapper = new ExpressionMapper(
                new TermHandlerFactory(() -> null, () -> null, () -> null), null);
        mapper.map(SourceCases.FIELDS.get(0), NAME, value -> value);
        mapper.map(SourceCases.FIELDS.get(1), COUNT, Long::valueOf);
        mapper.map(SourceCases.FIELDS.get(2), SIZE, Double::valueOf);
        mapper.map(SourceCases.FIELDS.get(3), TIME, value -> DateExpressionParser.getMs(SourceCases.TIME, value,
                SourceCases.dateTimeSettings()));
        final IndexSearchPlan plan = IndexSearchPlan.exactTerms(SourceCases.FIELDS);
        final ExpressionOperator where = sourceCase.expression();
        final Condition condition = mapper.apply(plan.searched(where).orElse(null));
        final FieldIndex fieldIndex = new FieldIndex();
        final Optional<WhereCheck> check = WhereCheck.create(
                where,
                plan::isChecked,
                fieldIndex,
                plan::fieldType,
                SourceCases.dateTimeSettings(),
                new ExpressionPredicateFactory(),
                message -> {
                });
        final Set<Integer> found = new TreeSet<>();
        try (final Connection connection = dataSource.getConnection()) {
            JooqUtil.createContext(connection)
                    .select(ROW, NAME, COUNT, SIZE, TIME)
                    .from(ROWS)
                    .where(condition)
                    .fetch()
                    .forEach(record -> {
                        if (check.map(c -> c.test(values(fieldIndex, record.value2(), record.value3(),
                                record.value4(), record.value5()))).orElse(true)) {
                            found.add(record.value1());
                        }
                    });
        }
        SourceCases.assertFindsExactly(sourceCase, found);
    }

    // The values of a row, as a store gives them, at the places of the fields of the field index.
    private static Val[] values(final FieldIndex fieldIndex,
                                final String name,
                                final Long count,
                                final Double size,
                                final Long time) {
        final Val[] values = new Val[fieldIndex.size()];
        put(values, fieldIndex, SourceCases.NAME, name == null
                ? ValNull.INSTANCE
                : ValString.create(name));
        put(values, fieldIndex, SourceCases.COUNT, count == null
                ? ValNull.INSTANCE
                : ValLong.create(count));
        put(values, fieldIndex, SourceCases.SIZE, size == null
                ? ValNull.INSTANCE
                : ValDouble.create(size));
        put(values, fieldIndex, SourceCases.TIME, time == null
                ? ValNull.INSTANCE
                : ValDateTime.ofStored(time));
        return values;
    }

    private static void put(final Val[] values, final FieldIndex fieldIndex, final String field, final Val value) {
        final Integer pos = fieldIndex.getPos(field);
        if (pos != null && pos < values.length) {
            values[pos] = value;
        }
    }
}
