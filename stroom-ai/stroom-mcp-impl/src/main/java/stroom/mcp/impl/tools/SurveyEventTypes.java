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
import stroom.ai.impl.tools.catalogue.CatalogueSample;
import stroom.ai.impl.tools.catalogue.DocumentedMatches;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.draft.PairMatches;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/// Which of the survey's examples each event type of the build's catalogue recognises, so the documentation steps one
/// record of every event type before it steps by shape ([SurveySteps], decided by the user, 2026-12-07: seen from an
/// external tester, a feed of some 15,500 shapes, of which 300 records can't step every one, so an event type whose
/// shapes fell past them showed "(not in the sample)" or no Sample values).
///
/// The catalogue keeps no record of which records it recognised as which event type (its check keeps counts only),
/// so the survey's own examples are judged as [NewSurveyKinds] judges a new kind's: read as the catalogue reads its
/// records (the reading its calls were given, else the draft's of the examples, with the build's Data Splitter, else
/// the one the draft infers) and each event type's conditions evaluated over them ([DocumentedMatches#recognised]),
/// with no stream read. An example a drop rule recognises is no event type's (the documentation leaves dropped records
/// out); one nothing recognises is the catch-all's. The cost is bounded however many shapes the survey found: at most
/// [#MOST_JUDGED] examples, taken a round at a time (each shape's first, then its second, ...) from the shapes ordered
/// from both ends of their record counts (the most recorded hold the common event types, the least the rare ones that
/// shape order leaves past the most records), and the verdict kept by everything it is judged from.
final class SurveyEventTypes {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SurveyEventTypes.class);

    /// The most examples judged.
    static final int MOST_JUDGED = 2_000;
    // The most examples of one shape judged.
    private static final int MOST_A_SHAPE = 3;
    // The verdicts kept, by everything they are judged from (the documentation steps for each of its sections and
    // rounds); the least recently used dropped past MOST_KEPT.
    private static final int MOST_KEPT = 16;
    private static final Map<String, Typed> KEPT = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(final Map.Entry<String, Typed> eldest) {
                    return size() > MOST_KEPT;
                }
            });
    // How many times examples were judged (not answered from KEPT), for the tests.
    static final AtomicLong JUDGED = new AtomicLong();

    private SurveyEventTypes() {
        // Static only.
    }

    /// As [#typed], kept by everything it is judged from (the examples judged, with where they are, the catalogue,
    /// the reading, the Data Splitter and the cut), so the documentation's sections and rounds judge once.
    ///
    /// @param catalogue    The build's catalogue.
    /// @param states       The build's survey states.
    /// @param scope        The source type group's scope whose pipeline is stepped, or null for every shape.
    /// @param reading      How the catalogue reads its records (its reading keys), or null for the draft's.
    /// @param splitterText The build's Data Splitter's text, or null.
    /// @param splitter     The build's Data Splitter, or null for the one the draft infers.
    /// @param cut          Where processing cuts JSON strings.
    /// @return The examples each event type recognises; null where none can be told (no event type, no example
    /// read, or none recognised).
    static Typed typedKept(final Catalogue catalogue,
                           final List<Map<String, Object>> states,
                           final SourceTypeScope scope,
                           final Map<String, Object> reading,
                           final String splitterText,
                           final SplitterSpec splitter,
                           final int cut) {
        final List<Example> examples = examples(states, scope);
        if (catalogue == null || typeIds(catalogue).isEmpty() || examples.isEmpty()) {
            return null;
        }
        final List<Object> judgedFrom = new ArrayList<>();
        examples.forEach(example -> judgedFrom.add(List.of(example.shape(), example.location(), example.text())));
        final String key = XsltCode.sha256(ToolJson.dumpsSortedKeys(Arrays.asList(judgedFrom,
                InputDigests.catalogueDigest(catalogue), reading, splitterText, cut)));
        if (KEPT.containsKey(key)) {
            return KEPT.get(key);
        }
        final Typed typed = typed(catalogue, examples, NewSurveyKinds.read(NewSurveyKinds.draftInput(states),
                reading, splitter), cut);
        KEPT.put(key, typed);
        return typed;
    }

    /// @param catalogue The build's catalogue.
    /// @param states    The build's survey states.
    /// @param scope     The scope whose shapes are judged, or null for every shape.
    /// @param read      How the examples are read ([NewSurveyKinds#read]), or null where they can't be.
    /// @param cut       Where processing cuts JSON strings.
    /// @return The examples each event type recognises; null where none can be told.
    static Typed typed(final Catalogue catalogue,
                       final List<Map<String, Object>> states,
                       final SourceTypeScope scope,
                       final NewSurveyKinds.Read read,
                       final int cut) {
        return typed(catalogue, examples(states, scope), read, cut);
    }

    private static Typed typed(final Catalogue catalogue,
                               final List<Example> examples,
                               final NewSurveyKinds.Read read,
                               final int cut) {
        JUDGED.incrementAndGet();
        final List<String> typeIds = typeIds(catalogue);
        if (read == null || typeIds.isEmpty() || examples.isEmpty()) {
            return null;
        }
        try {
            // Each example read on its own, so each record read is known to be its example's.
            final PairMatches matches = PairMatches.create();
            final List<Object> records = new ArrayList<>();
            final List<Object> whole = new ArrayList<>();
            final List<Integer> owners = new ArrayList<>();
            boolean wholeRead = true;
            for (int i = 0; i < examples.size(); i++) {
                final CatalogueSample one = CatalogueSample.read(read.reading(), examples.get(i).text(),
                        read.splitter(), cut, null, matches);
                records.addAll(one.records());
                if (one.whole() == null) {
                    wholeRead = false;
                } else {
                    whole.addAll(one.whole());
                }
                for (int n = 0; n < one.records().size(); n++) {
                    owners.add(i);
                }
            }
            if (records.isEmpty()) {
                return null;
            }
            final CatalogueSample sample = new CatalogueSample(read.reading(), records, wholeRead
                    ? whole
                    : null, null, null, cut, null, matches, null);
            final List<EventType> types = catalogue.eventTypes();
            final List<BitSet> recognised = DocumentedMatches.recognised(sample, types);
            final BitSet dropped = new BitSet(records.size());
            final BitSet any = new BitSet(records.size());
            for (int t = 0; t < types.size(); t++) {
                any.or(recognised.get(t));
                if (types.get(t).drop()) {
                    dropped.or(recognised.get(t));
                }
            }
            final Map<String, Set<Example>> byType = new LinkedHashMap<>();
            typeIds.forEach(typeId -> byType.put(typeId, new LinkedHashSet<>()));
            for (int t = 0; t < types.size(); t++) {
                final EventType type = types.get(t);
                if (type.drop() || NullSafe.isBlankString(type.typeId())) {
                    continue;
                }
                final BitSet kept = (BitSet) recognised.get(t).clone();
                kept.andNot(dropped);
                for (int n = kept.nextSetBit(0); n >= 0; n = kept.nextSetBit(n + 1)) {
                    byType.get(type.typeId()).add(examples.get(owners.get(n)));
                }
            }
            if (byType.values().stream().allMatch(Set::isEmpty)) {
                return null;
            }
            final Set<Example> uncatalogued = new LinkedHashSet<>();
            for (int n = 0; n < records.size(); n++) {
                if (!any.get(n)) {
                    uncatalogued.add(examples.get(owners.get(n)));
                }
            }
            final Map<String, List<Example>> out = new LinkedHashMap<>();
            byType.forEach((typeId, found) -> out.put(typeId, List.copyOf(found)));
            return new Typed(out, List.copyOf(uncatalogued), examples.size());
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The survey's examples weren't judged by event type: {}",
                    e.getMessage()), e);
            return null;
        }
    }

    // The catalogue's event types the documentation documents: those with a TypeId, drop rules aside, in its order.
    private static List<String> typeIds(final Catalogue catalogue) {
        final Set<String> out = new LinkedHashSet<>();
        catalogue.eventTypes().stream()
                .filter(type -> !type.drop() && !NullSafe.isBlankString(type.typeId()))
                .forEach(type -> out.add(type.typeId()));
        return List.copyOf(out);
    }

    /// The examples judged: each shape's examples (of the scope's records, with text and a location), a round at a
    /// time, of the shapes ordered from both ends of their record counts, at most [#MOST_JUDGED].
    ///
    /// @param states The build's survey states.
    /// @param scope  The scope whose shapes are judged, or null for every shape.
    /// @return The examples, in the order judged.
    static List<Example> examples(final List<Map<String, Object>> states, final SourceTypeScope scope) {
        final List<Map.Entry<Long, List<Example>>> shapes = new ArrayList<>();
        for (int i = 0; i < states.size(); i++) {
            final int state = i;
            JsonValues.mapOrEmpty(states.get(i).get("shapes")).forEach((signature, value) -> {
                if (!(value instanceof final Map<?, ?> shape) || scope != null && !scope.shapeInScope(shape)) {
                    return;
                }
                final String key = SurveySteps.shapeKey(state, states.get(state).get("feed"),
                        String.valueOf(signature));
                final List<Example> found = new ArrayList<>();
                for (final Map<String, Object> example : JsonValues.maps(shape.get("examples"))) {
                    final List<Long> location = SurveySteps.location(example.get("location"));
                    final String text = ToolText.str(example.get("text"));
                    if (location != null && !text.isBlank() && found.size() < MOST_A_SHAPE
                        && (scope == null || scope.exampleInScope(example))) {
                        found.add(new Example(key, location, text));
                    }
                }
                if (!found.isEmpty()) {
                    shapes.add(Map.entry(shape.get("count") instanceof final Number count
                            ? count.longValue()
                            : 0L, found));
                }
            });
        }
        shapes.sort(Comparator.<Map.Entry<Long, List<Example>>>comparingLong(entry -> -entry.getKey())
                .thenComparing(entry -> entry.getValue().getFirst().shape()));
        // From both ends: the most recorded, the least, the second most, ...
        final List<List<Example>> ordered = new ArrayList<>();
        for (int low = 0, high = shapes.size() - 1; low <= high; low++, high--) {
            ordered.add(shapes.get(low).getValue());
            if (high != low) {
                ordered.add(shapes.get(high).getValue());
            }
        }
        final List<Example> out = new ArrayList<>();
        for (int round = 0; round < MOST_A_SHAPE && out.size() < MOST_JUDGED; round++) {
            for (final List<Example> shape : ordered) {
                if (out.size() >= MOST_JUDGED) {
                    break;
                }
                if (round < shape.size()) {
                    out.add(shape.get(round));
                }
            }
        }
        return out;
    }


    // --------------------------------------------------------------------------------


    /// A survey example judged.
    ///
    /// @param shape    Its shape, as [SurveySteps] keys shapes.
    /// @param location Its record: stream, part and record.
    /// @param text     Its text.
    record Example(String shape, List<Long> location, String text) {

    }

    /// The survey's examples each event type recognises.
    ///
    /// @param byType       The examples of each event type the documentation documents (drop rules aside), in the
    ///                     catalogue's order; none for one no example judged is.
    /// @param uncatalogued The examples no event type nor drop rule recognises: the catch-all's.
    /// @param judged       How many examples were judged.
    record Typed(Map<String, List<Example>> byType, List<Example> uncatalogued, int judged) {

        /// @return The event types no example judged is, in the catalogue's order.
        List<String> missing() {
            return byType.entrySet().stream()
                    .filter(entry -> entry.getValue().isEmpty())
                    .map(Map.Entry::getKey)
                    .toList();
        }
    }
}
