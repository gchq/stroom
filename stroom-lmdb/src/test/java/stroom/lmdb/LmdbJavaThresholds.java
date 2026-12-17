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

package stroom.lmdb;

import java.lang.reflect.Field;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

/// Reads the thresholds lmdbjava is actually using to end ranges by key address.
///
/// lmdbjava reads its threshold properties once per JVM, when it first iterates, and a property of 0
/// turns ending by address off for every range whatever the range sets. A test that checks ending by
/// address can therefore be quietly testing nothing if something earlier in the same JVM set the
/// properties to 0, e.g. by loading a Stroom env wrapper (see `stroom.lmdb.LmdbJavaDefaults`).
final class LmdbJavaThresholds {

    static final int DEFAULT_RANGE_THRESHOLD = 32;
    static final int DEFAULT_PREFIX_THRESHOLD = 128;
    /// Set by stroom-lmdb's `lmdbjavaRangeTest` task, which runs tests that need lmdbjava's defaults.
    static final String RANGE_TEST_PROPERTY = "stroom.lmdbjavaRangeTest";

    private LmdbJavaThresholds() {
        // Static methods only.
    }

    /// Fails unless lmdbjava is using its own default thresholds in this JVM.
    ///
    /// @param testName The test that needs them, for the failure message.
    static void assertDefaults(final String testName) {
        assertThat(read("ADDRESS_THRESHOLD"))
                .as("%s needs lmdbjava's default range threshold; run it in a JVM of its own "
                    + "without lmdbjava.range.threshold set", testName)
                .isEqualTo(DEFAULT_RANGE_THRESHOLD);
        assertThat(read("PREFIX_THRESHOLD"))
                .as("%s needs lmdbjava's default prefix threshold; run it in a JVM of its own "
                    + "without lmdbjava.prefix.threshold set", testName)
                .isEqualTo(DEFAULT_PREFIX_THRESHOLD);
    }

    /// Skips the calling test unless it runs in stroom-lmdb's `lmdbjavaRangeTest` task, which sets
    /// [#RANGE_TEST_PROPERTY], and there fails unless lmdbjava is using its own default thresholds.
    ///
    /// @param testName The test that needs them, for the messages.
    static void requireRangeTestTask(final String testName) {
        assumeThat(Boolean.getBoolean(RANGE_TEST_PROPERTY))
                .as("%s runs in stroom-lmdb's lmdbjavaRangeTest task, with lmdbjava's default "
                    + "thresholds: ./gradlew :stroom-lmdb:lmdbjavaRangeTest", testName)
                .isTrue();
        assertDefaults(testName);
    }

    private static int read(final String fieldName) {
        try {
            final Field field = Class.forName("org.lmdbjava.CursorIterable").getDeclaredField(fieldName);
            field.setAccessible(true);
            return field.getInt(null);
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException("Can't read lmdbjava's CursorIterable." + fieldName, e);
        }
    }
}
