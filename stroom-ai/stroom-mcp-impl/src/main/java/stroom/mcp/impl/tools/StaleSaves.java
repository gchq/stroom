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

package stroom.mcp.impl.tools;

import stroom.documentation.shared.DocumentationDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/// A read-add-write of a build's Documentation docs (its source notes, a Reference doc's numbered parts, a parsed
/// manual's cache) that another node's save never loses. The locks the tools take hold within one Stroom node only;
/// across nodes Stroom refuses a doc saved from a read another save has since overtaken ("modified by another user"),
/// or a second doc of one name made in a build ("already in build"). Within [#retried], each Documentation doc is
/// saved with the version first read ([#seen], [#asRead]), so Stroom refuses the save where another came between, and
/// the change is made again from what is there now, as [BuildRecords] does with the build record.
final class StaleSaves {

    /// The most times a change is made before a refusal is given up to.
    static final int ATTEMPTS = 5;

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(StaleSaves.class);
    // The version each Documentation doc had when first read in this thread's change, by UUID: null outside one.
    private static final ThreadLocal<Map<String, String>> READ = new ThreadLocal<>();

    private StaleSaves() {
        // Static only.
    }

    /// @param e A failed save.
    /// @return True if Stroom refused it as stale: another save or doc of the name came between.
    static boolean stale(final RuntimeException e) {
        final String message = NullSafe.string(e.getMessage());
        return message.contains("modified by another user") || message.contains("already in build");
    }

    /// Makes a change, again from what is there now where Stroom refuses a save of it as stale, at most
    /// [#ATTEMPTS] times. A change made within another joins it: the outer one is made again.
    ///
    /// @param what   What is changed, for the log.
    /// @param change The read-add-write.
    /// @param <T>    What it gives.
    /// @return What it gave.
    static <T> T retried(final String what, final Supplier<T> change) {
        if (READ.get() != null) {
            return change.get();
        }
        for (int attempt = 1; ; attempt++) {
            READ.set(new HashMap<>());
            try {
                return change.get();
            } catch (final RuntimeException e) {
                if (attempt >= ATTEMPTS || !stale(e)) {
                    throw e;
                }
                final int made = attempt;
                LOGGER.info(() -> LogUtil.message("{} changed by another save while writing it ({}), attempt {}; "
                                                  + "again", what, e.getMessage(), made));
            } finally {
                READ.remove();
            }
        }
    }

    /// As [#retried(String, Supplier)], giving nothing.
    ///
    /// @param what   What is changed, for the log.
    /// @param change The read-add-write.
    static void retried(final String what, final Runnable change) {
        retried(what, () -> {
            change.run();
            return null;
        });
    }

    /// Notes a doc as read by the change being made: the version its save is checked against.
    ///
    /// @param doc A Documentation doc as read.
    /// @return The same doc.
    static DocumentationDoc seen(final DocumentationDoc doc) {
        final Map<String, String> read = READ.get();
        if (read != null && doc != null && doc.getUuid() != null) {
            read.putIfAbsent(doc.getUuid(), doc.getVersion());
        }
        return doc;
    }

    /// @param doc A Documentation doc about to be changed and saved.
    /// @return It with the version the change first read it at, so Stroom refuses the save where another came
    /// between; as it is outside a change or where it wasn't read before.
    static DocumentationDoc asRead(final DocumentationDoc doc) {
        final String version = NullSafe.get(READ.get(), read -> read.get(doc.getUuid()));
        return version == null || version.equals(doc.getVersion())
                ? doc
                : doc.copy().version(version).build();
    }

    /// Notes a doc as saved by the change: its next save is checked against the version saved.
    ///
    /// @param saved The doc as saved.
    /// @param <D>   Its type.
    /// @return The same doc.
    static <D> D saved(final D saved) {
        final Map<String, String> read = READ.get();
        if (read != null && saved instanceof final DocumentationDoc doc && doc.getUuid() != null) {
            read.put(doc.getUuid(), doc.getVersion());
        }
        return saved;
    }
}
