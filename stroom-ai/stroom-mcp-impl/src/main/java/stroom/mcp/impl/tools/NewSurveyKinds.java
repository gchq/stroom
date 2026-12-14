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
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueCheck;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;
import stroom.ai.impl.tools.catalogue.CatalogueSample;
import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.generation.Extraction;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;

/// The kinds of event a survey found since its build's catalogue was confirmed that nothing in the catalogue
/// recognises (decided by the user 2026-12-07): a confirmed catalogue reopens for those alone. A new kind that an event
/// type or a drop rule takes, or that the catch-all was confirmed for, leaves it confirmed.
///
/// Judged with no stream read: each new kind's records are the survey's own examples of it (kept with its shape, as
/// whole as the survey keeps them), read as the catalogue reads its records (the reading its calls were given, else the
/// draft's of the examples, with the Data Splitter the draft infers) and checked against the catalogue
/// ([CatalogueCheck]), the records no event type recognises judged as confirm=true judges them
/// ([Catalogue.CatchAll#coversKinds]). A kind that can't be judged (no example kept, none read) is taken as one
/// nothing recognises, so it reopens the catalogue as every new kind did before.
final class NewSurveyKinds {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(NewSurveyKinds.class);

    // The most examples of a kind read, and the most new kinds judged (past them, each is taken as unrecognised).
    private static final int MOST_EXAMPLES = 3;
    private static final int MOST_KINDS = 50;
    // The most shapes whose example the draft reads (as HeldMarkup reads at most 200 shapes).
    static final int MOST_DRAFT_SHAPES = 200;
    // The verdicts kept, by everything they are judged from, so a plan status with nothing changed doesn't judge
    // again; the least recently used dropped past MOST_VERDICTS.
    private static final int MOST_VERDICTS = 32;
    private static final Map<String, List<String>> VERDICTS = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(final Map.Entry<String, List<String>> eldest) {
                    return size() > MOST_VERDICTS;
                }
            });
    // How many times new kinds were judged (not answered from VERDICTS), for the tests.
    static final AtomicLong JUDGED = new AtomicLong();

    private NewSurveyKinds() {
        // Static only.
    }

    /// @param states The build's survey states.
    /// @return The kinds of event they found, as survey_feed counts them (a known kind's template widened since is
    /// that kind: [SurveyDoc#kindsOf]).
    static Set<String> kinds(final List<Map<String, Object>> states) {
        final Set<String> out = new TreeSet<>();
        states.forEach(state -> JsonValues.mapOrEmpty(state.get("shapes")).forEach((signature, shape) ->
                out.addAll(SurveyDoc.kindsOf(String.valueOf(signature), JsonValues.mapOrEmpty(shape)))));
        return out;
    }

    /// The new kinds of the build's scope that nothing in the catalogue recognises.
    ///
    /// @param catalogue The catalogue confirmed.
    /// @param states    The build's survey states now.
    /// @param kept      The kinds the catalogue was confirmed over.
    /// @param reading   How the catalogue reads its records (a mapping's reading keys: those its calls were given,
    ///                  else those of the mapping kept with the build's translation), or null for the draft's.
    /// @param splitter  The build's Data Splitter, or null for the one the draft infers.
    /// @param build     The build, for its source type scope.
    /// @param cut       Where processing cuts JSON strings.
    /// @return Those kinds, by signature, in order; none where every new kind is recognised (or none is new).
    static List<String> unrecognised(final Catalogue catalogue,
                                     final List<Map<String, Object>> states,
                                     final Set<String> kept,
                                     final Map<String, Object> reading,
                                     final SplitterSpec splitter,
                                     final String build,
                                     final int cut) {
        final Map<String, List<String>> examples = newKinds(states, kept, build);
        if (examples.isEmpty()) {
            return List.of();
        }
        final Read read = read(draftInput(states), reading, splitter);
        // Grouped by the same kind fields as the check that kept the catch-all's kinds (KindGroups).
        final List<String> kindFields = List.copyOf(SurveyKindCounts.of(states).fields());
        final List<String> out = new ArrayList<>();
        int judged = 0;
        for (final Map.Entry<String, List<String>> kind : examples.entrySet()) {
            if (read == null || kind.getValue().isEmpty() || judged++ >= MOST_KINDS
                || !recognised(catalogue, kind.getValue(), read, cut, kindFields)) {
                out.add(kind.getKey());
            }
        }
        return out;
    }

    /// As [#unrecognised], kept by `key` (everything the verdict is judged from: the build, the survey, the
    /// catalogue, the reading, the Data Splitter, the kinds kept and the cut), so it is judged once while they are
    /// unchanged.
    ///
    /// @param key       What the verdict is judged from, digested.
    /// @param catalogue The catalogue confirmed.
    /// @param states    The build's survey states now.
    /// @param kept      The kinds the catalogue was confirmed over.
    /// @param reading   How the catalogue reads its records, or null.
    /// @param splitter  The build's Data Splitter, or null.
    /// @param build     The build.
    /// @param cut       Where processing cuts JSON strings.
    /// @return The new kinds nothing recognises.
    static List<String> unrecognisedKept(final String key,
                                         final Catalogue catalogue,
                                         final List<Map<String, Object>> states,
                                         final Set<String> kept,
                                         final Map<String, Object> reading,
                                         final SplitterSpec splitter,
                                         final String build,
                                         final int cut) {
        final List<String> known = VERDICTS.get(key);
        if (known != null) {
            return known;
        }
        JUDGED.incrementAndGet();
        final List<String> judged = List.copyOf(unrecognised(catalogue, states, kept, reading, splitter, build, cut));
        VERDICTS.put(key, judged);
        return judged;
    }

    // The kinds found since those kept, of the build's scope, each with its examples' texts (none where it keeps
    // none), by signature.
    private static Map<String, List<String>> newKinds(final List<Map<String, Object>> states,
                                                      final Set<String> kept,
                                                      final String build) {
        final Map<String, List<String>> out = new LinkedHashMap<>();
        for (final Map<String, Object> state : states) {
            final SourceTypeScope scope = SourceTypeScope.ofSurvey(state, build, List.of()).orElse(null);
            new TreeMap<>(JsonValues.mapOrEmpty(state.get("shapes"))).forEach((signature, value) -> {
                final Map<String, Object> shape = JsonValues.mapOrEmpty(value);
                final List<String> kinds = SurveyDoc.kindsOf(String.valueOf(signature), shape);
                if (kept.containsAll(kinds) || scope != null && !scope.shapeInScope(shape)) {
                    return;
                }
                final List<String> texts = out.computeIfAbsent(String.valueOf(signature), key -> new ArrayList<>());
                JsonValues.maps(shape.get("examples")).stream()
                        .map(example -> ToolText.str(example.get("text")))
                        .filter(text -> !text.isBlank())
                        .limit(MOST_EXAMPLES)
                        .forEach(texts::add);
            });
        }
        return out;
    }

    // Whether the catalogue recognises a kind's examples: read, each is taken by an event type or a drop rule, or is
    // of a kind the catch-all was confirmed for (by kind value: another combination of a confirmed kind's fields is
    // that kind, decided by the user 2026-12-14).
    private static boolean recognised(final Catalogue catalogue,
                                      final List<String> texts,
                                      final Read read,
                                      final int cut,
                                      final List<String> kindFields) {
        try {
            final CatalogueSample sample = CatalogueSample.read(read.reading(), texts, read.splitter(), cut, null);
            if (sample.records().isEmpty() || sample.unread() != null) {
                return false;
            }
            final CatalogueCheckResult check = CatalogueCheck.check(catalogue, sample, null,
                    CatalogueCheck.Drafted.NONE, Set.of(), kindFields);
            final Map<String, Integer> uncatalogued = new LinkedHashMap<>();
            check.uncatalogued().shapes().forEach(shape -> uncatalogued.merge(shape.signature(), shape.records(),
                    Integer::sum));
            return uncatalogued.isEmpty() || catalogue.catchAll().confirmed()
                                             && catalogue.catchAll().caught() != null
                                             && catalogue.catchAll().coversKinds(uncatalogued);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("A new kind's examples couldn't be judged: {}", e.getMessage()), e);
            return false;
        }
    }

    /// The texts the draft reads the records' form from: the first example of each shape, known kinds' too (a few
    /// lines of one kind may not show it), of at most [#MOST_DRAFT_SHAPES] shapes, the most recorded first (then by
    /// signature), so the draft's cost is bounded however many shapes the survey found (seen: some 15,500).
    ///
    /// @param states The build's survey states.
    /// @return The texts, in that order.
    static List<String> draftInput(final List<Map<String, Object>> states) {
        final List<Map.Entry<String, Map<String, Object>>> shapes = new ArrayList<>();
        states.forEach(state -> JsonValues.mapOrEmpty(state.get("shapes")).forEach((signature, shape) ->
                shapes.add(Map.entry(String.valueOf(signature), JsonValues.mapOrEmpty(shape)))));
        shapes.sort(Comparator.<Map.Entry<String, Map<String, Object>>>comparingLong(entry -> -count(entry.getValue()))
                .thenComparing(Map.Entry::getKey));
        final List<String> out = new ArrayList<>();
        for (final Map.Entry<String, Map<String, Object>> shape : shapes) {
            if (out.size() >= MOST_DRAFT_SHAPES) {
                break;
            }
            JsonValues.maps(shape.getValue().get("examples")).stream()
                    .map(example -> ToolText.str(example.get("text")))
                    .filter(text -> !text.isBlank())
                    .findFirst()
                    .ifPresent(out::add);
        }
        return out;
    }

    // A shape's records, as the survey counted them; 0 where not said.
    private static long count(final Map<String, Object> shape) {
        return shape.get("count") instanceof final Number number
                ? number.longValue()
                : 0L;
    }

    /// How a survey's examples are read: the reading given, else the draft's of them; with the Data Splitter given,
    /// else the one the draft infers.
    ///
    /// @param texts    The texts the draft reads the records' form from ([#draftInput]).
    /// @param given    The catalogue's reading keys, or null for the draft's.
    /// @param splitter The build's Data Splitter, or null for the one the draft infers.
    /// @return How they are read; null where they can't be.
    static Read read(final List<String> texts,
                             final Map<String, Object> given,
                             final SplitterSpec splitter) {
        if (texts.isEmpty()) {
            return null;
        }
        try {
            final Map<String, Object> draft = DraftMapping.draft(String.join("\n", texts) + "\n", "survey", null,
                    null, null, null, splitter);
            final Map<String, Object> mapping = NullSafe.map(JsonValues.map(draft.get("mapping")));
            final TranslationMapping reading = given == null
                    ? draftReading(mapping)
                    : givenReading(given);
            return new Read(reading, splitter != null
                    ? splitter
                    : splitter(draft));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The new kinds' examples couldn't be read: {}", e.getMessage()), e);
            return null;
        }
    }

    // A reading given, as the catalogue parses one: its keys as a mapping with one rule, never evaluated.
    private static TranslationMapping givenReading(final Map<String, Object> reading) {
        final Map<String, Object> json = new LinkedHashMap<>(reading);
        json.putIfAbsent("input", "data_splitter");
        json.put("events", List.of(Map.of("name", "reading", "fields", List.of(Map.of("path", "EventDetail/TypeId",
                "value", "Reading")))));
        return TranslationMapping.parse(json);
    }

    // How the draft reads a record (its input, held fields, nil values and extractions), its rules aside.
    private static TranslationMapping draftReading(final Map<String, Object> mapping) {
        final List<Extraction> extractions = Extraction.allOf(mapping, e -> {
            throw e;
        });
        final String input = NullSafe.nonBlankStringElse(ToolText.str(mapping.getOrDefault("input", "")),
                "data_splitter");
        return CatalogueSample.reading(input, CatalogueEventTypesTool.text(mapping.get("record")),
                CatalogueEventTypesTool.text(mapping.get("xml_namespace")),
                JsonValues.strings(mapping.get("json_fields")), JsonValues.strings(mapping.get("xml_fields")),
                JsonValues.strings(mapping.get("columns")), JsonValues.strings(mapping.get("nil_values")),
                extractions);
    }

    // The Data Splitter the draft inferred, or null.
    @SuppressWarnings("unchecked")
    private static SplitterSpec splitter(final Map<String, Object> draft) {
        return draft.get("splitter") instanceof final Map<?, ?> spec
                ? SplitterSpec.fromMap((Map<String, ?>) spec)
                : null;
    }


    // --------------------------------------------------------------------------------


    /// How the examples are read.
    ///
    /// @param reading  The mapping the conditions are evaluated by.
    /// @param splitter The Data Splitter a data_splitter input is read with, or null.
    record Read(TranslationMapping reading, SplitterSpec splitter) {

    }
}
