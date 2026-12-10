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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.instructions.InstructionRules.RequiredImport;
import stroom.ai.impl.tools.sample.FeedSampling.SurveyRecord;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.util.shared.NullSafe;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// A source type group's build read over its import chain (regressions, 2026-12-01: external test note 1 and eval
/// case 143). The group's XSLT imports its feed's common module alone and calls the module's part; the module imports
/// the site's library and calls its template. The checks read only the group's own XSLT, so a group whose common
/// module calls the siblings' Meta template was told to add a shared call for it; and where an AGENTS doc requires
/// the library, every save was refused for not importing it, even after the agent took the shared entry out again
/// (the module, saved before the refusal, still imports it).
class TestBuildTranslationXsltToolImportChains {

    private static final String BUILD = "pega-v1";
    private static final String META_NAME = "Event Meta";
    private static final String WRAPPER = """
            [{"path": "EventTime/TimeCreated", "field": "timestamp"},
             {"path": "EventSource/System/Name", "value": "PEGA"},
             {"path": "EventSource/System/Environment", "value": "Test"},
             {"path": "EventSource/Generator", "value": "Pega"},
             {"path": "EventSource/Device/HostName", "field": "hostname"}]""";
    private static final String SECURITY_LOGIN = "{\"timestamp\": \"2026-09-28T10:00:00.000Z\", \"hostname\": "
                                                 + "\"h1\", \"sourcetype\": \"PegaSecurityEvent\", \"app\": \"pega\", "
                                                 + "\"message\": \"{\\\"eventType\\\": \\\"login\\\", "
                                                 + "\\\"operatorId\\\": \\\"alice\\\"}\"}\n";

    private final TranslationWorld world = new TranslationWorld();
    private final BuildTranslationXsltTool tool = world.buildTool();
    private final List<String> written = new ArrayList<>();

    @BeforeEach
    void setUp() {
        world.facts.ownRaw = List.of(1L);
        Mockito.when(world.sampleStreamTexts.read(List.of(1L))).thenAnswer(inv -> new SampleStreamTexts.Texts(
                Map.of("stream 1", SECURITY_LOGIN), List.of()));
        world.world.inBuild(BUILD, DocumentationDoc.TYPE, "PEGA source types", "r");
        Mockito.when(world.registries.registry(eq(BUILD), eq("PEGA"))).thenAnswer(inv -> Optional.of(written.isEmpty()
                ? registry()
                : new SourceTypeRegistries.Found(new SurveyRecord("r", "PEGA source types", written.getLast()), false,
                        SourceTypeRegistry.read(written.getLast()))));
        Mockito.when(world.registries.writeRegistry(any(), eq(BUILD), eq("PEGA"), any(), anyString()))
                .thenAnswer(inv -> {
                    written.add(inv.getArgument(4));
                    return new SurveyRecord("r", "PEGA source types", inv.getArgument(4));
                });
        // The site's shared library, writing Meta.
        world.world.add(XsltDoc.TYPE, META_NAME, world.world.folder("System/Shared").uuid, "u-meta");
        world.world.docs.put("u-meta", XsltDoc.builder().uuid("u-meta").name(META_NAME)
                .data("<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" version=\"3.0\">"
                      + "<xsl:template name=\"event-meta\"><Meta/></xsl:template></xsl:stylesheet>").build());
    }

    @Test
    void aGroupWhoseCommonModuleCallsTheSiblingsMetaTemplateIsNotToldToCallItAgain() {
        final String href = SourceTypeGroups.href("u-meta", META_NAME);
        siblingsCall(href);
        final Map<String, Object> mapping = security();
        mapping.put("shared", List.of(Map.of("href", href, "template", "event-meta", "at", "Meta")));

        final Map<String, Object> saved = world.call(tool, args(mapping));

        assertThat(saved.get("problems")).as("%s", saved).isEqualTo(List.of());
        // The common module does call it, and the group calls the module's Meta part.
        assertThat(JsonValues.strings(JsonValues.mapOrEmpty(saved.get("group")).get("common_parts")))
                .contains("Meta");
        // Was warned: "Meta: 2 existing pipelines (A, B) write it with event-meta from ..., but this XSLT leaves it
        // out. Call it as they do (shared {...}) ..." though the group's import chain calls it.
        assertThat(JsonValues.strings(saved.get("warnings")))
                .noneSatisfy(warning -> assertThat(warning).contains("event-meta"));
    }

    @Test
    void aGroupWhoseCommonModuleCallsTheRequiredImportsTemplateIsNotToldItCallsNone() {
        requireMeta();
        final Map<String, Object> mapping = security();
        mapping.put("shared", List.of(Map.of("href", META_NAME, "template", "event-meta", "at", "Meta")));

        final Map<String, Object> saved = world.call(tool, args(mapping));

        // Was refused: "Standing instructions require every translation XSLT to import 'Event Meta' (the AGENTS doc
        // in System): add <xsl:import href="Event Meta"/> first in the stylesheet, ...". The build rightly leaves the
        // import to the common module (a group importing it too is refused as a double import), then the save
        // checked the group's own imports alone.
        assertThat(saved).doesNotContainKey("error");
        assertThat(saved.get("problems")).as("%s", saved).isEqualTo(List.of());
        assertThat(JsonValues.strings(JsonValues.mapOrEmpty(saved.get("group")).get("common_parts")))
                .contains("Meta");
        // Nor warned "'Event Meta' is imported (...), but none of its named templates ['event-meta'] is called"
        // though the common module the group imports calls it.
        assertThat(JsonValues.strings(saved.get("warnings")))
                .noneSatisfy(warning -> assertThat(warning).contains("none of its named templates"));
    }

    @Test
    void aGroupThatAddedTheRequiredImportsCallAndTookItOutAgainStillSaves() {
        // Eval case 143 on Sonnet: once a shared call of the required library had been added (the common module
        // saved importing it), every build was refused, the same refusal with "shared": [] and with no changes.
        requireMeta();
        final Map<String, Object> added = security();
        added.put("shared", List.of(Map.of("href", META_NAME, "template", "event-meta", "at", "Meta")));

        final Map<String, Object> first = world.call(tool, args(added));

        assertThat(first).as("%s", first).doesNotContainKey("error");
        final Map<String, Object> removed = security();
        removed.put("shared", List.of());
        final Map<String, Object> again = world.call(tool, args(removed));

        assertThat(again).as("%s", again).doesNotContainKey("error");
        assertThat(again.get("problems")).as("%s", again).isEqualTo(List.of());
        // The module still calls it, which the group's XSLT never imports again (a double import).
        assertThat(JsonValues.strings(JsonValues.mapOrEmpty(again.get("group")).get("common_parts")))
                .contains("Meta");
        assertThat(String.valueOf(groupXslt())).doesNotContain("href=\"" + META_NAME + "\"");
    }

    // The standing instructions require Event Meta of every translation, found by its name.
    private void requireMeta() {
        Mockito.when(world.docFinder.findByName(eq(XsltDoc.TYPE), eq(META_NAME), anyBoolean()))
                .thenReturn(List.of(new DocRef(XsltDoc.TYPE, "u-meta", META_NAME)));
        Mockito.when(world.agentInstructions.importsRequired(any(), anyString(), any(), any())).thenAnswer(inv ->
                "translation".equals(inv.getArgument(1))
                        ? List.of(new RequiredImport(META_NAME, "System"))
                        : List.of());
    }

    // The group's XSLT as saved: the build's XSLT named for the group.
    private String groupXslt() {
        return world.world.docs.values().stream()
                .filter(doc -> doc instanceof final XsltDoc xslt
                               && NullSafe.string(xslt.getName()).contains("security"))
                .map(doc -> ((XsltDoc) doc).getData())
                .findFirst()
                .orElse(null);
    }

    // Two existing translation pipelines call event-meta for Meta.
    private void siblingsCall(final String href) {
        Mockito.when(world.pipelineTemplates.find(anyString())).thenReturn(Map.of("candidates", List.of(
                Map.of("uuid", "t1", "children", 2))));
        Mockito.when(world.pipelineTemplates.children("t1")).thenReturn(List.of(Map.of("uuid", "p1", "name", "A"),
                Map.of("uuid", "p2", "name", "B")));
        final Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("href", href);
        usage.put("template", "event-meta");
        usage.put("at", List.of("Meta"));
        usage.put("used_by", List.of("A", "B"));
        Mockito.when(world.pipelineTemplates.sharedXsltUsage(any())).thenReturn(List.of(usage));
    }

    private static Map<String, Object> args(final Map<String, Object> mapping) {
        final Map<String, Object> args = new LinkedHashMap<>();
        args.put("mapping", mapping);
        args.put("schema_version", TranslationWorld.VERSION);
        args.put("build", BUILD);
        args.put("feeds", List.of("PEGA"));
        args.put("group", "PEGA security");
        args.put("source_types", List.of("PegaSecurityEvent"));
        args.put("own_output_feed", false);
        return args;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> security() {
        return new LinkedHashMap<>((Map<String, Object>) ToolJson.loads("""
                {"input": "json", "json_layout": "lines", "json_fields": ["message"],
                 "common": %s,
                 "ignored_fields": ["app"],
                 "events": [{"name": "login", "when": [{"field": "message.eventType", "equals": "login"}],
                             "fields": [{"path": "EventDetail/TypeId", "value": "Login"},
                                        {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                                        {"path": "EventDetail/Authenticate/User/Id", "field": "message.operatorId"}]},
                            {"name": "other",
                             "fields": [{"path": "EventDetail/TypeId", "field": "message.eventType"},
                                        {"path": "EventDetail/Unknown/Data", "data_name": "operator",
                                         "field": "message.operatorId"}]}]}""".formatted(WRAPPER)));
    }

    private static SourceTypeRegistries.Found registry() {
        final Map<String, Object> state = new LinkedHashMap<>();
        state.put("feed", "PEGA");
        state.put("field", "sourcetype");
        state.put("environment", "Prod");
        state.put("system_name", "PEGA");
        state.put("rows", List.of(row("PegaSecurityEvent", "PEGA Security"), row("PegaIntegration", null)));
        return new SourceTypeRegistries.Found(new SurveyRecord("r", "PEGA source types",
                SourceTypeRegistry.render(state)), false, state);
    }

    private static Map<String, Object> row(final String name, final String systemName) {
        final Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", name);
        row.put("match", "value");
        row.put("value", name);
        row.put("system_name", systemName);
        row.put("status", SourceTypeRegistry.PARKED);
        return row;
    }
}
