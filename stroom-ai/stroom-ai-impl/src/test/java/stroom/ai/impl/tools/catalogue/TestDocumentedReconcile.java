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
import stroom.ai.impl.tools.generation.TranslationMapping;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The documented event types laid beside the confirmed ones: exact matches after normalising, the layout for the
/// agent, and a documented example checked as a record of the feed.
class TestDocumentedReconcile {

    private static final TranslationMapping JSON = CatalogueSample.reading("json", null, null, List.of(), null,
            null, null);

    @Test
    void normalisingSetsAsideCaseSpacesPunctuationAndCamelCase() {
        assertThat(DocumentedReconcile.normalised("Open Document")).isEqualTo("opendocument");
        assertThat(DocumentedReconcile.normalised("OpenDocument")).isEqualTo("opendocument");
        assertThat(DocumentedReconcile.normalised("open-document")).isEqualTo("opendocument");
        assertThat(DocumentedReconcile.normalised(null)).isEmpty();
    }

    @Test
    void aDocumentedValueLoggedInAnotherSpellingIsTheConfirmedType() {
        final CatalogueSample sample = sample("{\"Operation\":\"OpenDocument\",\"user\":\"alice\"}",
                "{\"Operation\":\"CloseDocument\",\"user\":\"bob\"}");
        final EventType open = type("View-Document", EventType.USER_CONFIRMED, equalsTo("Operation", "OpenDocument"));
        final EventType close = type("Close-Document", EventType.USER_CONFIRMED,
                equalsTo("Operation", "CloseDocument"));
        final EventType documented = type("Open-Document", EventType.DOCUMENTATION,
                equalsTo("Operation", "Open Document"));
        final EventType other = type("Delete-Document", EventType.DOCUMENTATION,
                equalsTo("Operation", "Delete Document"));

        final List<DocumentedReconcile.Match> matches = DocumentedReconcile.exactMatches(List.of(documented, other),
                List.of(open, close), sample);

        assertThat(matches).singleElement().satisfies(match -> {
            assertThat(match.documented()).isEqualTo("Open-Document");
            assertThat(match.sampled()).isEqualTo("View-Document");
            assertThat(match.logged()).isEqualTo("OpenDocument");
            assertThat(match.said()).contains("documented 'Open Document', logged 'OpenDocument'");
        });
    }

    @Test
    void aValueTheSampleHoldsAsDocumentedOrNoConfirmedTypeTakesIsNoMatch() {
        final CatalogueSample sample = sample("{\"Operation\":\"OpenDocument\"}", "{\"Operation\":\"Open_Document\"}");
        final EventType documented = type("Open-Document", EventType.DOCUMENTATION,
                equalsTo("Operation", "Open Document"));
        // Two spellings logged: not certain which is the documented one.
        final EventType open = type("View-Document", EventType.USER_CONFIRMED, oneOf("Operation", "OpenDocument",
                "Open_Document"));

        assertThat(DocumentedReconcile.exactMatches(List.of(documented), List.of(open), sample)).isEmpty();
        // No confirmed type recognises the records holding it.
        assertThat(DocumentedReconcile.exactMatches(List.of(documented), List.of(type("Other", EventType.USER_CONFIRMED,
                equalsTo("Operation", "x"))), sample("{\"Operation\":\"OpenDocument\"}"))).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void theLayoutGivesClosestValuesWithTheirConfirmedTypeAndTheRecordFields() {
        final CatalogueSample sample = sample("{\"EventID\":\"4672\",\"SubjectUserName\":\"alice\"}");
        final EventType special = type("Authenticate-SpecialPrivileges", EventType.USER_CONFIRMED,
                equalsTo("EventID", "4672"));
        final EventType documented = type("Special-Logon", EventType.DOCUMENTATION, equalsTo("EventID", "4964"));

        final Map<String, Object> layout = DocumentedReconcile.layout(List.of(documented), List.of(special), sample);

        assertThat((List<?>) layout.get("documented")).singleElement().asString()
                .startsWith("Special-Logon (Special-Logon): EventID (equals '4964'): closest '4672'")
                .endsWith("(confirmed as Authenticate-SpecialPrivileges)");
        assertThat((List<Object>) layout.get("record_fields"))
                .containsExactly("EventID: 4672", "SubjectUserName: alice");
    }

    @Test
    void aPristineExampleIsCheckedAgainstItsTypesConditionAndPlacements() {
        final EventType documented = EventType.builder()
                .typeId("Clear-AuditLog")
                .title("Audit log cleared")
                .eventDetail("Delete")
                .recognisedBy(List.of(new Way(List.of(equalsTo("EventID", "1102")), List.of())))
                .placements(List.of(new Placement(Map.of("path", "EventSource/User/Id", "field", "SubjectUserName")),
                        new Placement(Map.of("path", "EventSource/User/Domain", "field", "Domain"))))
                .basis(EventType.DOCUMENTATION)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();

        final DocumentedReconcile.ExampleCheck pristine = DocumentedReconcile.checkExample(documented,
                sample("{\"EventID\":\"1102\",\"SubjectUserName\":\"dadmin\"}"));
        final DocumentedReconcile.ExampleCheck notRecognised = DocumentedReconcile.checkExample(documented,
                sample("{\"EventID\":\"1100\",\"SubjectUserName\":\"dadmin\"}"));
        final DocumentedReconcile.ExampleCheck unread = DocumentedReconcile.checkExample(documented, null);

        assertThat(pristine.pristine()).isTrue();
        assertThat(pristine.recognised()).isTrue();
        assertThat(pristine.missingFields()).containsExactly("Domain");
        assertThat(pristine.fields()).contains("SubjectUserName");
        assertThat(notRecognised.recognised()).isFalse();
        assertThat(unread.pristine()).isFalse();
    }

    private static CatalogueSample sample(final String... lines) {
        return CatalogueSample.read(JSON, String.join("\n", lines) + "\n", null, 0, null);
    }

    private static EventType type(final String typeId, final String basis, final Condition condition) {
        return EventType.builder()
                .typeId(typeId)
                .title(typeId)
                .eventDetail("Process")
                .recognisedBy(List.of(new Way(List.of(condition), List.of())))
                .basis(basis)
                .confidence("high")
                .status(EventType.USER_CONFIRMED.equals(basis)
                        ? EventType.CONFIRMED
                        : EventType.PROPOSED)
                .build();
    }

    private static Condition equalsTo(final String field, final String value) {
        return Condition.fromJson(Map.of("field", field, "equals", value));
    }

    private static Condition oneOf(final String field, final String... values) {
        return Condition.fromJson(Map.of("field", field, "one_of", List.of(values)));
    }
}
