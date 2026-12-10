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
import stroom.ai.impl.tools.catalogue.CatalogueValidation;
import stroom.ai.impl.tools.sample.KindFields;
import stroom.ai.impl.tools.sample.KindValues;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SurveyDoc;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// What a build's surveys counted of the fields that name the kind of event, over the records of the build's scope,
/// beside the catalogue's own sample (decided by the user, 2026-12-09): the survey reads further into a stream than
/// the catalogue does, so a kind of event rare where the catalogue reads and common past it (seen in external
/// testing: a case audit logger with 117 records in the survey, 1 or 2 in the catalogue's sample) is told apart from
/// one rare everywhere.
///
/// A value is **commoner in the survey** when the survey counted at least [#MIN_SURVEY_RECORDS] records of it and
/// its records there, scaled to the sample's records (`survey × sample records ÷ survey records`), are at least
/// [#TIMES] times its records in the sample (one at least, so a value the sample lacks is weighed as one record).
/// A value rare in both is never so; nor is one as common in both, however common.
final class SurveyKindCounts {

    /// The fewest records the survey counted of a value commoner there.
    static final int MIN_SURVEY_RECORDS = 10;
    /// How many times its records in the sample a value's survey records, scaled to the sample's, are at least.
    static final int TIMES = 4;

    // A structured record's signature's first message field holding a JSON object: the field, and its object's
    // signature (`fields:event,host > event: json:level,logger_name | logger_name=x`).
    private static final Pattern HELD_JSON = Pattern.compile("^(?:fields|json):[^>|]* > ([^:\\s]+): json:(.*)$");
    private static final String JSON = "json:";
    private static final SurveyKindCounts NONE = new SurveyKindCounts(Set.of(), Map.of(), 0, Map.of());

    private final Set<String> chosen;
    private final Map<String, Map<String, Long>> counts;
    private final long records;
    private final Map<String, String> signatures;

    private SurveyKindCounts(final Set<String> chosen,
                             final Map<String, Map<String, Long>> counts,
                             final long records,
                             final Map<String, String> signatures) {
        this.chosen = chosen;
        this.counts = counts;
        this.records = records;
        this.signatures = signatures;
    }

    /// @param states The build's survey states (one a feed), or none.
    /// @return What they counted of the scope's records: the kind fields chosen, and every value of each field its
    /// shapes are signed by, with their records.
    static SurveyKindCounts of(final List<Map<String, Object>> states) {
        if (states == null || states.isEmpty()) {
            return NONE;
        }
        final Set<String> chosen = new LinkedHashSet<>();
        final Map<String, Long> shapeCounts = new LinkedHashMap<>();
        final Map<String, String> signatures = new LinkedHashMap<>();
        long records = 0;
        for (int i = 0; i < states.size(); i++) {
            final Map<String, Object> state = states.get(i);
            JsonValues.strings(JsonValues.mapOrEmpty(state.get(SurveyDoc.KIND_FIELDS)).get("fields")).stream()
                    .filter(field -> !KindFields.ONE_KIND.equals(field))
                    .forEach(chosen::add);
            final Optional<SourceTypeScope> scope = SourceTypeScope.ofSurvey(state, null, List.of());
            for (final Map.Entry<String, Object> entry : JsonValues.mapOrEmpty(state.get("shapes")).entrySet()) {
                if (entry.getValue() instanceof final Map<?, ?> shape
                    && shape.get("count") instanceof final Number count
                    && scope.map(found -> found.shapeInScope(shape)).orElse(true)) {
                    final String key = SampleCover.key(i, state, entry.getKey());
                    shapeCounts.put(key, count.longValue());
                    signatures.put(key, entry.getKey());
                    records += count.longValue();
                }
            }
        }
        final Map<String, Map<String, Long>> counts = new LinkedHashMap<>();
        shapeCounts.forEach((key, count) -> namingPairs(signatures.get(key)).forEach(pair -> counts
                .computeIfAbsent(pair.getKey(), field -> new LinkedHashMap<>())
                .merge(pair.getValue(), count, Long::sum)));
        return new SurveyKindCounts(Set.copyOf(chosen), counts, records, Map.copyOf(signatures));
    }

    /// The naming pairs a shape's signature signs its records by, each field as the records spell it: the record's
    /// own ([KindValues#namingPart]), else those of the JSON object a string field holds, the field's name before
    /// each key (`fields:event,host > event: json:level,logger_name | logger_name=x` names `event.logger_name`, as a
    /// build of several source types signs its records: seen in external testing, 2026-12-09).
    ///
    /// @param signature A shape's signature.
    /// @return Its naming pairs, field to value, in order; none for a signature without them.
    static List<Map.Entry<String, String>> namingPairs(final String signature) {
        String naming = KindValues.namingPart(signature);
        String prefix = "";
        if (naming == null) {
            final Matcher held = HELD_JSON.matcher(signature);
            if (held.find()) {
                naming = KindValues.namingPart(JSON + held.group(2));
                prefix = held.group(1) + ".";
            }
        }
        if (naming == null) {
            return List.of();
        }
        final List<Map.Entry<String, String>> out = new ArrayList<>();
        for (final String pair : naming.split(", ")) {
            final int eq = pair.indexOf('=');
            if (eq > 0) {
                out.add(Map.entry(prefix + pair.substring(0, eq), pair.substring(eq + 1)));
            }
        }
        return out;
    }

    /// The fields the survey told the kinds of event apart by: those chosen (by the user or [KindFields]), and those
    /// its shapes of the scope's records are signed by (seen in external testing, 2026-12-09: a build of several
    /// source types keeps no kind field by name, its kinds told apart within each source type, yet its records are
    /// signed by their logger).
    ///
    /// @return The fields, as the records spell them.
    Set<String> fields() {
        final Set<String> out = new LinkedHashSet<>(chosen);
        out.addAll(counts.keySet());
        return out;
    }

    /// @return The records of the scope the survey counted.
    long records() {
        return records;
    }

    /// The values of the kind fields commoner in the survey than in a sample (the rule is the class's).
    ///
    /// @param sample          The sample's records (the scope's), the fields inside held values among them.
    /// @param sourceTypeField The build's source type field, never weighed; or null.
    /// @return The values so, with their counts in both.
    Commoner commoner(final List<Map<String, Object>> sample, final String sourceTypeField) {
        if (records == 0 || sample.isEmpty()) {
            return Commoner.NONE;
        }
        final Map<String, Map<String, Long>> flagged = new LinkedHashMap<>();
        counts.forEach((field, values) -> {
            if (CatalogueValidation.onSourceTypeField(sourceTypeField, field)) {
                return;
            }
            final Map<String, Long> inSample = sampleCounts(sample, field);
            values.forEach((value, surveyed) -> {
                if (commoner(surveyed, inSample.getOrDefault(value, 0L), sample.size())) {
                    flagged.computeIfAbsent(field, f -> new LinkedHashMap<>()).put(value, surveyed);
                }
            });
        });
        return flagged.isEmpty()
                ? Commoner.NONE
                : new Commoner(records, sample.size(), flagged);
    }

    /// Whether a value is commoner in the survey than in a sample, as the class says.
    ///
    /// @param surveyed      Its records in the survey.
    /// @param sampled       Its records in the sample.
    /// @param sampleRecords The sample's records.
    /// @return True if it is.
    boolean commoner(final long surveyed, final long sampled, final long sampleRecords) {
        return surveyed >= MIN_SURVEY_RECORDS && records > 0
               && surveyed * sampleRecords >= TIMES * Math.max(1L, sampled) * records;
    }

    /// @param commoner Values commoner in the survey ([#commoner(List, String)]).
    /// @return The survey's shapes signed by one of them, by their keys ([SampleCover#key]).
    Set<String> shapesOf(final Commoner commoner) {
        final Set<String> out = new LinkedHashSet<>();
        signatures.forEach((key, signature) -> {
            if (namingPairs(signature).stream().anyMatch(pair -> commoner.values()
                    .getOrDefault(pair.getKey(), Map.of())
                    .containsKey(pair.getValue()))) {
                out.add(key);
            }
        });
        return out;
    }

    // Each value of a field in the sample's records, with its records.
    private static Map<String, Long> sampleCounts(final List<Map<String, Object>> sample, final String field) {
        final Map<String, Long> out = new LinkedHashMap<>();
        for (final Map<String, Object> record : sample) {
            final Object value = record.get(field);
            if (value != null && !String.valueOf(value).isBlank()) {
                out.merge(String.valueOf(value), 1L, Long::sum);
            }
        }
        return out;
    }


    // --------------------------------------------------------------------------------


    /// The values of the kind fields commoner in the survey than in the catalogue's sample.
    ///
    /// @param surveyRecords The scope's records the survey counted.
    /// @param sampleRecords The sample's records the values were weighed against.
    /// @param values        Each field's values so, with their records in the survey.
    record Commoner(long surveyRecords, long sampleRecords, Map<String, Map<String, Long>> values) {

        /// None.
        static final Commoner NONE = new Commoner(0, 0, Map.of());

        /// @return True if no value is commoner in the survey.
        boolean isEmpty() {
            return values.isEmpty();
        }

        /// @return How many values are commoner in the survey, over every field.
        int size() {
            return values.values().stream().mapToInt(Map::size).sum();
        }
    }
}
