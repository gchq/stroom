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

import stroom.ai.impl.tools.sample.ToolJson;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import io.modelcontextprotocol.spec.McpSchema.ElicitFormRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// How many of a source's kinds of event reach the build's catalogue and documentation, measured through the REAL
/// tools on a real Stroom (decided by the user, 2026-12-04: whether to build per-kind-value survey locations is
/// settled by measuring before and after the day's survey, reading and catalogue fixes).
///
/// Each fixture's streams are stored over the latest 24 hours, surveyed as a period sample (`latest_hours=24`), given
/// a reference catalogue of one event type per kind (derived from the fixture's reference mapping, one rule per kind,
/// as [EvalCatalogues#reference] derives a case's), translated with that mapping, stepped, and documented. For each
/// rule it records:
///
/// - `catalogue_records`: the records of its kind catalogue_event_types' check counted, reading the streams the plan
///   gives it (and the survey's examples), so 0 is a kind the catalogue saw no example of;
/// - `doc_sampled`: the documentation's sampled events the rule wrote (the compact Field mapping's `N of M`), so `0 of
///   M` is a rule whose section says no sample record reaches it.
///
/// It reports counts rather than asserting every kind is covered, so it runs only on request:
/// `-DtestKindCoverage=true` (forwarded to the test JVM by the root build's `test*` properties). Each fixture's table
/// is logged and written to `build/kind-coverage/<fixture>.json`. A step that refuses stops that fixture's
/// measurement there; the refusal is recorded as `stopped`.
///
/// The fixtures:
///
/// 1. `group-later-parts`: [TestE2eGroupInLaterParts]'s data, Add, Delete and Update user records in one text shape
///    in the streams' later parts.
/// 2. `rare-loggers`: eval case 145's data, rare activity rules' JSON lines among mixed log4j text and JSON lines.
/// 3. `event-string-actions`: JSON arrays of records whose `event` is a JSON string holding a logger's record, most
///    messages plain text, the security logger's messages JSON naming rare actions in few of 60 streams.
/// 4. `free-text`: text lines whose kinds are told apart only by the words of their message, no kind field.
@EnabledIfSystemProperty(named = "testKindCoverage", matches = "true")
@SuppressWarnings("unchecked")
class TestE2eKindCoverageMeasure extends AbstractE2eTest {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestE2eKindCoverageMeasure.class);

    private static final Path RESULTS = Path.of("build", "kind-coverage");
    private static final String STAMP = String.valueOf(System.currentTimeMillis() % 100_000);
    private static final int WINDOW_HOURS = 24;
    // The most survey calls a window's streams take to read.
    private static final int SURVEY_CALLS = 20;
    private static final List<String> READING_KEYS = List.of("input", "root", "record", "xml_namespace",
            "json_layout", "json_fields", "xml_fields", "pairs", "extract", "nil_values", "for_each");
    // A rule's row of the compact Field mapping's event types table, and its sampled events.
    private static final Pattern RULE_ROW = Pattern.compile("^\\| \\*\\*(.+?)\\*\\*");
    private static final Pattern SAMPLED = Pattern.compile("\\| (\\d+) of (\\d+)(?:<br>\\(not in the sample\\))? \\|");
    private static final String DOC_SKELETON = """
            ## Purpose and data

            Kind coverage measurement.

            ## Processing

            Child of the template.

            ## Output

            See Field mapping.
            """;

    // Fixture 1.
    private static final List<String> OPERATIONS = List.of("Add user", "Delete user", "Update user");
    private static final int OTHERS = 60;
    private static final int OWN = 10;

    // Fixture 3: 60 streams, the rare actions each in a few of them.
    private static final int HEC_STREAMS = 60;
    private static final int HEC_RECORDS = 40;
    private static final String SECURITY_LOGGER = "com.example.security.SecurityEventLogger";
    private static final List<String> ROUTINE_LOGGERS = List.of("com.example.engine.Scheduler",
            "com.example.data.ConnectionPool", "com.example.web.RequestHandler");
    private static final Map<String, List<Integer>> RARE_ACTIONS = Map.of(
            "View case", List.of(7, 33),
            "Operator login", List.of(12, 40, 51),
            "Role grant", List.of(25));

    // Fixture 4: 24 streams, the rare kinds each in a few of them.
    private static final int TEXT_STREAMS = 24;
    private static final int TEXT_LINES = 100;
    private static final Map<String, List<Integer>> RARE_MESSAGES = Map.of(
            "failed", List.of(3, 17),
            "password", List.of(9, 20),
            "grant", List.of(14));

    /// Fixture 1: Add, Delete and Update user records, one text shape told apart by OperationName's values, in the
    /// later parts of an aggregated feed's streams.
    @Test
    void groupInLaterParts() {
        final String feed = "KC-GROUP-" + STAMP;
        final String build = "kc-group-" + STAMP;
        createFeed(build + "-src", feed);
        final List<Long> raws = new ArrayList<>();
        final long now = System.currentTimeMillis();
        for (int stream = 0; stream < 2; stream++) {
            raws.add(storeParts(feed, List.of(Map.entry(Map.of("Feed", feed), securityEvents(stream)),
                    Map.entry(Map.of("Feed", feed), auditLogs(stream))), now - (2 - stream) * 60_000L));
        }
        json("promote_build", args("build", build + "-src", "destinations", Map.of("Feed", "E2E Feeds/KindCoverage"),
                "reviewed", json("promote_build", args("build", build + "-src", "destinations",
                        Map.of("Feed", "E2E Feeds/KindCoverage"))).get("review_id")));
        json("start_build", args("build", build, "feeds", List.of(feed)));
        final Map<String, Object> reference = args("mapping", groupMapping(), "source_types", args("field", "Type",
                "source_types", List.of("AuditLogs"), "group", "Identity"));
        final Fixture fixture = new Fixture("group-later-parts", feed, build, "Event Data (JSON)", raws, null,
                Map.of("id", "group-later-parts", "reference", reference), "Type", "Identity");
        measure(fixture);
    }

    /// Fixture 2: eval case 145's data, rare activity rules' JSON lines among log4j text and JSON lines.
    @Test
    void rareLoggers() {
        final Map<String, Object> evalCase = EvalCases.load("145_mixed_lines_rare_loggers_latest_day");
        final String feed = "KC-RARE-" + STAMP;
        final String build = "kc-rare-" + STAMP;
        agreed("create_feed", args("build", build, "name", feed));
        final List<List<EvalCases.StreamPart>> streams = EvalCases.streams(evalCase);
        final List<Long> createTimes = EvalCases.createTimes(streams, List.of(), System.currentTimeMillis());
        final List<Long> raws = new ArrayList<>();
        for (int i = 0; i < streams.size(); i++) {
            final List<Map.Entry<Map<String, String>, String>> parts = new ArrayList<>();
            for (final EvalCases.StreamPart part : streams.get(i)) {
                final Map<String, String> meta = new LinkedHashMap<>(part.meta());
                meta.put("Feed", feed);
                parts.add(Map.entry(meta, part.text()));
            }
            raws.add(createTimes.get(i) == null
                    ? storeParts(feed, parts)
                    : storeParts(feed, parts, createTimes.get(i)));
        }
        final Map<String, Object> reference = (Map<String, Object>) evalCase.get("reference");
        measure(new Fixture("rare-loggers", feed, build, (String) evalCase.get("template"), raws,
                (Map<String, Object>) reference.get("splitter"), evalCase, null, null));
    }

    /// Fixture 3: JSON arrays whose records' `event` is a JSON string holding a logger's record; most messages plain
    /// text, the security logger's JSON naming its action, three actions rare (in a few of the 60 streams).
    @Test
    void eventStringActions() {
        final String feed = "KC-HEC-" + STAMP;
        final String build = "kc-hec-" + STAMP;
        agreed("create_feed", args("build", build, "name", feed));
        final List<Long> raws = storedOver(feed, HEC_STREAMS, TestE2eKindCoverageMeasure::hecStream);
        measure(new Fixture("event-string-actions", feed, build, "Event Data (JSON)", raws, null,
                Map.of("id", "event-string-actions", "reference", Map.of("mapping", hecMapping(), "catalogue",
                        Map.of("drops", List.of("Drop-RoutineLogging")))), null, null));
    }

    /// Fixture 4: text lines whose kinds are told apart only by their message's words, with no kind field.
    @Test
    void freeText() {
        final String feed = "KC-TEXT-" + STAMP;
        final String build = "kc-text-" + STAMP;
        agreed("create_feed", args("build", build, "name", feed));
        final List<Long> raws = storedOver(feed, TEXT_STREAMS, TestE2eKindCoverageMeasure::textStream);
        measure(new Fixture("free-text", feed, build, "Event Data (Text)", raws, Map.of("kind", "regex",
                "pattern", "^(\\S+) (\\S+) ([^:]+): (.*)$", "names", List.of("time", "host", "process", "message")),
                Map.of("id", "free-text", "reference", Map.of("mapping", textMapping(), "catalogue",
                        Map.of("drops", List.of("Drop-HealthCheck")))), null, null));
    }

    // --------------------------------------------------------------------------------
    // The measurement

    // A fixture through survey, catalogue, translation, stepping and documentation, its table recorded.
    private void measure(final Fixture fixture) {
        final Map<String, Object> mapping = (Map<String, Object>) ((Map<String, Object>) fixture.evalCase()
                .get("reference")).get("mapping");
        final Measured measured = new Measured(fixture, mapping);
        final Function<ElicitFormRequest, ElicitResult> was = client.answering();
        try {
            client.answeringWith(choosing("Keep as is", "Draft a new translation"));
            run(fixture, mapping, measured);
        } catch (final AssertionError | RuntimeException e) {
            LOGGER.info(() -> fixture.name() + " stopped at " + measured.stage, e);
            measured.stopped = measured.stage + ": " + AbstractEvalTest.firstLines(e.getMessage());
        } finally {
            client.answeringWith(was);
        }
        final Map<String, Object> table = measured.toMap();
        write(fixture.name(), table);
        LOGGER.info(() -> "Kind coverage of " + fixture.name() + ":\n" + measured.markdown());
        assertThat(table).containsKey("rules");
    }

    private void run(final Fixture fixture, final Map<String, Object> mapping, final Measured measured) {
        measured.stage = "splitter";
        Object splitter = null;
        if (fixture.splitter() != null) {
            final Map<String, Object> made = json("build_data_splitter", args("stream_ids", fixture.raws(), "spec",
                    fixture.splitter(), "save_as", fixture.feed(), "build", fixture.build()));
            assertThat(made.get("saved")).as("the Data Splitter saved: %s", made).isNotNull();
            splitter = made.get("spec");
        }

        measured.stage = "survey";
        if (fixture.sourceTypeField() != null) {
            // The user puts the group's source types in the build's group when asked.
            client.answeringWith(TestE2eSourceTypeGroups.scopeOf(List.of("AuditLogs"), null));
        }
        surveyWindow(fixture, measured);
        if (fixture.sourceTypeField() != null) {
            measured.stage = "record_source_types";
            final Map<String, Object> shown = json("record_source_types", args("build", fixture.build(), "feed",
                    fixture.feed(), "system_name", "Entra ID", "environment", "Prod"));
            json("record_source_types", args("build", fixture.build(), "feed", fixture.feed(), "system_name",
                    "Entra ID", "environment", "Prod", "reviewed", shown.get("review_id"), "group",
                    fixture.group()));
            client.answeringWith(choosing("Keep as is", "Draft a new translation"));
        }

        measured.stage = "catalogue";
        final List<Object> streams = planStreams(fixture);
        measured.planStreams = streams.size();
        final Map<String, Object> reading = new LinkedHashMap<>();
        READING_KEYS.stream().filter(key -> mapping.get(key) != null).forEach(key -> reading.put(key,
                mapping.get(key)));
        json(CATALOGUE, args("build", fixture.build(), "stream_ids", streams, "reading", reading));
        final List<Map<String, Object>> proposals = new ArrayList<>();
        for (final Map<String, Object> type : (List<Map<String, Object>>) EvalCatalogues.reference(
                fixture.evalCase()).get("event_types")) {
            final Map<String, Object> proposal = new LinkedHashMap<>(type);
            proposal.put("op", "add");
            proposal.remove("status");
            proposal.put("basis", "agent_knowledge");
            proposals.add(proposal);
        }
        final Map<String, Object> checked = json(CATALOGUE, args("build", fixture.build(), "stream_ids", streams,
                "proposals", proposals, "reading", reading));
        dump("catalogue proposals", checked);
        if (checked.get("check") instanceof Map<?, ?>) {
            measured.catalogueCounts.putAll(countsOf(checked));
        }
        if (!Boolean.TRUE.equals(checked.get("recorded")) || checked.get("refused") != null) {
            throw new AssertionError("the reference catalogue refused: " + checked.getOrDefault("refused",
                    checked.get("hint")));
        }
        confirmedCatalogue(fixture.build());

        measured.stage = "translation";
        final Map<String, Object> translation = args("build", fixture.build(), "schema_version", VERSION,
                "mapping", mapping, "stream_ids", streams, "splitter", splitter);
        if (fixture.group() == null) {
            translation.put("name", fixture.feed() + "-Events");
        } else {
            translation.put("feeds", List.of(fixture.feed()));
        }
        Map<String, Object> generated = agreed("build_translation_xslt", translation);
        if (!Boolean.TRUE.equals(generated.get("ok"))) {
            // A rule whose fields no record of the plan's streams holds is refused by the save's sample check:
            // recorded, then saved against every stream, as an agent would give a sample that has them.
            measured.translationRefused = AbstractEvalTest.firstLines(String.valueOf(generated.get("problems")));
            translation.put("stream_ids", fixture.raws());
            generated = agreed("build_translation_xslt", translation);
        }
        assertThat(generated).as("saved: %s", generated.get("problems")).containsEntry("ok", true);

        measured.stage = "pipeline";
        final List<Map<String, Object>> properties = new ArrayList<>();
        if (fixture.group() == null) {
            properties.add(docProperty("translationFilter", "xslt", uuidOf(map(generated, "saved")), "XSLT"));
        }
        if ("Event Data (JSON)".equals(fixture.template())) {
            properties.add(valueProperty("jsonParser", "addRootObject", "lines".equals(mapping.get("json_layout"))));
        }
        final String pipeline = uuidOf(agreed("create_pipeline", args("build", fixture.build(), "name",
                fixture.group() == null
                        ? fixture.feed() + "-Events"
                        : null, "group", fixture.group(), "template_uuid", templateUuid("translation",
                        fixture.template()), "set_properties", fixture.group() == null
                        ? properties
                        : null)));

        measured.stage = "step_sample";
        final List<Long> stepStreams = streams.stream().map(AbstractE2eTest::number).toList();
        final Map<String, Object> stepped = stepSample(pipeline, stepStreams);
        measured.stepVerdict = String.valueOf(stepped.get("verdict"));

        measured.stage = "write_documentation";
        final Map<String, Object> written = agreed("write_documentation", args("build", fixture.build(),
                "pipeline_uuid", pipeline, "markdown", "# " + fixture.feed() + "\n\n" + DOC_SKELETON, "change",
                "Created", "stream_ids", stepStreams, "field_mapping_layout", "compact"));
        final String docText = documentation(uuidOf(written));
        measured.docText = docText;
        docText.lines()
                .filter(line -> line.contains("Stepped records chosen") || line.contains("stepped records"))
                .findFirst()
                .ifPresent(line -> measured.docSampleSaid = line.strip());
        for (final String line : docText.lines().toList()) {
            final Matcher rule = RULE_ROW.matcher(line);
            final Matcher sampled = SAMPLED.matcher(line);
            if (rule.find() && sampled.find()) {
                measured.docSampled.put(rule.group(1), Long.parseLong(sampled.group(1)));
                measured.docTotal = Long.parseLong(sampled.group(2));
            }
        }
        measured.stage = "done";
    }

    // The build's survey of the latest 24 hours, read on until every stream of the window is read.
    private void surveyWindow(final Fixture fixture, final Measured measured) {
        final Map<String, Object> arguments = args("feed", fixture.feed(), "build", fixture.build(), "latest_hours",
                WINDOW_HOURS, "source_type_field", fixture.sourceTypeField());
        for (int call = 0; call < SURVEY_CALLS; call++) {
            final Map<String, Object> survey = json("survey_feed", arguments);
            measured.surveyCalls++;
            measured.streamsSurveyed += ids(survey, "streams_read").size();
            measured.surveyCoverage = String.valueOf(survey.get("coverage"));
            if (!measured.surveyCoverage.startsWith("NOT COVERED")) {
                return;
            }
        }
    }

    // The streams the plan's next call gives the catalogue, as an agent follows it; else every stream.
    private List<Object> planStreams(final Fixture fixture) {
        final Map<String, Object> status = json("build_status", args("build", fixture.build()));
        final Object given = ((Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) status
                .getOrDefault("next", Map.of())).getOrDefault("call", Map.of())).getOrDefault("arguments", Map.of()))
                .get("stream_ids");
        if (given instanceof final List<?> ids && !ids.isEmpty()) {
            return new ArrayList<>(ids);
        }
        return new ArrayList<>(fixture.raws());
    }

    private static void write(final String name, final Map<String, Object> table) {
        try {
            Files.createDirectories(RESULTS);
            Files.writeString(RESULTS.resolve(name + ".json"), JsonUtil.writeValueAsString(table, true));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // Streams stored a stream an equal step apart over the latest 24 hours, the newest a minute before now.
    private List<Long> storedOver(final String feed, final int count, final Function<Integer, String> text) {
        final long now = System.currentTimeMillis();
        final long step = Duration.ofHours(WINDOW_HOURS).toMillis() / count;
        final List<Long> raws = new ArrayList<>();
        for (int stream = 0; stream < count; stream++) {
            final long createMs = now - 60_000L - (count - 1 - stream) * step;
            raws.add(storeParts(feed, List.of(Map.entry(Map.of("Feed", feed), text.apply(stream))), createMs));
        }
        return raws;
    }

    // --------------------------------------------------------------------------------
    // Fixture 1: the group in later parts

    private static Map<String, Object> groupMapping() {
        return TestE2eSourceTypeGroups.jsonValue("""
                {"input": "json", "json_layout": "lines",
                 "common": [{"path": "EventTime/TimeCreated", "field": "TimeGenerated"},
                            {"path": "EventSource/System/Name", "value": "Entra ID"},
                            {"path": "EventSource/System/Environment", "value": "Prod"},
                            {"path": "EventSource/Generator", "value": "Entra ID"},
                            {"path": "EventSource/Device/Name", "value": "Entra ID"},
                            {"path": "EventSource/User/Id", "field": "InitiatedBy"}],
                 "events": [{"name": "add_user",
                             "when": [{"field": "OperationName", "equals": "Add user"}],
                             "fields": [{"path": "EventDetail/TypeId", "value": "Create-User"},
                                        {"path": "EventDetail/Create/User/Id", "field": "Target"}]},
                            {"name": "delete_user",
                             "when": [{"field": "OperationName", "equals": "Delete user"}],
                             "fields": [{"path": "EventDetail/TypeId", "value": "Delete-User"},
                                        {"path": "EventDetail/Delete/User/Id", "field": "Target"}]},
                            {"name": "update_user",
                             "when": [{"field": "OperationName", "equals": "Update user"}],
                             "fields": [{"path": "EventDetail/TypeId", "value": "Update-User"},
                                        {"path": "EventDetail/Update/After/User/Id", "field": "Target"}]}]}""");
    }

    // A stream's first part: another table's records.
    private static String securityEvents(final int stream) {
        final StringBuilder out = new StringBuilder();
        for (int i = 0; i < OTHERS; i++) {
            out.append("{\"Type\": \"SecurityEvent\", \"TimeGenerated\": \"2026-11-20T08:%02d:%02d.000Z\", "
                            .formatted(stream * 10 + i / 60, i % 60))
                    .append("\"EventID\": ").append(4624 + i % 3).append(", \"Computer\": \"fs0").append(i % 4)
                    .append("\", \"Account\": \"user").append(i).append("\"}\n");
        }
        return out.toString();
    }

    // A stream's last part: the group's table's records.
    private static String auditLogs(final int stream) {
        final StringBuilder out = new StringBuilder();
        for (int i = 0; i < OWN; i++) {
            out.append("{\"Type\": \"AuditLogs\", \"TimeGenerated\": \"2026-11-20T09:%02d:%02d.000Z\", "
                            .formatted(stream * 10 + i / 60, i % 60))
                    .append("\"OperationName\": \"").append(OPERATIONS.get(i % OPERATIONS.size())).append("\", ")
                    .append("\"InitiatedBy\": \"admin").append(i % 2).append("@example.org\", ")
                    .append("\"Target\": \"user").append(i).append("@example.org\"}\n");
        }
        return out.toString();
    }

    // --------------------------------------------------------------------------------
    // Fixture 3: event strings with rare actions

    private static Map<String, Object> hecMapping() {
        return TestE2eSourceTypeGroups.jsonValue("""
                {"input": "json", "json_layout": "array", "json_fields": ["event", "event.message"],
                 "drop_when": [{"reason": "the application's routine logging",
                                "when": [{"field": "event.logger_name",
                                          "matches": "^com\\\\.example\\\\.(engine|data|web)\\\\..*$"}]}],
                 "common": [{"path": "EventTime/TimeCreated", "field": "time", "time_format": "epoch_ms"},
                            {"path": "EventSource/System/Name", "value": "Case platform"},
                            {"path": "EventSource/System/Environment", "value": "Test"},
                            {"path": "EventSource/Generator", "field": "event.logger_name"},
                            {"path": "EventSource/Device/HostName", "field": "host"},
                            {"path": "EventSource/User/Id", "field": "event.message.operator"}],
                 "events": [{"name": "case_update",
                             "when": [{"field": "event.message.actionName", "equals": "Case update"}],
                             "fields": [{"path": "EventDetail/TypeId", "value": "Update-Case"},
                                        {"path": "EventDetail/Update/After/Object/Type", "value": "Case"},
                                        {"path": "EventDetail/Update/After/Object/Id",
                                         "field": "event.message.caseId"}]},
                            {"name": "view_case",
                             "when": [{"field": "event.message.actionName", "equals": "View case"}],
                             "fields": [{"path": "EventDetail/TypeId", "value": "View-Case"},
                                        {"path": "EventDetail/View/Object/Type", "value": "Case"},
                                        {"path": "EventDetail/View/Object/Id", "field": "event.message.caseId"}]},
                            {"name": "operator_login",
                             "when": [{"field": "event.message.actionName", "equals": "Operator login"}],
                             "fields": [{"path": "EventDetail/TypeId", "value": "Authenticate-Logon"},
                                        {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                                        {"path": "EventDetail/Authenticate/User/Id",
                                         "field": "event.message.operator"},
                                        {"path": "EventDetail/Authenticate/Outcome/Success", "value": "true"}]},
                            {"name": "role_grant",
                             "when": [{"field": "event.message.actionName", "equals": "Role grant"}],
                             "fields": [{"path": "EventDetail/TypeId", "value": "Authorise-RoleGrant"},
                                        {"path": "EventDetail/Authorise/User/Id", "field": "event.message.target"},
                                        {"path": "EventDetail/Authorise/Action", "value": "Modify"},
                                        {"path": "EventDetail/Authorise/AddGroups/Group/Name",
                                         "field": "event.message.role"},
                                        {"path": "EventDetail/Authorise/Outcome/Success", "value": "true"}]}]}""");
    }

    // A stream: a JSON array of records, each record's event a JSON string; its security records' messages JSON.
    private static String hecStream(final int stream) {
        final List<String> records = new ArrayList<>();
        final long base = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli() + stream * 1_440_000L;
        for (int i = 0; i < HEC_RECORDS; i++) {
            final String logger;
            final String message;
            if (i % 8 == 5) {
                logger = SECURITY_LOGGER;
                message = securityMessage(i % 16 == 5
                        ? "Case update"
                        : rareActionOf(stream, i), stream, i);
            } else {
                logger = ROUTINE_LOGGERS.get(i % ROUTINE_LOGGERS.size());
                message = "Activity " + i % 13 + " completed for requestor H" + (stream + i) % 50 + " in "
                          + (stream * 7 + i) % 999 + " ms";
            }
            final Map<String, Object> event = new LinkedHashMap<>();
            event.put("logger_name", logger);
            event.put("level", i % 7 == 0
                    ? "WARN"
                    : "INFO");
            event.put("thread_name", "Worker-" + i % 16);
            event.put("appender_ref", SECURITY_LOGGER.equals(logger)
                    ? "SECURITY"
                    : "APP");
            event.put("message", message);
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("time", base + i * 1_000L);
            record.put("host", "app-node-" + i % 4);
            record.put("source", "/var/log/app/" + event.get("appender_ref").toString().toLowerCase() + ".log");
            record.put("sourcetype", "app:log");
            record.put("event", ToolJson.dumps(event));
            records.add(ToolJson.dumps(record));
        }
        return "[" + String.join(",\n", records) + "]\n";
    }

    // The rare action a stream's security record holds, where the stream is one of its few; else the common one.
    private static String rareActionOf(final int stream, final int record) {
        for (final Map.Entry<String, List<Integer>> rare : RARE_ACTIONS.entrySet()) {
            if (rare.getValue().contains(stream) && record == 13) {
                return rare.getKey();
            }
        }
        return "Case update";
    }

    private static String securityMessage(final String action, final int stream, final int record) {
        final Map<String, Object> message = new LinkedHashMap<>();
        message.put("actionName", action);
        message.put("operator", "operator" + (stream + record) % 9);
        message.put("caseId", "C-" + (1000 + stream * 10 + record));
        if ("Role grant".equals(action)) {
            message.put("target", "operator" + (stream + 3) % 9);
            message.put("role", "CaseSupervisor");
        }
        return ToolJson.dumps(message);
    }

    // --------------------------------------------------------------------------------
    // Fixture 4: free text

    private static Map<String, Object> textMapping() {
        return TestE2eSourceTypeGroups.jsonValue("""
                {"input": "data_splitter",
                 "extract": [{"field": "message", "regex": "^.*?[Uu]ser (\\\\S+).*$", "names": ["user"]},
                             {"field": "message", "regex": "^Group (\\\\S+) granted.*$", "names": ["group"]}],
                 "drop_when": [{"reason": "health checks",
                                "when": [{"field": "message", "matches": "^Health check .*$"}]}],
                 "common": [{"path": "EventTime/TimeCreated", "field": "time",
                             "time_format": "yyyy-MM-dd'T'HH:mm:ss.SSSX"},
                            {"path": "EventSource/System/Name", "value": "Access server"},
                            {"path": "EventSource/System/Environment", "value": "Test"},
                            {"path": "EventSource/Generator", "field": "process"},
                            {"path": "EventSource/Device/HostName", "field": "host"},
                            {"path": "EventSource/User/Id", "field": "user"},
                            {"path": "EventDetail/Description", "field": "message"}],
                 "events": [{"name": "session_start",
                             "when": [{"field": "message", "matches": "^Session started for user .*$"}],
                             "fields": [{"path": "EventDetail/TypeId", "value": "Authenticate-Logon"},
                                        {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                                        {"path": "EventDetail/Authenticate/User/Id", "field": "user"},
                                        {"path": "EventDetail/Authenticate/Outcome/Success", "value": "true"}]},
                            {"name": "session_close",
                             "when": [{"field": "message", "matches": "^Session closed for user .*$"}],
                             "fields": [{"path": "EventDetail/TypeId", "value": "Authenticate-Logoff"},
                                        {"path": "EventDetail/Authenticate/Action", "value": "Logoff"},
                                        {"path": "EventDetail/Authenticate/User/Id", "field": "user"}]},
                            {"name": "failed_logon",
                             "when": [{"field": "message", "matches": "^Authentication failure for user .*$"}],
                             "fields": [{"path": "EventDetail/TypeId", "value": "Authenticate-FailedLogon"},
                                        {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                                        {"path": "EventDetail/Authenticate/User/Id", "field": "user"},
                                        {"path": "EventDetail/Authenticate/Outcome/Success", "value": "false"}]},
                            {"name": "password_change",
                             "when": [{"field": "message", "matches": "^Password changed for user .*$"}],
                             "fields": [{"path": "EventDetail/TypeId", "value": "Authenticate-ChangePassword"},
                                        {"path": "EventDetail/Authenticate/Action", "value": "ChangePassword"},
                                        {"path": "EventDetail/Authenticate/User/Id", "field": "user"}]},
                            {"name": "group_grant",
                             "when": [{"field": "message", "matches": "^Group \\\\S+ granted to user .*$"}],
                             "fields": [{"path": "EventDetail/TypeId", "value": "Authorise-GroupGrant"},
                                        {"path": "EventDetail/Authorise/User/Id", "field": "user"},
                                        {"path": "EventDetail/Authorise/Action", "value": "Modify"},
                                        {"path": "EventDetail/Authorise/AddGroups/Group/Name", "field": "group"},
                                        {"path": "EventDetail/Authorise/Outcome/Success", "value": "true"}]}]}""");
    }

    // A stream of text lines: sessions started and closed and health checks, the rare kinds in their few streams.
    private static String textStream(final int stream) {
        final StringBuilder out = new StringBuilder();
        final Instant base = Instant.parse("2026-12-01T00:00:00Z").plus(Duration.ofHours(stream));
        for (int i = 0; i < TEXT_LINES; i++) {
            final String user = "user" + (stream + i) % 12;
            final String message;
            if (i == 61 && RARE_MESSAGES.get("failed").contains(stream)) {
                message = "Authentication failure for user " + user + " from 10.0.0." + i;
            } else if (i == 62 && RARE_MESSAGES.get("password").contains(stream)) {
                message = "Password changed for user " + user;
            } else if (i == 63 && RARE_MESSAGES.get("grant").contains(stream)) {
                message = "Group admins granted to user " + user + " by user0";
            } else if (i % 3 == 0) {
                message = "Session started for user " + user + " from 10.0.0." + i;
            } else if (i % 3 == 1) {
                message = "Session closed for user " + user;
            } else {
                message = "Health check passed in " + (stream + i) % 40 + " ms";
            }
            out.append(base.plusSeconds(i * 30L).toString().replace("Z", ".000Z")).append(" access0")
                    .append(i % 2).append(" authd[").append(1000 + stream).append("]: ").append(message).append('\n');
        }
        return out.toString();
    }

    // --------------------------------------------------------------------------------

    /// A fixture.
    ///
    /// @param name            Its name, for its results.
    /// @param feed            The feed.
    /// @param build           The build.
    /// @param template        The translation template pipeline.
    /// @param raws            Its raw streams.
    /// @param splitter        The Data Splitter's spec built by the server, or null for JSON.
    /// @param evalCase        A case map holding `reference.mapping` (one rule per kind) and its catalogue's overlay.
    /// @param sourceTypeField The aggregated feed's source type field, or null.
    /// @param group           The build's source type group, or null.
    private record Fixture(String name,
                           String feed,
                           String build,
                           String template,
                           List<Long> raws,
                           Map<String, Object> splitter,
                           Map<String, Object> evalCase,
                           String sourceTypeField,
                           String group) {

    }

    // What a fixture's measurement found, as it goes.
    private static final class Measured {

        private final Fixture fixture;
        private final List<Map<String, Object>> rules;
        private final Map<String, Long> catalogueCounts = new LinkedHashMap<>();
        private final Map<String, Long> docSampled = new LinkedHashMap<>();
        private String stage = "start";
        private String stopped;
        private String translationRefused;
        private int surveyCalls;
        private int streamsSurveyed;
        private String surveyCoverage;
        private int planStreams;
        private String stepVerdict;
        private String docSampleSaid;
        private Long docTotal;
        private String docText;

        private Measured(final Fixture fixture, final Map<String, Object> mapping) {
            this.fixture = fixture;
            this.rules = ((List<Map<String, Object>>) mapping.get("events"));
        }

        private static String typeIdOf(final Map<String, Object> rule) {
            for (final Map<String, Object> field : (List<Map<String, Object>>) rule.get("fields")) {
                if ("EventDetail/TypeId".equals(field.get("path"))) {
                    return String.valueOf(field.get("value"));
                }
            }
            return null;
        }

        private List<Map<String, Object>> rows() {
            final List<Map<String, Object>> rows = new ArrayList<>();
            for (final Map<String, Object> rule : rules) {
                final String name = String.valueOf(rule.get("name"));
                final String typeId = typeIdOf(rule);
                final Map<String, Object> row = new LinkedHashMap<>();
                row.put("rule", name);
                row.put("type_id", typeId);
                row.put("catalogue_records", catalogueCounts.get(typeId));
                row.put("doc_sampled", docSampled.get(name));
                rows.add(row);
            }
            return rows;
        }

        private Map<String, Object> toMap() {
            final List<Map<String, Object>> rows = rows();
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("fixture", fixture.name());
            out.put("raw_streams", fixture.raws().size());
            out.put("survey_calls", surveyCalls);
            out.put("streams_surveyed", streamsSurveyed);
            out.put("survey_coverage", surveyCoverage);
            out.put("catalogue_streams", planStreams);
            out.put("translation_refused_on_plan_streams", translationRefused);
            out.put("step_verdict", stepVerdict);
            out.put("doc_sample_said", docSampleSaid);
            out.put("doc_sampled_events", docTotal);
            out.put("rules", rows.size());
            out.put("rules_no_doc_record", rows.stream()
                    .filter(row -> !(row.get("doc_sampled") instanceof final Long n && n > 0))
                    .map(row -> row.get("rule"))
                    .toList());
            out.put("kinds_no_catalogue_example", rows.stream()
                    .filter(row -> !(row.get("catalogue_records") instanceof final Long n && n > 0))
                    .map(row -> row.get("rule"))
                    .toList());
            out.put("table", rows);
            out.put("catalogue_counts", catalogueCounts);
            out.put("stopped", stopped);
            out.put("documentation", docText);
            return out;
        }

        private String markdown() {
            final StringBuilder out = new StringBuilder("| rule | TypeId | catalogue records | doc sampled |\n"
                                                        + "|---|---|---|---|\n");
            for (final Map<String, Object> row : rows()) {
                out.append("| ").append(row.get("rule")).append(" | ").append(row.get("type_id")).append(" | ")
                        .append(row.get("catalogue_records")).append(" | ").append(row.get("doc_sampled"))
                        .append(docTotal == null
                                ? ""
                                : " of " + docTotal).append(" |\n");
            }
            if (stopped != null) {
                out.append("stopped at ").append(stopped).append('\n');
            }
            return out.toString();
        }
    }
}
