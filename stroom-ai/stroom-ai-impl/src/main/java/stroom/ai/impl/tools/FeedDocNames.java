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

package stroom.ai.impl.tools;

import stroom.util.shared.NullSafe;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/// The one place the names of a feed's shared documents are made: `<feed> - <What>` (decided by the user,
/// 2026-12-01), e.g. `ACME - Common`, `ACME - Source notes`, `ACME - Reference - Audit codes`. A blank feed gives the
/// bare `<What>`, never a name starting with a space or a dash. Pipelines, their XSLTs and documentation, indexes
/// and dashboards keep names of their own.
public final class FeedDocNames {

    /// Between the feed and what the document is.
    public static final String SEPARATOR = " - ";
    /// A feed's common module (XSLT).
    public static final String COMMON = "Common";
    /// A feed's helpers module (XSLT).
    public static final String HELPERS = "Helpers";
    /// A feed's source type registry.
    public static final String SOURCE_TYPES = "Source types";
    /// A build's source notes.
    public static final String SOURCE_NOTES = "Source notes";
    /// A reference document kept verbatim, before its title.
    public static final String REFERENCE = "Reference";
    /// The user's example index template kept in a build.
    public static final String EXAMPLE_INDEX_TEMPLATE = "Example index template";
    /// A feed's survey.
    public static final String SURVEY = "Survey";

    // The group names a source type group may not take, as they read as the feed's shared modules' names.
    private static final Set<String> RESERVED_GROUPS = Set.of(COMMON.toLowerCase(Locale.ROOT),
            HELPERS.toLowerCase(Locale.ROOT));

    private FeedDocNames() {
        // Static only.
    }

    /// @param feed The feed's name (blank for none).
    /// @param what What the document is, e.g. [#SOURCE_NOTES].
    /// @return `<feed> - <What>`, or `<What>` alone for a blank feed.
    public static String name(final String feed, final String what) {
        final String stripped = NullSafe.string(feed).strip();
        return stripped.isEmpty()
                ? what
                : stripped + SEPARATOR + what;
    }

    /// @param feed  The feed's name (blank for none).
    /// @param title The kept document's title.
    /// @return `<feed> - Reference - <title>`.
    public static String reference(final String feed, final String title) {
        return name(feed, REFERENCE + SEPARATOR + NullSafe.string(title).strip());
    }

    /// @param name A document's name.
    /// @return True if it is a kept reference document's ([#reference]): its title is free text, so it may end as
    /// another kind's name does.
    public static boolean isReference(final String name) {
        final String text = NullSafe.string(name);
        return text.startsWith(REFERENCE + SEPARATOR) || text.contains(SEPARATOR + REFERENCE + SEPARATOR);
    }

    /// @param name A document's name.
    /// @param what What the document would be, e.g. [#SOURCE_NOTES].
    /// @return The feed it is named for when it is named `<feed> - <What>` (empty text for the bare `<What>`); empty
    /// for any other name, a reference document's among them.
    public static Optional<String> feedOf(final String name, final String what) {
        final String text = NullSafe.string(name);
        if (isReference(text)) {
            return Optional.empty();
        }
        if (text.equals(what)) {
            return Optional.of("");
        }
        final String suffix = SEPARATOR + what;
        return text.endsWith(suffix) && text.length() > suffix.length()
                ? Optional.of(text.substring(0, text.length() - suffix.length()))
                : Optional.empty();
    }

    /// @param name A document's name.
    /// @param what What the document would be.
    /// @return True if it is named `<feed> - <What>` (or the bare `<What>`), and isn't a reference document.
    public static boolean isNamed(final String name, final String what) {
        return feedOf(name, what).isPresent();
    }

    /// @param group A source type group's name.
    /// @return True if a group may not be called it: `common` or `helpers` in any case, the feed's shared modules'.
    public static boolean isReservedGroup(final String group) {
        return RESERVED_GROUPS.contains(NullSafe.string(group).strip().toLowerCase(Locale.ROOT));
    }
}
