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

package stroom.ai.impl.tools.generation;

import stroom.ai.impl.tools.validation.XmlTrees;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/// The documents an XSLT pulls in: imports and includes followed breadth-first, each document once by its UUID,
/// however it is named.
class TestImportClosure {

    private static final String GROUP_COMMON = "uuid='u-c', name='ACME - Common'";

    @Test
    void importsAndIncludesAreFollowedBreadthFirst() {
        final Map<String, ModuleChecks.Imported> docs = new LinkedHashMap<>();
        docs.put(GROUP_COMMON, doc("u-c", "ACME - Common", sheet(importOf("Helpers") + include("Site lib"))));
        docs.put("Helpers", doc("u-h", "Helpers", sheet("")));
        docs.put("Site lib", doc("u-l", "Site lib", sheet(importOf("Event Meta"))));
        docs.put("Event Meta", doc("u-m", "Event Meta", sheet(template("event-meta", "<Meta/>"))));

        final ImportClosure closure = ImportClosure.of(sheet(importOf(GROUP_COMMON)), resolver(docs));

        assertThat(closure.documents()).extracting(ImportClosure.Document::uuid)
                .containsExactly("u-c", "u-h", "u-l", "u-m");
        assertThat(closure.documents()).extracting(ImportClosure.Document::depth).containsExactly(1, 2, 2, 3);
        assertThat(closure.documents()).extracting(ImportClosure.Document::via).containsOnly(GROUP_COMMON);
        assertThat(closure.reached("Event Meta")).map(ImportClosure.Document::href).contains("Event Meta");
        assertThat(closure.definer("event-meta")).map(ImportClosure.Document::uuid).contains("u-m");
        assertThat(closure.templates()).containsExactly("event-meta");
    }

    @Test
    void aDocumentNamedTwoWaysIsOneDocument() {
        final ModuleChecks.Imported meta = doc("u-m", "Event Meta", sheet(""));
        final Map<String, ModuleChecks.Imported> docs = Map.of("Event Meta", meta,
                "uuid='u-m', name='Event Meta'", meta);

        final ImportClosure closure = ImportClosure.of(sheet(importOf("uuid='u-m', name='Event Meta'")),
                resolver(docs));

        assertThat(closure.documents()).hasSize(1);
        // The siblings import it by name: the same document.
        assertThat(closure.reaches("Event Meta")).isTrue();
        assertThat(closure.reaches("Other")).isFalse();
    }

    @Test
    void anHrefNamingNothingIsReachedOnlyByThatHref() {
        final ImportClosure closure = ImportClosure.of(sheet(importOf("Missing")), resolver(Map.of()));

        assertThat(closure.documents()).isEmpty();
        assertThat(closure.unresolved()).containsExactly("Missing");
        assertThat(closure.reaches("Missing")).isTrue();
        assertThat(closure.reached("Missing")).isEmpty();
        assertThat(closure.reaches("Other")).isFalse();
        assertThat(closure.reaches(null)).isFalse();
    }

    @Test
    void aCycleIsFollowedOnce() {
        final Map<String, ModuleChecks.Imported> docs = Map.of(
                "A", doc("u-a", "A", sheet(importOf("B"))),
                "B", doc("u-b", "B", sheet(importOf("A"))));

        assertThat(ImportClosure.of(sheet(importOf("A")), resolver(docs)).documents())
                .extracting(ImportClosure.Document::uuid).containsExactly("u-a", "u-b");
    }

    @Test
    void importsNestNoDeeperThanTheLimit() {
        final Map<String, ModuleChecks.Imported> docs = new LinkedHashMap<>();
        for (int i = 1; i <= ModuleChecks.MAX_IMPORT_DEPTH + 3; i++) {
            docs.put("L" + i, doc("u-" + i, "L" + i, sheet(importOf("L" + (i + 1)))));
        }

        assertThat(ImportClosure.of(sheet(importOf("L1")), resolver(docs)).documents())
                .hasSize(ModuleChecks.MAX_IMPORT_DEPTH);
    }

    @Test
    void theTemplatesCalledAreFollowedThroughTheTemplatesThatCallThem() {
        // A group calls its common module's part, which calls the library's template; the library's helper is
        // called by nothing.
        final Map<String, ModuleChecks.Imported> docs = Map.of(
                "Common", doc("u-c", "Common", sheet(importOf("Lib")
                                                      + template("g_Meta", call("event-meta"))
                                                      + "<xsl:template match=\"x\">" + call("from-rule")
                                                      + "</xsl:template>")),
                "Lib", doc("u-l", "Lib", sheet(template("event-meta", "<Meta/>") + template("unused", call("deep"))
                                               + template("from-rule", ""))));

        final ImportClosure closure = ImportClosure.of(sheet(importOf("Common")
                                                             + "<xsl:template match=\"/\">" + call("g_Meta")
                                                             + "</xsl:template>"), resolver(docs));

        assertThat(closure.called()).containsExactlyInAnyOrder("g_Meta", "event-meta", "from-rule");
    }

    @Test
    void anUnreadableDocumentIsStillFollowedAndDefinesNothing() {
        final Map<String, ModuleChecks.Imported> docs = Map.of(
                "Broken", doc("u-b", "Broken", "<xsl:stylesheet>" + importOf("Lib") + " not xml"),
                "Lib", doc("u-l", "Lib", sheet(template("t", ""))));

        final ImportClosure closure = ImportClosure.of(sheet(importOf("Broken")), resolver(docs));

        assertThat(closure.documents()).extracting(ImportClosure.Document::uuid).containsExactly("u-b", "u-l");
        assertThat(closure.documents().getFirst().templates()).isEmpty();
        assertThat(ImportClosure.of("not xml at all", resolver(docs)).documents()).isEmpty();
        assertThat(ImportClosure.of(null, resolver(docs)).called()).isEmpty();
    }

    @Test
    void aResolverThatFailsNamesNothing() {
        final ImportClosure closure = ImportClosure.of(sheet(importOf("A")), href -> {
            throw new IllegalStateException("down");
        });

        assertThat(closure.documents()).isEmpty();
        assertThat(closure.unresolved()).containsExactly("A");
    }

    @Test
    void aStylesheetNotWrittenYetIsReadFromTheHrefsItWillImport() {
        final Map<String, String> texts = Map.of("Common", sheet(importOf("Lib")), "Lib", sheet(""));

        final ImportClosure closure = ImportClosure.ofHrefs(List.of("Common"), ImportClosure.byHref(texts));

        assertThat(closure.reaches("Lib")).isTrue();
        assertThat(closure.called()).isEmpty();
        assertThat(ImportClosure.ofHrefs(null, ImportClosure.byHref(null)).documents()).isEmpty();
    }

    private static Function<String, Optional<ModuleChecks.Imported>> resolver(
            final Map<String, ModuleChecks.Imported> docs) {
        return href -> Optional.ofNullable(docs.get(href));
    }

    private static ModuleChecks.Imported doc(final String uuid, final String name, final String text) {
        return new ModuleChecks.Imported(uuid, name, text);
    }

    private static String sheet(final String body) {
        return "<xsl:stylesheet xmlns:xsl=\"" + XmlTrees.XSL + "\" xmlns=\"event-logging:3\" version=\"3.0\">" + body
               + "</xsl:stylesheet>";
    }

    private static String importOf(final String href) {
        return "<xsl:import href=\"" + href + "\"/>";
    }

    private static String include(final String href) {
        return "<xsl:include href=\"" + href + "\"/>";
    }

    private static String template(final String name, final String body) {
        return "<xsl:template name=\"" + name + "\">" + body + "</xsl:template>";
    }

    private static String call(final String name) {
        return "<xsl:call-template name=\"" + name + "\"/>";
    }
}
