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

import stroom.ai.impl.tools.processing.ErrorTriage;
import stroom.ai.impl.tools.validation.OutputSchemas;
import stroom.ai.impl.tools.validation.SchemaErrors;
import stroom.docref.DocRef;
import stroom.pipeline.shared.SharedElementData;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.data.PipelineDataBuilder;
import stroom.pipeline.shared.data.PipelineElement;
import stroom.pipeline.shared.data.PipelineProperty;
import stroom.pipeline.shared.data.PipelinePropertyValue;
import stroom.pipeline.shared.stepping.SharedStepData;
import stroom.pipeline.shared.stepping.StepLocation;
import stroom.pipeline.shared.stepping.SteppingResult;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;

/// The Events as a pipeline writes them, after the XSLTs that follow its translation.
class TestFinalEvents {

    private static final String AN_EVENT = "<Events xmlns=\"event-logging:3\"><Event/></Events>";
    private static final String JUNK = "<Events xmlns=\"event-logging:3\"><Event><Junk/></Event></Events>";

    private final SteppingWorld world = new SteppingWorld();

    @Test
    void aPipelineWithNoXsltAfterItsTranslationIsNotJudged() {
        final FinalEvents check = check();

        assertThat(check).isSameAs(FinalEvents.NONE);
        assertThat(check.markers(SteppingWorld.step(7, 0, 0, AN_EVENT), "7:0")).isEmpty();
        assertThat(check.noEvents()).isNull();
        assertThat(check.said()).isEmpty();
    }

    @Test
    void anEmptyDecorationStepPassesTheEventsThroughAndIsNotJudged() {
        // Stroom's own Event Data templates have a decoration step with no XSLT set: Stroom passes its input through.
        world.pipeline(SteppingWorld.TEMPLATE, "Event Data (Text)", null, new PipelineDataBuilder()
                .addElement(new PipelineElement("dsParser", "DSParser"))
                .addElement(new PipelineElement("translationFilter", "XSLTFilter"))
                .addElement(new PipelineElement("decorationFilter", "XSLTFilter"))
                .addElement(new PipelineElement("schemaFilter", "SchemaFilter"))
                .addLink("dsParser", "translationFilter")
                .addLink("translationFilter", "decorationFilter")
                .addLink("decorationFilter", "schemaFilter"));

        assertThat(check()).isSameAs(FinalEvents.NONE);
    }

    @Test
    void recordsWhoseTranslationWroteNoEventAreNotJudged() {
        // A record the translation drops (an empty Events), or a translation writing no Events at all.
        world.withTemplateDecorator(true);
        final FinalEvents check = check();

        assertThat(check.markers(SteppingWorld.decorated(7, 0, 0, "<Events xmlns=\"event-logging:3\"/>", ""), "7:0"))
                .isEmpty();
        assertThat(check.markers(SteppingWorld.decorated(7, 0, 1, "<records/>", ""), "7:1")).isEmpty();
        assertThat(check.noEvents()).isNull();
        assertThat(check.said()).isEmpty();
    }

    @Test
    void aStepAfterTheEventsWritingSomethingElseIsNotTakenForALoss() {
        // A decoration step and then an XSLT making CEF lines from the Events: the decoration step is the final
        // Events stage, and the lines are no loss.
        world.pipeline(SteppingWorld.TEMPLATE, "Forwarding", null, new PipelineDataBuilder()
                .addElement(new PipelineElement("dsParser", "DSParser"))
                .addElement(new PipelineElement("translationFilter", "XSLTFilter"))
                .addElement(new PipelineElement("decorationFilter", "XSLTFilter"))
                .addElement(new PipelineElement("cefFilter", "XSLTFilter"))
                .addProperty(new PipelineProperty("decorationFilter", "xslt",
                        new PipelinePropertyValue(new DocRef(XsltDoc.TYPE, "dec", "Site Decoration"))))
                .addLink("dsParser", "translationFilter")
                .addLink("translationFilter", "decorationFilter")
                .addLink("decorationFilter", "cefFilter"));
        final FinalEvents check = check();
        final Map<String, SharedElementData> elements = new LinkedHashMap<>();
        elements.put("translationFilter", new SharedElementData("<records/>", AN_EVENT, null, false, false, true));
        elements.put("decorationFilter", new SharedElementData(AN_EVENT, AN_EVENT, null, false, false, true));
        elements.put("cefFilter", new SharedElementData(AN_EVENT, "CEF:0|Acme|Gate|1|login|Login|3|suser=a", null,
                false, false, true));
        final SteppingResult result = new SteppingResult("s", null, null, new StepLocation(7L, 0L, 0L),
                new SharedStepData(null, elements), null, true, null, false, true);

        assertThat(check.markers(result, "7:0")).isEmpty();
        assertThat(check.said()).hasValueSatisfying(said -> assertThat(said).contains("decorationFilter",
                "all 1 record(s) kept their Events"));
    }

    @Test
    void invalidEventsTheTranslationWroteAreLeftToTheTranslationsChecks() {
        world.withTemplateDecorator(false);
        Mockito.when(world.outputSchemas.checkEvents(any())).thenReturn(Optional.of(new OutputSchemas.Checked(
                "event-logging:3", "file://event-logging-v4.1.0.xsd", List.of(new SchemaErrors.SchemaError(3,
                "/Events/Event/Junk", "Invalid content was found starting with element 'Junk'")))));
        final FinalEvents check = check();

        assertThat(check.markers(SteppingWorld.decorated(7, 0, 0, JUNK, JUNK), "7:0")).isEmpty();
        assertThat(check.said()).hasValueSatisfying(said -> assertThat(said).contains(
                "all 1 record(s) kept their Events"));
    }

    @Test
    void thePipelinesOwnStepAfterItsTranslationIsItsOutputAndJudgedAsSuch() {
        // The pipeline sets the decoration step's XSLT itself: its own last XSLT is its output element, which
        // stepping judges already, so nothing follows it to judge here.
        world.withTemplateDecorator(true);
        world.pipeline(SteppingWorld.UUID, "ACME", SteppingWorld.TEMPLATE, new PipelineDataBuilder()
                .addProperty(new PipelineProperty("translationFilter", "xslt",
                        new PipelinePropertyValue(new DocRef(XsltDoc.TYPE, "x", "ACME"))))
                .addProperty(new PipelineProperty("decorationFilter", "xslt",
                        new PipelinePropertyValue(new DocRef(XsltDoc.TYPE, "d", "ACME Decoration")))));

        assertThat(check()).isSameAs(FinalEvents.NONE);
    }

    @Test
    void anInheritedStepThatWritesNoEventIsSaidAsTheTemplates() {
        world.withTemplateDecorator(true);
        final FinalEvents check = check();

        final List<ErrorTriage.Marker> markers = check.markers(SteppingWorld.decorated(7, 0, 0, AN_EVENT,
                "<Events xmlns=\"event-logging:3\"/>"), "7:0");

        // One record losing its Event is no marker (a decoration step may drop some), as for the translation.
        assertThat(markers).isEmpty();
        assertThat(check.noEvents()).isNotNull().satisfies(group -> {
            assertThat(group.get("own_element")).isEqualTo(false);
            assertThat(group.get("records")).isEqualTo(List.of("7:0"));
            assertThat(TestStepSampleTool.firstMessage(group)).contains("inherited from template 'Event Data "
                                                                        + "(Decorated)'");
        });
    }

    private FinalEvents check() {
        return world.stepping().finalEvents(world.stepping().load(SteppingWorld.UUID));
    }
}
