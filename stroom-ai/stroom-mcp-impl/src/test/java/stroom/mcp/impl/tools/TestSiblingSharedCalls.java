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

import stroom.ai.impl.tools.generation.ImportClosure;
import stroom.ai.impl.tools.generation.ModuleChecks;
import stroom.ai.impl.tools.generation.SharedTemplate;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class TestSiblingSharedCalls {

    private static final String META = "Stream-Meta-V1";
    private static final String USERS = "Common-Index-V1";
    private static final String XSL = "xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\"";
    private static final String LIBRARY = "Event Meta";
    private static final String LIBRARY_TEXT = sheet("<xsl:template name=\"event-meta\"><Meta/></xsl:template>");
    private static final String SITE_LIB = "Site lib";
    private static final String SITE_LIB_TEXT = sheet("<xsl:import href=\"" + LIBRARY + "\"/>"
                                                      + "<xsl:template name=\"site-wrapper\">"
                                                      + "<xsl:call-template name=\"event-meta\"/></xsl:template>");
    private static final String COMMON_REF = "uuid='u-c', name='PEGA common'";
    private static final SiblingSharedCalls.Call LIBRARY_CALL = new SiblingSharedCalls.Call(LIBRARY, "event-meta",
            List.of("Meta"), Map.of(), List.of("A", "B"));

    @Test
    void onlyACallMadeByTwoPipelinesCountsAndTheMostUsedWinsItsPlace() {
        final List<SiblingSharedCalls.Call> calls = SiblingSharedCalls.calls(List.of(
                usage(META, "eventMeta", List.of("Meta"), "A", "B", "C"),
                usage("Other-Meta", "otherMeta", List.of("Meta"), "D", "E"),
                usage(META, "deviceOnly", List.of("EventSource/Device"), "A"),
                usage(META, null, List.of(), "A", "B")), false);

        assertThat(calls).hasSize(1);
        assertThat(calls.getFirst().template()).isEqualTo("eventMeta");
        assertThat(calls.getFirst().usedBy()).containsExactly("A", "B", "C");
    }

    @Test
    void anIndexingCallsPlacesAreTheDocumentsKeys() {
        final List<SiblingSharedCalls.Call> calls = SiblingSharedCalls.calls(List.of(
                usage(USERS, "userId", List.of("user/id"), "A", "B")), true);

        assertThat(calls.getFirst().places()).containsExactly("user.id");
        assertThat(calls.getFirst().asShared()).isEqualTo(new SharedTemplate(USERS, "userId", "user.id", Map.of()));
    }

    @Test
    void aPipelineNamedTwiceCountsOnce() {
        assertThat(SiblingSharedCalls.calls(List.of(usage(META, "eventMeta", List.of("Meta"), "A", "A")), false))
                .isEmpty();
    }

    @Test
    void anXsltCallingTheTemplateFromTheSameImportFollowsIt() {
        final List<SiblingSharedCalls.Call> calls = List.of(call(META, "eventMeta", "Meta"));
        final String calling = xslt(META, "<xsl:call-template name=\"eventMeta\"/>");

        assertThat(SiblingSharedCalls.notFollowed(calls, closure(calling), null)).isEmpty();
        // The same name from another import is another template.
        assertThat(SiblingSharedCalls.notFollowed(calls,
                closure(xslt("Mine", "<xsl:call-template name=\"eventMeta\"/>")), null)).hasSize(1);
    }

    @Test
    void aGroupWhoseCommonModuleCallsTheTemplateFollowsIt() {
        // Regression (2026-12-01): a source type group imports its common module alone (by doc ref, as the generator
        // writes it), which imports the library and calls its template in the group's part: warned "leaves it out".
        final String common = sheet("<xsl:import href=\"" + LIBRARY + "\"/><xsl:template name=\"pega_Meta\">"
                                    + "<xsl:call-template name=\"event-meta\"/></xsl:template>");
        final String group = sheet("<xsl:import href=\"" + COMMON_REF + "\"/><xsl:template match=\"/\"><Events>"
                                   + "<Event><xsl:call-template name=\"pega_Meta\"/></Event></Events>"
                                   + "</xsl:template>");
        final Map<String, ModuleChecks.Imported> docs = Map.of(
                COMMON_REF, new ModuleChecks.Imported("u-c", "PEGA common", common),
                LIBRARY, new ModuleChecks.Imported("u-meta", LIBRARY, LIBRARY_TEXT));

        assertThat(SiblingSharedCalls.notFollowed(List.of(LIBRARY_CALL), closure(group, docs), at -> false))
                .isEmpty();
        // Importing the module without calling its part calls nothing of the library's.
        final String silent = sheet("<xsl:import href=\"" + COMMON_REF + "\"/><xsl:template match=\"/\">"
                                    + "<Events/></xsl:template>");
        assertThat(SiblingSharedCalls.notFollowed(List.of(LIBRARY_CALL), closure(silent, docs), at -> false))
                .singleElement().asString().contains("leaves it out");
    }

    @Test
    void anXsltReachingTheLibraryThroughAnotherFollowsIt() {
        // Regression (2026-12-01): imports a site library that imports the shared one and wraps its template.
        final String hand = sheet("<xsl:import href=\"" + SITE_LIB + "\"/><xsl:template match=\"/\"><Events><Event>"
                                  + "<xsl:call-template name=\"site-wrapper\"/></Event></Events></xsl:template>");

        assertThat(SiblingSharedCalls.notFollowed(List.of(LIBRARY_CALL), closure(hand, libraries()), null)).isEmpty();
    }

    @Test
    void theSameDocumentByAnotherHrefFollowsIt() {
        // Regression (2026-12-01): the pipelines import it by name, this XSLT by doc ref: one document to Stroom's
        // resolver, two strings to the old check.
        final String byRef = "uuid='u-meta', name='" + LIBRARY + "'";
        final String hand = sheet("<xsl:import href=\"" + byRef + "\"/><xsl:template match=\"/\"><Events><Event>"
                                  + "<xsl:call-template name=\"event-meta\"/></Event></Events></xsl:template>");
        final Map<String, ModuleChecks.Imported> docs = new LinkedHashMap<>(libraries());
        docs.put(byRef, docs.get(LIBRARY));

        assertThat(SiblingSharedCalls.notFollowed(List.of(LIBRARY_CALL), closure(hand, docs), null)).isEmpty();
    }

    @Test
    void anIncludedLibraryFollowsIt() {
        final String hand = sheet("<xsl:include href=\"" + LIBRARY + "\"/><xsl:template match=\"/\"><Events>"
                                  + "<Event><xsl:call-template name=\"event-meta\"/></Event></Events>"
                                  + "</xsl:template>");

        assertThat(SiblingSharedCalls.notFollowed(List.of(LIBRARY_CALL), closure(hand, libraries()), null)).isEmpty();
    }

    @Test
    void aWarningSaysWhetherTheXsltWritesThePlaceItselfOrLeavesItOut() {
        final List<SiblingSharedCalls.Call> calls = List.of(call(META, "eventMeta", "Meta"));
        final String code = xslt(META, "");

        assertThat(SiblingSharedCalls.notFollowed(calls, closure(code), "Meta"::equals).getFirst())
                .startsWith("Meta: 2 existing pipelines (A, B) write it with eventMeta from 'Stream-Meta-V1'")
                .contains("but this XSLT writes it itself", "shared {href=Stream-Meta-V1, template=eventMeta, "
                                                            + "at=Meta}");
        assertThat(SiblingSharedCalls.notFollowed(calls, closure(code), at -> false).getFirst())
                .contains("leaves it out");
        assertThat(SiblingSharedCalls.notFollowed(calls, closure(code), null).getFirst()).contains("doesn't call it");
    }

    @Test
    void aDraftedMappingCallsThePipelinesTemplateInPlaceOfWhatItMappedThere() {
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("common", List.of(Map.of("path", "Meta/OriginId", "field", "guid"),
                Map.of("path", "MetaData", "value", "x"),
                Map.of("path", "EventSource/System/Name", "value", "Acme")));
        mapping.put("events", List.of(Map.of("name", "logon", "fields", List.of(
                Map.of("path", "Meta", "value", "y"),
                Map.of("path", "EventDetail/TypeId", "value", "Logon")))));

        final List<String> notes = SiblingSharedCalls.intoMapping(List.of(call(META, "eventMeta", "Meta")), mapping);

        assertThat(mapping.get("shared")).isEqualTo(List.of(Map.of("href", META, "template", "eventMeta", "at",
                "Meta")));
        assertThat(paths(mapping.get("common"))).containsExactly("MetaData", "EventSource/System/Name");
        assertThat(paths(((Map<?, ?>) ((List<?>) mapping.get("events")).getFirst()).get("fields")))
                .containsExactly("EventDetail/TypeId");
        assertThat(notes).singleElement().asString().contains("so this mapping calls it too (shared), in place of "
                                                              + "['Meta/OriginId', 'Meta']");
    }

    @Test
    void aCallWithParametersOrOfSeveralElementsIsLeftToTheAgent() {
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("common", List.of(Map.of("path", "Meta/OriginId", "field", "guid")));
        final SiblingSharedCalls.Call withParams = new SiblingSharedCalls.Call(META, "eventMeta", List.of("Meta"),
                Map.of("guid", "data[@name='guid']/@value"), List.of("A", "B"));
        final SiblingSharedCalls.Call several = new SiblingSharedCalls.Call(META, "both", List.of("EventTime",
                "EventSource"), Map.of(), List.of("A", "B"));

        final List<String> notes = SiblingSharedCalls.intoMapping(List.of(withParams, several), mapping);

        assertThat(mapping).doesNotContainKey("shared");
        assertThat(paths(mapping.get("common"))).containsExactly("Meta/OriginId");
        assertThat(notes).hasSize(2);
        assertThat(notes.getFirst()).contains("with parameters [guid]", "this source's own values");
        assertThat(notes.get(1)).startsWith("EventTime, EventSource: ");
    }

    @Test
    void aMappingAlreadyCallingATemplateThereKeepsItsOwn() {
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("common", List.of());
        mapping.put("shared", List.of(Map.of("href", "Mine", "template", "myMeta", "at", "Meta")));

        assertThat(SiblingSharedCalls.intoMapping(List.of(call(META, "eventMeta", "Meta")), mapping)).isEmpty();
        assertThat(mapping.get("shared")).isEqualTo(List.of(Map.of("href", "Mine", "template", "myMeta", "at",
                "Meta")));
    }

    @Test
    void aPlanTakesTheCallsItCanAndNotesTheRest() {
        final List<String> notes = new ArrayList<>();
        final List<SharedTemplate> shared = SiblingSharedCalls.forPlan(List.of(call(USERS, "userId", "user.id"),
                new SiblingSharedCalls.Call(USERS, "host", List.of("host.name"), Map.of("h", "x"), List.of("A",
                        "B"))), notes);

        assertThat(shared).containsExactly(new SharedTemplate(USERS, "userId", "user.id", Map.of()));
        assertThat(notes).hasSize(2);
        assertThat(notes.getFirst()).contains("so this plan calls it too", "shared=[]");
        assertThat(notes.get(1)).contains("Give shared with it");
    }

    @Test
    void theStagesCallsAreReadFromItsTemplatesChildren() {
        final PipelineTemplates templates = Mockito.mock(PipelineTemplates.class);
        final List<Map<String, Object>> children = List.of(Map.of("name", "A"), Map.of("name", "B"));
        Mockito.when(templates.find("translation")).thenReturn(Map.of("candidates", List.of(
                Map.of("uuid", "t1", "children", 2),
                Map.of("uuid", "t2", "children", 0))));
        Mockito.when(templates.children("t1")).thenReturn(children);
        Mockito.when(templates.sharedXsltUsage(children)).thenReturn(List.of(usage(META, "eventMeta",
                List.of("Meta"), "A", "B")));

        assertThat(new SiblingSharedCalls(templates).forStage("translation"))
                .extracting(SiblingSharedCalls.Call::template)
                .containsExactly("eventMeta");
        Mockito.verify(templates, Mockito.never()).children("t2");
    }

    @Test
    void noneWhenThePipelinesCantBeRead() {
        final PipelineTemplates templates = Mockito.mock(PipelineTemplates.class);
        Mockito.when(templates.find("indexing")).thenThrow(new IllegalStateException("no index"));

        assertThat(new SiblingSharedCalls(templates).forStage("indexing")).isEmpty();
    }

    private static Map<String, Object> usage(final String href,
                                             final String template,
                                             final List<String> at,
                                             final String... usedBy) {
        final Map<String, Object> row = new LinkedHashMap<>();
        row.put("href", href);
        row.put("template", template);
        row.put("at", at);
        row.put("used_by", List.of(usedBy));
        return row;
    }

    private static SiblingSharedCalls.Call call(final String href, final String template, final String at) {
        return new SiblingSharedCalls.Call(href, template, List.of(at), Map.of(), List.of("A", "B"));
    }

    // An XSLT's closure with nothing its imports name found (each href as it is).
    private static ImportClosure closure(final String code) {
        return ImportClosure.of(code, href -> Optional.empty());
    }

    private static ImportClosure closure(final String code, final Map<String, ModuleChecks.Imported> docs) {
        return ImportClosure.of(code, href -> Optional.ofNullable(docs.get(href)));
    }

    private static Map<String, ModuleChecks.Imported> libraries() {
        return Map.of(LIBRARY, new ModuleChecks.Imported("u-meta", LIBRARY, LIBRARY_TEXT),
                SITE_LIB, new ModuleChecks.Imported("u-lib", SITE_LIB, SITE_LIB_TEXT));
    }

    private static String sheet(final String body) {
        return "<xsl:stylesheet " + XSL + " xmlns=\"event-logging:3\" version=\"3.0\">" + body + "</xsl:stylesheet>";
    }

    private static String xslt(final String imported, final String body) {
        return "<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" version=\"3.0\">"
               + "<xsl:import href=\"" + imported + "\"/><xsl:template match=\"Event\">" + body
               + "</xsl:template></xsl:stylesheet>";
    }

    private static List<Object> paths(final Object entries) {
        return ((List<?>) entries).stream().map(entry -> ((Map<?, ?>) entry).get("path")).map(Object.class::cast)
                .toList();
    }
}
