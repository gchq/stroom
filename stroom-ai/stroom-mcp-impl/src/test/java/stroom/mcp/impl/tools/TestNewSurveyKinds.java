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

import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueCheck;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;
import stroom.ai.impl.tools.catalogue.CatalogueSample;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// The new kinds a survey found that nothing in its build's catalogue recognises: what the draft reads to judge them.
class TestNewSurveyKinds {

    @Test
    void theDraftReadsTheFirstExampleOfAtMostTheCapsShapesTheMostRecordedFirst() {
        // Seen in testing: some 15,500 shapes, three examples each drafted on every plan status.
        final Map<String, Object> shapes = new LinkedHashMap<>();
        for (int n = 0; n < 1_000; n++) {
            final List<Object> examples = new ArrayList<>();
            for (int e = 0; e < 3; e++) {
                examples.add(Map.of("text", "{\"n\": " + n + ", \"e\": " + e + "}"));
            }
            shapes.put("json:n" + n, Map.of("count", (long) n, "examples", examples));
        }

        final List<String> read = NewSurveyKinds.draftInput(List.of(Map.of("shapes", shapes)));

        assertThat(read).hasSize(NewSurveyKinds.MOST_DRAFT_SHAPES);
        assertThat(read.getFirst()).isEqualTo("{\"n\": 999, \"e\": 0}");
        assertThat(read.getLast()).isEqualTo("{\"n\": 800, \"e\": 0}");
        // Fewer shapes than the cap: one example of each.
        assertThat(NewSurveyKinds.draftInput(List.of(Map.of("shapes", Map.of("json:a", Map.of("examples",
                List.of(Map.of("text", "a1"), Map.of("text", "a2")))))))).containsExactly("a1");
    }

    @Test
    void aNewCombinationOfFieldsOfAKindTheCatchAllWasConfirmedForIsRecognised() {
        // Decided by the user 2026-12-14: optional fields made every record a shape of its own, and a known kind
        // with a field it hadn't had before reopened the catalogue as a new kind.
        final String known = "fields:Operation,UserId | Operation=Set-Mailbox";
        final String moreFields = "fields:ClientIP,Operation,UserId | Operation=Set-Mailbox";
        final String newKind = "fields:Operation,UserId | Operation=New-InboxRule";
        final Map<String, Object> shapes = new LinkedHashMap<>();
        shapes.put(known, surveyShape("{\"Operation\": \"Set-Mailbox\", \"UserId\": \"a\"}"));
        shapes.put(moreFields, surveyShape("{\"ClientIP\": \"10.0.0.1\", \"Operation\": \"Set-Mailbox\", "
                                           + "\"UserId\": \"b\"}"));
        shapes.put(newKind, surveyShape("{\"Operation\": \"New-InboxRule\", \"UserId\": \"c\"}"));
        final List<Map<String, Object>> states = List.of(Map.of("feed", "ACME", "shapes", shapes));
        // The catch-all confirmed over the known kind's records, as the catalogue's check keeps them.
        final Catalogue none = new Catalogue(List.of(), Catalogue.CatchAll.CONFIRMED, null);
        final NewSurveyKinds.Read read = NewSurveyKinds.read(NewSurveyKinds.draftInput(states), null, null);
        final CatalogueCheckResult confirmedOver = CatalogueCheck.check(none, CatalogueSample.read(read.reading(),
                List.of("{\"Operation\": \"Set-Mailbox\", \"UserId\": \"a\"}"), read.splitter(), 0, null), null);
        final Map<String, Integer> caught = new LinkedHashMap<>();
        confirmedOver.uncatalogued().shapes().forEach(shape -> caught.put(shape.signature(), shape.records()));
        final Catalogue catalogue = none.withCatchAll(Catalogue.CatchAll.CONFIRMED.caughtFor(caught));

        assertThat(NewSurveyKinds.unrecognised(catalogue, states, Set.of(known), null, null, null, 0))
                .containsExactly(newKind);
    }

    private static Map<String, Object> surveyShape(final String text) {
        return Map.of("count", 1L, "examples", List.of(Map.of("text", text, "location", Map.of("stream", 1L, "part",
                0L, "record", 0L))));
    }
}
