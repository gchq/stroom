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

import stroom.docref.DocRef;
import stroom.pipeline.shared.XsltDoc;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A template whose decoration step, an XSLT the template sets, runs after the build's translation, driving the real
/// tools as the agent would (2026-12-02): stepping judges the Events as the pipeline writes them, after the decoration
/// step, and the documentation says what the step adds.
@SuppressWarnings("unchecked")
class TestE2eTemplateDecorator extends AbstractE2eTest {

    private static final String ADDS = "E2E Decorator Adds";
    private static final String ADDS_XSLT = "E2E-Decorate-Site";
    // The environment's decoration step: each Event copied, with the site it came from added to its EventSource
    // (whose Data come last, so the Events stay valid).
    private static final String ADD_SITE = """
            <?xml version="1.1" encoding="UTF-8"?>
            <xsl:stylesheet xmlns="event-logging:3" xpath-default-namespace="event-logging:3"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform" version="3.0">
              <xsl:template match="@*|node()"><xsl:copy><xsl:apply-templates select="@*|node()" /></xsl:copy>\
            </xsl:template>
              <xsl:template match="EventSource">
                <xsl:copy>
                  <xsl:apply-templates select="@*|node()" />
                  <Data Name="Site" Value="London" />
                </xsl:copy>
              </xsl:template>
            </xsl:stylesheet>
            """;
    private static final String DROPS = "E2E Decorator Drops";
    private static final String DROPS_XSLT = "E2E-Decorate-Drop";
    // A broken decoration step: it keeps the Events and drops every Event.
    private static final String DROP_EVENTS = """
            <?xml version="1.1" encoding="UTF-8"?>
            <xsl:stylesheet xmlns="event-logging:3" xpath-default-namespace="event-logging:3"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform" version="3.0">
              <xsl:template match="@*|node()"><xsl:copy><xsl:apply-templates select="@*|node()" /></xsl:copy>\
            </xsl:template>
              <xsl:template match="Event" />
            </xsl:stylesheet>
            """;
    private static final String SAMPLE = """
            time,user,host,ip,result
            2026-09-28T10:00:00,alice,ws01,10.0.0.1,ok
            2026-09-28T10:07:30,carol,ws03,10.0.0.3,locked
            """;
    private static final String MARKDOWN = "## Purpose and data\n\nCSV logons.\n\n## Field mapping\n\n"
                                           + "(see the mapping)\n";

    @Override
    boolean followsNext() {
        return true;
    }

    @Test
    void theDecorationStepIsSteppedAndDocumented() {
        final String build = "e2e-decorator";
        final String feed = "E2E-DECORATOR";
        createFeed(build, feed);
        final long raw = upload(feed, SAMPLE);
        final String adds = decoratedTemplate(ADDS, ADDS_XSLT, ADD_SITE);
        final String drops = decoratedTemplate(DROPS, DROPS_XSLT, DROP_EVENTS);
        final String converter = saveTextConverter(build, feed, CSV_SPLITTER);
        final Map<String, Object> mapping = E2eFixtures.csvMapping();
        E2eFixtures.rule(mapping, "logon").put("catch_all", true);
        surveyAndCatalogue(build);
        final Map<String, Object> saved = agreed("build_translation_xslt", args("mapping", mapping, "build", build,
                "name", feed + "-Events", "schema_version", VERSION));
        assertThat(saved.get("ok")).as("the translation saved: %s", saved.get("problems")).isEqualTo(true);
        final String xslt = (String) map(saved, "saved").get("uuid");

        // ### a decoration step that drops every Event: the translation's Events alone stepped clean before
        final String dropped = (String) createPipeline(build, feed + "-Dropped", drops,
                docProperty("dsParser", "textConverter", converter, "TextConverter"),
                docProperty("translationFilter", "xslt", xslt, "XSLT")).get("uuid");
        final Map<String, Object> broken = stepSample(dropped, List.of(raw));
        dump("dropped", broken);
        assertThat(broken.get("verdict")).as("the template's decoration step loses every Event").isEqualTo(
                "blocking");
        assertThat(list(broken, "groups")).as("named as the template's decoration step, the user's to fix")
                .anySatisfy(group -> {
                    assertThat(group).containsEntry("element", "decorationFilter")
                            .containsEntry("own_element", false)
                            .containsEntry("class", "blocking");
                    assertThat(String.valueOf(group.get("examples"))).contains(DROPS_XSLT, DROPS,
                            "the user's to fix");
                });

        // ### a decoration step that adds the site: clean, judged at its Events, and documented
        final String pipeline = (String) createPipeline(build, feed + "-Events", adds,
                docProperty("dsParser", "textConverter", converter, "TextConverter"),
                docProperty("translationFilter", "xslt", xslt, "XSLT")).get("uuid");
        final Map<String, Object> stepped = stepSample(pipeline, List.of(raw));
        assertThat(stepped.get("verdict")).as("clean: %s", said(list(stepped, "groups"))).isEqualTo("clean");
        assertThat(String.valueOf(stepped.get("final_events_check"))).as("judged after the decoration step")
                .contains("decorationFilter", ADDS_XSLT, "inherited from template '" + ADDS + "'",
                        "kept their Events");
        final Map<String, Object> written = agreed("write_documentation", args("build", build, "pipeline_uuid",
                pipeline, "markdown", MARKDOWN, "change", "Created", "stream_ids", List.of(raw)));
        final String text = documentation((String) written.get("uuid"));
        final String decoration = text.contains("## Decoration")
                ? text.split("## Decoration", 2)[1].split("\n## ", 2)[0]
                : "";
        dump("Decoration section", decoration);
        assertThat(decoration).as("the template's decoration step, generated: named, its lookups, what it adds")
                .contains("[" + ADDS_XSLT + "](", "inherited from template [" + ADDS + "](",
                        "- Lookups: none", "`EventSource/Data[@Name='Site']/@Value`");
    }

    // Event Data (Text) with its decoration step set, as an environment's template has it: inherited by children.
    private String decoratedTemplate(final String name, final String xsltName, final String code) {
        final String xslt = sharedXslt(xsltName, code);
        return childPipeline(templateFolder(), name, templateUuid("translation", "Event Data (Text)"),
                List.of(property("decorationFilter", "xslt", new DocRef(XsltDoc.TYPE, xslt, xsltName))));
    }
}
