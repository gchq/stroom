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

package stroom.mcp.impl.tools.manual;

import stroom.ai.impl.tools.catalogue.EventType;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// The documented event types put to the agent and the user a page at a time: by the manual's sections in the
/// manual's order, whole sections packed onto a page up to [#PAGE_TYPES] types, a section of more split at that many;
/// the types of no known section last. Without an outline, simply [#PAGE_TYPES] a page, in the order given.
public final class ManualPages {

    /// The most event types a page holds.
    public static final int PAGE_TYPES = 50;
    // The most section titles a page's line names.
    private static final int TITLES_SAID = 3;

    private ManualPages() {
        // Static only.
    }

    /// @param types  The event types to page, in the catalogue's order.
    /// @param manual The manual they are documented in, or [DocumentedManual#NONE].
    /// @return The pages, in order; none for no types.
    public static List<Page> pages(final List<EventType> types, final DocumentedManual manual) {
        final DocumentedManual known = Objects.requireNonNullElse(manual, DocumentedManual.NONE);
        // The types of each section, in the outline's order, then those of none.
        final Map<String, List<EventType>> bySection = new LinkedHashMap<>();
        known.sections().forEach(section -> bySection.put(section.id(), new ArrayList<>()));
        final List<EventType> unplaced = new ArrayList<>();
        for (final EventType type : NullSafe.list(types)) {
            known.sectionOf(type).map(bySection::get).orElse(unplaced).add(type);
        }
        final List<Group> groups = new ArrayList<>();
        bySection.forEach((id, ofSection) -> {
            if (!ofSection.isEmpty()) {
                groups.add(new Group(known.section(id).orElse(null), ofSection));
            }
        });
        if (!unplaced.isEmpty()) {
            groups.add(new Group(null, unplaced));
        }
        final List<List<Group>> packed = new ArrayList<>();
        List<Group> page = new ArrayList<>();
        int size = 0;
        for (final Group group : groups) {
            if (group.types().size() > PAGE_TYPES) {
                // A section of more than a page: split at a page's size, its last part left open for the next.
                if (!page.isEmpty()) {
                    packed.add(page);
                }
                final List<EventType> all = group.types();
                int from = 0;
                while (all.size() - from > PAGE_TYPES) {
                    packed.add(List.of(new Group(group.section(), all.subList(from, from + PAGE_TYPES))));
                    from += PAGE_TYPES;
                }
                page = new ArrayList<>(List.of(new Group(group.section(), all.subList(from, all.size()))));
                size = all.size() - from;
                continue;
            }
            if (size + group.types().size() > PAGE_TYPES) {
                packed.add(page);
                page = new ArrayList<>();
                size = 0;
            }
            page.add(group);
            size += group.types().size();
        }
        if (!page.isEmpty()) {
            packed.add(page);
        }
        final List<Page> out = new ArrayList<>();
        for (int n = 0; n < packed.size(); n++) {
            final List<ManualSection> sections = new ArrayList<>();
            final List<EventType> onPage = new ArrayList<>();
            for (final Group group : packed.get(n)) {
                if (group.section() != null && !sections.contains(group.section())) {
                    sections.add(group.section());
                }
                onPage.addAll(group.types());
            }
            out.add(new Page(n + 1, packed.size(), sections, onPage));
        }
        return out;
    }


    // --------------------------------------------------------------------------------


    /// One page of documented event types.
    ///
    /// @param number   Its number, from 1.
    /// @param of       How many pages there are.
    /// @param sections The outline's sections its types are documented in, in the manual's order; empty without an
    ///                 outline.
    /// @param types    Its event types.
    public record Page(int number, int of, List<ManualSection> sections, List<EventType> types) {

        /// @param number   Its number, from 1.
        /// @param of       How many pages there are.
        /// @param sections Its sections.
        /// @param types    Its event types.
        public Page {
            sections = List.copyOf(NullSafe.list(sections));
            types = List.copyOf(NullSafe.list(types));
        }

        /// @param done How many pages of the same types were done before these were paged.
        /// @return It numbered after those: page 1 of 2 after 3 done is page 4 of 5.
        public Page after(final int done) {
            return done <= 0
                    ? this
                    : new Page(number + done, of + done, sections, types);
        }

        /// @return True if it is one page of several.
        public boolean paged() {
            return of > 1;
        }

        /// @return True if more pages follow it.
        public boolean more() {
            return number < of;
        }

        /// @param type An event type.
        /// @return True if it is on this page.
        public boolean holds(final EventType type) {
            return types.stream().anyMatch(onPage -> onPage.typeId().equals(type.typeId()));
        }

        /// @return The page in a few words: its number and its sections' titles, e.g.
        /// `page 2 of 5 (Logon events; User administration)`.
        public String said() {
            final List<String> titles = sections.stream()
                    .map(section -> section.title().isBlank()
                            ? section.id()
                            : section.title())
                    .toList();
            final String named = titles.isEmpty()
                    ? ""
                    : " (" + String.join("; ", titles.subList(0, Math.min(TITLES_SAID, titles.size())))
                      + (titles.size() > TITLES_SAID
                            ? "; and " + (titles.size() - TITLES_SAID) + " more section(s)"
                            : "") + ")";
            return "page " + number + " of " + of + named;
        }
    }

    // A section's types, or those of no known section (no section).
    private record Group(ManualSection section, List<EventType> types) {

    }
}
