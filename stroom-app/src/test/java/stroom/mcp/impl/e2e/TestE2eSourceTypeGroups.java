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

package stroom.mcp.impl.e2e;

import stroom.ai.impl.tools.generation.XsltGenerator;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.data.store.api.Source;
import stroom.data.store.api.SourceUtil;
import stroom.data.store.api.Store;
import stroom.mcp.impl.McpTestClient;
import stroom.security.api.SecurityContext;

import io.modelcontextprotocol.spec.McpSchema.ElicitFormRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// An aggregated feed's source type groups through the REAL tools on a real Stroom: on the PEGA slice, one source type
/// group a build: a first build's group for PegaSecurityEvent (a JSON message), and, once it is promoted, a second
/// build's for PegaIntegration (SOAP, some bodies truncated), each built with build_translation_xslt, its group and
/// source types taken from the build's scope (a second group in the first build refused); the first makes the feed's
/// common module and helpers from its wrapper entries, the second reuses them, and each save sets the registry's
/// rows translated. Each group is the XSLT of a pipeline of its own
/// (create_pipeline, its XSLT set to the group's), Stroom resolving the chain of imports (group, common module,
/// helpers) by UUID: each steps clean with valid Events for its own source types' records only, the rest passed over
/// and counted; an unsaved group is stepped as draft code for its pipeline's XSLT; processing writes each group's
/// Events, logs the counts passed over and the truncated SOAP bodies, and doesn't stop. The samples are the synthetic
/// test resources under `aggregated/` that TestE2eSourceTypes reads (made by aggregated-feeds-generator.py).
@SuppressWarnings("unchecked")
class TestE2eSourceTypeGroups extends AbstractE2eTest {

    // Where the aggregated feeds' synthetic samples are, beside this class.
    static final String SAMPLES = "aggregated/";
    static final String SCOPE_FORM = "go in this build's source type group";
    private static final String FEED = "E2E-PEGA-GROUPS";
    // How the EventSource System form's message starts, as an MCP client is shown it (its title left out).
    private static final String SYSTEM_FORM = "Choose where each required System value of the events' EventSource";
    private static final String FOLDER = "E2E Feeds/PegaGroups";
    private static final String BUILD = "pega-groups";
    private static final String SECOND_BUILD = "pega-groups-2";
    private static final String NAMES_FEED = "E2E-PEGA-NAMES";
    private static final String NAMES_FOLDER = "E2E Feeds/PegaNames";
    private static final String NAMES_BUILD = "pega-names";
    private static final String NAMES_SECOND_BUILD = "pega-names-2";
    private static final String WRAPPER = """
            [{"path": "EventTime/TimeCreated", "field": "timestamp"},
             {"path": "EventSource/System/Name", "value": "PEGA"},
             {"path": "EventSource/System/Environment", "value": "Production"},
             {"path": "EventSource/Generator", "value": "Pega"},
             {"path": "EventSource/Device/HostName", "field": "hostname"}]""";

    @Inject
    private Store streamStore;
    @Inject
    private SecurityContext securityContext;

    @Test
    void eachGroupIsItsOwnPipelinesXsltTranslatingItsSourceTypesAndPassingTheRestOver() {
        createFeed("pega-groups-src", FEED);
        final String text = lines("pega/pega-1.json", 1500);
        final long stream = upload(FEED, text);
        promote("pega-groups-src", Map.of("Feed", FOLDER));
        final List<String> records = text.lines().toList();
        final int securityAt = indexOf(records, "\"PegaSecurityEvent\"", null);
        final int soapAt = indexOf(records, "\"PegaIntegration\"", "Envelope>\"}");
        final int truncatedAt = indexOfTruncated(records);
        final int dbAt = indexOf(records, "\"PegaDB\"", null);
        final long total = records.size();
        final String template = templateUuid("translation", "Event Data (JSON)");

        // --- The first build: the security group. ---
        json("start_build", args("build", BUILD, "feeds", List.of(FEED)));
        client.answeringWith(scopeOf(List.of("PegaSecurityEvent"), null));
        json("survey_feed", args("feed", FEED, "build", BUILD));
        final Map<String, Object> shown = json("record_source_types", args("build", BUILD, "feed", FEED));
        final Map<String, Object> scoped = json("record_source_types", args("build", BUILD, "feed", FEED, "reviewed",
                shown.get("review_id"), "group", "PEGA security"));
        assertThat(scoped).containsEntry("group", "PEGA security");
        // The census first, then the survey of the group (decided by the user, 2026-12-04).
        json("survey_feed", args("feed", FEED, "build", BUILD));

        // The group and its source types are the scope's: none given. The wrapper's entries make the feed's
        // common module; its helpers are made with it.
        surveyAndCatalogue(BUILD);
        final Map<String, Object> security = agreed("build_translation_xslt", args("build", BUILD, "feeds",
                List.of(FEED), "schema_version", VERSION, "stream_ids", List.of(stream), "mapping",
                securityMapping()));
        dump("build_translation_xslt PEGA security", security);
        assertThat(security).as("the security group saved: %s", security.get("problems")).containsEntry("ok", true);
        final Map<String, Object> first = map(security, "group");
        assertThat(first).containsEntry("name", "PEGA security").containsEntry("mode", "pega_security")
                .doesNotContainKey("dispatcher");
        assertThat(strings(first, "source_types")).containsExactly("PegaSecurityEvent");
        assertThat(String.valueOf(first.get("notes"))).contains("common module");
        // The sample check read the scope's records: the group's alone.
        assertThat(jsonOf(security.get("scope"))).contains("PegaSecurityEvent");
        final String commonUuid = uuidOf(map(first, "common"));
        final String helpersUuid = uuidOf(map(first, "helpers"));
        final String securityUuid = uuidOf(map(first, "xslt"));
        // One source type group a build: another refused, for a later build.
        surveyAndCatalogue(BUILD);
        assertThat(refusal("build_translation_xslt", args("build", BUILD, "feeds", List.of(FEED), "group",
                "PEGA integration", "source_types", List.of("PegaIntegration"), "schema_version", VERSION,
                "stream_ids", List.of(stream), "mapping", integrationMapping())))
                .contains("one source type group a build", "'PEGA security'", "later build");

        // The group's pipeline, made by the tools with the group's XSLT as its XSLT, Stroom resolving the imports
        // by UUID.
        final String securityPipeline = uuidOf(agreed("create_pipeline", args("build", BUILD, "group",
                "PEGA security", "template_uuid", template)));
        assertOneValidEvent(securityPipeline, stream, securityAt);
        final Element login = children(parse(translationOutput(securityPipeline, stream, securityAt))
                .getDocumentElement(), "Event").getFirst();
        assertThat(textAt(login, "EventSource/System/Name")).isEqualTo("PEGA");
        assertThat(textAt(login, "EventSource/System/Environment")).isEqualTo("Production");
        assertThat(textAt(login, "EventSource/Device/HostName")).startsWith("pega-app");
        assertThat(textAt(login, "EventTime/TimeCreated")).startsWith("2026-11-10T");
        // Not of its group's source types: no Event, the record passed over and counted.
        for (final int record : List.of(dbAt, soapAt)) {
            assertThat(children(parse(translationOutput(securityPipeline, stream, record)).getDocumentElement(),
                    "Event")).as("record %s in the security pipeline", record).isEmpty();
        }

        // An unsaved change to a group, stepped as draft code for its pipeline's XSLT.
        final String draft = readXslt(securityUuid).getData().replace("<TypeId>Login</TypeId>",
                "<TypeId>LoginDraft</TypeId>");
        assertThat(draft).contains("LoginDraft");
        final int loginAt = indexOf(records, "\\\"eventType\\\": \\\"login\\\"", null);
        final Map<String, Object> stepped = json("step_pipeline", args("pipeline_uuid", securityPipeline,
                "stream_id", stream, "record", loginAt, "draft_code", Map.of("translationFilter", draft)));
        assertThat(String.valueOf(map(map(stepped, "elements"), "translationFilter").get("output")))
                .contains("LoginDraft");
        steppedClean(securityPipeline, stream);

        // The pipeline's documentation: its group named, the registry named, the group's own Field mapping.
        final Map<String, Object> documented = agreed("write_documentation", args("build", BUILD, "pipeline_uuid",
                securityPipeline, "stream_ids", List.of(stream), "markdown", "# " + FEED + " PEGA security\n\n"
                                                                              + "## Purpose and data\n\nPEGA's "
                                                                              + "security events.\n\n## Field "
                                                                              + "mapping\n\nGenerated.\n",
                "change", "Created"));
        dump("write_documentation", documented);
        final String docText = documentation(uuidOf(documented));
        assertThat(docText).contains("source type group PEGA security's (PegaSecurityEvent)", FEED + " - Source types",
                "`EventDetail/Authenticate/User/Id`", "`EventTime/TimeCreated`");

        // Processing: the group's pipeline writes valid Events for its own source type alone; the rest passed over,
        // nothing logged of them (a line a document made Stroom write an Error stream for every raw stream each
        // group processed): review_coverage tells them from the raw stream by the registry. Nothing stops.
        final Processed securityDone = processed(securityPipeline, stream);
        final long securityRecords = recordsOf(records, "PegaSecurityEvent");
        assertThat(count(securityDone.events(), "<Event>")).isEqualTo(securityRecords);
        assertThat(passedOver(securityDone.logged())).isZero();
        assertThat(passedOverInProcessing(securityPipeline)).isEqualTo(total - securityRecords);
        assertThat(securityDone.logged()).doesNotContain("WARN New source type");
        promote(BUILD, Map.of("Pipeline", FOLDER, "XSLT", FOLDER, "Documentation", FOLDER));

        // --- The second build, once the first is promoted: the integration group. ---
        json("start_build", args("build", SECOND_BUILD, "feeds", List.of(FEED)));
        client.answeringWith(scopeOf(List.of("PegaIntegration"), null));
        json("survey_feed", args("feed", FEED, "build", SECOND_BUILD));
        final Map<String, Object> shownAgain = json("record_source_types", args("build", SECOND_BUILD, "feed",
                FEED));
        json("record_source_types", args("build", SECOND_BUILD, "feed", FEED, "reviewed",
                shownAgain.get("review_id"), "group", "PEGA integration"));
        json("survey_feed", args("feed", FEED, "build", SECOND_BUILD));

        // It reuses the feed's common module, promoted beside the feed.
        surveyAndCatalogue(SECOND_BUILD);
        final Map<String, Object> integration = agreed("build_translation_xslt", args("build", SECOND_BUILD,
                "feeds", List.of(FEED), "schema_version", VERSION, "stream_ids", List.of(stream), "mapping",
                integrationMapping()));
        dump("build_translation_xslt PEGA integration", integration);
        assertThat(integration).as("the integration group saved: %s", integration.get("problems"))
                .containsEntry("ok", true);
        final Map<String, Object> second = map(integration, "group");
        assertThat(second).containsEntry("name", "PEGA integration");
        assertThat(uuidOf(map(second, "common"))).isEqualTo(commonUuid);
        final String integrationUuid = uuidOf(map(second, "xslt"));
        // A chain of imports: each group imports the common module alone, which imports the helpers.
        for (final String group : List.of(securityUuid, integrationUuid)) {
            final String code = readXslt(group).getData();
            assertThat(code).contains("uuid='" + commonUuid + "'", "<xsl:template match=\"/\">")
                    .doesNotContain("uuid='" + helpersUuid + "'");
        }
        assertThat(readXslt(commonUuid).getData()).contains("uuid='" + helpersUuid + "'");
        // The registry's rows for the two translated, by their groups; the rest still parked.
        final Map<String, Object> registry = SourceTypeRegistry.read(documentation(uuidOf(map(second,
                "registry"))));
        final Map<String, Map<String, Object>> rows = new LinkedHashMap<>();
        list(registry, "rows").forEach(row -> rows.put((String) row.get("name"), row));
        assertThat(rows.get("PegaSecurityEvent")).containsEntry("status", "translated")
                .containsEntry("group", "PEGA security");
        assertThat(map(rows.get("PegaSecurityEvent"), "group_xslt")).containsEntry("uuid", securityUuid);
        assertThat(rows.get("PegaIntegration")).containsEntry("status", "translated")
                .containsEntry("group", "PEGA integration");
        assertThat(rows.get("PegaDB")).containsEntry("status", "parked");

        final String integrationPipeline = uuidOf(agreed("create_pipeline", args("build", SECOND_BUILD, "group",
                "PEGA integration", "template_uuid", template)));
        for (final int record : List.of(soapAt, truncatedAt)) {
            assertOneValidEvent(integrationPipeline, stream, record);
        }
        assertThat(children(parse(translationOutput(integrationPipeline, stream, securityAt)).getDocumentElement(),
                "Event")).isEmpty();
        steppedClean(integrationPipeline, stream);

        // Processing: its Events for its own source type alone, the rest passed over, the truncated SOAP bodies
        // counted, and nothing stops.
        final Processed integrationDone = processed(integrationPipeline, stream);
        final long integrationRecords = recordsOf(records, "PegaIntegration");
        assertThat(count(integrationDone.events(), "<Event>")).isEqualTo(integrationRecords);
        assertThat(passedOver(integrationDone.logged())).isZero();
        assertThat(passedOverInProcessing(integrationPipeline)).isEqualTo(total - integrationRecords);
        final long truncated = records.stream().filter(TestE2eSourceTypeGroups::isTruncatedSoap).count();
        assertThat(truncated).isPositive();
        assertThat(count(integrationDone.logged(), "pega_integration: soap" + XsltGenerator.NOT_PARSED + "XML"))
                .isEqualTo(truncated);
        assertThat(integrationDone.logged()).doesNotContain("WARN New source type");

        // Integration records whose host is empty: the common module reads Device from hostname, so it has no
        // value, and stepping blocks. The user's fallback, given in the chat with its source at the next save, is
        // the common module's (a new version of the promoted one, which this group imports), and stepping no longer
        // blocks (decided by the user 2026-12-12: it was written nowhere, the group's mapping leaving Device to the
        // module; 2026-12-13: given with its source, nothing kept from stepping). Stored as Stroom's receiver stores
        // it: the promoted feed is no longer uploaded to by the tools.
        final long noHost = storeParts(FEED, List.of(Map.entry(Map.of("Feed", FEED), records.get(soapAt)
                .replaceFirst("\"hostname\": \"[^\"]*\"", "\"hostname\": \"\"") + "\n")));
        final Map<String, Object> blocked = stepSample(integrationPipeline, List.of(noHost));
        dump("step_sample no host", blocked.get("groups"));
        assertThat(blocked).containsEntry("verdict", "blocking");
        final Map<String, Object> fellBack = agreed("build_translation_xslt", args("build", SECOND_BUILD,
                "feeds", List.of(FEED), "schema_version", VERSION, "stream_ids", List.of(stream), "mapping",
                integrationMapping(), "event_source_choices", Map.of("Device/HostName",
                        "field:hostname|unknown-host")));
        dump("build_translation_xslt fallback", fellBack);
        assertThat(fellBack).as("saved: %s", fellBack.get("problems")).containsEntry("ok", true);
        assertThat(jsonOf(map(fellBack, "group").get("notes"))).contains("'unknown-host'",
                "every group importing that module");
        final String newCommon = uuidOf(map(map(fellBack, "group"), "common"));
        assertThat(newCommon).isNotEqualTo(commonUuid);
        assertThat(readXslt(newCommon).getData()).contains("unknown-host");
        assertThat(readXslt(commonUuid).getData()).doesNotContain("unknown-host");
        assertThat(readXslt(integrationUuid).getData()).contains("uuid='" + newCommon + "'")
                .doesNotContain("unknown-host");
        // Nothing blocks: the one record's 'Kept as Unknown' log, which every record of a one-record stream has, is
        // for review.
        final Map<String, Object> unblocked = stepSample(integrationPipeline, List.of(noHost));
        assertThat(map(unblocked, "groups_by_class")).as("%s", unblocked.get("groups")).containsEntry("blocking", 0);
        assertThat(textAt(children(parse(translationOutput(integrationPipeline, noHost, 0)).getDocumentElement(),
                "Event").getFirst(), "EventSource/Device/HostName")).isEqualTo("unknown-host");
    }

    @Test
    void aGroupNamedPerSourceTypeWritesEachRecordsOwnSystemNameAndALaterGroupItsOwn() {
        // Seen in chat 182: the user named the system "as per source type"; a map put in the feed's common module
        // left a later group's records with no System/Name.
        createFeed("pega-names-src", NAMES_FEED);
        final String text = lines("pega/pega-1.json", 1500);
        final long stream = upload(NAMES_FEED, text);
        promote("pega-names-src", Map.of("Feed", NAMES_FOLDER));
        final List<String> records = text.lines().toList();
        final int securityAt = indexOf(records, "\"PegaSecurityEvent\"", null);
        final int dbAt = indexOf(records, "\"PegaDB\"", null);
        final int soapAt = indexOf(records, "\"PegaIntegration\"", "Envelope>\"}");
        final String template = templateUuid("translation", "Event Data (JSON)");

        // --- The first build: a group of two source types, each named its own. ---
        json("start_build", args("build", NAMES_BUILD, "feeds", List.of(NAMES_FEED)));
        client.answeringWith(scopeOf(List.of("PegaSecurityEvent", "PegaDB"), null));
        json("survey_feed", args("feed", NAMES_FEED, "build", NAMES_BUILD));
        final Map<String, Object> shown = json("record_source_types", args("build", NAMES_BUILD, "feed",
                NAMES_FEED));
        json("record_source_types", args("build", NAMES_BUILD, "feed", NAMES_FEED,
                "reviewed", shown.get("review_id"), "group", "PEGA app"));
        json("survey_feed", args("feed", NAMES_FEED, "build", NAMES_BUILD));

        // Unnamed: one name for the group, or a name for each source type, each one's then asked in a form of its
        // own (decided by the user 2026-12-16; no tab of each in the System form). The upload's parts carry no sender
        // headers (Stroom's own UploadedBy is no candidate), so there is no header proposal round; nothing in the data
        // names the system, so the agent is asked once for its suggestions, then the forms are shown on the next
        // draft; the user declines the System form (Stroom's form won't send System/Name blank, decided by the user
        // 2026-12-16) and names them in the chat.
        final Map<String, Object> wanting = json("draft_translation_mapping", args("build", NAMES_BUILD,
                "stream_ids", List.of(stream), "schema_version", VERSION));
        assertThat(jsonOf(wanting.get("event_source_proposals_wanted"))).contains("System/Name");
        final int formsBefore = client.forms().size();
        final Function<ElicitFormRequest, ElicitResult> agreeing = client.answering();
        client.answeringWith(form -> form.message().startsWith(SYSTEM_FORM)
                ? McpTestClient.decline(form)
                : agreeing.apply(form));
        final Map<String, Object> unnamed = json("draft_translation_mapping", args("build", NAMES_BUILD,
                "stream_ids", List.of(stream), "schema_version", VERSION));
        client.answeringWith(agreeing);
        dump("draft_translation_mapping unnamed", unnamed);
        assertThat(unnamed).doesNotContainKey("meta_headers");
        assertThat(formsText(formsSince(formsBefore))).contains(SYSTEM_FORM,
                "System/Name", "A name for each source type").doesNotContain("Same as System/Name",
                "Type another name for PegaDB");
        assertThat(jsonOf(unnamed.get("notes"))).contains("The user declined to give System/Name")
                .doesNotContain("event_source_headers", "Ask the user which; give system_name");
        // The names the user gave in the chat, sent by the agent: not settled by it, but shown in the declined form
        // once more, pre-selected, and settled by the user's answer (decided by the user 2026-12-20).
        final int formsBeforeNamed = client.forms().size();
        final Map<String, Object> named = json("draft_translation_mapping", args("build", NAMES_BUILD,
                "stream_ids", List.of(stream), "schema_version", VERSION, "system_name",
                Map.of("PegaSecurityEvent", "PEGA Security", "PegaDB", "PEGA DB")));
        dump("draft_translation_mapping named per source type", named);
        assertThat(formsText(formsSince(formsBeforeNamed))).contains(SYSTEM_FORM, "A name for each source type",
                "PEGA Security", "PEGA DB");
        final Map<String, Object> nameEntry = list(map(named, "mapping"), "common").stream()
                .filter(entry -> "EventSource/System/Name".equals(entry.get("path")))
                .findFirst()
                .orElseThrow();
        assertThat(nameEntry).containsEntry("field", "sourcetype")
                .containsEntry("map", Map.of("PegaSecurityEvent", "PEGA Security", "PegaDB", "PEGA DB"));

        // Built with the draft's System/Name, as the agent sends it.
        final Map<String, Object> mapping = withSystemName(securityMapping(), nameEntry);
        surveyAndCatalogue(NAMES_BUILD);
        final Map<String, Object> app = agreed("build_translation_xslt", args("build", NAMES_BUILD, "feeds",
                List.of(NAMES_FEED), "schema_version", VERSION, "stream_ids", List.of(stream), "mapping", mapping));
        dump("build_translation_xslt PEGA app", app);
        assertThat(app).as("the group saved: %s", app.get("problems")).containsEntry("ok", true);
        final Map<String, Object> first = map(app, "group");
        final String commonUuid = uuidOf(map(first, "common"));
        // The feed's common module holds no group's names.
        assertThat(readXslt(commonUuid).getData()).doesNotContain("PEGA Security", "PEGA DB");
        // Each source type's own name on its row of the registry, every row kept.
        final Map<String, Map<String, Object>> rows = new LinkedHashMap<>();
        list(SourceTypeRegistry.read(documentation(uuidOf(map(first, "registry")))), "rows")
                .forEach(row -> rows.put((String) row.get("name"), row));
        assertThat(rows).containsKeys("PegaSecurityEvent", "PegaDB", "PegaIntegration");
        assertThat(rows.get("PegaSecurityEvent")).containsEntry("system_name", "PEGA Security");
        assertThat(rows.get("PegaDB")).containsEntry("system_name", "PEGA DB");

        final String appPipeline = uuidOf(agreed("create_pipeline", args("build", NAMES_BUILD, "group",
                "PEGA app", "template_uuid", template)));
        for (final Map.Entry<Integer, String> record : Map.of(securityAt, "PEGA Security", dbAt, "PEGA DB")
                .entrySet()) {
            assertOneValidEvent(appPipeline, stream, record.getKey());
            final Element event = children(parse(translationOutput(appPipeline, stream, record.getKey()))
                    .getDocumentElement(), "Event").getFirst();
            assertThat(textAt(event, "EventSource/System/Name")).as("record %s", record.getKey())
                    .isEqualTo(record.getValue());
            assertThat(textAt(event, "EventSource/System/Environment")).isEqualTo("Production");
        }
        promote(NAMES_BUILD, Map.of("Pipeline", NAMES_FOLDER, "XSLT", NAMES_FOLDER, "Documentation",
                NAMES_FOLDER));

        // --- A later build's group of one name: its records get its own. ---
        json("start_build", args("build", NAMES_SECOND_BUILD, "feeds", List.of(NAMES_FEED)));
        client.answeringWith(scopeOf(List.of("PegaIntegration"), null));
        json("survey_feed", args("feed", NAMES_FEED, "build", NAMES_SECOND_BUILD));
        final Map<String, Object> shownAgain = json("record_source_types", args("build", NAMES_SECOND_BUILD,
                "feed", NAMES_FEED));
        json("record_source_types", args("build", NAMES_SECOND_BUILD, "feed", NAMES_FEED, "reviewed",
                shownAgain.get("review_id"), "group", "PEGA integration"));
        json("survey_feed", args("feed", NAMES_FEED, "build", NAMES_SECOND_BUILD));
        surveyAndCatalogue(NAMES_SECOND_BUILD);
        final Map<String, Object> integration = agreed("build_translation_xslt", args("build", NAMES_SECOND_BUILD,
                "feeds", List.of(NAMES_FEED), "schema_version", VERSION, "stream_ids", List.of(stream), "mapping",
                integrationMapping()));
        dump("build_translation_xslt PEGA integration", integration);
        assertThat(integration).as("the later group saved: %s", integration.get("problems"))
                .containsEntry("ok", true);
        final String integrationPipeline = uuidOf(agreed("create_pipeline", args("build", NAMES_SECOND_BUILD,
                "group", "PEGA integration", "template_uuid", template)));
        assertOneValidEvent(integrationPipeline, stream, soapAt);
        final Element call = children(parse(translationOutput(integrationPipeline, stream, soapAt))
                .getDocumentElement(), "Event").getFirst();
        assertThat(textAt(call, "EventSource/System/Name")).isEqualTo("PEGA");
    }

    // The mapping with its common EventSource/System/Name entry replaced by the one given.
    private static Map<String, Object> withSystemName(final Map<String, Object> mapping,
                                                      final Map<String, Object> entry) {
        final Map<String, Object> out = new LinkedHashMap<>(mapping);
        out.put("common", ((List<Map<String, Object>>) mapping.get("common")).stream()
                .map(each -> "EventSource/System/Name".equals(each.get("path"))
                        ? entry
                        : each)
                .toList());
        return out;
    }

    // Stepped clean with the saved code: the passed-over records and the truncated bodies are counted, not faults,
    // and no module is imported twice.
    private void steppedClean(final String pipeline, final long stream) {
        final Map<String, Object> sampled = stepSample(pipeline, List.of(stream));
        dump("step_sample", sampled.get("groups"));
        assertThat(sampled).as("stepped clean: %s", sampled.get("groups")).containsEntry("verdict", "clean");
        assertThat(jsonOf(sampled)).doesNotContain("imported more than once", "cannot import itself");
    }

    // promote_build: the layout shown first (needs_review), then promoted once the user agrees in the form.
    private void promote(final String build, final Map<String, Object> destinations) {
        final Map<String, Object> review = json("promote_build", args("build", build, "destinations",
                destinations));
        assertThat(review).as("the layout first: %s", review).containsEntry("status", "needs_review");
        final Map<String, Object> promoted = json("promote_build", args("build", build, "destinations",
                destinations, "reviewed", review.get("review_id")));
        dump("promote_build " + build, promoted);
        assertThat(promoted).as("promoted: %s", promoted).containsKey("promoted");
    }

    // One record's output in a pipeline: valid, one Event.
    private void assertOneValidEvent(final String pipeline, final long stream, final int record) {
        final String output = translationOutput(pipeline, stream, record);
        final Map<String, Object> valid = json("check_events", args("events_xml", output));
        assertThat(map(valid, "schema")).as("record %s valid: %s", record, output).containsEntry("valid", true);
        assertThat(children(parse(output).getDocumentElement(), "Event")).as("record %s: one Event", record)
                .hasSize(1);
    }

    // A pipeline's processing of the stream: its one Events stream, valid, and what it logged beside it.
    private Processed processed(final String pipeline, final long stream) {
        final Map<String, Object> done = process(pipeline, List.of(stream));
        dump("wait_for_processing", done);
        final Map<String, Object> processed = list(done, "streams").getFirst();
        final List<Long> events = ids(processed, "events");
        assertThat(events).as("an Events stream: %s", processed).hasSize(1);
        final Map<String, Object> checked = json("check_events", args("stream_ids", events));
        assertThat(map(checked, "schema")).as("Events valid: %s", checked).containsEntry("valid", true);
        final List<Long> errors = ids(processed, "errors");
        return new Processed(streamText(events.getFirst()), errors.isEmpty()
                ? ""
                : streamText(errors.getFirst()));
    }

    private static long recordsOf(final List<String> records, final String sourceType) {
        return records.stream().filter(line -> line.contains("\"sourcetype\": \"" + sourceType + "\"")).count();
    }

    // --- the mappings an agent would send for each group ---

    static Map<String, Object> securityMapping() {
        return jsonValue("""
                {"input": "json", "json_layout": "lines", "json_fields": ["message"],
                 "common": %s,
                 "ignored_fields": ["app", "environment"],
                 "events": [{"name": "login", "when": [{"field": "message.eventType", "equals": "login"}],
                             "fields": [{"path": "EventDetail/TypeId", "value": "Login"},
                                        {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                                        {"path": "EventDetail/Authenticate/User/Id", "field": "message.operatorId"},
                                        {"path": "EventDetail/Authenticate/Outcome/Success",
                                         "field": "message.outcome", "map": {"success": "true", "failure": "false"}}]},
                            {"name": "logout", "when": [{"field": "message.eventType", "equals": "logout"}],
                             "fields": [{"path": "EventDetail/TypeId", "value": "Logout"},
                                        {"path": "EventDetail/Authenticate/Action", "value": "Logoff"},
                                        {"path": "EventDetail/Authenticate/User/Id", "field": "message.operatorId"}]},
                            {"name": "other", "allow_unknown": "access, password and role events, for a later build",
                             "fields": [{"path": "EventDetail/TypeId", "field": "message.eventType"},
                                        {"path": "EventDetail/Unknown/Data", "data_name": "operator",
                                         "field": "message.operatorId"},
                                        {"path": "EventDetail/Unknown/Data", "data_name": "outcome",
                                         "field": "message.outcome"}]}]}""".formatted(WRAPPER));
    }

    static Map<String, Object> integrationMapping() {
        return jsonValue("""
                {"input": "json", "json_layout": "lines", "xml_fields": ["soap"],
                 "extract": [{"field": "message", "regex": "^(Request|Response): (.*)$", "names": ["direction", "soap"],
                              "flags": "s"}],
                 "common": %s,
                 "ignored_fields": ["app", "environment"],
                 "events": [{"name": "call", "allow_unknown": "integration calls name no action of the schema's",
                             "fields": [{"path": "EventDetail/TypeId", "field": "direction"},
                                        {"path": "EventDetail/Unknown/Data", "data_name": "correlation",
                                         "field": "soap/Envelope/Header/CorrelationId"}]}]}""".formatted(WRAPPER));
    }

    static Map<String, Object> jsonValue(final String text) {
        return (Map<String, Object>) ToolJson.loads(text);
    }

    // --- the sample ---

    static int indexOf(final List<String> records, final String part, final String alsoEndingWith) {
        for (int i = 0; i < records.size(); i++) {
            if (records.get(i).contains(part) && (alsoEndingWith == null || records.get(i).endsWith(alsoEndingWith))) {
                return i;
            }
        }
        throw new IllegalStateException("No record holds " + part);
    }

    private static int indexOfTruncated(final List<String> records) {
        for (int i = 0; i < records.size(); i++) {
            if (isTruncatedSoap(records.get(i))) {
                return i;
            }
        }
        throw new IllegalStateException("No truncated SOAP body");
    }

    static boolean isTruncatedSoap(final String line) {
        return line.contains("\"sourcetype\": \"PegaIntegration\"") && !line.endsWith("Envelope>\"}");
    }

    // The records a group's pipeline generated before 2026-11-15 said it passed over, added up over its lines (one a
    // document): none now, its XSLT logging nothing of them.
    static long passedOver(final String logged) {
        final Matcher matcher = Pattern.compile(Pattern.quote(XsltGenerator.PASSED_OVER) + "(\\d+)"
                                                + Pattern.quote(XsltGenerator.PASSED_OVER_END) + "$",
                Pattern.MULTILINE).matcher(logged);
        long total = 0;
        while (matcher.find()) {
            total += Long.parseLong(matcher.group(1));
        }
        return total;
    }

    static long count(final String text, final String part) {
        long n = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + part.length())) {
            n++;
        }
        return n;
    }

    // A stream's text, as Stroom stores it.
    private String streamText(final long id) {
        return securityContext.asProcessingUserResult(() -> {
            try (final Source source = streamStore.openSource(id)) {
                return SourceUtil.readString(source);
            } catch (final IOException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    // A slice of a sample file, its first lines.
    static String lines(final String file, final int count) {
        return slice(file, 0, count);
    }

    // A slice of a sample file: so many lines from a line. The samples are the test resources under `aggregated/`,
    // made by its aggregated-feeds-generator.py.
    static String slice(final String file, final int from, final int count) {
        final String text = textResource(SAMPLES + file);
        return String.join("\n", text.lines().skip(from).limit(count).toList()) + "\n";
    }

    // A user who puts these source types in the build's source type group, keeping the group's suggested name (or
    // naming it so, where a name is given), and agrees to everything else.
    static Function<ElicitFormRequest, ElicitResult> scopeOf(final List<String> chosen, final String group) {
        return form -> {
            final ElicitResult agreed = McpTestClient.agree(form);
            if (!form.message().contains(SCOPE_FORM)) {
                return agreed;
            }
            final Map<String, Object> content = new LinkedHashMap<>(agreed.content());
            final Map<?, ?> properties = (Map<?, ?>) form.requestedSchema().get("properties");
            // One list to tick: those chosen, by name.
            properties.forEach((key, field) -> {
                final Map<?, ?> definition = (Map<?, ?>) field;
                if ("array".equals(definition.get("type"))) {
                    content.put(String.valueOf(key), McpTestClient.options(definition).stream()
                            .filter(chosen::contains)
                            .toList());
                }
            });
            content.put("text", group != null
                    ? group
                    : ((Map<?, ?>) properties.get("text")).get("default"));
            return new ElicitResult(ElicitResult.Action.ACCEPT, content, null);
        };
    }


    // --------------------------------------------------------------------------------


    // A pipeline's Events and what it logged, as Stroom stored them.
    private record Processed(String events, String logged) {

    }
}
