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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lmdbjava.SystemProperties;

import java.io.File;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestLmdbJavaDefaults {

    private String originalRange;
    private String originalPrefix;

    @BeforeEach
    void saveProperties() {
        originalRange = System.getProperty(SystemProperties.RANGE_THRESHOLD);
        originalPrefix = System.getProperty(SystemProperties.PREFIX_THRESHOLD);
    }

    @AfterEach
    void restoreProperties() {
        restore(SystemProperties.RANGE_THRESHOLD, originalRange);
        restore(SystemProperties.PREFIX_THRESHOLD, originalPrefix);
    }

    /// Loading an env wrapper must apply the defaults, so they are in place before any range is read.
    /// The class is loaded afresh in its own class loader, so its static initialiser runs even if
    /// this JVM has loaded it already.
    @ParameterizedTest
    @ValueSource(strings = {"stroom.lmdb.LmdbEnvFactory", "stroom.lmdb2.LmdbEnv"})
    void testEnvWrapperAppliesDefaults(final String className) throws Exception {
        System.clearProperty(SystemProperties.RANGE_THRESHOLD);
        System.clearProperty(SystemProperties.PREFIX_THRESHOLD);

        try (final URLClassLoader classLoader = isolatedClassLoader()) {
            final Class<?> wrapper = Class.forName(className, true, classLoader);
            assertThat(wrapper.getClassLoader()).isSameAs(classLoader);
        }

        assertThat(System.getProperty(SystemProperties.RANGE_THRESHOLD)).isEqualTo("0");
        assertThat(System.getProperty(SystemProperties.PREFIX_THRESHOLD)).isEqualTo("0");
    }

    /// A class loader over this JVM's class path that shares no classes with the test's own.
    static URLClassLoader isolatedClassLoader() throws MalformedURLException {
        final String[] entries = System.getProperty("java.class.path").split(File.pathSeparator);
        final List<URL> urls = new ArrayList<>();
        for (final String entry : entries) {
            urls.add(Path.of(entry).toUri().toURL());
        }
        return new URLClassLoader(urls.toArray(new URL[0]), ClassLoader.getPlatformClassLoader());
    }

    @Test
    void testTurnsAddressEndingOff() {
        System.clearProperty(SystemProperties.RANGE_THRESHOLD);
        System.clearProperty(SystemProperties.PREFIX_THRESHOLD);

        LmdbJavaDefaults.applyAgain();

        assertThat(System.getProperty(SystemProperties.RANGE_THRESHOLD)).isEqualTo("0");
        assertThat(System.getProperty(SystemProperties.PREFIX_THRESHOLD)).isEqualTo("0");
    }

    @Test
    void testLeavesValuesAlreadySet() {
        System.setProperty(SystemProperties.RANGE_THRESHOLD, "16");
        System.setProperty(SystemProperties.PREFIX_THRESHOLD, "64");

        LmdbJavaDefaults.applyAgain();

        assertThat(System.getProperty(SystemProperties.RANGE_THRESHOLD)).isEqualTo("16");
        assertThat(System.getProperty(SystemProperties.PREFIX_THRESHOLD)).isEqualTo("64");
    }

    private static void restore(final String property, final String value) {
        if (value == null) {
            System.clearProperty(property);
        } else {
            System.setProperty(property, value);
        }
    }
}
