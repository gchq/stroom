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

package stroom.ai.impl.tools.catalogue;

import stroom.ai.impl.tools.generation.Condition;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestDocumentedFlags {

    @Test
    void aWayIsByAValueAloneWhenItTestsOneFieldForAValueAndNothingElse() {
        assertThat(DocumentedFlags.valueAlone(way(equalsTo("Operation", "FileAccessed")))).isTrue();
        assertThat(DocumentedFlags.valueAlone(way(Condition.fromJson(Map.of("field", "Operation", "one_of",
                List.of("A", "B")))))).isTrue();
        assertThat(DocumentedFlags.valueAlone(way(equalsTo("Operation", "FileAccessed"),
                equalsTo("Workload", "Mail")))).isFalse();
        assertThat(DocumentedFlags.valueAlone(way(Condition.fromJson(Map.of("field", "Operation", "equals",
                "FileAccessed", "not", true))))).isFalse();
        assertThat(DocumentedFlags.valueAlone(way(Condition.fromJson(Map.of("field", "Operation", "matches",
                "^File.*"))))).isFalse();
        assertThat(DocumentedFlags.valueAlone(null)).isFalse();
    }

    @Test
    void typesRecognisedByOneValueAloneInOneFieldAnySpellingShareIt() {
        final EventType mail = type("View-MailFile", way(equalsTo("Operation", "FileAccessed")));
        final EventType sites = type("View-SiteFile", way(equalsTo("Operation", "File Accessed")));
        final EventType other = type("View-Other", way(equalsTo("Operation", "OtherAccessed")));

        assertThat(DocumentedFlags.sharedValues(List.of(mail, sites, other)))
                .containsOnlyKeys("View-MailFile", "View-SiteFile")
                .containsEntry("View-MailFile", List.of("View-SiteFile"))
                .containsEntry("View-SiteFile", List.of("View-MailFile"));
    }

    @Test
    void aFieldGivenThatTellsThemApartOrAnotherFieldIsNoSharing() {
        final EventType mail = type("View-MailFile", way(equalsTo("Operation", "FileAccessed"),
                equalsTo("Workload", "Mail")));
        final EventType sites = type("View-SiteFile", way(equalsTo("Operation", "FileAccessed"),
                equalsTo("Workload", "Sites")));
        final EventType inAnotherField = type("View-Audit", way(equalsTo("Category", "FileAccessed")));

        assertThat(DocumentedFlags.sharedValues(List.of(mail, sites, inAnotherField))).isEmpty();
        // One of two told apart, the other still by the value alone: neither shares a value alone.
        assertThat(DocumentedFlags.sharedValues(List.of(mail, type("View-SiteFile",
                way(equalsTo("Operation", "FileAccessed")))))).isEmpty();
    }

    @Test
    void aValueEndingInPunctuationOrWithSpacesItsSiblingsHaventIsALikelyDocumentationError() {
        final List<EventType> documented = new ArrayList<>();
        for (final String name : List.of("AddMember", "RemoveMember", "SetPolicy", "NewRole")) {
            documented.add(type("T-" + name, way(equalsTo("Operation", name))));
        }
        final EventType stopped = type("Create-Group", way(equalsTo("Operation", "NewGroup.")));
        final EventType spaced = type("Update-Group", way(equalsTo("Operation", "Set Group")));
        final EventType marked = type("View-Var", way(equalsTo("Operation", "&A")));
        documented.addAll(List.of(stopped, spaced, marked));

        assertThat(DocumentedFlags.documentationErrors(stopped, documented)).singleElement().asString()
                .contains("'NewGroup.' starts or ends in punctuation");
        assertThat(DocumentedFlags.documentationErrors(spaced, documented)).singleElement().asString()
                .contains("'Set Group' has spaces inside it");
        assertThat(DocumentedFlags.documentationErrors(marked, documented)).isEmpty();
        assertThat(DocumentedFlags.documentationErrors(documented.getFirst(), documented)).isEmpty();
    }

    @Test
    void spacesAreNoErrorWhereTheFieldsValuesAreWordsOrTooFewToTell() {
        final List<EventType> phrases = List.of(type("A", way(equalsTo("msg", "Log In"))),
                type("B", way(equalsTo("msg", "Log Out"))), type("C", way(equalsTo("msg", "Password Changed"))),
                type("D", way(equalsTo("msg", "Locked"))), type("E", way(equalsTo("msg", "User Created"))));
        assertThat(DocumentedFlags.documentationErrors(phrases.getFirst(), phrases)).isEmpty();
        final List<EventType> few = List.of(type("A", way(equalsTo("msg", "Log In"))),
                type("B", way(equalsTo("msg", "LogOut"))));
        assertThat(DocumentedFlags.documentationErrors(few.getFirst(), few)).isEmpty();
    }

    private static EventType type(final String typeId, final Way way) {
        return EventType.builder()
                .typeId(typeId)
                .title(typeId)
                .eventDetail("View")
                .recognisedBy(List.of(way))
                .basis(EventType.DOCUMENTATION)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
    }

    private static Way way(final Condition... conditions) {
        return new Way(List.of(conditions), List.of());
    }

    private static Condition equalsTo(final String field, final String value) {
        return Condition.fromJson(Map.of("field", field, "equals", value));
    }
}
