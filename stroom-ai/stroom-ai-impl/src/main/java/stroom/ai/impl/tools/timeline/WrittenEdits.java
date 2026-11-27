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

package stroom.ai.impl.tools.timeline;

import stroom.docref.DocRef;
import stroom.util.shared.NullSafe;

import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/// Who last edited the doc (an AGENTS doc, or a skills doc) that wrote an `## Exclusions` line, and when, so a
/// timeline's result names each written exclusion with them ("Exclusions watched", the user 2026-11-27): an
/// exclusion hides events, so who chose to hide them stays in view. Stroom keeps a document's last editor and time
/// with it (no version history of a doc's lines), so it is the doc's last edit, not the line's. Each doc is read
/// once.
final class WrittenEdits {

    private final Function<DocRef, Optional<Edit>> reader;
    private final ZoneId zone;
    private final Map<String, Optional<Edit>> read = new HashMap<>();

    /// @param reader Reads a doc's last edit, as the user (empty where they can't view it or it can't be read).
    /// @param zone   The user's zone, for the date.
    WrittenEdits(final Function<DocRef, Optional<Edit>> reader, final ZoneId zone) {
        this.reader = reader;
        this.zone = zone;
    }

    /// @param where Where a line is written, e.g. `the AGENTS doc in /Feeds`.
    /// @param doc   The doc that writes it, or null if it isn't known.
    /// @return Where it is written, with who last edited the doc and when where that is known, e.g. `the AGENTS doc
    /// in /Feeds, last edited by jdoe on 2026-11-20`.
    String said(final String where, final DocRef doc) {
        if (doc == null) {
            return where;
        }
        final Optional<Edit> edit = read.computeIfAbsent(doc.getUuid(), uuid -> {
            try {
                return Objects.requireNonNullElse(reader.apply(doc), Optional.empty());
            } catch (final RuntimeException e) {
                return Optional.empty();
            }
        });
        return edit.map(found -> where + ", " + found.said(zone)).orElse(where);
    }


    // --------------------------------------------------------------------------------


    /// A doc's last edit.
    ///
    /// @param user   Who made it, or null.
    /// @param timeMs When, epoch milliseconds, or null.
    record Edit(String user, Long timeMs) {

        /// @param zone The user's zone.
        /// @return It in words, e.g. `last edited by jdoe on 2026-11-20`; `last edit not recorded` with neither.
        String said(final ZoneId zone) {
            if (NullSafe.isBlankString(user) && timeMs == null) {
                return "last edit not recorded";
            }
            return "last edited" + (NullSafe.isBlankString(user)
                    ? ""
                    : " by " + user.strip()) + (timeMs == null
                    ? ""
                    : " on " + Instant.ofEpochMilli(timeMs).atZone(zone).toLocalDate());
        }
    }
}
