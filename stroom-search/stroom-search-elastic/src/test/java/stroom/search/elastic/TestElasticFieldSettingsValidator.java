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

package stroom.search.elastic;

import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.DenseVectorFieldConfig.VectorSimilarityFunctionType;
import stroom.query.api.datasource.FieldType;
import stroom.search.elastic.shared.ElasticDenseVectorSettings;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticIndexField;
import stroom.search.elastic.shared.ElasticIndexFieldSettings;
import stroom.search.elastic.shared.ElasticVirtualFieldGroup;
import stroom.util.shared.EntityServiceException;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestElasticFieldSettingsValidator {

    private static final List<ElasticIndexField> FIELDS = List.of(
            field("host", FieldType.KEYWORD, "keyword", null),
            field("message", FieldType.TEXT, "text", null),
            field("port", FieldType.KEYWORD, "keyword", Map.of("a", "long", "b", "keyword")),
            vectorField("vec", VectorSimilarityFunctionType.COSINE),
            vectorField("mip", VectorSimilarityFunctionType.MAXIMUM_INNER_PRODUCT));

    @Test
    void testValid() {
        assertValid(virtual("Category", group("web", term("host", "web01"))));
    }

    @Test
    void testValidWithoutMapping() {
        // When the mapping can't be read, a doc can still be saved
        final ElasticIndexDoc doc = doc(virtual("Category", group("web", term("unknown", "x"))));

        assertThatCode(() -> ElasticFieldSettingsValidator.validate(doc, List.of())).doesNotThrowAnyException();
    }

    @Test
    void testMandatoryFieldsCannotBeDisabled() {
        assertInvalid("Field 'StreamId' can't be disabled, as Stroom needs it to search the index",
                ElasticIndexFieldSettings.builder("StreamId").enabled(false).build());
        assertInvalid("Field 'EventId' can't be disabled, as Stroom needs it to search the index",
                ElasticIndexFieldSettings.builder("EventId").enabled(false).build());
        // The doc's time field, which defaults to @timestamp
        assertInvalid("Field '@timestamp' can't be disabled, as Stroom needs it to search the index",
                ElasticIndexFieldSettings.builder("@timestamp").enabled(false).build());
    }

    @Test
    void testDuplicateSettings() {
        assertInvalid("Field 'host' has more than one set of settings",
                ElasticIndexFieldSettings.builder("host").enabled(false).build(),
                ElasticIndexFieldSettings.builder("host").enabled(false).build());
    }

    @Test
    void testVirtualFieldClashesWithMappedField() {
        assertInvalid("Virtual field 'host' has the same name as a field of the index",
                virtual("host", group("web", term("host", "web01"))));
    }

    @Test
    void testVirtualFieldWithNoGroups() {
        assertInvalid("Virtual field 'Category' has no groups", virtual("Category"));
    }

    @Test
    void testDuplicateGroupNames() {
        assertInvalid("Virtual field 'Category' has more than one group named 'web'",
                virtual("Category", group("web", term("host", "a")), group("web", term("host", "b"))));
    }

    @Test
    void testBlankGroupName() {
        assertInvalid("A group of virtual field 'Category' has no name",
                virtual("Category", group(" ", term("host", "a"))));
    }

    @Test
    void testGroupWithNoConditions() {
        assertInvalid("Group 'web' of virtual field 'Category' has no conditions",
                virtual("Category", new ElasticVirtualFieldGroup("web", ExpressionOperator.builder().build())));
    }

    @Test
    void testGroupWithOnlyDisabledConditions() {
        final ExpressionTerm disabled = ExpressionTerm.builder()
                .field("host")
                .condition(Condition.EQUALS)
                .value("a")
                .enabled(false)
                .build();

        assertInvalid("Group 'web' of virtual field 'Category' has no conditions",
                virtual("Category", group("web", disabled)));
    }

    @Test
    void testGroupUsingNonKeywordField() {
        assertInvalid("Group 'web' of virtual field 'Category' uses field 'message', which is not a keyword field " +
                      "of the index",
                virtual("Category", group("web", term("message", "a"))));
    }

    @Test
    void testGroupUsingConflictingField() {
        assertInvalid("Group 'web' of virtual field 'Category' uses field 'port', which is not a keyword field " +
                      "of the index",
                virtual("Category", group("web", term("port", "80"))));
    }

    @Test
    void testGroupUsingVirtualField() {
        assertInvalid("Group 'web' of virtual field 'Category' uses virtual field 'Role'. Groups may only use " +
                      "keyword fields of the index.",
                virtual("Role", group("admin", term("host", "a"))),
                virtual("Category", group("web", term("Role", "admin"))));
    }

    /// Regression test: a threshold from an import or the REST API was only refused when a search used it.
    @Test
    void testSimilarityThresholdOutOfRange() {
        assertInvalid("Field 'vec' has a similarity threshold that cannot be used. The similarity threshold must "
                      + "be a number from 0 to 1, or blank for none.",
                vector("vec", 5F));
    }

    @Test
    void testSimilarityThresholdOnMaximumInnerProductField() {
        assertInvalid("Field 'mip' has a similarity threshold that cannot be used. A similarity threshold cannot "
                      + "be used with maximum inner product, as its scores are not limited to 0 to 1. Leave the "
                      + "threshold blank, or use another similarity function.",
                vector("mip", 0.8F));
    }

    @Test
    void testValidSimilarityThresholds() {
        assertValid(vector("vec", 0.8F), vector("mip", null), vector("unmapped", 1F));
    }

    private static void assertValid(final ElasticIndexFieldSettings... settings) {
        assertThatCode(() -> ElasticFieldSettingsValidator.validate(doc(settings), FIELDS))
                .doesNotThrowAnyException();
    }

    private static void assertInvalid(final String message, final ElasticIndexFieldSettings... settings) {
        assertThatThrownBy(() -> ElasticFieldSettingsValidator.validate(doc(settings), FIELDS))
                .isInstanceOf(EntityServiceException.class)
                .hasMessage(message);
    }

    private static ElasticIndexDoc doc(final ElasticIndexFieldSettings... settings) {
        return ElasticIndexDoc.builder().uuid("uuid").fieldSettings(List.of(settings)).build();
    }

    private static ElasticIndexFieldSettings virtual(final String name, final ElasticVirtualFieldGroup... groups) {
        return ElasticIndexFieldSettings.builder(name).virtualGroups(List.of(groups)).build();
    }

    private static ElasticVirtualFieldGroup group(final String name, final ExpressionTerm term) {
        return new ElasticVirtualFieldGroup(name, ExpressionOperator.builder().addTerm(term).build());
    }

    private static ExpressionTerm term(final String field, final String value) {
        return ExpressionTerm.builder().field(field).condition(Condition.EQUALS).value(value).build();
    }

    private static ElasticIndexField field(final String name,
                                           final FieldType type,
                                           final String nativeType,
                                           final Map<String, String> conflictingTypes) {
        return ElasticIndexField.builder()
                .fldName(name)
                .fldType(type)
                .nativeType(nativeType)
                .conflictingTypes(conflictingTypes)
                .build();
    }

    private static ElasticIndexField vectorField(final String name,
                                                 final VectorSimilarityFunctionType similarityFunction) {
        return ElasticIndexField.builder()
                .fldName(name)
                .fldType(FieldType.DENSE_VECTOR)
                .nativeType("dense_vector")
                .denseVectorFieldConfig(DenseVectorFieldConfig.builder()
                        .vectorSimilarityFunction(similarityFunction)
                        .build())
                .build();
    }

    private static ElasticIndexFieldSettings vector(final String name, final Float threshold) {
        return ElasticIndexFieldSettings.builder(name)
                .denseVector(new ElasticDenseVectorSettings(
                        DenseVectorFieldConfig.builder().similarityThreshold(threshold).build(),
                        null,
                        null))
                .build();
    }
}
