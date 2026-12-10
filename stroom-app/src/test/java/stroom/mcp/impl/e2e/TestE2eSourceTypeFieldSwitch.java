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

import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.explorer.shared.ExplorerNode;
import stroom.mcp.impl.McpTestClient;

import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// The source type field changed part-way through onboarding an aggregated feed, through the REAL tools on a real
/// Stroom (seen in external /mcp testing of a PEGA feed, 2026-12-07): the user first nominated
/// `event.logger_name` (dozens of values) as the source type field, a group of loggers was chosen and catalogued,
/// then they switched to `event.appender_ref` (four values) and chose group "Audit" of PEGA and SECURITYEVENT. The
/// tester then saw conditions on `event.appender_ref` refused as conditions on "the build's source type field"
/// (allowed in a group of several), and drop rules on `event.logger_name` refused or flagged.
///
/// After the switch the build's scope is the new field's, its two source types, and nothing of the old field is
/// kept as the source type field: the scope, the registry, the catalogue's check. Found by this repro (2026-12-07):
/// once every stream of the build's sample was read, survey_feed ignored `source_type_field`, so the old field,
/// scope and group stood; where the switch's call named the streams it landed, but the registry and the scope kept
/// the old field's rows, and the old group's catalogue was offered as another group's. Decided by the user
/// (2026-12-07): the sample is surveyed again under the new field, record_source_types replaces the old field's rows
/// and says so, and catalogue_event_types drops the old field's catalogue and says what went.
@SuppressWarnings("unchecked")
class TestE2eSourceTypeFieldSwitch extends AbstractE2eTest {

    private static final int RECORDS = 240;
    private static final int MODULES = 34;
    private static final String LOGGER_READING = "event>logger_name";
    private static final String APPENDER_READING = "event>appender_ref";
    private static final String LOGGER = "event.logger_name";
    private static final String APPENDER = "event.appender_ref";
    private static final String EVENT_TYPE = "event.eventType";
    private static final String SECURITY = "com.pega.pegarules.web.security.SecurityEventLogger";
    private static final String AUTH = "com.pega.pegarules.session.internal.authentication."
                                       + "AuthenticationServiceProviderImpl";
    private static final String OLD_GROUP = "Pega security loggers";
    private static final String NEW_GROUP = "Audit";
    private static final List<String> NEW_SCOPE = List.of("PEGA", "SECURITYEVENT");
    private static final String SOURCE_TYPE_FIELD_SAID = "the build's source type field";

    // The user switches the field and records the source types again, choosing group Audit of two: the scope is
    // the new field's two source types, conditions on it are allowed, and the old field is kept nowhere as the
    // source type field.
    @Test
    void afterSwitchingTheSourceTypeFieldTheScopeAndCatalogueAreTheNewFieldsOnly() {
        switchedAndRecordedAgain("field-switch-1", "E2E-FIELD-SWITCH", false);
    }

    // As above, the switch's survey_feed naming the sample's streams (as an agent may): the survey reads them
    // again rather than answering that every stream of the sample has been read.
    @Test
    void afterSwitchingTheSourceTypeFieldOverNamedStreamsTheScopeAndCatalogueAreTheNewFieldsOnly() {
        switchedAndRecordedAgain("field-switch-3", "E2E-FIELD-SWITCH-3", true);
    }

    // The agent forgets record_source_types after the switch: whatever scope the catalogue reads then, it is never
    // the old field's.
    @Test
    void afterSwitchingTheSourceTypeFieldWithoutRecordingAgainNothingOfTheOldFieldIsKept() {
        final String build = "field-switch-2";
        final String feed = "E2E-FIELD-SWITCH-2";
        final List<Long> raw = cataloguedUnderTheLogger(build, feed);

        final Map<String, Object> switched = json("survey_feed", args("feed", feed, "build", build,
                "source_type_field", APPENDER_READING));
        dump("survey_feed switched (no record)", switched);
        final String again = replyText("survey_feed", args("feed", feed, "build", build));
        dump("survey_feed again (no record)", again);
        final Map<String, Object> resurveyed = (Map<String, Object>) ToolJson.loads(again);

        final SoftAssertions softly = new SoftAssertions();
        final Map<String, Object> sources = surveySources(resurveyed);
        softly.assertThat(sources.get("field")).as("the survey's source type field").isEqualTo(APPENDER_READING);
        final Map<String, Object> scope = (Map<String, Object>) sources.getOrDefault("scope", Map.of());
        softly.assertThat(String.valueOf(scope)).as("the survey's scope after the switch").doesNotContain(SECURITY);
        // The registry is written afresh for the new field only by record_source_types (decided by the user,
        // 2026-12-07): until then the survey sends the agent there, and reads nothing through the old scope.
        softly.assertThat(String.valueOf(resurveyed.get("hint"))).as("the survey after the switch")
                .contains("call record_source_types");
        final String listed = replyText(CATALOGUE, args("build", build, "stream_ids", raw));
        dump("catalogue listed (no record)", listed);
        softly.assertThat(listed).as("the old field's catalogue, dropped and said")
                .contains("\"dropped_with_old_field\"", "Authenticate-Logon",
                        "Drop-AuthLogs (drop rule)");
        final String proposed = proposedText(build, raw, appenderProposals());
        dump("catalogue appender proposals (no record)", proposed);
        softly.assertThat(proposed).as("the appender proposals, no source types recorded again")
                .doesNotContain(LOGGER + ": " + SOURCE_TYPE_FIELD_SAID);
        final String oldDropRule = proposedText(build, raw, List.of(withKeys(loggerDropRule("Drop-AuthLogs-2"),
                "title", "Authentication logs again")));
        dump("catalogue logger drop rule (no record)", oldDropRule);
        softly.assertThat(oldDropRule).as("a drop rule on the old field, no longer the source type field")
                .doesNotContain(LOGGER + ": " + SOURCE_TYPE_FIELD_SAID);
        dump("build_status (no record)", json("build_status", args("build", build)));
        softly.assertAll();
    }

    // The tester's sequence: catalogued under the logger, the field switched to the appender, the source types
    // recorded again and group Audit of two chosen (the table reviewed as the tool asks); then everything the
    // build keeps, asserted as it should be and logged as it is.
    private void switchedAndRecordedAgain(final String build, final String feed, final boolean namingStreams) {
        final List<Long> raw = cataloguedUnderTheLogger(build, feed);

        client.answeringWith(TestE2eSourceTypeGroups.scopeOf(NEW_SCOPE, NEW_GROUP));
        final Map<String, Object> switchArgs = args("feed", feed, "build", build, "source_type_field",
                APPENDER_READING);
        if (namingStreams) {
            switchArgs.put("stream_ids", raw);
        }
        final String switched = replyText("survey_feed", switchArgs);
        dump("survey_feed switched", switched);
        final List<String> recorded = recordedAgain(build, feed);
        final Map<String, Object> resurveyed = json("survey_feed", args("feed", feed, "build", build));
        dump("survey_feed after switch", resurveyed);

        final SoftAssertions softly = new SoftAssertions();
        softly.assertThat(switched).as("survey_feed given the new field").contains(APPENDER_READING);
        observed(softly, build, feed, resurveyed, raw);
        softly.assertThat(recorded.getLast()).as("record_source_types after the switch")
                .contains("\"scope\"", "SECURITYEVENT", "PEGA", "\"rows_replaced\"",
                        "row(s) recorded under the old source type field '" + LOGGER_READING + "' were replaced");
        softly.assertThat(rowNames(recorded.getLast())).as("record_source_types' rows after the switch")
                .doesNotContain(SECURITY, AUTH);
        softly.assertAll();
    }

    // record_source_types called as an agent would after the switch: with the group and its source types, the
    // table's review id given back when it asks for one. Returns each answer, logged.
    private List<String> recordedAgain(final String build, final String feed) {
        final List<String> answers = new ArrayList<>();
        Object reviewed = null;
        for (int round = 0; round < 4; round++) {
            final Map<String, Object> call = args("build", build, "feed", feed, "patterns", "exact", "group",
                    NEW_GROUP, "scope", NEW_SCOPE);
            if (reviewed != null) {
                call.put("reviewed", reviewed);
            }
            final String answer = replyText("record_source_types", call);
            dump("record_source_types switched, round " + round, answer);
            answers.add(answer);
            if (!answer.contains("\"needs_review\"")) {
                return answers;
            }
            reviewed = ((Map<String, Object>) ToolJson.loads(answer)).get("review_id");
        }
        return answers;
    }

    // A build of the feed surveyed by the logger, its group of the security and authentication loggers recorded,
    // and a catalogue recorded under it (a drop rule on the logger among it). Returns the sample streams.
    private List<Long> cataloguedUnderTheLogger(final String build, final String feed) {
        createFeed(build + "-src", feed);
        final List<Long> raw = List.of(upload(feed, lines()));
        json("start_build", args("build", build, "feeds", List.of(feed)));
        final Map<String, Object> surveyed = json("survey_feed", args("feed", feed, "build", build,
                "source_type_field", LOGGER_READING));
        dump("survey_feed logger", surveyed);
        final Map<String, Object> shown = json("record_source_types", args("build", build, "feed", feed,
                "patterns", "exact"));
        final List<String> oldScope = namesOf(shown, List.of(SECURITY, AUTH));
        client.answeringWith(TestE2eSourceTypeGroups.scopeOf(oldScope, OLD_GROUP));
        final Map<String, Object> scoped = json("record_source_types", args("build", build, "feed", feed,
                "patterns", "exact", "reviewed", shown.get("review_id"), "group", OLD_GROUP));
        dump("record_source_types logger", scoped);
        json("survey_feed", args("feed", feed, "build", build));
        json(CATALOGUE, args("build", build, "stream_ids", raw));
        final List<Map<String, Object>> proposals = new ArrayList<>();
        proposals.add(withKeys(eventType("Authenticate-Logon", "Authenticate", "high", when(LOGGER, "equals",
                SECURITY, EVENT_TYPE, "equals", "Login")), "action", "Logon", "actor", "event.userid"));
        proposals.add(withKeys(eventType("Authenticate-PasswordChange", "Authenticate", "high", when(LOGGER,
                "equals", SECURITY, EVENT_TYPE, "equals", "Password change")), "action", "ChangePassword", "actor",
                "event.userid"));
        proposals.add(loggerDropRule("Drop-AuthLogs"));
        final String recorded = proposedText(build, raw, proposals);
        dump("catalogue under the logger", recorded);
        return raw;
    }

    // What the build keeps after the switch, each asserted as it should be and logged as it is.
    private void observed(final SoftAssertions softly,
                          final String build,
                          final String feed,
                          final Map<String, Object> resurveyed,
                          final List<Long> raw) {
        // The survey's scope (the catalogue's scope comes from it).
        final Map<String, Object> sources = surveySources(resurveyed);
        final Map<String, Object> scope = (Map<String, Object>) sources.getOrDefault("scope", Map.of());
        dump("OBSERVED survey source_types.field", sources.get("field"));
        dump("OBSERVED survey scope", scope);
        softly.assertThat(sources.get("field")).as("the survey's source type field").isEqualTo(APPENDER_READING);
        softly.assertThat((List<String>) scope.getOrDefault("source_types", List.of()))
                .as("the survey's scope").containsExactlyInAnyOrderElementsOf(NEW_SCOPE);
        softly.assertThat(namesIn(scope.get("rows"))).as("the scope's rows").doesNotContain(SECURITY, AUTH);

        // The registry.
        final Map<String, Object> registry = registryOf(build, feed);
        dump("OBSERVED registry field", registry.get("field"));
        dump("OBSERVED registry rows", registry.get("rows"));
        dump("OBSERVED registry scope", registry.get("scope"));
        softly.assertThat(registry.get("field")).as("the registry's field").isEqualTo(APPENDER_READING);
        softly.assertThat(namesIn(registry.get("rows"))).as("the registry's rows")
                .containsExactlyInAnyOrder("PEGA", "SECURITYEVENT", "CATALINA", "ALERT");

        // The catalogue as it stands, the entries recorded under the logger among it.
        final String listed = replyText(CATALOGUE, args("build", build, "stream_ids", raw));
        dump("OBSERVED catalogue listed after switch", listed);
        final Map<String, Object> listedResult = (Map<String, Object>) ToolJson.loads(listed);
        softly.assertThat(String.valueOf(listedResult.get("other_groups")))
                .as("the build's old group isn't another group of the feed").doesNotContain(OLD_GROUP);
        softly.assertThat(jsonOf(listedResult.get("catalogue"))).as("the old field's catalogue")
                .doesNotContain("Authenticate-Logon", "Drop-AuthLogs");
        softly.assertThat(String.valueOf(listedResult.get("dropped_with_old_field"))).as("what was dropped")
                .contains(LOGGER_READING, "Authenticate-Logon", "Authenticate-PasswordChange",
                        "Drop-AuthLogs (drop rule)");

        // A proposal set conditioned on the appender: allowed in a group of two.
        final String proposed = proposedText(build, raw, appenderProposals());
        dump("OBSERVED catalogue appender proposals", proposed);
        // In a group of several a condition on the source type field is recorded, at most worth a look (decided
        // 2026-12-04); never refused, and the old field is never called the source type field.
        softly.assertThat(proposed).as("the appender proposals").contains("\"recorded\":true")
                .doesNotContain(LOGGER + ": " + SOURCE_TYPE_FIELD_SAID);
        softly.assertThat(problemsSaid(proposed)).as("the appender proposals' problems")
                .doesNotContain(SOURCE_TYPE_FIELD_SAID);

        // The drop rule on the logger, re-sent: an ordinary field now.
        final String oldDropRule = proposedText(build, raw, List.of(loggerDropRule("Drop-AuthLogs")));
        dump("OBSERVED catalogue logger drop rule after switch", oldDropRule);
        softly.assertThat(oldDropRule).as("the drop rule on the logger after the switch")
                .doesNotContain(LOGGER + ": " + SOURCE_TYPE_FIELD_SAID);

        final Map<String, Object> status = json("build_status", args("build", build));
        dump("OBSERVED build_status", status);
        softly.assertThat(jsonOf(status)).as("build_status").doesNotContain(SECURITY);
    }

    // The names of rows (maps with a `name`).
    private static List<String> namesIn(final Object rows) {
        final List<String> names = new ArrayList<>();
        if (rows instanceof final List<?> list) {
            list.forEach(row -> names.add(String.valueOf(((Map<?, ?>) row).get("name"))));
        }
        return names;
    }

    // The names of the rows a record_source_types answer lists; none for an answer that isn't JSON.
    private static List<String> rowNames(final String answer) {
        return answer.startsWith("{")
                ? namesIn(((Map<String, Object>) ToolJson.loads(answer)).get("rows"))
                : List.of();
    }

    // The proposals of the new group: the PEGA appender's operational records dropped, the authentication
    // logger's logons told apart by the appender alone.
    private static List<Map<String, Object>> appenderProposals() {
        final List<Map<String, Object>> out = new ArrayList<>();
        out.add(args("op", "add", "type_id", "Drop-PegaOperational", "title", "Pega operational logs",
                "description", "Operational records of the PEGA appender, dropped as the user said", "drop", true,
                "basis", "user_confirmed", "confidence", "high", "event_detail", "Process",
                "recognised_by", List.of(args("when", List.of(args("field", APPENDER, "equals", "PEGA"),
                        args("field", LOGGER, "equals", AUTH, "not", true)), "names", List.of()))));
        out.add(withKeys(eventType("Authenticate-Operator", "Authenticate", "high", when(LOGGER, "equals", AUTH,
                APPENDER, "equals", "SECURITYEVENT")), "action", "Logon", "actor", "event.userid"));
        return out;
    }

    // A drop rule on the logger: the authentication logger's operational records.
    private static Map<String, Object> loggerDropRule(final String typeId) {
        return args("op", "add", "type_id", typeId, "title", "Authentication operational logs",
                "description", "The authentication logger's operational records, dropped as the user said",
                "drop", true, "basis", "user_confirmed", "confidence", "high", "event_detail", "Process",
                "recognised_by", List.of(args("when", List.of(args("field", LOGGER, "equals", AUTH),
                        args("field", APPENDER, "equals", "PEGA")), "names", List.of())));
    }

    // The problems (refusals) a catalogue answer's check says, as one text; empty for an answer that isn't JSON.
    private static String problemsSaid(final String reply) {
        if (!reply.startsWith("{")) {
            return "";
        }
        final Map<String, Object> result = (Map<String, Object>) ToolJson.loads(reply);
        return jsonOf(list(checkOf(result), "problems"));
    }

    // What the catalogue says of the proposals, whatever it says.
    private String proposedText(final String build, final List<Long> raw, final List<Map<String, Object>> proposals) {
        return McpTestClient.text(client.call(CATALOGUE, args("build", build, "stream_ids", raw, "proposals",
                proposals)));
    }

    // The survey state's source_types, read from the survey doc a survey_feed answer names.
    private Map<String, Object> surveySources(final Map<String, Object> surveyed) {
        final Object doc = surveyed.get("survey_doc");
        if (!(doc instanceof final Map<?, ?> named) || named.get("uuid") == null) {
            dump("no survey_doc in", surveyed);
            return Map.of();
        }
        final Map<String, Object> state = SurveyDoc.readState(documentation(String.valueOf(named.get("uuid"))));
        return state == null
                ? Map.of()
                : (Map<String, Object>) state.getOrDefault("source_types", Map.of());
    }

    // The feed's source types registry in the build's workspace, read; empty when there is none.
    private Map<String, Object> registryOf(final String build, final String feed) {
        final List<ExplorerNode> found = documentsIn("System/MCP Workspace/" + build, "Documentation",
                SourceTypeRegistry.docName(feed));
        if (found.isEmpty()) {
            return Map.of();
        }
        final Map<String, Object> registry = SourceTypeRegistry.read(documentation(found.getFirst().getUuid()));
        return registry == null
                ? Map.of()
                : registry;
    }

    // The names record_source_types gave the rows of the values (each row written `<name> <how it matches>`).
    private static List<String> namesOf(final Map<String, Object> shown, final List<String> values) {
        final List<String> names = new ArrayList<>();
        for (final String row : strings(shown, "rows")) {
            if (values.stream().anyMatch(row::contains)) {
                names.add(row.substring(0, row.indexOf(' ')));
            }
        }
        dump("old scope's names", names);
        return names;
    }

    // The feed's records, JSON lines: a sixth each from the security logger (SECURITYEVENT) and the authentication
    // logger (SECURITYEVENT for every other one, PEGA otherwise: only the appender tells them apart), the rest from
    // 34 module loggers writing to PEGA, CATALINA or ALERT.
    private static String lines() {
        final StringBuilder out = new StringBuilder();
        for (int i = 0; i < RECORDS; i++) {
            out.append(ToolJson.dumps(record(i))).append('\n');
        }
        return out.toString();
    }

    private static Map<String, Object> record(final int i) {
        final String time = "2026-12-07T09:%02d:%02d.%03dZ".formatted(i / 3600 % 60, i / 60 % 60, i % 60 * 7);
        final Map<String, Object> event = new LinkedHashMap<>();
        event.put("@timestamp", time);
        switch (i % 6) {
            case 0 -> {
                event.put("logger_name", SECURITY);
                event.put("appender_ref", "SECURITYEVENT");
                event.put("eventType", i % 12 == 0
                        ? "Login"
                        : "Password change");
                event.put("userid", "user" + i % 7);
                event.put("message", "Security event for user" + i % 7);
            }
            case 1 -> {
                final boolean security = i % 12 == 1;
                event.put("logger_name", AUTH);
                event.put("appender_ref", security
                        ? "SECURITYEVENT"
                        : "PEGA");
                event.put("userid", "user" + i % 5);
                event.put("message", security
                        ? "Operator user" + i % 5 + " authenticated"
                        : "Authentication provider cache refreshed");
            }
            default -> {
                final int module = (i / 6 * 4 + i % 6 - 2) % MODULES;
                event.put("logger_name", "com.pega.pegarules.module" + module + ".internal.Module" + module + "Impl");
                event.put("appender_ref", switch (module % 3) {
                    case 0 -> "CATALINA";
                    case 1 -> "ALERT";
                    default -> "PEGA";
                });
                event.put("thread_name", "PRPCWorkManager-" + i % 9);
                event.put("message", "Module " + module + " step " + i + " done");
            }
        }
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("@timestamp", time);
        record.put("host", "pega-app-0" + i % 3);
        record.put("event", ToolJson.dumps(event));
        return record;
    }
}
