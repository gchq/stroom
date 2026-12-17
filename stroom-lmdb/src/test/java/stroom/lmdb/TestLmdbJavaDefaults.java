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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lmdbjava.Env;

import static org.assertj.core.api.Assertions.assertThat;

class TestLmdbJavaDefaults {

    private String originalRange;
    private String originalPrefix;

    @BeforeEach
    void saveProperties() {
        originalRange = System.getProperty(Env.RANGE_THRESHOLD_PROP);
        originalPrefix = System.getProperty(Env.PREFIX_THRESHOLD_PROP);
    }

    @AfterEach
    void restoreProperties() {
        restore(Env.RANGE_THRESHOLD_PROP, originalRange);
        restore(Env.PREFIX_THRESHOLD_PROP, originalPrefix);
    }

    @Test
    void testTurnsAddressEndingOff() {
        System.clearProperty(Env.RANGE_THRESHOLD_PROP);
        System.clearProperty(Env.PREFIX_THRESHOLD_PROP);

        LmdbJavaDefaults.apply();

        assertThat(System.getProperty(Env.RANGE_THRESHOLD_PROP)).isEqualTo("0");
        assertThat(System.getProperty(Env.PREFIX_THRESHOLD_PROP)).isEqualTo("0");
    }

    @Test
    void testLeavesValuesAlreadySet() {
        System.setProperty(Env.RANGE_THRESHOLD_PROP, "16");
        System.setProperty(Env.PREFIX_THRESHOLD_PROP, "64");

        LmdbJavaDefaults.apply();

        assertThat(System.getProperty(Env.RANGE_THRESHOLD_PROP)).isEqualTo("16");
        assertThat(System.getProperty(Env.PREFIX_THRESHOLD_PROP)).isEqualTo("64");
    }

    private static void restore(final String property, final String value) {
        if (value == null) {
            System.clearProperty(property);
        } else {
            System.setProperty(property, value);
        }
    }
}
