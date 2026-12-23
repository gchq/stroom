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

package stroom.search.elastic.template;

import stroom.ai.api.ElasticIndexPresence;
import stroom.ai.api.ElasticIndexPresence.Presence;
import stroom.ai.api.ElasticIndexPresence.State;
import stroom.ai.api.ElasticIndexResolver.Resolved;
import stroom.search.elastic.template.ElasticIndexTemplatesResponse.ComponentTemplate;
import stroom.search.elastic.template.ElasticIndexTemplatesResponse.IndexTemplate;
import stroom.search.elastic.template.ElasticIndexTemplatesResponse.OverlappingTemplate;
import stroom.search.elastic.template.ElasticIndexTemplatesResponse.Status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.ConnectException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class TestElasticIndexTemplateService {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static final String FORBIDDEN_REASON = "action [indices:admin/index_template/get] is unauthorized "
                                                   + "for user [stroom] with effective roles [reader], this "
                                                   + "action is granted by the cluster privileges "
                                                   + "[manage_index_templates,manage,all]";

    private static final String PROXY_NOT_FOUND = """
            <html><head><title>404 Not Found</title></head><body><center><h1>404 Not Found</h1></center>
            <hr><center>nginx</center></body></html>""";

    private static final String KEYCLOAK_TEMPLATE = """
            {"index_patterns": ["ecs-keycloak-v1*"], "priority": 300,
             "composed_of": ["ecs@mappings", "org-ilm"],
             "template": {"settings": {"number_of_shards": 1}, "mappings": {"dynamic": false}}}""";
    private static final String DEFAULT_TEMPLATE = """
            {"index_patterns": ["ecs-*"], "priority": 100, "composed_of": []}""";
    private static final String LOGS_TEMPLATE = """
            {"index_patterns": ["logs-app*"], "data_stream": {}, "composed_of": []}""";

    private final ElasticIndexTemplateService service = new ElasticIndexTemplateService();

    @Test
    void testConcreteIndex() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/ecs-keycloak-v1-000003", """
                        {"indices": [{"name": "ecs-keycloak-v1-000003", "attributes": ["open"]}],
                         "aliases": [], "data_streams": []}""")
                .ok("/_index_template", indexTemplates(
                        "ecs-keycloak-v1", KEYCLOAK_TEMPLATE,
                        "logs", LOGS_TEMPLATE))
                .ok("/_component_template/ecs%40mappings", componentTemplate("ecs@mappings"))
                .ok("/_component_template/org-ilm", componentTemplate("org-ilm"));

        final ElasticIndexTemplatesResponse response = service.read("ecs-keycloak-v1-000003", elastic);

        assertThat(response.getIndexName()).isEqualTo("ecs-keycloak-v1-000003");
        assertThat(response.getResolvedName()).isEqualTo("ecs-keycloak-v1-000003");
        assertThat(response.getResolveMessage()).isNull();
        final IndexTemplate indexTemplate = response.getIndexTemplate();
        assertThat(indexTemplate.getStatus()).isEqualTo(Status.OK);
        assertThat(indexTemplate.getName()).isEqualTo("ecs-keycloak-v1");
        assertThat(json(indexTemplate.getBody())).isEqualTo(json(KEYCLOAK_TEMPLATE));
        assertThat(indexTemplate.getOverlapping()).isEmpty();
        assertThat(response.getComponentTemplates())
                .extracting(ComponentTemplate::getName, ComponentTemplate::getStatus)
                .containsExactly(
                        tuple("ecs@mappings", Status.OK),
                        tuple("org-ilm", Status.OK));
        assertThat(json(response.getComponentTemplates().getFirst().getBody()))
                .isEqualTo(json(componentTemplateBody("ecs@mappings")));
    }

    @Test
    void testTemplatesListsEachWithItsPatterns() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .ok("/_index_template", indexTemplates(
                        "ecs-keycloak-v1", KEYCLOAK_TEMPLATE,
                        "logs", LOGS_TEMPLATE));

        final ElasticIndexPresence.Templates templates = service.templates(elastic);

        assertThat(templates.known()).isTrue();
        assertThat(templates.templates())
                .extracting(ElasticIndexPresence.Template::name, ElasticIndexPresence.Template::indexPatterns)
                .containsExactly(
                        tuple("ecs-keycloak-v1", List.of("ecs-keycloak-v1*")),
                        tuple("logs", List.of("logs-app*")));
        // Refused: not known, with Elasticsearch's reason, never taken as none.
        final ElasticIndexPresence.Templates refused = service.templates(new FakeElastic()
                .forbidden("/_index_template", FORBIDDEN_REASON));
        assertThat(refused.known()).isFalse();
        assertThat(refused.message()).contains("unauthorized");
    }

    @Test
    void testPattern_newestByCreationDate() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/ecs-keycloak-v1-*", """
                        {"indices": [{"name": "ecs-keycloak-v1-000001"},
                                     {"name": "ecs-keycloak-v1-000002"},
                                     {"name": "ecs-keycloak-v1-000003"}],
                         "aliases": [], "data_streams": []}""")
                .ok("/ecs-keycloak-v1-*/_settings/index.creation_date", """
                        {"ecs-keycloak-v1-000001": {"settings": {"index": {"creation_date": "1000"}}},
                         "ecs-keycloak-v1-000002": {"settings": {"index": {"creation_date": "3000"}}},
                         "ecs-keycloak-v1-000003": {"settings": {"index": {"creation_date": "2000"}}}}""")
                .ok("/_index_template", indexTemplates("ecs-default", DEFAULT_TEMPLATE));

        final ElasticIndexTemplatesResponse response = service.read("ecs-keycloak-v1-*", elastic);

        assertThat(response.getResolvedName()).isEqualTo("ecs-keycloak-v1-000002");
        assertThat(response.getIndexTemplate().getName()).isEqualTo("ecs-default");
    }

    @Test
    void testPattern_newestByNameWhenCreationDatesRefused() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/ecs-keycloak-v1-*", """
                        {"indices": [{"name": "ecs-keycloak-v1-000003"},
                                     {"name": "ecs-keycloak-v1-000001"},
                                     {"name": "ecs-keycloak-v1-000002"}]}""")
                .forbidden("/ecs-keycloak-v1-*/_settings/index.creation_date", FORBIDDEN_REASON)
                .ok("/_index_template", indexTemplates("ecs-default", DEFAULT_TEMPLATE));

        final ElasticIndexTemplatesResponse response = service.read("ecs-keycloak-v1-*", elastic);

        assertThat(response.getResolvedName()).isEqualTo("ecs-keycloak-v1-000003");
        assertThat(response.getResolveMessage()).isNull();
        assertThat(response.getIndexTemplate().getStatus()).isEqualTo(Status.OK);
    }

    @Test
    void testAlias() throws IOException {
        // The alias's indices are listed under the alias, not under indices, as they need not match the name
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/ecs-keycloak", """
                        {"indices": [],
                         "aliases": [{"name": "ecs-keycloak",
                                      "indices": ["ecs-keycloak-v1-000001", "ecs-keycloak-v1-000002"]}],
                         "data_streams": []}""")
                .ok("/ecs-keycloak/_settings/index.creation_date", """
                        {"ecs-keycloak-v1-000001": {"settings": {"index": {"creation_date": "2000"}}},
                         "ecs-keycloak-v1-000002": {"settings": {"index": {"creation_date": "1000"}}}}""")
                .ok("/_index_template", indexTemplates("ecs-keycloak-v1", KEYCLOAK_TEMPLATE))
                .ok("/_component_template/ecs%40mappings", componentTemplate("ecs@mappings"))
                .ok("/_component_template/org-ilm", componentTemplate("org-ilm"));

        final ElasticIndexTemplatesResponse response = service.read("ecs-keycloak", elastic);

        assertThat(response.getResolvedName()).isEqualTo("ecs-keycloak-v1-000001");
        assertThat(response.getIndexTemplate().getName()).isEqualTo("ecs-keycloak-v1");
    }

    @Test
    void testDataStream() throws IOException {
        // Templates match the data stream's name, not its backing indices'
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/logs-app", """
                        {"indices": [],
                         "aliases": [],
                         "data_streams": [{"name": "logs-app",
                                           "backing_indices": [".ds-logs-app-2026.10.01-000001",
                                                               ".ds-logs-app-2026.10.08-000002"],
                                           "timestamp_field": "@timestamp"}]}""")
                .ok("/_index_template", indexTemplates(
                        "ecs-keycloak-v1", KEYCLOAK_TEMPLATE,
                        "logs", LOGS_TEMPLATE));

        final ElasticIndexTemplatesResponse response = service.read("logs-app", elastic);

        assertThat(response.getResolvedName()).isEqualTo("logs-app");
        assertThat(response.getIndexTemplate().getStatus()).isEqualTo(Status.OK);
        assertThat(response.getIndexTemplate().getName()).isEqualTo("logs");
        assertThat(response.getComponentTemplates()).isEmpty();
    }

    @Test
    void testDataStream_backingIndexListedUnderIndices() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/.ds-logs-app-*", """
                        {"indices": [{"name": ".ds-logs-app-2026.10.01-000001", "data_stream": "logs-app"}]}""")
                .ok("/_index_template", indexTemplates("logs", LOGS_TEMPLATE));

        final ElasticIndexTemplatesResponse response = service.read(".ds-logs-app-*", elastic);

        assertThat(response.getResolvedName()).isEqualTo("logs-app");
        assertThat(response.getIndexTemplate().getName()).isEqualTo("logs");
    }

    @Test
    void testNothingResolves_templateFoundByPattern() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .respond("/_resolve/index/ecs-keycloak-v1", 404, """
                        {"error": {"type": "index_not_found_exception", "reason": "no such index [ecs-keycloak-v1]"},
                         "status": 404}""")
                .ok("/_index_template", indexTemplates("ecs-keycloak-v1", KEYCLOAK_TEMPLATE))
                .ok("/_component_template/ecs%40mappings", componentTemplate("ecs@mappings"))
                .ok("/_component_template/org-ilm", componentTemplate("org-ilm"));

        final ElasticIndexTemplatesResponse response = service.read("ecs-keycloak-v1", elastic);

        assertThat(response.getResolvedName()).isNull();
        assertThat(response.getResolveMessage()).isNull();
        assertThat(response.getIndexTemplate().getName()).isEqualTo("ecs-keycloak-v1");
    }

    @Test
    void testNothingResolves_emptyResolution() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/ecs-keycloak-v1*", """
                        {"indices": [], "aliases": [], "data_streams": []}""")
                .ok("/_index_template", indexTemplates("ecs-keycloak-v1", KEYCLOAK_TEMPLATE))
                .ok("/_component_template/ecs%40mappings", componentTemplate("ecs@mappings"))
                .ok("/_component_template/org-ilm", componentTemplate("org-ilm"));

        final ElasticIndexTemplatesResponse response = service.read("ecs-keycloak-v1*", elastic);

        assertThat(response.getResolvedName()).isNull();
        assertThat(response.getIndexTemplate().getName()).isEqualTo("ecs-keycloak-v1");
        assertThat(elastic.calls()).doesNotContain("/ecs-keycloak-v1*/_settings/index.creation_date");
    }

    @Test
    void testNothingResolves_a404NotFromElasticsearchIsSaid() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .respond("/_resolve/index/ecs-keycloak-v1", 404, PROXY_NOT_FOUND)
                .ok("/_index_template", indexTemplates("ecs-keycloak-v1", KEYCLOAK_TEMPLATE))
                .ok("/_component_template/ecs%40mappings", componentTemplate("ecs@mappings"))
                .ok("/_component_template/org-ilm", componentTemplate("org-ilm"));

        final ElasticIndexTemplatesResponse response = service.read("ecs-keycloak-v1", elastic);

        assertThat(response.getResolvedName()).isNull();
        assertThat(response.getResolveMessage()).contains("HTTP 404", "index-not-found");
        assertThat(response.getIndexTemplate().getName()).isEqualTo("ecs-keycloak-v1");
    }

    @Test
    void testResolveRefused() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .forbidden("/_resolve/index/ecs-keycloak-v1", FORBIDDEN_REASON)
                .ok("/_index_template", indexTemplates("ecs-keycloak-v1", KEYCLOAK_TEMPLATE))
                .ok("/_component_template/ecs%40mappings", componentTemplate("ecs@mappings"))
                .ok("/_component_template/org-ilm", componentTemplate("org-ilm"));

        final ElasticIndexTemplatesResponse response = service.read("ecs-keycloak-v1", elastic);

        assertThat(response.getResolvedName()).isNull();
        assertThat(response.getResolveMessage()).isEqualTo(FORBIDDEN_REASON);
        assertThat(response.getIndexTemplate().getStatus()).isEqualTo(Status.OK);
        assertThat(response.getIndexTemplate().getName()).isEqualTo("ecs-keycloak-v1");
    }

    @Test
    void testHighestPriorityApplies_othersOverlapping() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/ecs-keycloak-v1-000001", """
                        {"indices": [{"name": "ecs-keycloak-v1-000001"}]}""")
                // Listed lowest priority first, so the order Elasticsearch gives does not decide
                .ok("/_index_template", indexTemplates(
                        "catch-all", """
                                {"index_patterns": ["*"]}""",
                        "ecs-default", DEFAULT_TEMPLATE,
                        "ecs-keycloak-v1", KEYCLOAK_TEMPLATE,
                        "logs", LOGS_TEMPLATE))
                .ok("/_component_template/ecs%40mappings", componentTemplate("ecs@mappings"))
                .ok("/_component_template/org-ilm", componentTemplate("org-ilm"));

        final ElasticIndexTemplatesResponse response = service.read("ecs-keycloak-v1-000001", elastic);

        assertThat(response.getIndexTemplate().getName()).isEqualTo("ecs-keycloak-v1");
        assertThat(response.getIndexTemplate().getOverlapping()).containsExactly(
                new OverlappingTemplate("ecs-default", List.of("ecs-*"), 100L),
                new OverlappingTemplate("catch-all", List.of("*"), 0L));
    }

    @Test
    void testNoTemplateMatches() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/other-index", """
                        {"indices": [{"name": "other-index"}]}""")
                .ok("/_index_template", indexTemplates("ecs-keycloak-v1", KEYCLOAK_TEMPLATE));

        final ElasticIndexTemplatesResponse response = service.read("other-index", elastic);

        assertThat(response.getResolvedName()).isEqualTo("other-index");
        assertThat(response.getIndexTemplate().getStatus()).isEqualTo(Status.NOT_FOUND);
        assertThat(response.getIndexTemplate().getName()).isNull();
        assertThat(response.getIndexTemplate().getBody()).isNull();
        assertThat(response.getIndexTemplate().getMessage()).contains("other-index");
        assertThat(response.getComponentTemplates()).isEmpty();
    }

    @Test
    void testTemplatesRefused() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/ecs-keycloak-v1-000001", """
                        {"indices": [{"name": "ecs-keycloak-v1-000001"}]}""")
                .forbidden("/_index_template", FORBIDDEN_REASON);

        final ElasticIndexTemplatesResponse response = service.read("ecs-keycloak-v1-000001", elastic);

        assertThat(response.getResolvedName()).isEqualTo("ecs-keycloak-v1-000001");
        assertThat(response.getIndexTemplate().getStatus()).isEqualTo(Status.FORBIDDEN);
        assertThat(response.getIndexTemplate().getMessage()).isEqualTo(FORBIDDEN_REASON);
        assertThat(response.getComponentTemplates()).isEmpty();
        assertThat(elastic.calls()).noneMatch(call -> call.startsWith("/_component_template"));
    }

    @Test
    void testTemplatesError_nonJsonBodyPassedOn() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .respond("/_index_template", 502, "Bad Gateway from proxy");

        final ElasticIndexTemplatesResponse response = service.read("ecs-keycloak-v1-000001", elastic);

        assertThat(response.getIndexTemplate().getStatus()).isEqualTo(Status.ERROR);
        assertThat(response.getIndexTemplate().getMessage()).isEqualTo("Bad Gateway from proxy");
    }

    @Test
    void testTemplatesError_emptyBody() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .respond("/_index_template", 401, "");

        final ElasticIndexTemplatesResponse response = service.read("ecs-keycloak-v1-000001", elastic);

        assertThat(response.getIndexTemplate().getStatus()).isEqualTo(Status.ERROR);
        assertThat(response.getIndexTemplate().getMessage()).contains("401");
    }

    @Test
    void testTemplatesUnparseable() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .ok("/_index_template", "not json");

        final ElasticIndexTemplatesResponse response = service.read("ecs-keycloak-v1-000001", elastic);

        assertThat(response.getIndexTemplate().getStatus()).isEqualTo(Status.ERROR);
        assertThat(response.getIndexTemplate().getMessage()).contains("_index_template");
    }

    @Test
    void testComponentTemplatesReportedEach() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/ecs-keycloak-v1-000001", """
                        {"indices": [{"name": "ecs-keycloak-v1-000001"}]}""")
                .ok("/_index_template", indexTemplates("ecs-keycloak-v1", """
                        {"index_patterns": ["ecs-keycloak-v1*"],
                         "composed_of": ["ecs@mappings", "org-ilm", "deleted", "broken"]}"""))
                .ok("/_component_template/ecs%40mappings", componentTemplate("ecs@mappings"))
                .forbidden("/_component_template/org-ilm", FORBIDDEN_REASON)
                .respond("/_component_template/deleted", 404, """
                        {"error": {"type": "resource_not_found_exception",
                                   "reason": "component template matching [deleted] not found"},
                         "status": 404}""")
                .respond("/_component_template/broken", 500, """
                        {"error": {"type": "exception", "reason": "something broke"}, "status": 500}""");

        final ElasticIndexTemplatesResponse response = service.read("ecs-keycloak-v1-000001", elastic);

        assertThat(response.getIndexTemplate().getStatus()).isEqualTo(Status.OK);
        assertThat(response.getComponentTemplates()).containsExactly(
                new ComponentTemplate("ecs@mappings",
                        Status.OK,
                        MAPPER.writeValueAsString(json(componentTemplateBody("ecs@mappings"))),
                        null),
                new ComponentTemplate("org-ilm", Status.FORBIDDEN, null, FORBIDDEN_REASON),
                new ComponentTemplate("deleted",
                        Status.NOT_FOUND,
                        null,
                        "component template matching [deleted] not found"),
                new ComponentTemplate("broken", Status.ERROR, null, "something broke"));
    }

    @Test
    void testComponentTemplateMissingFromSuccessfulResponse() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .ok("/_index_template", indexTemplates("ecs-keycloak-v1", """
                        {"index_patterns": ["ecs-keycloak-v1*"], "composed_of": ["org-ilm"]}"""))
                .ok("/_component_template/org-ilm", """
                        {"component_templates": []}""");

        final ElasticIndexTemplatesResponse response = service.read("ecs-keycloak-v1", elastic);

        assertThat(response.getComponentTemplates())
                .singleElement()
                .extracting(ComponentTemplate::getStatus)
                .isEqualTo(Status.NOT_FOUND);
    }

    @Test
    void testClusterUnreachable() {
        final ElasticGet unreachable = endpoint -> {
            throw new ConnectException("Connection refused");
        };

        assertThatThrownBy(() -> service.read("ecs-keycloak-v1", unreachable))
                .isInstanceOf(ConnectException.class)
                .hasMessage("Connection refused");
    }

    @Test
    void testBodiesWrittenAsJson() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .forbidden("/_resolve/index/ecs-keycloak-v1", FORBIDDEN_REASON)
                .ok("/_index_template", indexTemplates("ecs-keycloak-v1", KEYCLOAK_TEMPLATE))
                .ok("/_component_template/ecs%40mappings", componentTemplate("ecs@mappings"))
                .forbidden("/_component_template/org-ilm", FORBIDDEN_REASON);

        final ElasticIndexTemplatesResponse response = service.read("ecs-keycloak-v1", elastic);
        final JsonNode written = MAPPER.readTree(MAPPER.writeValueAsString(response));

        assertThat(written.path("indexTemplate").path("body")).isEqualTo(json(KEYCLOAK_TEMPLATE));
        assertThat(written.path("componentTemplates").path(0).path("body"))
                .isEqualTo(json(componentTemplateBody("ecs@mappings")));
        assertThat(written.path("componentTemplates").path(1).has("body")).isFalse();
        // Written as null rather than left out, so it is always there to read
        assertThat(written.has("resolvedName")).isTrue();
        assertThat(written.path("resolvedName").isNull()).isTrue();
        assertThat(written.path("resolveMessage").asString()).isEqualTo(FORBIDDEN_REASON);
        assertThat(written.path("indexTemplate").path("overlapping").isArray()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
            "ecs-*, ecs-keycloak-v1, true",
            "ecs-keycloak-v1*, ecs-keycloak-v1, true",
            "ecs-keycloak-v1*, ecs-keycloak-v1-000001, true",
            "ecs-keycloak-v1*, ecs-keycloak-v2, false",
            "*, anything, true",
            "logs-*-prod, logs-app-prod, true",
            "logs-*-prod, logs-app-dev, false",
            "exact, exact, true",
            "exact, exactly, false",
            "a.b, axb, false",
            "a+b*, a+bc, true"})
    void testMatchesIndexPattern(final String pattern, final String name, final boolean expected) {
        assertThat(ElasticIndexTemplateService.matchesIndexPattern(pattern, name)).isEqualTo(expected);
    }

    @Test
    void testMatchesIndexPattern_nulls() {
        assertThat(ElasticIndexTemplateService.matchesIndexPattern(null, "a")).isFalse();
        assertThat(ElasticIndexTemplateService.matchesIndexPattern("a", null)).isFalse();
    }

    @Test
    void testPresence_dataStreamWithDocuments() throws IOException {
        // Otherwise a build's first run goes into a data stream of the same name that holds documents
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/logs-app", """
                        {"indices": [], "aliases": [],
                         "data_streams": [{"name": "logs-app",
                                           "backing_indices": [".ds-logs-app-2026.10.01-000001"]}]}""")
                .ok("/logs-app/_count", """
                        {"count": 1234, "_shards": {"total": 1, "successful": 1}}""");

        final Presence presence = service.presence("logs-app", elastic);

        assertThat(presence.state()).isEqualTo(State.PRESENT);
        assertThat(presence.dataStreams()).containsExactly("logs-app");
        assertThat(presence.indices()).isEmpty();
        assertThat(presence.aliases()).isEmpty();
        assertThat(presence.documents()).isEqualTo(1234L);
        assertThat(presence.holdsDocuments()).isTrue();
        assertThat(presence.kind()).isEqualTo("a data stream");
        assertThat(presence.message()).isNull();
    }

    @Test
    void testPresence_backingIndexStandsForItsDataStream() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/logs-app*", """
                        {"indices": [{"name": ".ds-logs-app-2026.10.01-000001", "data_stream": "logs-app"},
                                     {"name": "logs-app-old"}],
                         "aliases": [{"name": "logs-app-all", "indices": ["logs-app-old"]}]}""")
                .ok("/logs-app*/_count", "{\"count\": \"0\"}");

        final Presence presence = service.presence("logs-app*", elastic);

        assertThat(presence.dataStreams()).containsExactly("logs-app");
        assertThat(presence.indices()).containsExactly("logs-app-old");
        assertThat(presence.aliases()).containsExactly("logs-app-all");
        assertThat(presence.kind()).isEqualTo("a data stream and an index and an alias");
        assertThat(presence.documents()).isZero();
        assertThat(presence.holdsDocuments()).isFalse();
    }

    @Test
    void testPresence_aliasNamesWhatItPointsAt() throws IOException {
        // An alias is emptied by deleting what it points at: its indices and data streams are listed with it
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/ecs-acme", """
                        {"indices": [], "data_streams": [],
                         "aliases": [{"name": "ecs-acme", "indices": ["ecs-acme-2025", "logs-app"]}]}""")
                // Elasticsearch doesn't say which target is a data stream: each is resolved on its own
                .ok("/_resolve/index/ecs-acme-2025", """
                        {"indices": [{"name": "ecs-acme-2025"}], "aliases": [], "data_streams": []}""")
                .ok("/_resolve/index/logs-app", """
                        {"indices": [], "aliases": [], "data_streams": [{"name": "logs-app"}]}""")
                .ok("/ecs-acme/_count", "{\"count\": 7}");

        final Presence presence = service.presence("ecs-acme", elastic);

        assertThat(presence.aliases()).containsExactly("ecs-acme");
        assertThat(presence.dataStreams()).containsExactly("logs-app");
        assertThat(presence.indices()).containsExactly("ecs-acme-2025");
        assertThat(presence.holdsDocuments()).isTrue();
    }

    @Test
    void testPresence_absent() throws IOException {
        final FakeElastic notFound = new FakeElastic()
                .respond("/_resolve/index/ecs-acme-v1", 404, """
                        {"error": {"type": "index_not_found_exception", "reason": "no such index"}, "status": 404}""");
        final FakeElastic empty = new FakeElastic()
                .ok("/_resolve/index/ecs-acme-*", """
                        {"indices": [], "aliases": [], "data_streams": []}""");

        assertThat(service.presence("ecs-acme-v1", notFound).state()).isEqualTo(State.ABSENT);
        assertThat(service.presence("ecs-acme-*", empty).state()).isEqualTo(State.ABSENT);
        // Nothing counted for a name that stands for nothing
        assertThat(empty.calls()).containsExactly("/_resolve/index/ecs-acme-*");
    }

    @Test
    void testPresence_unknownForAListDateMathAnExclusionOrARemoteName() throws IOException {
        // As Elasticsearch 9.5 answers: a list is 404 when any one of its names is missing, though others exist; date
        // math is resolved to one date's name; an exclusion alone matches nothing.
        final FakeElastic elastic = new FakeElastic()
                .respond("/_resolve/index/ecs-acme-v1%2Cecs-acme-v2", 404, """
                        {"error": {"type": "index_not_found_exception", "reason": "no such index [ecs-acme-v2]"},
                         "status": 404}""")
                .respond("/_resolve/index/%3Cecs-acme-%7Bnow%2Fd%7D%3E", 404, """
                        {"error": {"type": "index_not_found_exception", "reason": "no such index \
                        [ecs-acme-2026.12.23]"}, "status": 404}""")
                .ok("/_resolve/index/-ecs-acme-v1", """
                        {"indices": [], "aliases": [], "data_streams": []}""")
                .respond("/_resolve/index/other%3Aecs-acme-v1", 404, """
                        {"error": {"type": "index_not_found_exception", "reason": "no such index"}, "status": 404}""");

        for (final String name : List.of("ecs-acme-v1,ecs-acme-v2", "<ecs-acme-{now/d}>", "-ecs-acme-v1",
                "other:ecs-acme-v1")) {
            final Presence presence = service.presence(name, elastic);
            assertThat(presence.state()).as(name).isEqualTo(State.UNKNOWN);
            assertThat(presence.message()).as(name).contains("'" + name + "'");
        }
    }

    @Test
    void testPresence_aDataStreamIndexOrAliasNameIsPresentWhateverItIs() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/ecs-acme-v1", """
                        {"indices": [], "aliases": [], "data_streams": [{"name": "ecs-acme-v1",
                         "backing_indices": [".ds-ecs-acme-v1-2026.12.23-000001"]}]}""")
                .ok("/_resolve/index/ecs-acme-old", """
                        {"indices": [{"name": "ecs-acme-old"}]}""")
                .ok("/_resolve/index/ecs-acme", """
                        {"aliases": [{"name": "ecs-acme", "indices": ["ecs-acme-old"]}]}""")
                .ok("/ecs-acme-v1/_count", "{\"count\": 0}")
                .ok("/ecs-acme-old/_count", "{\"count\": 0}")
                .ok("/ecs-acme/_count", "{\"count\": 0}");

        assertThat(service.presence("ecs-acme-v1", elastic).dataStreams()).containsExactly("ecs-acme-v1");
        assertThat(service.presence("ecs-acme-old", elastic).indices()).containsExactly("ecs-acme-old");
        assertThat(service.presence("ecs-acme", elastic).aliases()).containsExactly("ecs-acme");
        for (final String name : List.of("ecs-acme-v1", "ecs-acme-old", "ecs-acme")) {
            assertThat(service.presence(name, elastic).state()).as(name).isEqualTo(State.PRESENT);
        }
    }

    @Test
    void testPresence_unknownForA404NotFromElasticsearch() throws IOException {
        // Only Elasticsearch's own index_not_found_exception says the name is absent: a 404 from something in front
        // of the cluster, such as a reverse proxy, says nothing of what the cluster holds
        final Map<String, String> bodies = Map.of(
                "a proxy's page", PROXY_NOT_FOUND,
                "no body", "",
                "another error", """
                        {"error": {"type": "resource_not_found_exception", "reason": "not here"}, "status": 404}""",
                "JSON without an error type", "{\"message\": \"Not Found\"}");

        for (final Map.Entry<String, String> entry : bodies.entrySet()) {
            final FakeElastic elastic = new FakeElastic()
                    .respond("/_resolve/index/ecs-acme-v1", 404, entry.getValue());

            final Presence presence = service.presence("ecs-acme-v1", elastic);

            assertThat(presence.state()).as(entry.getKey()).isEqualTo(State.UNKNOWN);
            assertThat(presence.message()).as(entry.getKey()).contains("HTTP 404", "index-not-found");
        }
    }

    @Test
    void testPresence_unknownWhenRefusedOrUnreadable() throws IOException {
        final FakeElastic refused = new FakeElastic()
                .forbidden("/_resolve/index/ecs-acme-v1", FORBIDDEN_REASON);
        final FakeElastic unreadable = new FakeElastic()
                .ok("/_resolve/index/ecs-acme-v1", "not json");

        final Presence forbidden = service.presence("ecs-acme-v1", refused);
        assertThat(forbidden.state()).isEqualTo(State.UNKNOWN);
        assertThat(forbidden.message()).isEqualTo(FORBIDDEN_REASON);
        final Presence garbled = service.presence("ecs-acme-v1", unreadable);
        assertThat(garbled.state()).isEqualTo(State.UNKNOWN);
        assertThat(garbled.message()).startsWith("Unable to read the _resolve/index response");
    }

    @Test
    void testPresence_countRefused() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/ecs-acme-v1", """
                        {"indices": [{"name": "ecs-acme-v1"}]}""")
                .forbidden("/ecs-acme-v1/_count", FORBIDDEN_REASON);

        final Presence presence = service.presence("ecs-acme-v1", elastic);

        assertThat(presence.state()).isEqualTo(State.PRESENT);
        assertThat(presence.indices()).containsExactly("ecs-acme-v1");
        assertThat(presence.documents()).isNull();
        assertThat(presence.holdsDocuments()).isFalse();
        assertThat(presence.message()).isEqualTo("Its documents couldn't be counted: " + FORBIDDEN_REASON);
    }

    @Test
    void testPresence_unreachable() {
        final ElasticGet unreachable = endpoint -> {
            throw new ConnectException("Connection refused");
        };

        assertThatThrownBy(() -> service.presence("ecs-acme-v1", unreachable))
                .isInstanceOf(ConnectException.class);
    }

    @Test
    void testConcreteIndices_patternIndicesDataStreamsAndAliases() throws IOException {
        // A pattern's indices, a data stream's backing indices and an alias's targets are all concrete indices
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/x-*", """
                        {"indices": [{"name": "x-mail"}, {"name": "x-proxy"}],
                         "aliases": [{"name": "x-all", "indices": ["x-mail", "y-old"]}],
                         "data_streams": [{"name": "x-exchange",
                                           "backing_indices": [".ds-x-exchange-2026.11.01-000001",
                                                               ".ds-x-exchange-2026.11.08-000002"]}]}""");

        final Resolved resolved = service.concreteIndices("cluster-uuid", "x-*", elastic);

        assertThat(resolved.resolved()).isTrue();
        assertThat(resolved.cluster()).isEqualTo("cluster-uuid");
        assertThat(resolved.indices()).containsExactly(".ds-x-exchange-2026.11.01-000001",
                ".ds-x-exchange-2026.11.08-000002", "x-mail", "x-proxy", "y-old");
    }

    @Test
    void testConcreteIndices_dataStreamByNameIsItsBackingIndices() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/x-exchange", """
                        {"indices": [], "aliases": [],
                         "data_streams": [{"name": "x-exchange",
                                           "backing_indices": [".ds-x-exchange-2026.11.01-000001"]}]}""");

        assertThat(service.concreteIndices("c", "x-exchange", elastic).indices())
                .containsExactly(".ds-x-exchange-2026.11.01-000001");
    }

    @Test
    void testConcreteIndices_aliasOfADataStreamResolvesItsBackingIndices() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .ok("/_resolve/index/mail", """
                        {"indices": [], "data_streams": [],
                         "aliases": [{"name": "mail", "data_streams": ["x-exchange"]}]}""")
                .ok("/_resolve/index/x-exchange", """
                        {"indices": [], "aliases": [],
                         "data_streams": [{"name": "x-exchange",
                                           "backing_indices": [".ds-x-exchange-2026.11.01-000001"]}]}""");

        assertThat(service.concreteIndices("c", "mail", elastic).indices())
                .containsExactly(".ds-x-exchange-2026.11.01-000001");
    }

    @Test
    void testConcreteIndices_nothingOfThatName() throws IOException {
        final FakeElastic notFound = new FakeElastic()
                .respond("/_resolve/index/x-none", 404, """
                        {"error": {"type": "index_not_found_exception", "reason": "no such index"}, "status": 404}""");

        final Resolved resolved = service.concreteIndices("c", "x-none", notFound);

        assertThat(resolved.resolved()).isTrue();
        assertThat(resolved.indices()).isEmpty();
    }

    @Test
    void testConcreteIndices_failedForA404NotFromElasticsearch() throws IOException {
        final FakeElastic elastic = new FakeElastic()
                .respond("/_resolve/index/x-mail", 404, PROXY_NOT_FOUND);

        final Resolved resolved = service.concreteIndices("c", "x-mail", elastic);

        assertThat(resolved.resolved()).isFalse();
        assertThat(resolved.failure()).contains("HTTP 404", "index-not-found");
        assertThat(resolved.indices()).isEmpty();
    }

    @Test
    void testConcreteIndices_failedWhenRefusedOrUnreadable() throws IOException {
        final FakeElastic refused = new FakeElastic()
                .forbidden("/_resolve/index/x-mail", FORBIDDEN_REASON);
        final FakeElastic unreadable = new FakeElastic()
                .ok("/_resolve/index/x-mail", "not json");

        final Resolved forbidden = service.concreteIndices("c", "x-mail", refused);
        assertThat(forbidden.resolved()).isFalse();
        assertThat(forbidden.failure()).isEqualTo(FORBIDDEN_REASON);
        assertThat(forbidden.indices()).isEmpty();
        final Resolved garbled = service.concreteIndices("c", "x-mail", unreadable);
        assertThat(garbled.resolved()).isFalse();
        assertThat(garbled.failure()).startsWith("Unable to read the _resolve/index response");
    }

    @Test
    void testConcreteIndices_unreachable() {
        final ElasticGet unreachable = endpoint -> {
            throw new ConnectException("Connection refused");
        };

        assertThatThrownBy(() -> service.concreteIndices("c", "x-mail", unreachable))
                .isInstanceOf(ConnectException.class);
    }

    private static JsonNode json(final String json) {
        return MAPPER.readTree(json);
    }

    // A GET _index_template response, from alternating names and template bodies
    private static String indexTemplates(final String... namesAndBodies) {
        final List<String> entries = new ArrayList<>();
        for (int i = 0; i < namesAndBodies.length; i += 2) {
            entries.add("{\"name\": \"" + namesAndBodies[i] + "\", \"index_template\": "
                        + namesAndBodies[i + 1] + "}");
        }
        return "{\"index_templates\": [" + String.join(", ", entries) + "]}";
    }

    private static String componentTemplate(final String name) {
        return "{\"component_templates\": [{\"name\": \"" + name + "\", \"component_template\": "
               + componentTemplateBody(name) + "}]}";
    }

    private static String componentTemplateBody(final String name) {
        return "{\"template\": {\"mappings\": {\"_meta\": {\"from\": \"" + name + "\"}}}, \"version\": 1}";
    }

    private static String errorBody(final int status, final String reason) {
        return "{\"error\": {\"type\": \"security_exception\", \"reason\": \"" + reason + "\"}, \"status\": "
               + status + "}";
    }

    // Answers each endpoint as set up, and anything else as Elasticsearch answers a name it doesn't have, 404
    private static final class FakeElastic implements ElasticGet {

        private final Map<String, ElasticGetResponse> responses = new HashMap<>();
        private final List<String> calls = new ArrayList<>();

        FakeElastic ok(final String endpoint, final String body) {
            return respond(endpoint, 200, body);
        }

        FakeElastic forbidden(final String endpoint, final String reason) {
            return respond(endpoint, 403, errorBody(403, reason));
        }

        FakeElastic respond(final String endpoint, final int statusCode, final String body) {
            responses.put(endpoint, new ElasticGetResponse(statusCode, body));
            return this;
        }

        List<String> calls() {
            return calls;
        }

        @Override
        public ElasticGetResponse get(final String endpoint) {
            calls.add(endpoint);
            return responses.getOrDefault(endpoint, new ElasticGetResponse(404, """
                    {"error": {"type": "index_not_found_exception", "reason": "no such index"}, "status": 404}"""));
        }
    }
}
