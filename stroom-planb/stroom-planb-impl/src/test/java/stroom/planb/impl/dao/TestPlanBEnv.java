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

import stroom.util.io.ByteSize;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lmdbjava.Env.AlreadyClosedException;
import org.lmdbjava.Env.EnvInUseException;
import org.lmdbjava.SystemProperties;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestPlanBEnv {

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

    /// Loading PlanBEnv must apply Stroom's lmdbjava defaults (stroom.lmdb.LmdbJavaDefaults), so
    /// they are in place before any range is read. The class is loaded afresh in its own class
    /// loader, so its static initialiser runs even if this JVM has loaded it already.
    @Test
    void testAppliesLmdbJavaDefaults() throws Exception {
        System.clearProperty(SystemProperties.RANGE_THRESHOLD);
        System.clearProperty(SystemProperties.PREFIX_THRESHOLD);

        final List<URL> urls = new ArrayList<>();
        for (final String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            urls.add(Path.of(entry).toUri().toURL());
        }
        try (final URLClassLoader classLoader = new URLClassLoader(
                urls.toArray(new URL[0]), ClassLoader.getPlatformClassLoader())) {
            final Class<?> planBEnv = Class.forName(PlanBEnv.class.getName(), true, classLoader);
            assertThat(planBEnv.getClassLoader()).isSameAs(classLoader);
        }

        assertThat(System.getProperty(SystemProperties.RANGE_THRESHOLD)).isEqualTo("0");
        assertThat(System.getProperty(SystemProperties.PREFIX_THRESHOLD)).isEqualTo("0");
    }

    /// lmdbjava refuses to close an env with a transaction open, and leaves it open and usable.
    @Test
    void testCloseWithOpenReadTxn(@TempDir final Path dir) {
        final PlanBEnv env = new PlanBEnv(dir,
                ByteSize.ofMebibytes(10).getBytes(),
                1,
                false,
                new HashClashCommitRunnable());
        try (env) {
            env.read(readTxn -> {
                assertThatThrownBy(env::close)
                        .isInstanceOf(EnvInUseException.class);
                return null;
            });

            // Still open, so a new read works
            final long txnId = env.read(readTxn -> readTxn.id());
            assertThat(txnId)
                    .isNotNegative();

            env.close();
            // A read after the close fails cleanly rather than touching unmapped memory
            assertThatThrownBy(() -> env.read(readTxn -> null))
                    .isInstanceOf(AlreadyClosedException.class);
        }
    }

    private static void restore(final String property, final String value) {
        if (value == null) {
            System.clearProperty(property);
        } else {
            System.setProperty(property, value);
        }
    }
}
