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

import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import org.lmdbjava.SystemProperties;

import java.util.concurrent.atomic.AtomicBoolean;

/// Sets Stroom's defaults for lmdbjava's system properties.
///
/// lmdbjava reads these once, when it first iterates a range, so [#apply()] must run before any
/// range is read. Stroom's environment wrappers call it from their static initialisers, as every
/// range is read through an environment one of them created. A value already set, e.g. with `-D` on
/// the command line, is left alone.
public final class LmdbJavaDefaults {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(LmdbJavaDefaults.class);

    /// Turns off ending ranges by key address. It found no gain on Stroom's short keys, compared in
    /// Java, and cost up to 15% on short ranges (see the lmdbjava master trial design, stage 2).
    static final String ADDRESS_THRESHOLD_OFF = "0";

    private static final AtomicBoolean APPLIED = new AtomicBoolean();

    private LmdbJavaDefaults() {
        // Static methods only.
    }

    /// Sets each of Stroom's lmdbjava defaults that has not already been set. Only the first call in
    /// a JVM does anything, as lmdbjava reads the properties only once.
    public static void apply() {
        if (APPLIED.compareAndSet(false, true)) {
            setIfAbsent(SystemProperties.RANGE_THRESHOLD, ADDRESS_THRESHOLD_OFF);
            setIfAbsent(SystemProperties.PREFIX_THRESHOLD, ADDRESS_THRESHOLD_OFF);
        }
    }

    /// Sets each of Stroom's lmdbjava defaults that has not already been set, even if [#apply()]
    /// has already run. For tests.
    static void applyAgain() {
        APPLIED.set(true);
        setIfAbsent(SystemProperties.RANGE_THRESHOLD, ADDRESS_THRESHOLD_OFF);
        setIfAbsent(SystemProperties.PREFIX_THRESHOLD, ADDRESS_THRESHOLD_OFF);
    }

    private static void setIfAbsent(final String property, final String value) {
        final String existing = System.getProperty(property);
        if (existing == null) {
            System.setProperty(property, value);
            LOGGER.debug("Set {} to {}", property, value);
        } else if (existing.equals(value)) {
            LOGGER.debug("{} already {}", property, value);
        } else {
            LOGGER.info("Leaving {} at {}, set outside Stroom (Stroom's default is {})", property, existing, value);
        }
    }
}
