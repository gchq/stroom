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

package stroom.ai.impl.tools.indexing;

import stroom.ai.impl.tools.generation.XsltStyle;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.streams.StreamSummaries;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/// Nested Data (a structured old/new value written as a Data holding Data, Lane 11) planned by its shape in the
/// sample (decided by the user, 2026-12-02): fixed names as named fields, varying names as one object Elasticsearch
/// maps dynamically, each name typed as it first arrives (replacing a flattened field, 2026-12-02), or left out
/// (Lucene, or an index of subobjects: false), bounded.
class TestNestedData {

    private static final String AFTER = "EventDetail/Update/After/User/";
    private static final String SAM = AFTER + "Data[@Name='StrongAuthenticationMethod']";
    private static final String DETAILS = AFTER + "Data[@Name='AdditionalDetails']";
    private static final NestedData.Naming ECS = new NestedData.Naming("ecs", true, null);
    private static final NestedData.Naming FLAT = new NestedData.Naming("pascal", false, null);

    @Test
    void namesTheSameInEachEventAreANamedFieldEachTheItemsPooled() {
        final NestedData.Planned planned = plan(List.of(event(sam("6", "true", "7", "false")),
                event(sam("6", "true"))), FieldPlan.ELASTICSEARCH, ECS);

        assertThat(planned.fields()).extracting(PlannedField::name, PlannedField::type, PlannedField::source)
                .containsExactlyInAnyOrder(
                        tuple("after.strong_authentication_method.default", "keyword",
                                SAM + "/Data/Data[@Name='Default']/@Value"),
                        tuple("after.strong_authentication_method.method_type", "keyword",
                                SAM + "/Data/Data[@Name='MethodType']/@Value"));
        assertThat(planned.notes()).singleElement().asString()
                .contains(SAM)
                .contains("its names are the same in each event");
    }

    @Test
    void namesVaryingBetweenEventsAreOneDynamicObjectForElasticsearch() {
        // Name/value items written as a Data per name: the names differ from one event to the next.
        final NestedData.Planned planned = plan(List.of(
                event(details("UserType", "Member", "User-Agent", "Firefox", "A1", "x")),
                event(details("UserType", "Guest", "B1", "y", "B2", "z")),
                event(details("UserType", "Member", "C1", "y", "C2", "z"))), FieldPlan.ELASTICSEARCH, ECS);

        assertThat(planned.fields()).extracting(PlannedField::name, PlannedField::type, PlannedField::source)
                .containsExactly(tuple("after.additional_details", PlannedField.DYNAMIC, DETAILS));
        assertThat(planned.notes()).singleElement().asString()
                .contains("its 7 names vary between events")
                .contains("one object mapped dynamically")
                .contains("searched as after.additional_details.<name>")
                .contains("after a field refresh")
                .doesNotContain("flattened");
    }

    @Test
    void namesVaryingBetweenEventsAreLeftOutOfAnIndexOfSubobjectsFalse() {
        // Elasticsearch refuses an object mapped dynamically in an index whose subobjects is false (9.5.3: "not
        // compatible with the value from its parent context").
        final NestedData.Planned planned = NestedData.plan(held(List.of(
                event(details("UserType", "Member", "A1", "x", "A2", "x")),
                event(details("UserType", "Guest", "B1", "y", "B2", "z")))), FieldPlan.ELASTICSEARCH, ECS, false,
                Set.of(), path -> false);

        assertThat(planned.fields()).isEmpty();
        assertThat(planned.notes()).singleElement().asString()
                .startsWith("left out: " + DETAILS)
                .contains("subobjects: false")
                .contains("extra_fields");
    }

    @Test
    void namesVaryingBetweenEventsAreLeftOutOfALuceneIndexAndSaid() {
        final NestedData.Planned planned = plan(List.of(
                event(details("UserType", "Member", "A1", "x", "A2", "x")),
                event(details("UserType", "Guest", "B1", "y", "B2", "z"))), FieldPlan.LUCENE, FLAT);

        assertThat(planned.fields()).isEmpty();
        assertThat(planned.notes()).singleElement().asString()
                .startsWith("left out: " + DETAILS)
                .contains("a Lucene index has no dynamic mapping")
                .contains("extra_fields");
    }

    @Test
    void fixedAndVaryingNestedDataInOneSampleArePlannedEachByItsShape() {
        final NestedData.Planned planned = plan(List.of(
                event(sam("6", "true") + details("UserType", "Member", "A1", "x", "A2", "x")),
                event(sam("7", "false") + details("UserType", "Guest", "B1", "y", "B2", "z"))),
                FieldPlan.ELASTICSEARCH, ECS);

        assertThat(planned.fields()).extracting(PlannedField::name).containsExactlyInAnyOrder(
                "after.strong_authentication_method.method_type", "after.strong_authentication_method.default",
                "after.additional_details");
        assertThat(planned.notes()).hasSize(2);
    }

    @Test
    void aLuceneIndexNamesFixedNamesInItsStyle() {
        final NestedData.Planned planned = plan(List.of(event(sam("6", "true"))), FieldPlan.LUCENE, FLAT);

        assertThat(planned.fields()).extracting(PlannedField::name).containsExactlyInAnyOrder(
                "AfterStrongAuthenticationMethodMethodType", "AfterStrongAuthenticationMethodDefault");
    }

    @Test
    void nestedDataThreeLevelsDeepIsNamedByEveryNameOnTheWay() {
        // An object holding a list of objects, at Lane 11's cap of three levels of Data; below it a value is the
        // JSON text, one value like any other.
        final String policy = "<Data Name=\"Policy\"><Data Name=\"Rules\">"
                              + "<Data Name=\"1\"><Data Name=\"Action\" Value=\"allow\"/>"
                              + "<Data Name=\"Match\" Value=\"{&quot;ip&quot;:[&quot;10.0.0.1&quot;]}\"/></Data>"
                              + "<Data Name=\"2\"><Data Name=\"Action\" Value=\"deny\"/>"
                              + "<Data Name=\"Match\" Value=\"{}\"/></Data>"
                              + "</Data></Data>";

        final NestedData.Planned planned = plan(List.of(event(policy)), FieldPlan.ELASTICSEARCH, ECS);

        assertThat(planned.fields()).extracting(PlannedField::name, PlannedField::source)
                .containsExactlyInAnyOrder(
                        tuple("after.policy.rules.action", AFTER + "Data[@Name='Policy']/Data[@Name='Rules']/Data/"
                                                            + "Data[@Name='Action']/@Value"),
                        tuple("after.policy.rules.match", AFTER + "Data[@Name='Policy']/Data[@Name='Rules']/Data/"
                                                           + "Data[@Name='Match']/@Value"));
    }

    @Test
    void aListOfSingleValuesIsOneFieldAndOneMixingValuesAndObjectsVaries() {
        final String tags = "<Data Name=\"Tags\"><Data Name=\"1\" Value=\"a\"/><Data Name=\"2\" Value=\"b\"/></Data>";
        final String mixed = "<Data Name=\"Mixed\"><Data Name=\"1\" Value=\"a\"/>"
                             + "<Data Name=\"2\"><Data Name=\"k\" Value=\"b\"/></Data></Data>";

        final NestedData.Planned planned = plan(List.of(event(tags + mixed)), FieldPlan.ELASTICSEARCH, ECS);

        assertThat(planned.fields()).extracting(PlannedField::name, PlannedField::type, PlannedField::source)
                .containsExactlyInAnyOrder(
                        tuple("after.tags", "keyword", AFTER + "Data[@Name='Tags']/Data/@Value"),
                        tuple("after.mixed", PlannedField.DYNAMIC, AFTER + "Data[@Name='Mixed']"));
    }

    @Test
    void nestedDataWithNoValueAndSamplesWithNoneAreNothingToPlan() {
        assertThat(plan(List.of(event("<Data Name=\"Empty\"><Data Name=\"1\"/><Data Name=\"2\" Value=\"\"/></Data>")),
                FieldPlan.ELASTICSEARCH, ECS)).isEqualTo(new NestedData.Planned(List.of(), List.of()));
        assertThat(plan(List.of(event("<Data Name=\"flat\" Value=\"1\"/>")), FieldPlan.ELASTICSEARCH, ECS))
                .isEqualTo(new NestedData.Planned(List.of(), List.of()));
        assertThat(NestedData.held(Map.of())).isEmpty();
        assertThat(NestedData.held(Map.of(NestedData.SUMMARY_KEY, "not a map"))).isEmpty();
    }

    @Test
    void aPlanHoldsAtMostThirtyFieldsOfNestedData() {
        // Four nested Data of ten names each: the fourth would pass the cap.
        final StringBuilder data = new StringBuilder();
        for (int outer = 1; outer <= 4; outer++) {
            data.append("<Data Name=\"Object").append(outer).append("\">");
            for (int key = 1; key <= 10; key++) {
                data.append("<Data Name=\"key").append((char) ('a' + key)).append("\" Value=\"v\"/>");
            }
            data.append("</Data>");
        }

        final NestedData.Planned elastic = plan(List.of(event(data.toString())), FieldPlan.ELASTICSEARCH, ECS);
        final NestedData.Planned lucene = plan(List.of(event(data.toString())), FieldPlan.LUCENE, FLAT);

        assertThat(elastic.fields()).hasSize(31);
        assertThat(elastic.fields()).filteredOn(PlannedField::isDynamic).singleElement()
                .extracting(PlannedField::name).isEqualTo("after.object_4");
        assertThat(elastic.notes().getLast()).contains("capped at 30");
        assertThat(lucene.fields()).hasSize(30);
        assertThat(lucene.notes().getLast()).startsWith("left out: " + AFTER + "Data[@Name='Object4']")
                .contains("capped at 30");
    }

    @Test
    void aNameTakenTakesTheElementHoldingTheDataAndAReadDataIsLeftAlone() {
        final List<NestedData.Held> held = held(List.of(event(sam("6", "true"))));

        final NestedData.Planned renamed = NestedData.plan(held, FieldPlan.ELASTICSEARCH, ECS, true,
                Set.of("after.strong_authentication_method"), path -> false);
        final NestedData.Planned read = NestedData.plan(held, FieldPlan.ELASTICSEARCH, ECS, true, Set.of(),
                path -> path.equals(SAM));

        assertThat(renamed.fields()).extracting(PlannedField::name).containsExactlyInAnyOrder(
                "after.user.strong_authentication_method.method_type",
                "after.user.strong_authentication_method.default");
        assertThat(read).isEqualTo(new NestedData.Planned(List.of(), List.of()));
    }

    @Test
    void underANamespaceTheNamesGoBelowIt() {
        final NestedData.Planned planned = plan(List.of(event(sam("6", "true"))), FieldPlan.ELASTICSEARCH,
                new NestedData.Naming("ecs", true, "acme"));

        assertThat(planned.fields()).extracting(PlannedField::name).contains(
                "acme.after.strong_authentication_method.method_type");
    }

    @Test
    void aStepNamesItsDataAndAPositionPools() {
        assertThat(NestedData.step("MethodType")).isEqualTo("Data[@Name='MethodType']");
        assertThat(NestedData.step("12")).isEqualTo("Data");
        assertThat(NestedData.step("")).isEqualTo("Data");
        assertThat(NestedData.step("it's")).isEqualTo("Data[@Name='it''s']");
        assertThat(NestedData.nameOf("Data[@Name='it''s']")).isEqualTo("it's");
        assertThat(NestedData.nameOf("Data[@Name=\"x\"]")).isEqualTo("x");
        assertThat(NestedData.nameOf("User")).isNull();
        assertThat(NestedData.pooled("Data[@Name='3']")).isEqualTo("Data");
        assertThat(NestedData.pooled("Data[@Name='x']")).isEqualTo("Data[@Name='x']");
        assertThat(NestedData.positional("007")).isTrue();
        assertThat(NestedData.positional("x1")).isFalse();
        assertThat(NestedData.dataDepth(SAM + "/Data/Data[@Name='a']/@Value")).isEqualTo(3);
    }

    // The fields written for an Elasticsearch index: a nested Data's fixed names as fields of several values, its
    // varying names as one object, each name a key (positions left out), a name held twice an array, a value in
    // JSON's number form a number (so Elasticsearch types it long or float as it first arrives), any other a
    // string. Checked against Elasticsearch 9.5.3 (2026-12-02).
    @Test
    void theIndexingXsltWritesFixedNamesAsFieldsAndVaryingNamesAsOneObjectTypedByValue() {
        final String events = "<Events xmlns=\"event-logging:3\">"
                              + event(sam("6", "true", "7", "false")
                                      + details("UserType", "Member", "User-Agent", "Firefox", "A1", "x",
                                      "Version", "12", "Ratio", "-1.5", "Code", "007", "Big", "1234567890123456789",
                                      "Exp", "1e3", "Inf", "INF", "Padded", " 1")
                                      + "<Data Name=\"Mixed\"><Data Name=\"1\" Value=\"a\"/>"
                                      + "<Data Name=\"2\"><Data Name=\"k\" Value=\"3\"/></Data>"
                                      + "<Data Name=\"3\"><Data Name=\"k\" Value=\"c\"/></Data></Data>")
                              + event("<Data Name=\"flat\" Value=\"1\"/>")
                              + "</Events>";
        final String numbered = events.replaceFirst("<Event>", "<Event StreamId=\"1\" EventId=\"1\">")
                .replaceFirst("<Event>", "<Event StreamId=\"1\" EventId=\"2\">");
        final FieldPlan plan = FieldPlan.of(FieldPlan.ELASTICSEARCH, "x", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("EventId", "id", "@EventId"),
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("after.sam.method_type", "keyword", SAM + "/Data/Data[@Name='MethodType']/@Value")
                        .withMultiple(true),
                PlannedField.of("after.additional_details", PlannedField.DYNAMIC, DETAILS),
                PlannedField.of("after.mixed", PlannedField.DYNAMIC, AFTER + "Data[@Name='Mixed']")));

        final String json = IndexingFixtures.xmlToJson(IndexingFixtures.transform(plan.xslt(), numbered));

        // Fixed names: keyword fields, as before.
        assertThat(json).contains("\"method_type\":[\"6\",\"7\"]")
                .contains("\"additional_details\":{\"UserType\":\"Member\",\"User-Agent\":\"Firefox\",\"A1\":\"x\","
                          + "\"Version\":12,\"Ratio\":-1.5,\"Code\":\"007\",\"Big\":\"1234567890123456789\","
                          + "\"Exp\":\"1e3\",\"Inf\":\"INF\",\"Padded\":\" 1\"}")
                .contains("\"mixed\":{\"" + NestedData.VALUE_KEY + "\":\"a\",\"k\":[3,\"c\"]}");
        // The event without nested Data writes none of them, not an empty object.
        assertThat(json.substring(json.lastIndexOf("\"EventId\""))).doesNotContain("after");
    }

    // The template maps the object dynamically, its strings keywords (as the plan's are), with the two guards the
    // user chose: a value its name's type can't take is dropped (ignore_malformed) rather than the document, and a
    // name past the field limit is left unindexed (ignore_dynamic_beyond_limit) rather than the document refused.
    // Checked against Elasticsearch 9.5.3 (2026-12-02): numeric_detection is refused on an object, and on the root
    // it retypes ECS fields left to ecs@mappings (event.code "4624" mapped long), so the XSLT types numbers instead.
    @Test
    void theTemplateMapsTheObjectDynamicallyWithTheTwoGuards() {
        final FieldPlan plan = FieldPlan.of(FieldPlan.ELASTICSEARCH, "x", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("EventId", "id", "@EventId"),
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("after.additional_details", PlannedField.DYNAMIC, DETAILS)));

        final String template = ToolJson.dumps(plan.elasticTemplate("x", null, false, null));

        assertThat(template)
                .contains("\"additional_details\": {\"type\": \"object\", \"dynamic\": true, \"subobjects\": false}")
                .contains("\"settings\": {\"index\": {\"mapping\": {\"ignore_malformed\": true, \"total_fields\": "
                          + "{\"ignore_dynamic_beyond_limit\": true}}}}")
                .contains("\"date_detection\": true")
                .contains("{\"nested_data_after.additional_details\": {\"path_match\": \"after.additional_details.*\", "
                          + "\"match_mapping_type\": \"string\", \"mapping\": {\"type\": \"keyword\", "
                          + "\"ignore_above\": 1024}}}")
                .doesNotContain("numeric_detection")
                .doesNotContain("flattened");
        // A plan without one is mapped as before: no guards, no dynamic templates.
        final FieldPlan without = plan.withFields(plan.fields().subList(0, 3));
        assertThat(ToolJson.dumps(without.elasticTemplate("x", null, false, null)))
                .doesNotContain("settings")
                .doesNotContain("dynamic_templates")
                .doesNotContain("date_detection");
    }

    @Test
    void aLuceneIndexWritesEachValueOfAFixedNameAndRefusesADynamicField() {
        final FieldPlan plan = FieldPlan.of(FieldPlan.LUCENE, "x", "EventTime", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("EventId", "id", "@EventId"),
                PlannedField.of("EventTime", "date", "EventTime/TimeCreated"),
                PlannedField.of("AfterSamMethodType", "keyword", SAM + "/Data/Data[@Name='MethodType']/@Value")
                        .withMultiple(true)));

        final String out = IndexingFixtures.compact(IndexingFixtures.transform(plan.xslt(),
                "<Events xmlns=\"event-logging:3\">" + event(sam("6", "true", "7", "false")) + "</Events>"));

        assertThat(out).contains("<data name=\"AfterSamMethodType\" value=\"6\"/>"
                                 + "<data name=\"AfterSamMethodType\" value=\"7\"/>");
        final List<PlannedField> fields = new ArrayList<>(plan.fields());
        fields.add(PlannedField.of("Details", PlannedField.DYNAMIC, DETAILS));
        final FieldPlan dynamic = plan.withFields(fields);
        assertThat(dynamic.required()).singleElement().asString()
                .startsWith("['Details']: dynamic fields are Elasticsearch's");
        assertThat(dynamic.luceneFields()).extracting(field -> field.get("fldName")).doesNotContain("Details");
    }

    @Test
    void anIndexOfSubobjectsFalseRefusesADynamicField() {
        final FieldPlan plan = new FieldPlan(FieldPlan.ELASTICSEARCH, "x", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("EventId", "id", "@EventId"),
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("after.details", PlannedField.DYNAMIC, DETAILS)), List.of(), null, List.of(),
                List.of(), false, null, List.of(), XsltStyle.DEFAULT, Map.of());

        assertThat(plan.required()).singleElement().asString()
                .startsWith("['after.details']: an index of subobjects: false holds no object");
    }

    private static NestedData.Planned plan(final List<String> events,
                                           final String backend,
                                           final NestedData.Naming naming) {
        return NestedData.plan(held(events), backend, naming, true, Set.of(), path -> false);
    }

    private static List<NestedData.Held> held(final List<String> events) {
        final List<String> records = events.stream()
                .map(event -> "<Events xmlns=\"event-logging:3\">" + event + "</Events>")
                .toList();
        return NestedData.held(StreamSummaries.summariseEventRecords(records, 200));
    }

    private static String event(final String data) {
        return "<Event><EventTime><TimeCreated>2026-11-20T08:16:49.863Z</TimeCreated></EventTime><EventDetail>"
               + "<TypeId>Update user</TypeId><Update><After><User><Id>ari</Id>" + data
               + "</User></After></Update></EventDetail></Event>";
    }

    // StrongAuthenticationMethod as Lane 11 writes it: a Data per item, by position, each a MethodType and a Default.
    private static String sam(final String... typesAndDefaults) {
        final StringBuilder sb = new StringBuilder("<Data Name=\"StrongAuthenticationMethod\">");
        for (int i = 0; i < typesAndDefaults.length; i += 2) {
            sb.append("<Data Name=\"").append(i / 2 + 1).append("\"><Data Name=\"MethodType\" Value=\"")
                    .append(typesAndDefaults[i]).append("\"/><Data Name=\"Default\" Value=\"")
                    .append(typesAndDefaults[i + 1]).append("\"/></Data>");
        }
        return sb.append("</Data>").toString();
    }

    // Name/value items as a Data per name.
    private static String details(final String... namesAndValues) {
        final StringBuilder sb = new StringBuilder("<Data Name=\"AdditionalDetails\">");
        for (int i = 0; i < namesAndValues.length; i += 2) {
            sb.append("<Data Name=\"").append(namesAndValues[i]).append("\" Value=\"").append(namesAndValues[i + 1])
                    .append("\"/>");
        }
        return sb.append("</Data>").toString();
    }

}
