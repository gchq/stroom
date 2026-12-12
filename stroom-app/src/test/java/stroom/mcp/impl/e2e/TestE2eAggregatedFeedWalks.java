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

import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.draft.FieldPlacements;
import stroom.ai.impl.tools.draft.GroupCatalogues;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.generation.XsltGenerator;
import stroom.ai.impl.tools.indexing.FeedIndexes;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.data.shared.StreamTypeNames;
import stroom.data.store.api.Source;
import stroom.data.store.api.SourceUtil;
import stroom.data.store.api.Store;
import stroom.data.store.api.Target;
import stroom.data.store.api.TargetUtil;
import stroom.explorer.shared.ExplorerNode;
import stroom.mcp.impl.McpTestClient;
import stroom.meta.api.MetaProperties;
import stroom.meta.api.StandardHeaderArguments;
import stroom.security.api.SecurityContext;

import io.modelcontextprotocol.spec.McpSchema.ElicitFormRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// An aggregated feed walked through the REAL tools as an agent would, one walk per synthetic sample family under
/// `aggregated/` (made by aggregated-feeds-generator.py): PEGA's JSON wrapper around a message holding JSON, text or
/// SOAP (`sourcetype`); Azure's audit log, with no wrapper (`Workload`); and a collector's `LogFilePath`, matched by
/// patterns. Every source type group has a pipeline of its own.
///
/// Each walk's first build surveys the feed, confirms its source type field, profiles the source types and writes the
/// registry with a scope of one source type; classifies, drafts and builds that group from the draft (where its Events
/// go asked in a form), makes the group's pipeline, steps it clean, processes it, reviews coverage (every other
/// record passed over and summed from the group's own lines, the other source types parked, no kind missed), plans
/// the group's index and promotes. Its second build carries on, one source type group a build: a second group with a
/// pipeline and an index of its own (in the PEGA walk writing to an output feed of its own; in the Azure
/// walk of two source types, ExchangeOnline and MicrosoftTeams, its pipeline translating both and passing over the
/// rest); data arriving later holds a value no registry row matches, which neither pipeline warns of (counted with
/// the rest passed over); both pipelines process it, coverage is reviewed, and promotion leaves the registry beside
/// the feed with both groups translated, each by its own pipeline (the first group's by the new version of it the
/// second build processed with: a build processes only its own pipelines, and a promoted one is copied only as a new
/// version). In the Azure walk a third build changes the promoted first group alone (its scope naming the group, no
/// source type added), in a new version of its pipeline, promoted beside the old one, nothing asked.
///
/// A last walk translates an aggregated feed whole, as a normal source: its later data's source type value the
/// survey didn't see is logged once a stream, triaged benign, and reported by review_coverage. Translated whole after
/// an assessment put its registry beside it, a value no row matches in a kind the translation missed is added by
/// review_coverage to the build's registry as new, and is beside the feed after promotion.
@SuppressWarnings("unchecked")
class TestE2eAggregatedFeedWalks extends AbstractE2eTest {

    // The feed's Generator, as the user gives it in the chat: the draft has none of its own (no source_name), and a
    // save asks it (decided by the user 2026-12-12; this client shows no form for it).
    private static final Map<String, Object> GENERATOR_CHOSEN = Map.of("Generator", "Microsoft 365 audit");

    private static final String STROOM_FLAT = "Stroom flat convention";
    private static final int RECORDS = 1000;
    private static final int LATER_RECORDS = 300;
    private static final String OWN_FEED = "To an output feed of its own";
    private static final String PLACEMENT = "is new. It gets a pipeline of its own";
    // The form that asked whether a change to a promoted group went to its pipeline or a new version: never asked
    // now, a new version being the only way.
    private static final String PIPELINE_FORM = "runs in pipeline";
    // In a family's rules: common entries the agent adds to the draft's.
    private static final String COMMON_ADDED = "common_added";
    private static final String AZURE_FIRST_RULES = """
            {"common_added": [{"path": "EventSource/Device/Name", "value": "Microsoft 365"}],
             "events": [
              {"name": "logon", "when": [{"field": "Operation", "equals": "UserLoggedIn"}],
               "fields": [{"path": "EventDetail/TypeId", "value": "Logon"},
                          {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                          {"path": "EventDetail/Authenticate/User/Id", "field": "UserId"},
                          {"path": "EventDetail/Authenticate/Outcome/Success", "value": "true"}]},
              {"name": "logon_failed", "when": [{"field": "Operation", "equals": "UserLoginFailed"}],
               "fields": [{"path": "EventDetail/TypeId", "value": "LogonFailed"},
                          {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                          {"path": "EventDetail/Authenticate/User/Id", "field": "UserId"},
                          {"path": "EventDetail/Authenticate/Outcome/Success", "value": "false"}]},
              {"name": "other", "allow_unknown": "role and password changes, for a later build",
               "fields": [{"path": "EventDetail/TypeId", "field": "Operation"},
                          {"path": "EventDetail/Unknown/Data", "data_name": "user",
                           "field": "UserId"}]}]}""";

    @Inject
    private Store streamStore;
    @Inject
    private SecurityContext securityContext;

    @Test
    void pegasWrappedMessagesInTwoBuildsTheSecondGroupWithAnOutputFeedOfItsOwn() {
        walk(new Family("pega", "pega/pega-1.json", "pega/pega-2.json", "sourcetype", "PegaSecurityEvent",
                rules(TestE2eSourceTypeGroups.securityMapping()), List.of("PegaIntegration"),
                rules(TestE2eSourceTypeGroups.integrationMapping()), "PegaBatch", true, false));
    }

    @Test
    void azuresAuditLogByWorkloadAMessagingGroupOfTwoWorkloadsAndTheFirstGroupChangedThroughWorkingCopies() {
        walk(new Family("azure", "azure-audit/azure-audit-1.json", "azure-audit/azure-audit-2.json", "Workload",
                "AzureActiveDirectory", TestE2eSourceTypeGroups.jsonValue(AZURE_FIRST_RULES),
                List.of("ExchangeOnline", "MicrosoftTeams"),
                TestE2eSourceTypeGroups.jsonValue("""
                        {"events": [
                          {"name": "messaging", "allow_unknown": "mailbox and Teams activity, for a later build",
                           "fields": [{"path": "EventDetail/TypeId", "field": "Operation"},
                                      {"path": "EventDetail/Unknown/Data", "data_name": "user",
                                       "field": "UserId"}]}]}"""),
                "PowerBI", false, true));
    }

    @Test
    void collectorPathsByPatternInTwoBuildsBothGroupsIntoTheFeedsEvents() {
        walk(new Family("collector", "collector-paths/collector-paths-1.json",
                "collector-paths/collector-paths-2.json", "LogFilePath", "/var/log/secure",
                TestE2eSourceTypeGroups.jsonValue("""
                        {"extract": [{"field": "message",
                                      "regex": "sshd\\\\[\\\\d+\\\\]: (Accepted|Failed) password for \
                        (\\\\S+) from (\\\\S+) port",
                                      "names": ["result", "user", "client"]}],
                         "events": [
                          {"name": "logon", "when": [{"field": "result", "equals": "Accepted"}],
                           "fields": [{"path": "EventDetail/TypeId", "value": "Logon"},
                                      {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                                      {"path": "EventDetail/Authenticate/User/Id", "field": "user"},
                                      {"path": "EventDetail/Authenticate/Outcome/Success", "value": "true"}]},
                          {"name": "logon_failed", "when": [{"field": "result", "equals": "Failed"}],
                           "fields": [{"path": "EventDetail/TypeId", "value": "LogonFailed"},
                                      {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                                      {"path": "EventDetail/Authenticate/User/Id", "field": "user"},
                                      {"path": "EventDetail/Authenticate/Outcome/Success", "value": "false"}]},
                          {"name": "other", "allow_unknown": "other sshd lines, for a later build",
                           "fields": [{"path": "EventDetail/TypeId", "value": "sshd"},
                                      {"path": "EventDetail/Unknown/Data", "data_name": "message",
                                       "field": "message"}]}]}"""),
                List.of("^/var/log/mail/audit/"), TestE2eSourceTypeGroups.jsonValue("""
                        {"events": [
                          {"name": "audit", "allow_unknown": "mailbox administration, for a later build",
                           "fields": [{"path": "EventDetail/TypeId", "value": "mailaudit"},
                                      {"path": "EventDetail/Unknown/Data", "data_name": "message",
                                       "field": "message"}]}]}"""),
                "/srv/batch/job.log", false, false));
    }

    @Test
    void aFeedTranslatedWholeLogsASourceTypeItsSurveyDidNotSeeOnceAStream() {
        final String feed = "E2E-WALK-WHOLE";
        final String build = "walk-whole";
        final String text = TestE2eSourceTypeGroups.lines("azure-audit/azure-audit-1.json", RECORDS);
        createFeed("walk-whole-src", feed);
        final long stream = upload(feed, text);
        json("start_build", args("build", build, "feeds", List.of(feed)));
        // The user chooses to translate the feed whole, in no group (decided by the user, 2026-12-04): after the
        // census, every record of the sample is surveyed, no source type scope.
        final Map<String, Object> surveyed = json("survey_feed", args("feed", feed, "build", build, "whole_feed",
                true));
        assertThat(map(surveyed, "source_types")).as("the source type field confirmed: %s",
                surveyed.get("source_types")).containsEntry("field", "Workload");
        // A record whose values hold \u2028 (four of them) is one record, as Stroom reads it (seen in chat 176:
        // split there, every part failed and the survey read nothing).
        assertThat(text.lines().filter(line -> line.contains("\u2028")).count()).isEqualTo(4);
        assertThat(((Number) surveyed.get("records_read")).intValue()).isEqualTo(RECORDS);

        // Translated whole, as a normal source: no registry, no group. The values the survey saw are kept.
        final Map<String, Object> rules = new LinkedHashMap<>(TestE2eSourceTypeGroups.jsonValue(
                AZURE_FIRST_RULES));
        cataloguedAsSeeded(build, List.of(stream));
        final Map<String, Object> draft = agreed("draft_translation_mapping", args("stream_ids", List.of(stream),
                "build", build));
        final Map<String, Object> mapping = withSystem(withRules(map(draft, "mapping"), rules));
        final Map<String, Object> saved = agreed("build_translation_xslt", args("build", build, "feeds",
                List.of(feed), "name", feed + "-XSLT", "schema_version", VERSION, "stream_ids", List.of(stream),
                "mapping", mapping, "event_source_choices", GENERATOR_CHOSEN));
        dump("build_translation_xslt whole", saved);
        assertThat(saved).as("saved: %s", saved.get("problems")).containsEntry("ok", true).doesNotContainKey(
                "group");
        assertThat(String.valueOf(saved.get("seen_source_types"))).contains("Workload");
        final Map<String, Object> seen = map(keptMapping(uuidOf(saved)), "seen_source_types");
        assertThat(seen).containsEntry("field", "Workload");
        assertThat((List<String>) seen.get("values")).contains("SharePoint", "ExchangeOnline",
                "AzureActiveDirectory").doesNotContain("PowerBI");
        final String pipeline = uuidOf(agreed("create_pipeline", args("build", build, "name", feed + "-Events",
                "template_uuid", templateUuid("translation", "Event Data (JSON)"))));

        // The surveyed data: every value seen, nothing logged of them.
        assertThat(stepSample(pipeline, List.of(stream))).containsEntry("verdict", "clean");
        final Map<String, Object> first = list(processed(pipeline, List.of(stream)), "streams").getFirst();
        assertThat(streamText(ids(first, "errors").getFirst())).doesNotContain(XsltGenerator.UNSEEN_SOURCE_TYPE);
        // Every record an Event, those holding \u2028 and the JSON-escaped control characters (NUL, BEL, FF, ESC)
        // too.
        assertThat(TestE2eSourceTypeGroups.count(streamText(ids(first, "events").getFirst()), "<Event>"))
                .isEqualTo(RECORDS);

        // Later data carries a source the survey never met: logged once a stream however many records, benign.
        final long later = send(feed, withNewSourceType(TestE2eSourceTypeGroups.lines(
                "azure-audit/azure-audit-2.json", LATER_RECORDS), "Workload", "PowerBI"));
        final long laterAgain = send(feed, withNewSourceType(TestE2eSourceTypeGroups.slice(
                "azure-audit/azure-audit-2.json", LATER_RECORDS, LATER_RECORDS), "Workload", "PowerBI"));
        final Map<String, Object> stepped = stepSample(pipeline, List.of(later));
        assertThat(stepped).as("stepped clean: %s", stepped).containsEntry("verdict", "clean");
        final Map<String, Object> done = process(pipeline, List.of(later, laterAgain));
        final String line = XsltGenerator.UNSEEN_SOURCE_TYPE + "PowerBI" + XsltGenerator.UNSEEN_SOURCE_TYPE_IN
                            + "Workload" + XsltGenerator.UNSEEN_SOURCE_TYPE_END;
        for (final Map<String, Object> each : list(done, "streams")) {
            final String logged = streamText(ids(each, "errors").getFirst());
            assertThat(TestE2eSourceTypeGroups.count(logged, line)).as("once a stream: %s", logged).isEqualTo(1);
            // Its records translated by the rules as any other.
            assertThat(TestE2eSourceTypeGroups.count(streamText(ids(each, "events").getFirst()), "<Event>"))
                    .isEqualTo(LATER_RECORDS);
        }
        assertThat(list(done, "look_into")).filteredOn(entry -> String.valueOf(entry.get("message")).contains(
                "New source type 'PowerBI'")).isNotEmpty().allSatisfy(entry -> assertThat(entry)
                .containsEntry("class", "benign"));
        assertThat(list(done, "problems")).isEmpty();

        // review_coverage reports it, for the user to survey the feed again; no registry is written.
        final Map<String, Object> review = json("review_coverage", args("pipeline_uuid", pipeline, "follow_on",
                false));
        dump("review_coverage whole", review);
        final Map<String, Object> sourceTypes = map(review, "source_types");
        assertThat(map(map(sourceTypes, "unseen_source_types"), "PowerBI")).containsEntry("raw_streams",
                List.of(later, laterAgain));
        assertThat(sourceTypes).doesNotContainKeys("new_source_types", "group", "processing");
        assertThat(String.valueOf(review.get("tell_user"))).contains("PowerBI", "surveys the feed again");
    }

    @Test
    void aValueNoRowMatchesInAMissedKindIsAddedToTheRegistryAsNewAndGoesBesideTheFeed() {
        // A feed assessed (its registry beside it, every source type parked), then translated whole: review_coverage
        // meets a value no registry row matches in a kind the translation missed, and adds it to the build's
        // registry as new, through a working copy written back beside the feed at promotion. (A source type group's
        // pipeline passes such records over, counted, and adds nothing: see the walks.)
        final String feed = "E2E-WALK-NEWROW";
        final String folder = "E2E Feeds/WalkNewRow";
        final String text = TestE2eSourceTypeGroups.lines("azure-audit/azure-audit-1.json", RECORDS);
        createFeed("walk-newrow-src", feed);
        final long stream = upload(feed, text);
        promote("walk-newrow-src", Map.of("Feed", folder));
        json("start_onboarding", args("source_name", "Azure audit", "build", "walk-newrow-assess", "kind",
                "assessment", "feed", feed));
        json("survey_feed", args("feed", feed, "build", "walk-newrow-assess"));
        json("record_source_types", args("build", "walk-newrow-assess", "feed", feed));
        promote("walk-newrow-assess", Map.of());
        final List<ExplorerNode> assessed = documentsIn("System/" + folder, "Documentation",
                SourceTypeRegistry.docName(feed));
        assertThat(assessed).hasSize(1);
        final String registryUuid = assessed.getFirst().getUuid();
        assertThat(rows(SourceTypeRegistry.read(documentation(registryUuid)))).doesNotContainKey("PowerBI");

        // Translated whole, with a catch-all keeping the rest as Unknown.
        final String build = "walk-newrow";
        json("start_build", args("build", build, "feeds", List.of(feed)));
        json("survey_feed", args("feed", feed, "build", build, "whole_feed", true));
        final Map<String, Object> rules = new LinkedHashMap<>(TestE2eSourceTypeGroups.jsonValue(
                AZURE_FIRST_RULES));
        cataloguedAsSeeded(build, List.of(stream));
        final Map<String, Object> draft = agreed("draft_translation_mapping", args("stream_ids", List.of(stream),
                "build", build));
        final Map<String, Object> saved = agreed("build_translation_xslt", args("build", build, "feeds",
                List.of(feed), "name", feed + "-XSLT", "schema_version", VERSION, "stream_ids", List.of(stream),
                "mapping", withSystem(withRules(map(draft, "mapping"), rules)), "event_source_choices",
                GENERATOR_CHOSEN));
        dump("build_translation_xslt newrow", saved);
        assertThat(saved).as("saved: %s", saved.get("problems")).containsEntry("ok", true).doesNotContainKey(
                "group");
        final String pipeline = uuidOf(agreed("create_pipeline", args("build", build, "name", feed + "-Events",
                "template_uuid", templateUuid("translation", "Event Data (JSON)"))));

        // Later data carries a source the registry lacks, its records of an operation no other source has: a
        // kind of its own, kept as Unknown by the catch-all, so missed.
        final long later = send(feed, withNewSourceType(withNewSourceType(TestE2eSourceTypeGroups.lines(
                "azure-audit/azure-audit-2.json", LATER_RECORDS), "Workload", "PowerBI"), "Operation",
                "ViewReport"));
        final Map<String, Object> stepped = stepSample(pipeline, List.of(stream));
        assertThat(stepped).as("stepped clean: %s", stepped).containsEntry("verdict", "clean");
        process(pipeline, List.of(stream, later));
        final Map<String, Object> review = json("review_coverage", args("pipeline_uuid", pipeline, "follow_on",
                false));
        dump("review_coverage newrow", review);
        final Map<String, Object> sourceTypes = map(review, "source_types");
        assertThat(strings(sourceTypes, "new_source_types")).containsExactly("PowerBI");
        final String added = String.valueOf(sourceTypes.get("registry"));
        assertThat(added).contains("added to the registry", "working copy");

        // In the build's working copy of the registry, as new; the one beside the feed unchanged until promotion.
        final String copy = added.substring(added.indexOf('(') + 1, added.indexOf(')'));
        assertThat(copy).isNotEqualTo(registryUuid);
        assertThat(folderOf(copy)).contains(build);
        assertThat(rows(SourceTypeRegistry.read(documentation(copy))).get("PowerBI"))
                .containsEntry("status", SourceTypeRegistry.NEW).containsEntry("value", "PowerBI");
        assertThat(rows(SourceTypeRegistry.read(documentation(registryUuid)))).doesNotContainKey("PowerBI");
        // Asked again, the value is the registry's: not added twice.
        final Map<String, Object> again = json("review_coverage", args("pipeline_uuid", pipeline, "follow_on",
                false));
        assertThat(map(again, "source_types")).doesNotContainKey("new_source_types");

        // Promoted: beside the feed, the value is a new source type, for a later build to place.
        promote(build, Map.of("Pipeline", folder, "XSLT", folder, "Documentation", folder));
        final Map<String, Map<String, Object>> rows = rows(SourceTypeRegistry.read(documentation(registryUuid)));
        assertThat(rows.get("PowerBI")).containsEntry("status", SourceTypeRegistry.NEW);
        assertThat(map(rows.get("PowerBI"), "decided")).containsEntry("by", "review_coverage");
        assertThat(rows.get("AzureActiveDirectory")).containsEntry("status", SourceTypeRegistry.PARKED);
    }

    @Test
    void aNominatedSourceTypeTheSurveyHasntMetIsFoundInTheNewestStreamsThatHoldIt() {
        // Asked for by the user: a source type they named, not in the streams surveyed, had no way to be found.
        final String feed = "E2E-WALK-FIND";
        final String build = "walk-find";
        createFeed("walk-find-src", feed);
        upload(feed, TestE2eSourceTypeGroups.lines("azure-audit/azure-audit-1.json", RECORDS));
        json("start_build", args("build", build, "feeds", List.of(feed)));
        json("survey_feed", args("feed", feed, "build", build));
        final Map<String, Object> written = nominated(build, feed, "PowerBI", List.of(), "Directory");
        assertThat(strings(written, "unseen_source_types")).containsExactly("PowerBI");
        assertThat(String.valueOf(written.get("hint"))).contains("stream_ids=[<id>] find='<name>'",
                "survey_feed feed='" + feed + "' build='" + build + "' find='<name>'");

        // Data holding it arrives later; the newest stream holds none of it.
        final String later = TestE2eSourceTypeGroups.lines("azure-audit/azure-audit-2.json", LATER_RECORDS);
        final long older = send(feed, withNewSourceType(later, "Workload", "PowerBI"));
        final long holding = send(feed, withNewSourceType(later, "Workload", "PowerBI"));
        final long newest = send(feed, later);

        final Map<String, Object> found = json("survey_feed", args("feed", feed, "build", build, "find",
                "PowerBI"));
        dump("survey_feed find", found);
        final Map<String, Object> search = map(found, "find");
        // Newest first, stopping at the first stream that held it: the older one isn't read.
        assertThat(search).containsEntry("found", true);
        assertThat(number(search.get("records_found"))).isEqualTo(LATER_RECORDS / 5);
        assertThat(ids(found, "streams_read")).containsExactly(newest, holding).doesNotContain(older);
        assertThat(list(search, "streams_holding")).singleElement().satisfies(stream -> {
            assertThat(number(stream.get("stream"))).isEqualTo(holding);
            assertThat(number(stream.get("records"))).isEqualTo(LATER_RECORDS / 5);
            assertThat(stream).containsKey("created");
        });
        assertThat(number(map(search, "profile").get("records_read"))).isEqualTo(LATER_RECORDS / 5);
        assertThat(String.valueOf(found.get("hint"))).startsWith("Found " + LATER_RECORDS / 5 + " record(s) of "
                                                                 + "source type 'PowerBI' in stream(s) [" + holding
                                                                 + "]");

        // The stream the user names, holding none: said plainly, with the values it holds.
        final Map<String, Object> none = json("survey_feed", args("feed", feed, "build", build, "find", "PowerBI",
                "stream_ids", List.of(newest)));
        assertThat(map(none, "find")).containsEntry("found", false).containsKey("values_held");
        assertThat(String.valueOf(none.get("hint"))).contains("hold no record of source type 'PowerBI'");
    }

    @Test
    void aNominatedSourceTypeInAGroupBeforeItIsSeenIsCaughtByTheGroupsCatchAllWhenItArrives() {
        final String feed = "E2E-WALK-UNSEEN";
        final String build = "walk-unseen";
        final String group = "Directory and reports";
        final String text = TestE2eSourceTypeGroups.lines("azure-audit/azure-audit-1.json", RECORDS);
        createFeed("walk-unseen-src", feed);
        final long stream = upload(feed, text);
        json("start_build", args("build", build, "feeds", List.of(feed)));
        json("survey_feed", args("feed", feed, "build", build));
        final Map<String, Object> written = nominated(build, feed, "PowerBI", List.of("AzureActiveDirectory",
                "PowerBI"), group);
        assertThat(strings(written, "scope")).containsExactly("AzureActiveDirectory", "PowerBI");
        assertThat(strings(written, "unseen_source_types")).containsExactly("PowerBI");
        json("survey_feed", args("feed", feed, "build", build));

        // The group's rules end in a hand-written catch-all writing a real event: flagged catch_all (never inferred
        // from a rule with no conditions), so its records are logged as caught by it.
        final Map<String, Object> rules = TestE2eSourceTypeGroups.jsonValue("""
                {"common_added": [{"path": "EventSource/Device/Name", "value": "Microsoft 365"}],
                 "events": [
                  {"name": "logon_failed", "when": [{"field": "Operation", "equals": "UserLoginFailed"}],
                   "fields": [{"path": "EventDetail/TypeId", "value": "LogonFailed"},
                              {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                              {"path": "EventDetail/Authenticate/User/Id", "field": "UserId"},
                              {"path": "EventDetail/Authenticate/Outcome/Success", "value": "false"}]},
                  {"name": "logon", "catch_all": true,
                   "fields": [{"path": "EventDetail/TypeId", "field": "Operation"},
                              {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                              {"path": "EventDetail/Authenticate/User/Id", "field": "UserId"},
                              {"path": "EventDetail/Authenticate/Outcome/Success", "value": "true"}]}]}""");
        cataloguedAsSeeded(build, List.of(stream));
        group(build, feed, group, List.of("AzureActiveDirectory", "PowerBI"), rules, stream, Map.of("System/Name",
                "Microsoft 365", "System/Environment", "Prod", "Generator", "Microsoft 365 audit"));
        final String pipeline = uuidOf(agreed("create_pipeline", args("build", build, "group", group,
                "template_uuid", templateUuid("translation", "Event Data (JSON)"))));
        events(pipeline, List.of(stream));

        // Its records arrive: the group's, not passed over; the catch-all takes them and says so.
        final long reports = send(feed, withSourceType(withSourceType(TestE2eSourceTypeGroups.lines(
                "azure-audit/azure-audit-2.json", LATER_RECORDS), "Workload", "PowerBI", 1), "Operation",
                "ViewReport", 1));
        final Map<String, Object> done = process(pipeline, List.of(reports));
        dump("process unseen", done);
        final Map<String, Object> processedStream = list(done, "streams").getFirst();
        final String logged = streamText(ids(processedStream, "errors").getFirst());
        assertThat(logged).contains(XsltGenerator.CAUGHT.replace("{rule}", "logon"), "ViewReport");
        // Nothing logged of records passed over (none here: they are the group's).
        assertThat(TestE2eSourceTypeGroups.passedOver(logged)).isZero();
        assertThat(TestE2eSourceTypeGroups.count(streamText(ids(processedStream, "events").getFirst()), "<Event>"))
                .isEqualTo(LATER_RECORDS);
    }

    // record_source_types with a row the user names that the survey hasn't met: the table shown with it, then the
    // group chosen (these source types, by this name).
    private Map<String, Object> nominated(final String build,
                                          final String feed,
                                          final String row,
                                          final List<String> scope,
                                          final String group) {
        final Map<String, Object> shown = json("record_source_types", args("build", build, "feed", feed));
        final List<String> rows = new ArrayList<>(strings(shown, "rows"));
        rows.add(row + " = " + row);
        final Map<String, Object> withRow = json("record_source_types", args("build", build, "feed", feed, "rows",
                rows));
        assertThat(withRow).containsEntry("status", "needs_review");
        assertThat(String.valueOf(withRow.get("table"))).contains(row);
        client.answeringWith(answering(scope.isEmpty()
                ? List.of(rowName(withRow, "AzureActiveDirectory"))
                : scope, null));
        final Map<String, Object> written = json("record_source_types", args("build", build, "feed", feed, "reviewed",
                withRow.get("review_id"), "rows", withRow.get("rows"), "group", group));
        dump("record_source_types " + build, written);
        assertThat(written).as("written: %s", written).containsKey("registry");
        return written;
    }

    // --- the walk ---

    private void walk(final Family family) {
        final String tag = family.name().toUpperCase(Locale.ROOT);
        final String feed = "E2E-WALK-" + tag;
        final String folder = "E2E Feeds/Walk" + tag;
        final String index = "e2e-walk-" + family.name();
        final String firstName = tag + " first";
        final String secondName = tag + " second";
        final String template = templateUuid("translation", "Event Data (JSON)");
        final String text = TestE2eSourceTypeGroups.lines(family.file(), RECORDS);
        createFeed("walk-src-" + family.name(), feed);
        final long stream = upload(feed, text);
        promote("walk-src-" + family.name(), Map.of("Feed", folder));

        // --- The first build: the source types step, one group, its pipeline, processing, coverage, index. ---
        final String first = "walk-" + family.name() + "-1";
        json("start_build", args("build", first, "feeds", List.of(feed)));
        final Map<String, Object> surveyed = json("survey_feed", args("feed", feed, "build", first));
        assertThat(map(surveyed, "source_types")).as("the source type field found: %s", surveyed.get("source_types"))
                .containsEntry("field", family.field());
        // The source type census first (decided by the user, 2026-12-04): the whole sample's values, no shapes yet.
        assertThat(map(surveyed, "census")).containsEntry("complete", true);
        assertThat(surveyed).doesNotContainKey("shapes");
        final Map<String, Object> shown = json("record_source_types", args("build", first, "feed", feed));
        assertThat(shown).containsEntry("status", "needs_review");
        final String firstType = rowName(shown, family.firstGroup());
        client.answeringWith(answering(List.of(firstType), null));
        final Map<String, Object> written = json("record_source_types", args("build", first, "feed", feed, "reviewed",
                shown.get("review_id"), "rows", shown.get("rows"), "group", firstName));
        assertThat(strings(written, "scope")).containsExactly(firstType);
        assertThat(written).containsEntry("group", firstName);
        // Then the survey of the group: each shape says the source types its records are of (seen in chat 177: a
        // group's translation checked with another source type's value).
        final Map<String, Object> groupSurveyed = json("survey_feed", args("feed", feed, "build", first));
        assertThat(list(groupSurveyed, "shapes")).isNotEmpty()
                .allSatisfy(shape -> assertThat(shape).containsKey("source_types"));

        cataloguedAsSeeded(first, List.of(stream), userField(family.firstRules()));
        final int placedBefore = client.forms().size();
        final Saved firstSaved = group(first, feed, firstName, List.of(firstType), family.firstRules(), stream,
                firstEventSource(family, tag));
        assertThat(formsSince(placedBefore)).anySatisfy(form -> assertThat(form.message())
                .contains("'" + firstName + "'", PLACEMENT));
        // Its default name, with V1.0 (decided by the user, 2026-11-17).
        final String firstPipelineName = feed + " " + firstName + " V1.0";
        assertThat(map(firstSaved.group(), "pipeline")).containsEntry("name", firstPipelineName);
        final Map<String, Object> made = agreed("create_pipeline", args("build", first, "group", firstName,
                "template_uuid", template));
        assertThat(made).containsEntry("name", firstPipelineName);
        assertThat(strings(made, "source_types")).containsExactly(firstType);
        final String firstPipeline = uuidOf(made);
        final List<Long> firstEvents = events(firstPipeline, List.of(stream));

        // Coverage: every other record passed over, told from the raw stream by the registry; no kind missed.
        final Map<String, Object> firstReview = json("review_coverage", args("pipeline_uuid", firstPipeline,
                "follow_on", false));
        dump("review_coverage " + first, firstReview);
        final Map<String, Object> firstTypes = map(firstReview, "source_types");
        assertThat(firstTypes).containsEntry("group", firstName).doesNotContainKeys("other_groups",
                "new_source_types", "unseen_source_types");
        assertThat(passedOver(firstTypes)).isEqualTo(RECORDS - records(text, family, List.of(firstType), written));
        assertThat(String.valueOf(firstReview.get("tell_user"))).contains("Judged against source type group '"
                                                                          + firstName + "'", "passed over");
        assertThat(firstReview).doesNotContainKey("passed_over");
        noKindMissed(firstReview, List.of(firstType));
        // The other source types parked, for later builds.
        final Map<String, Map<String, Object>> firstRows = rows(registryInBuild(firstSaved));
        firstRows.forEach((name, row) -> assertThat(row).as(name).containsEntry("status", name.equals(firstType)
                ? SourceTypeRegistry.TRANSLATED
                : SourceTypeRegistry.PARKED));

        // The feed's index, its backend and naming chosen with the user.
        client.answeringWith(choosing(STROOM_FLAT));
        json("get_field_conventions", args());
        client.answeringWith(McpTestClient::agree);
        final Map<String, Object> firstPlan = map(drafted(index, firstEvents), "plan");
        agreed("create_index_doc", args("build", first, "backend", "lucene", "name", index, "time_field",
                firstPlan.get("time_field")));
        json("save_xslt", args("build", first, "name", index + "-XSLT", "index_plan", firstPlan));
        promote(first, Map.of("Pipeline", folder, "XSLT", folder, "Index", folder, "Documentation", folder));
        // The group's documents in a folder of its own beside the feed (asked for by the user).
        assertThat(folderOf(firstPipeline)).startsWith("System/" + folder + "/" + firstName);
        // The registry beside the feed; the survey doc stays in the build, nobody asked where it goes (decided
        // 2026-11-13).
        assertThat(documentsIn("System/" + folder, "Documentation", SourceTypeRegistry.docName(feed))).hasSize(1);
        assertThat(documentsIn("System/" + folder, "Documentation", feed + " - Survey")).isEmpty();
        assertThat(documentsIn("System/MCP Workspace/" + first, "Documentation", feed + " - Survey")).hasSize(1);
        assertThat(formMessages()).noneMatch(message -> message.contains("survey doc")
                                                  || message.contains("survey's findings"));
        // The feed's one source notes doc beside it, holding the first group's catalogue.
        final Map<String, Object> firstNotes = notesBesideFeed(folder, feed);
        final List<String> firstTypeIds = typeIds(firstNotes, firstName);
        assertThat(firstTypeIds).isNotEmpty();

        // --- The second build: another group, of one or more source types, with its own pipeline. ---
        final String second = "walk-" + family.name() + "-2";
        json("start_build", args("build", second, "feeds", List.of(feed)));
        json("survey_feed", args("feed", feed, "build", second));
        final Map<String, Object> shownAgain = json("record_source_types", args("build", second, "feed", feed));
        final List<String> secondTypes = family.secondGroups().stream()
                .map(value -> rowName(shownAgain, value))
                .toList();
        client.answeringWith(answering(secondTypes, family.secondOwnFeed()
                ? secondName
                : null));
        final Map<String, Object> secondScoped = json("record_source_types", args("build", second, "feed", feed,
                "reviewed", shownAgain.get("review_id"), "rows", shownAgain.get("rows"), "group", secondName));
        assertThat(strings(secondScoped, "scope")).containsExactlyElementsOf(secondTypes);
        json("survey_feed", args("feed", feed, "build", second));
        // The second group's build starts with a catalogue of its own, empty: the first group's event types (whose
        // conditions read the first group's records) are not its own (seen in the PEGA walk, 2026-12-03). The
        // feed's notes are carried in, the shared notes and the first group's catalogue as promoted.
        final Map<String, Object> secondListed = json("catalogue_event_types", args("build", second, "stream_ids",
                List.of(stream)));
        assertThat(list(map(secondListed, "catalogue"), "event_types")).isEmpty();
        assertThat(String.valueOf(secondListed.get("carried"))).contains("source type group '" + secondName
                                                                         + "' starts with a catalogue of its own");
        final Map<String, Object> carried = SourceNotes.readNotes(documentation(documentsIn(
                "System/MCP Workspace/" + second, "Documentation", feed + " - Source notes").getFirst().getUuid()));
        assertThat(typeIds(carried, firstName)).containsExactlyElementsOf(firstTypeIds);
        assertThat(typeIds(carried, secondName)).isEmpty();
        assertThat(carried.get("summary")).isEqualTo(firstNotes.get("summary"));
        assertThat(carried.get(FieldPlacements.KEY)).isEqualTo(firstNotes.get(FieldPlacements.KEY));
        cataloguedAsSeeded(second, List.of(stream), userField(family.secondRules()));
        final int formsBefore = client.forms().size();
        final Saved secondSaved = group(second, feed, secondName, secondTypes, family.secondRules(), stream, null);
        assertThat(formsSince(formsBefore)).anySatisfy(form -> assertThat(form.message())
                .contains("'" + secondName + "'", PLACEMENT));
        final String outputFeed = feed + "-SECOND-EVENTS";
        if (family.secondOwnFeed()) {
            assertThat(secondSaved.group()).containsEntry("output_feed", "");
            agreed("create_feed", args("build", second, "name", outputFeed, "stream_type", "Events", "group",
                    secondName));
        } else {
            assertThat(secondSaved.group()).doesNotContainKey("output_feed");
        }
        final Map<String, Object> secondMade = agreed("create_pipeline", args("build", second, "group", secondName,
                "template_uuid", template));
        assertThat(strings(secondMade, "source_types")).containsExactlyElementsOf(secondTypes);
        final String secondPipeline = uuidOf(secondMade);
        // One source type group a build: the first group isn't this build's to change.
        assertThat(refusal("build_translation_xslt", args("build", second, "feeds", List.of(feed), "group",
                firstName, "source_types", List.of(firstType), "schema_version", VERSION, "stream_ids",
                List.of(stream), "mapping", firstSaved.mapping()))).contains("one source type group a build",
                "'" + secondName + "'");
        if (secondTypes.size() > 1) {
            // A group of several source types: its one pipeline translates a record of each.
            final List<String> lines = text.lines().toList();
            for (final String value : family.secondGroups()) {
                final int at = TestE2eSourceTypeGroups.indexOf(lines, "\"" + family.field() + "\": \"" + value
                                                                      + "\"", null);
                assertThat(children(parse(translationOutput(secondPipeline, stream, at)).getDocumentElement(),
                        "Event")).as("a record of %s", value).hasSize(1);
            }
        }
        // Processing in the build runs the build's pipelines: the first group's production pipeline through a new
        // version of it (a promoted pipeline is copied only as a new version, decided by the user 2026-11-17), which
        // the first group's rows move to.
        final Map<String, Object> firstCopied = agreed("copy_pipeline", args("build", second, "source_uuid",
                firstPipeline, "new_name", firstPipelineName));
        dump("copy_pipeline " + second, firstCopied);
        assertThat(firstCopied).doesNotContainKey("working_copy");
        assertThat(strings(firstCopied, "source_types")).containsExactly(firstType);
        final String firstRunning = uuidOf(firstCopied);
        final String firstRunningName = (String) firstCopied.get("name");
        assertThat(firstRunningName).isNotEqualTo(firstPipelineName);

        // Data arrives with a value no registry row matches: neither pipeline warns of it, both count it passed
        // over.
        final String later = withNewSourceType(TestE2eSourceTypeGroups.lines(family.laterFile(), LATER_RECORDS),
                family.field(), family.newValue());
        final long laterStream = send(feed, later);
        final Map<String, Long> passed = new LinkedHashMap<>();
        passed.put(firstRunning, RECORDS - records(text, family, List.of(firstType), written)
                                 + LATER_RECORDS - records(later, family, List.of(firstType), written));
        passed.put(secondPipeline, RECORDS - records(text, family, secondTypes, written)
                                   + LATER_RECORDS - records(later, family, secondTypes, written));
        for (final String pipeline : passed.keySet()) {
            final Map<String, Object> stepped = stepSample(pipeline, List.of(laterStream));
            assertThat(stepped).as("stepped clean: %s", stepped).containsEntry("verdict", "clean");
            // The other source types' records are counted apart, by source type, never as records with errors
            // (seen in chat 177: 304 of 500 "with errors", 238 of them only passed over).
            final List<String> own = pipeline.equals(secondPipeline)
                    ? secondTypes
                    : List.of(firstType);
            assertThat(((Number) stepped.get("records_passed_over")).longValue()).as("passed over: %s", stepped)
                    .isPositive();
            assertThat(map(stepped, "passed_over_by_source_type")).doesNotContainKeys(own.toArray(String[]::new));
            assertThat(String.valueOf(stepped.get("groups"))).doesNotContain(XsltGenerator.PASSED_OVER_END);
            final Map<String, Object> done = processed(pipeline, List.of(stream, laterStream));
            for (final Map<String, Object> each : list(done, "streams")) {
                final List<Long> errors = ids(each, "errors");
                final String logged = errors.isEmpty()
                        ? ""
                        : streamText(errors.getFirst());
                assertThat(logged.lines().filter(line -> line.contains(family.newValue()))).as(pipeline).isEmpty();
                assertThat(logged.lines().filter(line -> line.contains("WARN") && line.contains("source type")))
                        .isEmpty();
                // Nothing logged of the records passed over (a line a document made Stroom write an Error stream
                // for every raw stream each group processed): review_coverage tells them from the raw streams.
                assertThat(TestE2eSourceTypeGroups.passedOver(logged)).as("passed over in %s", each.get("input"))
                        .isZero();
            }
        }
        if (family.secondOwnFeed()) {
            assertThat(streamIdsOf(outputFeed)).isNotEmpty();
        }

        // Coverage of each pipeline: its group's own, the other's source type left to it, nothing new.
        final Map<String, Object> secondReview = json("review_coverage", args("pipeline_uuid", secondPipeline,
                "follow_on", false));
        dump("review_coverage " + second, secondReview);
        final Map<String, Object> secondReviewed = map(secondReview, "source_types");
        assertThat(secondReviewed).containsEntry("group", secondName).doesNotContainKeys("new_source_types",
                "unseen_source_types");
        assertThat(passedOver(secondReviewed)).isEqualTo(passed.get(secondPipeline));
        noKindMissed(secondReview, secondTypes);
        final Map<String, Object> firstAgain = json("review_coverage", args("pipeline_uuid", firstRunning,
                "follow_on", false));
        assertThat(map(firstAgain, "source_types")).containsEntry("group", firstName);
        assertThat(passedOver(map(firstAgain, "source_types"))).isEqualTo(passed.get(firstRunning));
        noKindMissed(firstAgain, List.of(firstType));

        // The index: one of the group's own, wherever its Events go (decided 2026-11-14), named like the first's
        // with the group in it; the backend and naming inherited.
        final Map<String, Object> inherited = json("get_field_conventions", args());
        assertThat(inherited).containsEntry("status", "chosen");
        final String secondIndex = FeedIndexes.groupIndexName(index, List.of(firstName), secondName);
        assertThat(String.valueOf(inherited.get("index_name"))).contains("index_name=" + secondIndex);
        final List<Long> secondEvents = eventsWritten(secondPipeline, List.of(stream));
        final Map<String, Object> secondDraft = drafted(secondIndex, secondEvents);
        assertThat(map(secondDraft, "feed_index")).containsEntry("output_feed", family.secondOwnFeed()
                ? outputFeed
                : feed).containsEntry("group", secondName);
        assertThat((List<String>) map(secondDraft, "feed_index").get("groups")).containsExactly(secondName);
        json("save_xslt", args("build", second, "name", secondIndex + "-XSLT", "index_plan", map(secondDraft,
                "plan")));
        promote(second, Map.of("Pipeline", folder, "XSLT", folder, "Documentation", folder));

        // Beside the feed: both groups translated, each by its own pipeline; the value no row matches not added.
        final Map<String, Object> registry = SourceTypeRegistry.read(documentation(documentsIn("System/" + folder,
                "Documentation", SourceTypeRegistry.docName(feed)).getFirst().getUuid()));
        final Map<String, Map<String, Object>> rows = rows(registry);
        assertThat(rows.get(firstType)).containsEntry("status", SourceTypeRegistry.TRANSLATED)
                .containsEntry("group", firstName);
        assertThat(map(rows.get(firstType), "pipeline")).containsEntry("uuid", firstRunning)
                .containsEntry("name", firstRunningName);
        for (final String secondType : secondTypes) {
            assertThat(rows.get(secondType)).containsEntry("status", SourceTypeRegistry.TRANSLATED)
                    .containsEntry("group", secondName);
            assertThat(map(rows.get(secondType), "pipeline")).containsEntry("uuid", secondPipeline);
            if (family.secondOwnFeed()) {
                assertThat(rows.get(secondType)).containsEntry("output_feed", outputFeed);
            }
        }
        assertThat(rows).doesNotContainKey(family.newValue());
        // The feed's notes: the second group's catalogue added beside the first's, which is as it was.
        final Map<String, Object> bothNotes = notesBesideFeed(folder, feed);
        assertThat(typeIds(bothNotes, firstName)).containsExactlyElementsOf(firstTypeIds);
        // The second group's own catalogue (in the Azure and collector walks no event type, every record its
        // catch-all's), confirmed.
        assertThat(SourceNotes.catalogue(GroupCatalogues.view(bothNotes, secondName))).isNotNull()
                .satisfies(catalogue -> assertThat(catalogue.catchAll().confirmed()).isTrue());
        // An index each: the first group's and the second's, wherever their Events go.
        assertThat(FeedIndexes.groupsOf(FeedIndexes.indexNamed(registry, index))).containsExactly(firstName);
        assertThat(FeedIndexes.groupsOf(FeedIndexes.indexNamed(registry, secondIndex))).containsExactly(secondName);
        // Each group's pipeline in its own group's folder beside the feed.
        assertThat(folderOf(secondPipeline)).startsWith("System/" + folder + "/" + secondName)
                .isNotEqualTo(folderOf(firstPipeline));
        // The first group's new version beside its old one, which is left as it was.
        assertThat(folderOf(firstRunning)).startsWith("System/" + folder + "/" + firstName)
                .isNotEqualTo(folderOf(firstPipeline));
        assertThat(jsonOf(registry)).doesNotContain(firstPipeline);
        if (family.changesFirst()) {
            changeFirst(family, feed, folder, firstName, firstType, firstSaved, firstRunning, stream, laterStream,
                    later);
        }
    }

    // A third build that changes the promoted first group alone: its scope names the group, no source type added; the
    // change goes to a new version of the group's pipeline, nothing asked, promoted beside the current one.
    private void changeFirst(final Family family,
                             final String feed,
                             final String folder,
                             final String firstName,
                             final String firstType,
                             final Saved firstSaved,
                             final String current,
                             final long stream,
                             final long laterStream,
                             final String later) {
        final String third = "walk-" + family.name() + "-3";
        json("start_build", args("build", third, "feeds", List.of(feed)));
        final Map<String, Object> thirdSurvey = json("survey_feed", args("feed", feed, "build", third));
        // The field the registry beside the feed says, not chosen again from the newest stream's head.
        assertThat(map(thirdSurvey, "source_types")).containsEntry("field", family.field())
                .containsEntry("by", "registry");
        final Map<String, Object> shown = json("record_source_types", args("build", third, "feed", feed));
        client.answeringWith(answering(List.of(), null));
        final Map<String, Object> scoped = json("record_source_types", args("build", third, "feed", feed,
                "reviewed", shown.get("review_id"), "rows", shown.get("rows"), "group", firstName));
        assertThat(scoped).containsEntry("group", firstName).containsKey("joins");
        assertThat(strings(scoped, "scope")).containsExactly(firstType);
        json("survey_feed", args("feed", feed, "build", third));
        // The group's pipeline copied first, before the group is saved (seen in eval case 61: the agent copied it
        // before build_translation_xslt): a new version, whatever the order, its names the only thing the user is
        // asked; build_translation_xslt then changes the new version's XSLT, asking nothing.
        assertThat(refusal("copy_pipeline", args("build", third, "source_uuid", current, "new_name",
                feed + " " + firstName, "working_copy", true))).contains("never a working copy",
                "Nothing was copied");
        final int changeBefore = client.forms().size();
        // The version where the original has it (' V1.1' to ' V1.2'), as copy_pipeline requires since 9b0721a5a7.
        final Map<String, Object> copied = agreed("copy_pipeline", args("build", third, "source_uuid",
                current, "new_name", feed + " " + firstName + " V1.2"));
        assertThat(copied).doesNotContainKey("working_copy");
        assertThat(strings(copied, "source_types")).containsExactly(firstType);
        final String running = uuidOf(copied);
        final String currentXslt = uuidOf(map(rows(registryBeside(folder, feed)).get(firstType), "group_xslt"));
        final String currentCode = readXslt(currentXslt).getData();
        surveyAndCatalogue(third);
        // The group and its source types are the scope's: none given.
        final Map<String, Object> changed = agreed("build_translation_xslt", args("build", third, "feeds",
                List.of(feed), "schema_version", VERSION, "stream_ids", List.of(stream), "mapping",
                TestE2eSourceTypeGroups.jsonValue(jsonOf(firstSaved.mapping()).replace("\"LogonFailed\"",
                        "\"LogonFailedV2\""))));
        assertThat(changed).as("changed: %s", changed.get("problems")).containsEntry("ok", true);
        assertThat(map(changed, "group")).containsEntry("name", firstName);
        assertThat(formsSince(changeBefore)).noneSatisfy(form -> assertThat(form.message())
                .contains(PIPELINE_FORM));
        final String original = uuidOf(map(firstSaved.group(), "xslt"));
        final String copy = uuidOf(map(map(changed, "group"), "xslt"));
        assertThat(copy).isNotIn(original, currentXslt);
        assertThat(String.valueOf(copied.get("copied_documents"))).contains(copy);
        assertThat(readXslt(copy).getData()).contains("LogonFailedV2");
        final int failedAt = TestE2eSourceTypeGroups.indexOf(later.lines().toList(), "\"UserLoginFailed\"", null);
        assertThat(translationOutput(running, laterStream, failedAt)).contains("LogonFailedV2");
        promote(third, Map.of("Pipeline", folder, "XSLT", folder, "Documentation", folder));
        // The new version beside the current one, which is left as it was; the registry beside the feed names it.
        assertThat(readXslt(currentXslt).getData()).isEqualTo(currentCode).doesNotContain("LogonFailedV2");
        assertThat(readXslt(original).getData()).doesNotContain("LogonFailedV2");
        assertThat(translationOutput(current, laterStream, failedAt)).doesNotContain("LogonFailedV2");
        assertThat(translationOutput(running, laterStream, failedAt)).contains("LogonFailedV2");
        assertThat(folderOf(running)).isNotEqualTo(folderOf(current));
        final Map<String, Object> promotedRow = rows(registryBeside(folder, feed)).get(firstType);
        assertThat(map(promotedRow, "pipeline")).containsEntry("uuid", running);
        assertThat(map(promotedRow, "group_xslt")).containsEntry("uuid", copy);
    }

    // The registry beside the feed, read.
    private Map<String, Object> registryBeside(final String folder, final String feed) {
        return SourceTypeRegistry.read(documentation(documentsIn("System/" + folder, "Documentation",
                SourceTypeRegistry.docName(feed)).getFirst().getUuid()));
    }

    // --- the steps ---

    // The EventSource values the user gives the first group in the chat: the System Name and Environment, and for
    // Azure, whose records name no Generator, the feed's Generator.
    private static Map<String, Object> firstEventSource(final Family family, final String tag) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("System/Name", tag);
        out.put("System/Environment", "Prod");
        if ("azure".equals(family.name())) {
            out.putAll(GENERATOR_CHOSEN);
        }
        return out;
    }

    // build_translation_xslt group= from the scope's draft, its rules the agent's (the draft's reading of the input
    // and its common entries kept), with the EventSource values the user gave in the chat (none for a later group of
    // the feed, which takes the feed's: asked once, decided by the user 2026-12-13).
    private Saved group(final String build,
                        final String feed,
                        final String name,
                        final List<String> sourceTypes,
                        final Map<String, Object> rules,
                        final long stream,
                        final Map<String, Object> eventSource) {
        // eventSource: null for none.
        // The user's choice for values longer than the JSON parser keeps, cut, as the step's review asks: a group's
        // own records are stepped (2026-12-01), and the Azure group's include a value of 25,486 characters.
        final Map<String, Object> draft = agreed("draft_translation_mapping", args("stream_ids", List.of(stream),
                "build", build, "long_values", "cut"));
        dump("draft_translation_mapping " + name, draft);
        assertThat(map(draft, "scope")).as("drafted through the scope").isNotEmpty();
        final Map<String, Object> mapping = withRules(map(draft, "mapping"), rules);
        final Map<String, Object> saved = agreed("build_translation_xslt", args("build", build, "feeds",
                List.of(feed), "group", name, "source_types", sourceTypes, "schema_version", VERSION,
                "stream_ids", List.of(stream), "mapping", mapping, "event_source_choices", eventSource));
        dump("build_translation_xslt " + name, saved);
        assertThat(saved).as("group %s saved: %s", name, saved.get("problems")).containsEntry("ok", true);
        return new Saved(map(saved, "group"), mapping);
    }

    // A draft's mapping with the agent's rules: the draft's common entries kept, a time it couldn't choose chosen
    // (the first candidate, the collector's or wrapper's time), and what the source lacks added; its rules replace
    // the draft's; how it reads the message (extractions, held fields) adds to the draft's.
    private static Map<String, Object> withRules(final Map<String, Object> drafted, final Map<String, Object> rules) {
        final Map<String, Object> mapping = new LinkedHashMap<>(drafted);
        final Map<String, Object> changed = new LinkedHashMap<>(rules);
        final List<Map<String, Object>> common = new ArrayList<>();
        for (final Map<String, Object> entry : list(mapping, "common")) {
            final Map<String, Object> kept = new LinkedHashMap<>(entry);
            if (kept.remove("choose_from") instanceof final List<?> candidates) {
                kept.put("field", candidates.getFirst());
            }
            common.add(kept);
        }
        common.addAll((List<Map<String, Object>>) changed.getOrDefault(COMMON_ADDED, List.of()));
        changed.remove(COMMON_ADDED);
        mapping.put("common", common);
        changed.forEach((key, value) -> {
            if (!"events".equals(key) && value instanceof final List<?> added
                && mapping.get(key) instanceof final List<?> drafts) {
                final List<Object> both = new ArrayList<>(drafts);
                added.stream().filter(item -> !both.contains(item)).forEach(both::add);
                mapping.put(key, both);
            } else {
                mapping.put(key, value);
            }
        });
        return mapping;
    }

    // The Events of the streams, processed through a pipeline once it steps clean.
    private List<Long> events(final String pipeline, final List<Long> streams) {
        final Map<String, Object> stepped = stepSample(pipeline, streams);
        assertThat(stepped).as("stepped clean: %s", stepped).containsEntry("verdict", "clean");
        return eventsWritten(pipeline, streams, processed(pipeline, streams));
    }

    // The Events streams a pipeline wrote for these raw streams, as a processing round gave them.
    private List<Long> eventsWritten(final String pipeline, final List<Long> streams, final Map<String, Object> done) {
        final List<Long> events = new ArrayList<>();
        list(done, "streams").forEach(each -> events.addAll(ids(each, "events")));
        assertThat(events).as("%s wrote Events for %s", pipeline, streams).isNotEmpty();
        return events;
    }

    // The Events streams a pipeline has written for these raw streams, as wait_for_processing finds them.
    private List<Long> eventsWritten(final String pipeline, final List<Long> streams) {
        return eventsWritten(pipeline, streams, json("wait_for_processing", args("pipeline_uuid", pipeline,
                "stream_ids", streams, "timeout_seconds", 10)));
    }

    // Processed through the pipeline, with nothing to fix.
    private Map<String, Object> processed(final String pipeline, final List<Long> streams) {
        final Map<String, Object> done = process(pipeline, streams);
        assertThat(list(done, "problems")).as("%s", done).isEmpty();
        return done;
    }

    // draft_index_mapping for the Events, on Lucene with the flat convention.
    private Map<String, Object> drafted(final String index, final List<Long> events) {
        final Map<String, Object> drafted = agreed("draft_index_mapping", args("backend", "lucene", "index_name",
                index, "convention", "stroom-flat", "events_stream_ids", events));
        assertThat(drafted).as("drafted: %s", drafted).containsKey("plan");
        return drafted;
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

    // The text stored in the feed as Stroom's receiver stores data posted to its datafeed.
    private long send(final String feed, final String data) {
        return securityContext.asProcessingUserResult(() -> {
            final MetaProperties properties = MetaProperties.builder()
                    .feedName(feed)
                    .typeName(StreamTypeNames.RAW_EVENTS)
                    .createMs(System.currentTimeMillis())
                    .build();
            try (final Target target = streamStore.openTarget(properties)) {
                TargetUtil.write(target, data);
                target.getAttributes().put(StandardHeaderArguments.FEED, feed);
                return target.getMeta().getId();
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    // A stream's text, as Stroom stores it.
    private String streamText(final long id) {
        return securityContext.asProcessingUserResult(() -> {
            try (final Source source = streamStore.openSource(id)) {
                return SourceUtil.readString(source);
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    // The registry in the build, as a group's save named it.
    private Map<String, Object> registryInBuild(final Saved saved) {
        return SourceTypeRegistry.read(documentation(uuidOf(map(saved.group(), "registry"))));
    }

    // --- the review ---

    // The records the group's pipeline passed over, summed from its lines a document over the streams read.
    private static long passedOver(final Map<String, Object> sourceTypes) {
        return number(map(map(sourceTypes, "processing"), "passed_over").get("records"));
    }

    // No kind the rules missed: only the kinds the group keeps as Unknown (logged once a stream), all of its own
    // source types, none of another's.
    // The feed's one source notes doc beside it, as stored.
    private Map<String, Object> notesBesideFeed(final String folder, final String feed) {
        final List<ExplorerNode> found = documentsIn("System/" + folder, "Documentation", feed + " - Source notes");
        assertThat(found).hasSize(1);
        return SourceNotes.readNotes(documentation(found.getFirst().getUuid()));
    }

    // The TypeIds of a source type group's catalogue in a feed's notes; none without one.
    private static List<String> typeIds(final Map<String, Object> notes, final String group) {
        final Catalogue catalogue = SourceNotes.catalogue(GroupCatalogues.view(notes, group));
        return catalogue == null
                ? List.of()
                : catalogue.eventTypes().stream().map(EventType::typeId).toList();
    }

    private static void noKindMissed(final Map<String, Object> review, final List<String> sourceTypes) {
        assertThat(list(review, "missed")).allSatisfy(kind -> assertThat(kind)
                .hasEntrySatisfying("source_type", type -> assertThat(sourceTypes).contains((String) type))
                .containsKey("streams")
                .doesNotContainKey("events"));
        assertThat(review).doesNotContainKeys("passed_over", "other_groups");
    }

    // --- the data and the registry ---

    // The mapping with the system's name and environment as the user gives them.
    private static Map<String, Object> withSystem(final Map<String, Object> mapping) {
        final List<Map<String, Object>> common = new ArrayList<>();
        for (final Map<String, Object> entry : list(mapping, "common")) {
            final Map<String, Object> given = new LinkedHashMap<>(entry);
            if ("EventSource/System/Name".equals(entry.get("path"))) {
                given.put("value", "Microsoft 365");
            } else if ("EventSource/System/Environment".equals(entry.get("path"))) {
                given.put("value", "Prod");
            }
            common.add(given);
        }
        final Map<String, Object> out = new LinkedHashMap<>(mapping);
        out.put("common", common);
        return out;
    }

    // Every fifth record given this value of the source type field, as a source the feed starts carrying.
    private static String withNewSourceType(final String text, final String field, final String value) {
        return withSourceType(text, field, value, 5);
    }

    // Every `every`th record (from the first) given this value of a field.
    private static String withSourceType(final String text, final String field, final String value, final int every) {
        final List<String> lines = text.lines().toList();
        final StringBuilder out = new StringBuilder();
        final String key = "\"" + field + "\": \"";
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            final int at = line.indexOf(key);
            if (i % every == 0 && at >= 0) {
                final int start = at + key.length();
                line = line.substring(0, start) + value + line.substring(line.indexOf('"', start));
            }
            out.append(line).append('\n');
        }
        return out.toString();
    }

    // The name of the row a needs_review reply proposes for a value or pattern: `name = value` or `name ~ pattern`.
    private static String rowName(final Map<String, Object> shown, final String valueOrPattern) {
        for (final Object row : (List<Object>) shown.get("rows")) {
            final String text = String.valueOf(row);
            final int at = Math.max(text.indexOf(" = "), text.indexOf(" ~ "));
            if (at > 0 && text.substring(at + 3).equals(valueOrPattern)) {
                return text.substring(0, at);
            }
        }
        throw new AssertionError("No row for " + valueOrPattern + ": " + shown.get("rows"));
    }

    private static Map<String, Map<String, Object>> rows(final Map<String, Object> registry) {
        final Map<String, Map<String, Object>> rows = new LinkedHashMap<>();
        list(registry, "rows").forEach(row -> rows.put((String) row.get("name"), row));
        return rows;
    }

    // The records of a text of these source types, as the registry's rows tell them (the first match winning).
    private static long records(final String text,
                                final Family family,
                                final List<String> sourceTypes,
                                final Map<String, Object> registry) {
        final List<Map<String, Object>> rows = list(registry, "rows");
        final String key = "\"" + family.field() + "\": \"";
        return text.lines().filter(line -> {
            final int at = line.indexOf(key);
            if (at < 0) {
                return false;
            }
            final int start = at + key.length();
            final String value = line.substring(start, line.indexOf('"', start));
            return rows.stream()
                    .filter(row -> matches(String.valueOf(row.get("match")), value))
                    .findFirst()
                    .map(row -> sourceTypes.contains(String.valueOf(row.get("name"))))
                    .orElse(false);
        }).count();
    }

    // A row's match as record_source_types shows it (`= value` or `~ pattern`) against a value.
    private static boolean matches(final String match, final String value) {
        if (match.startsWith("~ ")) {
            return Pattern.compile(match.substring(2)).matcher(value).find();
        }
        return match.startsWith("= ") && match.substring(2).equals(value);
    }

    // A hand mapping's rules and its reading of the held message, without its input or common entries: what the
    // agent changes in a draft.
    private static Map<String, Object> rules(final Map<String, Object> mapping) {
        final Map<String, Object> out = new LinkedHashMap<>(mapping);
        out.keySet().removeAll(List.of("input", "json_layout", "common"));
        return out;
    }

    // A user who puts these source types in the build's group (its suggested name kept), gives the group named (if
    // any) an output feed of its own, and agrees to everything else (a new group's Events into the feed's, a change
    // to a promoted group's pipeline going to that pipeline).
    private static Function<ElicitFormRequest, ElicitResult> answering(final List<String> scope,
                                                                       final String ownGroup) {
        final Function<ElicitFormRequest, ElicitResult> scoping = TestE2eSourceTypeGroups.scopeOf(scope, null);
        return form -> {
            if (form.message().contains(TestE2eSourceTypeGroups.SCOPE_FORM)) {
                return scoping.apply(form);
            }
            final ElicitResult agreed = McpTestClient.agree(form);
            if (ownGroup == null || !form.message().contains("'" + ownGroup + "'")
                || !form.message().contains("is new")) {
                return agreed;
            }
            final Map<String, Object> content = new LinkedHashMap<>(agreed.content());
            final Map<?, ?> properties = (Map<?, ?>) form.requestedSchema().get("properties");
            properties.forEach((key, field) -> {
                final List<?> options = (List<?>) ((Map<?, ?>) field).get("enum");
                if (options != null) {
                    options.stream()
                            .map(String::valueOf)
                            .filter(option -> option.startsWith(OWN_FEED))
                            .findFirst()
                            .ifPresent(option -> content.put(String.valueOf(key), option));
                }
            });
            return new ElicitResult(ElicitResult.Action.ACCEPT, content, null);
        };
    }


    // The field a group's rules write at an action element's User/Id, the records' user (as an agent would place it
    // where the catalogue's check says an event type needs a User); null where they write none.
    @SuppressWarnings("unchecked")
    private static String userField(final Map<String, Object> rules) {
        for (final Object rule : (List<Object>) rules.getOrDefault("events", List.of())) {
            for (final Object entry : (List<Object>) ((Map<String, Object>) rule).getOrDefault("fields",
                    List.of())) {
                final Map<String, Object> field = (Map<String, Object>) entry;
                if (String.valueOf(field.get("path")).endsWith("/User/Id") && field.get("field") != null) {
                    return String.valueOf(field.get("field"));
                }
            }
        }
        return null;
    }


    // --------------------------------------------------------------------------------


    /// A sample family.
    ///
    /// @param name          Short, for names.
    /// @param file          Its sample under `aggregated/`.
    /// @param laterFile     Its later sample, for data arriving after the first build.
    /// @param field         Its source type field.
    /// @param firstGroup    The value (or pattern) of the first build's source type.
    /// @param firstRules    What the agent changes in the first group's draft: its rules, and how it reads the
    ///                      message.
    /// @param secondGroups  The values (or patterns) of the second build's source types: one group of them.
    /// @param secondRules   What it changes in the second's.
    /// @param newValue      A value no row matches, for data that arrives later.
    /// @param secondOwnFeed Whether the second group's Events go to an output feed of its own.
    /// @param changesFirst  Whether a third build changes the promoted first group alone.
    private record Family(String name,
                          String file,
                          String laterFile,
                          String field,
                          String firstGroup,
                          Map<String, Object> firstRules,
                          List<String> secondGroups,
                          Map<String, Object> secondRules,
                          String newValue,
                          boolean secondOwnFeed,
                          boolean changesFirst) {

    }

    /// A group saved.
    ///
    /// @param group   What build_translation_xslt said of the group.
    /// @param mapping The mapping sent.
    private record Saved(Map<String, Object> group, Map<String, Object> mapping) {

    }
}
