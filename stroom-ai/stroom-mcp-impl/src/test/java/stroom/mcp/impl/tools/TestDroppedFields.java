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

import stroom.ai.api.ElasticIgnoredFields;
import stroom.ai.api.ElasticIgnoredFields.Cause;
import stroom.ai.api.ElasticIgnoredFields.Field;
import stroom.ai.api.ElasticIgnoredFields.Reason;
import stroom.ai.api.ElasticIgnoredFields.Refusal;
import stroom.ai.api.ElasticIgnoredFields.Result;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.docref.DocRef;
import stroom.search.elastic.shared.ElasticIndexDoc;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;

/// The fields Elasticsearch dropped from an index's documents, as verify_index and evaluate_pipeline say them.
class TestDroppedFields {

    private static final DocRef INDEX = new DocRef(ElasticIndexDoc.TYPE, "e", "ACME");
    private static final FieldPlan PLAN = FieldPlan.of("elasticsearch", "acme-v1", "@timestamp", List.of(
            PlannedField.of("StreamId", "id", "@StreamId"),
            PlannedField.of("source.port", "long", "EventSource/Device/Port"),
            PlannedField.of("acme.details", PlannedField.DYNAMIC, "EventDetail/Update/After/User/"
                                                                  + "Data[@Name='AdditionalDetails']")));

    @Test
    void eachDroppedFieldIsListedWithItsCountWhyAndFix() {
        final Map<String, Object> said = said(new Result(4, 1, List.of(
                new Field("acme.details.BrowserVersion", 1, Cause.MALFORMED, "long"),
                new Field("message.keyword", 1, Cause.TOO_LONG, "keyword"),
                new Field("acme.details.Extra", 1, Cause.PAST_FIELD_LIMIT, null),
                new Field("other", 1, Cause.UNKNOWN, null)), false, "{}"), PLAN);

        assertThat(said).containsEntry("documents", 4L).containsEntry("documents_dropping", 1L)
                .doesNotContainKeys("blocking", "more");
        final List<Map<String, Object>> fields = fields(said);
        assertThat(fields).extracting(field -> field.get("field")).containsExactly("acme.details.BrowserVersion",
                "message.keyword", "acme.details.Extra", "other");
        assertThat(fields).extracting(field -> field.get("documents")).containsOnly(1L);
        assertThat((String) fields.get(0).get("why")).contains("A type clash", "as long",
                "a name below acme.details, mapped dynamically");
        assertThat((String) fields.get(0).get("fix")).contains("Name it in the plan as a field of its own with an "
                                                               + "explicit type");
        assertThat((String) fields.get(1).get("why")).contains("Too long", "ignore_above");
        assertThat((String) fields.get(1).get("fix")).contains("Raise the field's ignore_above");
        assertThat((String) fields.get(2).get("why")).contains("Past the field limit",
                "index.mapping.total_fields.limit");
        assertThat((String) fields.get(2).get("fix")).contains("Raise index.mapping.total_fields.limit");
        assertThat((String) fields.get(3).get("why")).contains("couldn't be read");
        assertThat((String) said.get("next")).contains("Not a failure");
        assertThat(DroppedFields.failedCheck(said)).isEmpty();
    }

    @Test
    void aFieldThePlanNamesDroppedInEveryDocumentBlocks() {
        final Map<String, Object> said = said(new Result(3, 3, List.of(
                new Field("source.port", 3, Cause.MALFORMED, "long")), true, "{}"), PLAN);

        assertThat(said.get("blocking")).isEqualTo(List.of("source.port"));
        assertThat((String) said.get("more")).contains("More fields were dropped than the 100 listed");
        assertThat((String) said.get("next")).contains("A failure: ['source.port']");
        assertThat((String) fields(said).getFirst().get("fix")).contains("Map the field's type explicitly in the "
                                                                         + "plan");
        final Optional<Map<String, Object>> check = DroppedFields.failedCheck(said);
        assertThat(check).isPresent();
        assertThat(check.get()).containsEntry("pass", false).containsEntry("dropped", List.of("source.port"));
    }

    @Test
    void aFieldDroppedInSomeDocumentsOrNotNamedByThePlanDoesNotBlock() {
        // Some documents only.
        assertThat(said(new Result(3, 2, List.of(new Field("source.port", 2, Cause.MALFORMED, "long")), false,
                "{}"), PLAN)).doesNotContainKey("blocking");
        // Every document, a name below the dynamic object: not a field the plan names.
        assertThat(said(new Result(3, 3, List.of(new Field("acme.details.Version", 3, Cause.MALFORMED, "long")),
                false, "{}"), PLAN)).doesNotContainKey("blocking");
        // No plan known.
        assertThat(said(new Result(3, 3, List.of(new Field("source.port", 3, Cause.MALFORMED, "long")), false,
                "{}"), null)).doesNotContainKey("blocking");
    }

    @Test
    void nothingIsSaidWhereNoDocumentDroppedAField() {
        assertThat(DroppedFields.said(new Result(5, 0, List.of(), false, "{}"), PLAN)).isEmpty();
        assertThat(DroppedFields.said(null, PLAN)).isEmpty();
        assertThat(DroppedFields.read(null, INDEX, List.of(1L), PLAN)).isEmpty();
        assertThat(DroppedFields.failedCheck(null)).isEmpty();
    }

    @Test
    void aReadThatFailsIsSaidNotThrown() {
        final ElasticIgnoredFields reader = Mockito.mock(ElasticIgnoredFields.class);
        Mockito.when(reader.read(any())).thenThrow(new Refusal(Reason.FAILED, "Elasticsearch refused the read"));

        final Optional<Map<String, Object>> said = DroppedFields.read(reader, INDEX, List.of(1L), PLAN);

        assertThat(said).isPresent();
        assertThat(said.get()).containsEntry("read", false);
        assertThat((String) said.get().get("why")).contains("can't be read: Elasticsearch refused the read");
        assertThat(DroppedFields.failedCheck(said.get())).isEmpty();
    }

    private static Map<String, Object> said(final Result result, final FieldPlan plan) {
        return DroppedFields.said(result, plan).orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> fields(final Map<String, Object> said) {
        return (List<Map<String, Object>>) said.get("fields");
    }
}
