/*
 * Copyright 2025 Crown Copyright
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

import stroom.bytebuffer.impl6.ByteBufferFactoryImpl;
import stroom.bytebuffer.impl6.ByteBuffers;
import stroom.entity.shared.ExpressionCriteria;
import stroom.planb.impl.InstantRange;
import stroom.planb.impl.dao.StateKeyTestUtil.ValueFunction;
import stroom.planb.impl.dao.session.SessionDb;
import stroom.planb.impl.dao.session.SessionFields;
import stroom.planb.impl.dao.session.SessionRequest;
import stroom.planb.impl.data.value.Session;
import stroom.planb.impl.serde.keyprefix.KeyPrefix;
import stroom.planb.shared.KeyType;
import stroom.planb.shared.PlanBDoc;
import stroom.planb.shared.SessionKeySchema;
import stroom.planb.shared.SessionSettings;
import stroom.planb.shared.TemporalPrecision;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDate;
import stroom.util.io.ByteSize;
import stroom.util.io.FileUtil;
import stroom.util.shared.PageRequest;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

class TestSessionDb {

    private static final int ITERATIONS = 100;
    private static final SessionSettings BASIC_SETTINGS = new SessionSettings
            .Builder()
            .maxStoreSize(ByteSize.ofGibibytes(100).getBytes())
            .build();
    private static final PlanBDoc DOC = getDoc(BASIC_SETTINGS);
    private static final ByteBuffers BYTE_BUFFERS = new ByteBuffers(new ByteBufferFactoryImpl());

    @Test
    void test(@TempDir final Path tempDir) {
        final Ranges ranges = testWrite(tempDir);

        final KeyPrefix key = KeyPrefix.create("TEST");
        final Instant refTime = Instant.parse("2000-01-01T00:00:00.000Z");
        final InstantRange highRange = ranges.highRange;
        final InstantRange lowRange = ranges.lowRange;

        try (final SessionDb db = SessionDb.create(
                tempDir,
                BYTE_BUFFERS,
                DOC,
                true)) {
            assertThat(db.count()).isEqualTo(109);
            testGet(db, key, refTime, 10);

            checkState(db, i -> key, highRange.max(), true);
            checkState(db, i -> key, highRange.min(), true);
            checkState(db, i -> key, lowRange.max(), true);
            checkState(db, i -> key, lowRange.min(), true);
            checkState(db, i -> key, highRange.max().plusMillis(1), false);
            checkState(db, i -> key, lowRange.min().minusMillis(1), false);

            final ExpressionOperator expression = ExpressionOperator.builder()
                    .addTextTerm(SessionFields.KEY_FIELD, Condition.EQUALS, "TEST")
                    .build();
            final ExpressionCriteria criteria = new ExpressionCriteria(expression);

            final FieldIndex fieldIndex = new FieldIndex();
            fieldIndex.create(SessionFields.KEY);
            fieldIndex.create(SessionFields.START);
            fieldIndex.create(SessionFields.END);

            final InstantRange outerRange = InstantRange.combine(highRange, lowRange);
            final ValDate minTime = ValDate.create(outerRange.min());
            final ValDate maxTime = ValDate.create(outerRange.max());
            final List<Val[]> results = new ArrayList<>();
            final ExpressionPredicateFactory expressionPredicateFactory = new ExpressionPredicateFactory();
            db.search(
                    criteria,
                    fieldIndex,
                    null,
                    expressionPredicateFactory,
                    results::add);
            assertThat(results.size()).isEqualTo(1);
            assertThat(results.getFirst()[0].toString()).isEqualTo("TEST");
            assertThat(results.getFirst()[1]).isEqualTo(minTime);
            assertThat(results.getFirst()[2]).isEqualTo(maxTime);
        }
    }

    /// getState reads back from the requested time to the start of the key's own sessions. Sessions
    /// of the keys either side must never be returned, nor the key's own later sessions.
    @Test
    void testGetStateStaysWithinItsKey(@TempDir final Path tempDir) {
        final Instant t0 = Instant.parse("2000-01-01T00:00:00.000Z");
        // Plain string keys, so keys sort by their text and "a" and "c" are next to "b".
        final PlanBDoc doc = getDoc(new SessionSettings.Builder()
                .maxStoreSize(ByteSize.ofGibibytes(1).getBytes())
                .keySchema(new SessionKeySchema.Builder()
                        .keyType(KeyType.STRING)
                        .build())
                .build());
        try (final SessionDb db = SessionDb.create(tempDir, BYTE_BUFFERS, doc, false)) {
            db.write(writer -> {
                // "a" sorts just below "b" and "c" just above it, and both span every time used.
                insertSession(db, writer, "a", t0, 0, 10);
                insertSession(db, writer, "b", t0, 1, 2);
                insertSession(db, writer, "b", t0, 3, 5);
                insertSession(db, writer, "b", t0, 6, 7);
                insertSession(db, writer, "c", t0, 0, 10);
            });
        }

        try (final SessionDb db = SessionDb.create(tempDir, BYTE_BUFFERS, doc, true)) {
            // Before, between and after the key's sessions: nothing, not a neighbour's session.
            assertThat(getStateHours(db, "b", t0, 0.5)).isNull();
            assertThat(getStateHours(db, "b", t0, 2.5)).isNull();
            assertThat(getStateHours(db, "b", t0, 8)).isNull();
            // In a session, including at its start and end, and never a later session.
            assertThat(getStateHours(db, "b", t0, 1)).isEqualTo("b 1-2");
            assertThat(getStateHours(db, "b", t0, 1.5)).isEqualTo("b 1-2");
            assertThat(getStateHours(db, "b", t0, 2)).isEqualTo("b 1-2");
            assertThat(getStateHours(db, "b", t0, 4)).isEqualTo("b 3-5");
            assertThat(getStateHours(db, "b", t0, 6.5)).isEqualTo("b 6-7");
            // The first and last keys in the store.
            assertThat(getStateHours(db, "a", t0, 5)).isEqualTo("a 0-10");
            assertThat(getStateHours(db, "c", t0, 5)).isEqualTo("c 0-10");
            // Keys with no sessions, between and beyond the stored ones.
            assertThat(getStateHours(db, "bb", t0, 5)).isNull();
            assertThat(getStateHours(db, "d", t0, 5)).isNull();
        }
    }

    private static void insertSession(final SessionDb db,
                                      final LmdbWriter writer,
                                      final String key,
                                      final Instant t0,
                                      final int startHour,
                                      final int endHour) {
        db.insert(writer, Session.builder()
                .prefix(KeyPrefix.create(key))
                .start(t0.plusSeconds(startHour * 3600L))
                .end(t0.plusSeconds(endHour * 3600L))
                .build());
    }

    /// The session getState finds, as "key startHour-endHour", or null.
    private static String getStateHours(final SessionDb db,
                                        final String key,
                                        final Instant t0,
                                        final double hour) {
        final Session session = db.getState(new SessionRequest(
                KeyPrefix.create(key),
                t0.plusSeconds((long) (hour * 3600))));
        if (session == null) {
            return null;
        }
        return session.getPrefix().getVal()
               + " " + (session.getStart().getEpochSecond() - t0.getEpochSecond()) / 3600
               + "-" + (session.getEnd().getEpochSecond() - t0.getEpochSecond()) / 3600;
    }

    @Test
    void testSessionQuery() throws IOException {
        final Path dbDir = Files.createTempDirectory("stroom");
        final KeyPrefix prefix = KeyPrefix.create("User1");
        final Instant refTime = Instant.parse("2025-12-01T00:00:00.000Z");
        // Outer try so the dir (created outside @TempDir) is deleted after the db
        // try-with-resources has closed the env
        try (final SessionDb db = SessionDb.create(dbDir, BYTE_BUFFERS, DOC, false)) {
            db.write(writer -> {
                Instant day = refTime;
                for (int i = 0; i < 9; i++) {
                    for (int j = 6; j < 15; j++) {
                        final Instant start = day.plus(j, ChronoUnit.HOURS);
                        final Instant end = day.plus(j + 1, ChronoUnit.HOURS);
                        final Session session = Session.builder().prefix(prefix).start(start).end(end).build();
                        db.insert(writer, session);
                    }
                    day = day.plus(1, ChronoUnit.DAYS);
                }
            });

            final FieldIndex fieldIndex = new FieldIndex();
            fieldIndex.create(SessionFields.KEY);
            fieldIndex.create(SessionFields.START);
            fieldIndex.create(SessionFields.END);
            final ExpressionCriteria criteria = new ExpressionCriteria(
                    PageRequest.unlimited(),
                    Collections.emptyList(),
                    ExpressionOperator.builder().build());
            final DateTimeSettings dateTimeSettings = DateTimeSettings.builder().build();
            final List<Val[]> results = new ArrayList<>();
            final ExpressionPredicateFactory expressionPredicateFactory = new ExpressionPredicateFactory();
            db.search(
                    criteria,
                    fieldIndex,
                    dateTimeSettings,
                    expressionPredicateFactory,
                    results::add);

            // Assert the data is as expected.
            validateResults(results, refTime, 9);

            // Condense and delete.
            db.condense(Instant.parse("2025-12-07T00:10:00.000Z"));
            db.runRetention(Instant.parse("2025-12-04T00:10:00.000Z"), true);

            results.clear();
            db.search(
                    criteria,
                    fieldIndex,
                    dateTimeSettings,
                    expressionPredicateFactory,
                    results::add);

            // Assert the data is as expected.
            validateResults(results, refTime.plus(3, ChronoUnit.DAYS), 6);
        } finally {
            FileUtil.deleteDir(dbDir);
        }
    }

    private void validateResults(final List<Val[]> results,
                                 final Instant refTime,
                                 final int expectedSize) {
        assertThat(results.size()).isEqualTo(expectedSize);
        Instant day = refTime;
        for (final Val[] vals : results) {
            final Instant start = day.plus(6, ChronoUnit.HOURS);
            final Instant end = day.plus(15, ChronoUnit.HOURS);
            assertThat(vals[1]).isEqualTo(ValDate.create(start));
            assertThat(vals[2]).isEqualTo(ValDate.create(end));
            day = day.plus(1, ChronoUnit.DAYS);
        }
    }

    @TestFactory
    Collection<DynamicTest> testMultiWrite() {
        return createMultiKeyTest(1, false);
    }

    @TestFactory
    Collection<DynamicTest> testMultiWritePerformance() {
        return createMultiKeyTest(ITERATIONS, false);
    }

    @TestFactory
    Collection<DynamicTest> testMultiWriteRead() {
        return createMultiKeyTest(1, true);
    }

    @TestFactory
    Collection<DynamicTest> testMultiWriteReadPerformance() {
        return createMultiKeyTest(ITERATIONS, true);
    }

    Collection<DynamicTest> createMultiKeyTest(final int iterations, final boolean read) {
        final Instant refTime = Instant.parse("2000-01-01T00:00:00.000Z");
        final List<DynamicTest> tests = new ArrayList<>();
        for (final ValueFunction valueFunction : StateKeyTestUtil.getValueFunctions()) {
            for (final TemporalPrecision temporalPrecision : TemporalPrecision.values()) {

                tests.add(DynamicTest.dynamicTest("Value type = " + valueFunction +
                                                  ", Temporal precision = " + temporalPrecision,
                        () -> {
                            final SessionSettings settings = new SessionSettings
                                    .Builder()
                                    .keySchema(new SessionKeySchema.Builder()
                                            .keyType(valueFunction.stateValueType())
                                            .temporalPrecision(temporalPrecision)
                                            .build())
                                    .build();

                            Path path = null;
                            try {
                                path = Files.createTempDirectory("stroom");

                                testWrite(path, settings, iterations,
                                        valueFunction.function(), refTime);
                                if (read) {
                                    testSimpleRead(path, settings, iterations,
                                            valueFunction.function(), refTime);
                                }

                            } catch (final IOException e) {
                                throw new UncheckedIOException(e);
                            } finally {
                                if (path != null) {
                                    FileUtil.deleteDir(path);
                                }
                            }
                        }));
            }
        }
        return tests;
    }

    private void testWrite(final Path dbDir,
                           final SessionSettings settings,
                           final int insertRows,
                           final Function<Integer, KeyPrefix> valueFunction,
                           final Instant refTime) {
        try (final SessionDb db = SessionDb.create(dbDir, BYTE_BUFFERS, getDoc(settings), false)) {
            insertData(db, valueFunction, refTime, insertRows, 0);
        }
    }

    private void testSimpleRead(final Path dbDir,
                                final SessionSettings settings,
                                final int rows,
                                final Function<Integer, KeyPrefix> valueFunction,
                                final Instant time) {
        try (final SessionDb db = SessionDb.create(dbDir, BYTE_BUFFERS, getDoc(settings), true)) {
            for (int i = 0; i < rows; i++) {
                final KeyPrefix key = valueFunction.apply(i);
                final Session session = db.getState(new SessionRequest(key, time));
                assertThat(session).isNotNull();
                assertThat(session.getPrefix().getVal().type()).isEqualTo(key.getVal().type());
                assertThat(session.getPrefix().getVal()).isEqualTo(key.getVal());
            }
        }
    }

    @Test
    void testMerge(@TempDir final Path rootDir) throws IOException {
        final Path dbPath1 = rootDir.resolve("db1");
        final Path dbPath2 = rootDir.resolve("db2");
        Files.createDirectory(dbPath1);
        Files.createDirectory(dbPath2);

        testWrite(dbPath1);
        testWrite(dbPath2);

        try (final SessionDb db = SessionDb.create(dbPath1, BYTE_BUFFERS, DOC, false)) {
            db.merge(dbPath2);
        }
    }

    @Test
    void testCondenseAndDelete(@TempDir final Path rootDir) throws IOException {
        final Path dbPath = rootDir.resolve("db");
        Files.createDirectory(dbPath);

        testWrite(dbPath);

        try (final SessionDb db = SessionDb.create(dbPath, BYTE_BUFFERS, DOC, false)) {
            assertThat(db.count()).isEqualTo(109);
            db.condense(Instant.now());
            db.runRetention(Instant.MIN, true);
            assertThat(db.count()).isEqualTo(1);
            db.condense(Instant.now());
            db.runRetention(Instant.now(), true);
            assertThat(db.count()).isEqualTo(0);
        }
    }

    @Test
    void testCondenseKeepsTheEndOfASessionWithOneNestedInIt(@TempDir final Path rootDir) {
        final KeyPrefix prefix = KeyPrefix.create("User1");
        final Instant refTime = Instant.parse("2025-12-01T00:00:00.000Z");
        try (final SessionDb db = SessionDb.create(rootDir, BYTE_BUFFERS, DOC, false)) {
            db.write(writer -> {
                db.insert(writer, session(prefix, refTime, 0, 10));
                db.insert(writer, session(prefix, refTime, 2, 5));
            });

            db.condense(refTime.plus(1, ChronoUnit.DAYS));

            // Before, the merged session took the nested one's end, so ended at 5 hours
            assertThat(db.count()).isEqualTo(1);
            assertThat(db.get(session(prefix, refTime, 0, 10))).isNotNull();
        }
    }

    @Test
    void testCondenseMergesASessionInsideTheMergedOne(@TempDir final Path rootDir) {
        final KeyPrefix prefix = KeyPrefix.create("User1");
        final Instant refTime = Instant.parse("2025-12-01T00:00:00.000Z");
        try (final SessionDb db = SessionDb.create(rootDir, BYTE_BUFFERS, DOC, false)) {
            db.write(writer -> {
                db.insert(writer, session(prefix, refTime, 0, 10));
                db.insert(writer, session(prefix, refTime, 2, 5));
                db.insert(writer, session(prefix, refTime, 7, 8));
                db.insert(writer, session(prefix, refTime, 9, 12));
            });

            db.condense(refTime.plus(1, ChronoUnit.DAYS));

            // The 7 to 8 hour session overlaps the merged 0 to 10, though not the 2 to 5 before it
            assertThat(db.count()).isEqualTo(1);
            assertThat(db.get(session(prefix, refTime, 0, 12))).isNotNull();
        }
    }

    // A session from `startHours` to `endHours` after `refTime`
    private static Session session(final KeyPrefix prefix,
                                   final Instant refTime,
                                   final int startHours,
                                   final int endHours) {
        return Session.builder()
                .prefix(prefix)
                .start(refTime.plus(startHours, ChronoUnit.HOURS))
                .end(refTime.plus(endHours, ChronoUnit.HOURS))
                .build();
    }

    private Ranges testWrite(final Path dbDir) {
        final KeyPrefix key = KeyPrefix.create("TEST");
        final Instant refTime = Instant.parse("2000-01-01T00:00:00.000Z");
        final InstantRange highRange;
        final InstantRange lowRange;
        try (final SessionDb db = SessionDb.create(dbDir, BYTE_BUFFERS, DOC, false)) {
            highRange = insertData(db, i -> key, refTime, 100, 10);
            lowRange = insertData(db, i -> key, refTime, 10, -10);
        }
        return new Ranges(highRange, lowRange);
    }

    private record Ranges(InstantRange highRange,
                          InstantRange lowRange) {

    }

    private void testGet(final SessionDb db,
                         final KeyPrefix key,
                         final Instant refTime,
                         final long deltaSeconds) {
        final Session k = Session.builder().start(refTime).end(refTime.plusSeconds(deltaSeconds)).prefix(key).build();
        final Session session = db.get(k);
        assertThat(session).isNotNull();
        assertThat(session.getPrefix()).isEqualTo(key);
    }

    private void checkState(final SessionDb db,
                            final Function<Integer, KeyPrefix> valueFunction,
                            final Instant time,
                            final boolean expected) {
        final SessionRequest request = new SessionRequest(valueFunction.apply(0), time);
        final Session session = db.getState(request);
        assertThat(session != null).isEqualTo(expected);
    }

    private InstantRange insertData(final SessionDb db,
                                    final Function<Integer, KeyPrefix> valueFunction,
                                    final Instant refTime,
                                    final int rows,
                                    final long deltaSeconds) {
        final AtomicReference<InstantRange> reference = new AtomicReference<>();
        db.write(writer -> {
            Instant min = refTime;
            Instant max = refTime;
            for (int i = 0; i < rows; i++) {
                final Instant start = refTime.plusSeconds(i * deltaSeconds);
                final Instant end = start.plusSeconds(Math.abs(deltaSeconds));
                if (start.isBefore(min)) {
                    min = start;
                }
                if (end.isAfter(max)) {
                    max = end;
                }

                final Session session = Session.builder().prefix(valueFunction.apply(i)).start(start).end(end).build();
                db.insert(writer, session);
            }
            reference.set(new InstantRange(min, max));
        });
        return reference.get();
    }

    private static PlanBDoc getDoc(final SessionSettings settings) {
        return PlanBDoc.builder().uuid(UUID.randomUUID().toString()).name("test").settings(settings).build();
    }
}
