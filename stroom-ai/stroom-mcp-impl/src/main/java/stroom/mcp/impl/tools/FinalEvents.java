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
import stroom.ai.impl.tools.processing.MergedPipeline;
import stroom.ai.impl.tools.processing.MergedPipeline.TranslationDoc;
import stroom.ai.impl.tools.streams.SteppingWalks;
import stroom.ai.impl.tools.validation.OutputSchemas;
import stroom.ai.impl.tools.validation.SchemaErrors;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.stepping.SteppingResult;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// For one walk of an events pipeline's records: the Events as the pipeline writes them, after the XSLTs that follow
/// its translation (a template's decoration step, say), judged as the translation's are. The translation's output
/// alone was judged before, so a template's decoration step that dropped or broke every Event stepped clean.
///
/// For each record whose translation wrote an Event, the XSLTs after it are read in chain order: the first that
/// writes nothing at all (no element, and no text of its own) is a marker of that XSLT; else the last whose output is
/// Events is the final Events stage, whose Events are checked against the event-logging schema (or the fork's) where
/// the translation's pass it. With no Event at the final stage for any record, the walk blocks ([#noEvents]). Each
/// marker's message says [#BROKE], by which [ErrorTriage] blocks it, whoever owns the XSLT, and names the XSLT and the
/// template it is inherited from: an inherited one is the template's, the user's to fix.
final class FinalEvents {

    /// What a marker's message says, by which [ErrorTriage] tells it.
    static final String BROKE = "drops or breaks the Events the translation wrote";

    /// Nothing judged: no XSLT follows the pipeline's translation.
    static final FinalEvents NONE = new FinalEvents(null, null, List.of(), Map.of(), Set.of());

    private static final String XSLT_FILTER = "XSLTFilter";

    private final OutputSchemas outputSchemas;
    private final String translation;
    // The XSLT elements after the translation, in chain order, and each in words.
    private final List<String> stages;
    private final Map<String, String> described;
    // Those set by a template the pipeline inherits from, not by the pipeline itself.
    private final Set<String> inherited;
    // Records whose translation wrote an Event and whose final stage wrote Events; of those, with an Event; and those
    // whose final Events failed the schema the translation's passed.
    private int judged;
    private int keptAnEvent;
    private int failedSchema;
    private final List<String> lostEvents = new ArrayList<>();
    private String finalStage;

    private FinalEvents(final OutputSchemas outputSchemas,
                        final String translation,
                        final List<String> stages,
                        final Map<String, String> described,
                        final Set<String> inherited) {
        this.outputSchemas = outputSchemas;
        this.translation = translation;
        this.stages = stages;
        this.described = described;
        this.inherited = inherited;
    }

    /// @param outputSchemas Checks Events against the schemas Stroom holds; null to check none.
    /// @param pipeline      The pipeline walked.
    /// @return The check for its records: [#NONE] when no XSLT follows its output element (its translation).
    static FinalEvents of(final OutputSchemas outputSchemas, final SteppedPipeline pipeline) {
        final String translation = pipeline.outputElement();
        final MergedPipeline merged = pipeline.merged();
        final List<String> chain = merged.chain();
        if (!chain.contains(translation)) {
            return NONE;
        }
        final Map<String, TranslationDoc> docs = new LinkedHashMap<>();
        merged.translationDocs(pipeline.ref().getUuid()).stream()
                .filter(doc -> XsltDoc.TYPE.equals(doc.doc().getType()))
                .forEach(doc -> docs.putIfAbsent(doc.element(), doc));
        // An XSLT element with no XSLT set passes its input through as it is (Stroom's own templates have an empty
        // decoration step): nothing of it to judge.
        final Set<String> after = merged.downstream(translation);
        final List<String> stages = chain.stream()
                .filter(after::contains)
                .filter(id -> XSLT_FILTER.equals(pipeline.types().get(id)) && docs.containsKey(id))
                .toList();
        if (stages.isEmpty()) {
            return NONE;
        }
        final Map<String, String> described = new LinkedHashMap<>();
        final Set<String> inherited = new HashSet<>();
        for (final String stage : stages) {
            final TranslationDoc doc = docs.get(stage);
            if (doc.inheritedFromTemplate() || !pipeline.own().contains(stage)) {
                inherited.add(stage);
            }
            described.put(stage, describe(stage, doc, inherited.contains(stage)));
        }
        return new FinalEvents(outputSchemas, translation, stages, described, inherited);
    }

    // An XSLT after the translation in words: its element, its XSLT, and whose it is.
    private static String describe(final String element, final TranslationDoc doc, final boolean inherited) {
        final String xslt = "XSLT '" + doc.doc().getName() + "'";
        if (inherited) {
            return element + " (" + xslt + ", inherited from template '" + doc.setBy() + "')";
        }
        return element + " (" + xslt + ", the pipeline's own)";
    }

    /// @param result The record's step.
    /// @param record The record's key.
    /// @return A marker of the XSLT after the translation that dropped or broke the Events the translation wrote for
    /// the record; none if they came through, or the translation wrote no Event.
    List<ErrorTriage.Marker> markers(final SteppingResult result, final String record) {
        if (stages.isEmpty()) {
            return List.of();
        }
        final String translated = SteppingWalks.output(result, translation);
        if (!SteppingVerdicts.writesEvents(translated) || EventXml.countEvents(translated) == 0) {
            return List.of();
        }
        for (final String stage : stages) {
            if (!SteppingVerdicts.emptyOutput(result, stage, record).isEmpty()) {
                return List.of(marker(stage, SteppingVerdicts.NO_ELEMENTS + ": " + described.get(stage) + " wrote "
                                             + "nothing for a record the translation wrote Events for, so it "
                                             + BROKE + whose(stage), null, record));
            }
        }
        final String stage = stages.reversed().stream()
                .filter(id -> SteppingVerdicts.writesEvents(SteppingWalks.output(result, id)))
                .findFirst()
                .orElse(null);
        if (stage == null) {
            // Each XSLT after it writes something else (CEF lines, say): no Events stage to judge.
            return List.of();
        }
        finalStage = stage;
        judged++;
        final String written = SteppingWalks.output(result, stage);
        if (EventXml.countEvents(written) > 0) {
            keptAnEvent++;
        } else {
            lostEvents.add(record);
        }
        return schemaMarkers(stage, translated, written, record);
    }

    // A marker where the final stage's Events fail the schema the translation's pass.
    private List<ErrorTriage.Marker> schemaMarkers(final String stage,
                                                   final String translated,
                                                   final String written,
                                                   final String record) {
        if (outputSchemas == null) {
            return List.of();
        }
        final Optional<OutputSchemas.Checked> checked = outputSchemas.checkEvents(written);
        if (checked.isEmpty() || checked.get().errors().isEmpty()) {
            return List.of();
        }
        final boolean translationValid = outputSchemas.checkEvents(translated)
                .map(before -> before.errors().isEmpty())
                .orElse(true);
        if (!translationValid) {
            // The translation's own fault, which its own checks say.
            return List.of();
        }
        failedSchema++;
        final SchemaErrors.SchemaError first = checked.get().errors().getFirst();
        return List.of(marker(stage, first.message() + ": the Events " + described.get(stage) + " writes fail "
                                     + checked.get().systemId() + " at " + first.path() + ", where the "
                                     + "translation's pass it, so it " + BROKE + whose(stage), first.line() > 0
                ? Map.of("line", first.line())
                : null, record));
    }

    // Whose the XSLT is to fix: an inherited one is the template's.
    private String whose(final String stage) {
        return inherited.contains(stage)
                ? "; it is the template's, the user's to fix, not the translation's"
                : "";
    }

    private static ErrorTriage.Marker marker(final String stage,
                                             final String message,
                                             final Map<String, Integer> location,
                                             final String record) {
        return ErrorTriage.marker("ERROR", stage, message, location).withRecord(record);
    }

    /// @return A blocking group when the final Events stage wrote an Event for none of the records whose translation
    /// wrote one; null otherwise.
    Map<String, Object> noEvents() {
        if (judged == 0 || keptAnEvent > 0) {
            return null;
        }
        final String message = "None of the " + judged + " records the translation wrote an Event for has one as "
                               + "the pipeline writes them: " + described.get(finalStage) + " writes Events with no "
                               + "Event, so it " + BROKE + whose(finalStage) + ". Every record would be lost.";
        final Map<String, Object> group = SteppingVerdicts.blocking("No record kept an Event at the final Events "
                                                                    + "stage", finalStage, judged, message,
                lostEvents);
        group.put("own_element", !inherited.contains(finalStage));
        return group;
    }

    /// @return What was judged, for the result: the translation and the final Events stage, and how many records
    /// lost or broke their Events there; empty where no XSLT follows the translation, or no record was judged.
    Optional<String> said() {
        if (judged == 0) {
            return Optional.empty();
        }
        final int lost = lostEvents.size();
        return Optional.of("Events judged at the translation (" + translation + ") and as the pipeline writes them, "
                           + "at the final Events stage " + described.get(finalStage) + ": " + (lost == 0
                                                                                                 && failedSchema == 0
                ? "all " + judged + " record(s) kept their Events"
                : lost + " of " + judged + " record(s) lost their Events there, " + failedSchema
                  + " failed the schema there") + ".");
    }
}
