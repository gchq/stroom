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

package stroom.meta.impl.db.migration;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// Tests `V08_00_00_005__meta_attribute_cols.sql`, which adds the stream attribute columns to `meta`, copies the
/// values held in `meta_val` into them, then drops `meta_val` and `meta_key`.
class TestV08_00_00_005 extends AbstractMetaMigrationTest {

    private static final List<String> ATTRIBUTE_COLUMNS = List.of(
            "rec_read",
            "rec_write",
            "rec_info",
            "rec_warn",
            "rec_error",
            "rec_fatal",
            "duration",
            "file_size",
            "raw_size");

    // More than one batch of the migration.
    private static final int MANY_STREAMS = 10_500;
    private static final long FIRST_MANY_STREAMS_ID = 1_000;

    private static final long ALL_KEYS_ID = 1;
    private static final long SOME_KEYS_ID = 2;
    private static final long NO_KEYS_ID = 3;
    private static final long MISSING_META_ID = 999_999;
    private static final long MISSING_META_VALUE = 31;

    @Override
    protected String getTestDataScript() {
        return scriptBuilder()
                .append("""
                        insert into meta_feed (name) values ('FEED');
                        SET @feedId = (SELECT LAST_INSERT_ID());
                        insert into meta_type (name) values ('Raw Events');
                        SET @typeId = (SELECT LAST_INSERT_ID());

                        insert into meta_key (id, name, field_type) values
                            (1, 'Read Count', 1),
                            (2, 'Write Count', 1),
                            (3, 'Info Count', 1),
                            (4, 'Warning Count', 1),
                            (5, 'Error Count', 1),
                            (6, 'Fatal Error Count', 1),
                            (7, 'Duration', 2),
                            (8, 'File Size', 3),
                            (9, 'Raw Size', 3),
                            (10, 'Custom', 1);
                        """)
                .append(insertMeta(ALL_KEYS_ID))
                .append(insertMeta(SOME_KEYS_ID))
                .append(insertMeta(NO_KEYS_ID))
                .append("""
                        insert into meta_val (create_time, meta_id, meta_key_id, val) values
                            (1, %1$s, 1, 11),
                            (1, %1$s, 2, 12),
                            (1, %1$s, 3, 13),
                            (1, %1$s, 4, 14),
                            (1, %1$s, 5, 15),
                            (1, %1$s, 6, 16),
                            (1, %1$s, 7, 17),
                            (1, %1$s, 8, 18),
                            (1, %1$s, 9, 19),
                            (1, %2$s, 5, 25),
                            (1, %2$s, 10, 210),
                            (1, %3$s, 1, %4$s);
                        """.formatted(ALL_KEYS_ID, SOME_KEYS_ID, MISSING_META_ID, MISSING_META_VALUE))
                .append("""
                        insert into meta (id, create_time, status, feed_id, type_id)
                        with digit as (
                            select 0 d union all select 1 union all select 2 union all select 3 union all select 4
                            union all select 5 union all select 6 union all select 7 union all select 8
                            union all select 9)
                        select id, 1, 0, @feedId, @typeId
                        from (
                            select %1$s + a.d + (10 * b.d) + (100 * c.d) + (1000 * d.d) + (10000 * e.d) id
                            from digit a, digit b, digit c, digit d, digit e) ids
                        where id < %2$s;

                        insert into meta_val (create_time, meta_id, meta_key_id, val)
                        select 1, id, 1, id
                        from meta
                        where id >= %1$s;

                        insert into meta_val (create_time, meta_id, meta_key_id, val)
                        select 1, id, 9, id * 2
                        from meta
                        where id >= %1$s;
                        """.formatted(FIRST_MANY_STREAMS_ID, FIRST_MANY_STREAMS_ID + MANY_STREAMS))
                .build();
    }

    @Test
    void testAllKeysCopied() {
        assertThat(getAttributes(ALL_KEYS_ID))
                .containsExactly(11L, 12L, 13L, 14L, 15L, 16L, 17L, 18L, 19L);
    }

    @Test
    void testUnknownKeyNotCopied() {
        assertThat(getAttributes(SOME_KEYS_ID))
                .containsExactly(null, null, null, null, 25L, null, null, null, null);
    }

    @Test
    void testStreamWithoutValuesLeftNull() {
        assertThat(getAttributes(NO_KEYS_ID))
                .containsOnlyNulls()
                .hasSize(ATTRIBUTE_COLUMNS.size());
    }

    @Test
    void testValuesForMissingStreamNotCopied() {
        // The value is only held for a stream that is not in meta, so must not turn up on any stream that is.
        assertThat(getSingleValue("select count(*) from meta where rec_read = " + MISSING_META_VALUE, int.class))
                .isZero();
    }

    @Test
    void testEveryBatchCopied() {
        assertThat(getSingleValue("""
                        select count(*)
                        from meta
                        where id >= %s
                        and rec_read = id
                        and raw_size = id * 2
                        and rec_write is null""".formatted(FIRST_MANY_STREAMS_ID),
                int.class))
                .isEqualTo(MANY_STREAMS);
    }

    @Test
    void testColumnsAreNullableBigints() {
        assertThat(getRows("""
                        select column_name, data_type, is_nullable
                        from information_schema.columns
                        where table_schema = database()
                        and table_name = 'meta'
                        and column_name in ('rec_read', 'rec_write', 'rec_info', 'rec_warn', 'rec_error',
                            'rec_fatal', 'duration', 'file_size', 'raw_size')
                        order by ordinal_position""",
                rec -> rec.get(0, String.class) + " " + rec.get(1, String.class) + " " + rec.get(2, String.class)))
                .containsExactlyElementsOf(ATTRIBUTE_COLUMNS.stream()
                        .map(column -> column + " bigint YES")
                        .toList());
    }

    @Test
    void testOldTablesAreDropped() {
        assertThat(getSingleValue("""
                        select count(*)
                        from information_schema.tables
                        where table_schema = database()
                        and table_name in ('meta_val', 'meta_key')""",
                int.class)).isZero();
    }

    @Test
    void testProceduresAreRemoved() {
        assertThat(getSingleValue("""
                        select count(*)
                        from information_schema.routines
                        where routine_schema = database()
                        and routine_name like 'meta_attribute_cols%'""",
                int.class)).isZero();
    }

    private List<Long> getAttributes(final long metaId) {
        return getRows("select " + String.join(", ", ATTRIBUTE_COLUMNS) + " from meta where id = " + metaId,
                rec -> ATTRIBUTE_COLUMNS.stream()
                        .map(column -> rec.get(column, Long.class))
                        .toList())
                .getFirst();
    }

    private static String insertMeta(final long id) {
        return """
                insert into meta (id, create_time, status, feed_id, type_id)
                values (%s, 1, 0, @feedId, @typeId);
                """.formatted(id);
    }
}
