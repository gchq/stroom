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
import stroom.ai.impl.tools.catalogue.Way;
import stroom.ai.impl.tools.generation.Condition;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestManualPages {

    @Test
    void withoutAnOutlineTheTypesArePagedFiftyAPageInTheirOrder() {
        final List<EventType> types = types("CODE", 0, 120);

        final List<ManualPages.Page> pages = ManualPages.pages(types, DocumentedManual.NONE);

        assertThat(pages).extracting(page -> page.types().size()).containsExactly(50, 50, 20);
        assertThat(pages.get(1).types().getFirst().typeId()).isEqualTo("Type-CODE50");
        assertThat(pages).allSatisfy(page -> assertThat(page.sections()).isEmpty());
        assertThat(pages.getLast().said()).isEqualTo("page 3 of 3");
        assertThat(pages.getFirst().more()).isTrue();
        assertThat(pages.getLast().more()).isFalse();
    }

    @Test
    void fiftyOrFewerTypesAreOnePageAndNoneAreNoPages() {
        assertThat(ManualPages.pages(types("CODE", 0, 50), DocumentedManual.NONE)).singleElement()
                .satisfies(page -> assertThat(page.paged()).isFalse());
        assertThat(ManualPages.pages(List.of(), DocumentedManual.NONE)).isEmpty();
    }

    @Test
    void wholeSectionsArePackedInTheManualsOrderASectionOfMoreThanFiftySplit() {
        // The catalogue lists the types in another order than the manual's: the pages follow the manual.
        final List<EventType> types = new ArrayList<>();
        types.addAll(types("LOG", 0, 30));
        types.addAll(types("ADM", 0, 30));
        types.addAll(types("SEC", 0, 120));
        types.addAll(types("TRN", 0, 10));
        final DocumentedManual manual = new DocumentedManual(List.of(section("s1", "Security events"),
                section("s2", "Logon events"), section("s3", "Administration"), section("s4", "Transactions")),
                entries(types));

        final List<ManualPages.Page> pages = ManualPages.pages(types, manual);

        // Security's 120 split 50, 50 and 20, the 20 left open for Logon's 30; Administration's 30 and
        // Transactions' 10 together.
        assertThat(pages).extracting(page -> page.types().size()).containsExactly(50, 50, 50, 40);
        assertThat(pages.get(2).sections()).extracting(ManualSection::id).containsExactly("s1", "s2");
        assertThat(pages.get(3).sections()).extracting(ManualSection::id).containsExactly("s3", "s4");
        assertThat(pages.getFirst().types()).allSatisfy(type -> assertThat(type.typeId()).startsWith("Type-SEC"));
        assertThat(pages.get(2).said()).isEqualTo("page 3 of 4 (Security events; Logon events)");
    }

    @Test
    void typesOfNoKnownSectionComeLast() {
        final List<EventType> types = new ArrayList<>(types("ODD", 0, 3));
        types.addAll(types("LOG", 0, 60));
        final DocumentedManual manual = new DocumentedManual(List.of(section("s1", "Logon events")),
                entries("s1", types("LOG", 0, 60)));

        final List<ManualPages.Page> pages = ManualPages.pages(types, manual);

        assertThat(pages).extracting(page -> page.types().size()).containsExactly(50, 13);
        assertThat(pages.getLast().types().subList(10, 13)).extracting(EventType::typeId)
                .containsExactly("Type-ODD0", "Type-ODD1", "Type-ODD2");
        assertThat(pages.getLast().holds(types.getFirst())).isTrue();
    }

    @Test
    void aPageNamesAtMostThreeSectionsAndCountsTheRest() {
        final List<EventType> types = new ArrayList<>();
        final List<ManualSection> sections = new ArrayList<>();
        for (int n = 0; n < 5; n++) {
            types.addAll(types("S" + n + "X", 0, 2));
            sections.add(section("s" + n, "Chapter " + n));
        }
        final List<ExtractionEntry> entries = new ArrayList<>();
        for (int n = 0; n < 5; n++) {
            entries.addAll(entries("s" + n, types("S" + n + "X", 0, 2)));
        }

        final List<ManualPages.Page> pages = ManualPages.pages(types, new DocumentedManual(sections, entries));

        assertThat(pages).singleElement().satisfies(page -> assertThat(page.said())
                .isEqualTo("page 1 of 1 (Chapter 0; Chapter 1; Chapter 2; and 2 more section(s))"));
    }

    // Types whose code starts with the prefix, n from `from` to before `to`.
    static List<EventType> types(final String prefix, final int from, final int to) {
        final List<EventType> out = new ArrayList<>();
        for (int n = from; n < to; n++) {
            out.add(type("Type-" + prefix + n, prefix + n));
        }
        return out;
    }

    static EventType type(final String typeId, final String code) {
        return EventType.builder()
                .typeId(typeId)
                .title(typeId)
                .recognisedBy(List.of(new Way(List.of(Condition.fromJson(Map.of("field", "op", "equals", code))),
                        List.of())))
                .build();
    }

    static ManualSection section(final String id, final String title) {
        return new ManualSection(id, List.of("Manual", title), 0, 1, 10, "", SectionKind.EVENT_REFERENCE);
    }

    // The types' entries, each in the section named by its code's prefix (LOG in s2, and so on).
    private static List<ExtractionEntry> entries(final List<EventType> types) {
        final List<ExtractionEntry> out = new ArrayList<>();
        for (final EventType type : types) {
            final String code = type.typeId().substring("Type-".length());
            final String section = switch (code.substring(0, 3)) {
                case "SEC" -> "s1";
                case "LOG" -> "s2";
                case "ADM" -> "s3";
                default -> "s4";
            };
            out.add(new ExtractionEntry(section, code, "", "", null, null, null, false, null));
        }
        return out;
    }

    private static List<ExtractionEntry> entries(final String section, final List<EventType> types) {
        return types.stream()
                .map(type -> new ExtractionEntry(section, type.typeId().substring("Type-".length()), "", "", null,
                        null, null, false, null))
                .toList();
    }
}
