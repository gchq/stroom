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

package stroom.ai.impl.tools.compare;

import stroom.ai.impl.tools.compare.ActivityScoring.Block;
import stroom.ai.impl.tools.compare.ActivityScoring.HeldDays;
import stroom.ai.impl.tools.compare.ActivityScoring.Scored;
import stroom.ai.impl.tools.compare.ActivityScoring.SourceData;
import stroom.ai.impl.tools.compare.ActivityScoring.Spec;
import stroom.ai.impl.tools.compare.ActivityScoring.Status;
import stroom.ai.impl.tools.compare.ActivityScoring.Unit;
import stroom.ai.impl.tools.compare.ActivityStatistics.Score;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/// `compare_activity`'s `explain` (decided by the user 2026-11-27: explainable on request): one feature of one
/// person, step by step, from what their last comparison in the chat scored, with no new query: the value, the
/// baseline's values (each day that wasn't scored, and why), the median, the median absolute deviation, the spread,
/// the robust z against the threshold, each guard's outcome, and so whether it was flagged and, if not, why not.
///
/// Each comparison of one person keeps what it scored in their folder ([#FILE]): each source's daily features and
/// days' statuses, everyone else's events per person, the fields held over only part of the days, and the findings
/// with their workings. A feature that isn't daily (the rhythm, the peers, a location) is explained by its
/// finding's workings.
final class CompareExplain {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(CompareExplain.class);

    /// What a comparison scored, kept in the person's folder for `explain`.
    static final String FILE = "scored.json";
    /// The feature to explain.
    static final String FEATURE_KEY = "feature";
    /// The source, where several have it.
    static final String SOURCE_KEY = "source";
    /// The window day (or a day in the window's week or month) to explain.
    static final String DAY_KEY = "day";
    // The finding threshold a comparison was scored with.
    private static final String THRESHOLD_KEY = "threshold";

    private CompareExplain() {
        // Static only.
    }

    /// Keeps what a comparison scored, for `explain`.
    ///
    /// @param workspace The chat's workspace.
    /// @param folder    The person's folder.
    /// @param spec      What was compared.
    /// @param data      Each source's aggregates, as scored.
    /// @param scored    Each source scored, in the same order.
    /// @param profile   The scoring profile it was scored under.
    static void write(final SessionWorkspace workspace,
                      final String folder,
                      final Spec spec,
                      final List<SourceData> data,
                      final List<Scored> scored,
                      final ScoringProfile profile) {
        final List<LocalDate> dates = new ArrayList<>();
        for (LocalDate d = spec.baselineFrom(); d.isBefore(spec.windowTo()); d = d.plusDays(1)) {
            dates.add(d);
        }
        final Map<String, Object> saved = new LinkedHashMap<>();
        saved.put("baselineFrom", spec.baselineFrom().toString());
        saved.put("baselineTo", spec.baselineTo().toString());
        saved.put("windowFrom", spec.windowFrom().toString());
        saved.put("windowTo", spec.windowTo().toString());
        saved.put("unit", spec.unit().name());
        saved.put(THRESHOLD_KEY, spec.threshold());
        saved.put(ScoringProfile.KEY, profile.json());
        final List<Map<String, Object>> sources = new ArrayList<>();
        for (int i = 0; i < scored.size() && i < data.size(); i++) {
            final Scored one = scored.get(i);
            final Map<String, Object> source = new LinkedHashMap<>();
            source.put("source", one.source());
            final Map<String, Map<String, Double>> features = new LinkedHashMap<>();
            final Map<String, List<String>> held = new LinkedHashMap<>();
            for (final Map.Entry<String, Map<LocalDate, Double>> feature : one.features().entrySet()) {
                features.put(feature.getKey(), byDay(feature.getValue()));
                ActivityScoring.heldDays(spec, data.get(i), feature.getKey()).ifPresent(days -> held.put(
                        feature.getKey(), Arrays.asList(NullSafe.get(days.from(), LocalDate::toString),
                                NullSafe.get(days.until(), LocalDate::toString), String.join(", ",
                                        days.fields()))));
            }
            source.put("features", features);
            source.put("held", held);
            final Map<String, String> status = new TreeMap<>();
            one.status().forEach((date, s) -> status.put(date.toString(), s.name()));
            source.put("status", status);
            source.put("population", byDay(ActivityScoring.othersPerPerson(data.get(i), dates)));
            source.put("findings", one.findings().stream().map(finding -> {
                final Map<String, Object> map = new LinkedHashMap<>();
                map.put("feature", finding.feature());
                map.put("kind", finding.kind().name().toLowerCase(Locale.ROOT));
                map.put("window", finding.window());
                map.put("score", finding.score());
                map.put("sourceWide", finding.sourceWide());
                map.put("evidence", finding.evidence());
                map.put("workings", finding.workingsText());
                return map;
            }).toList());
            sources.add(source);
        }
        saved.put("sources", sources);
        workspace.write(WorkspacePath.parse(folder + FILE), JsonUtil.writeValueAsString(saved, false), null);
    }

    /// Explains one feature of the person's last comparison.
    ///
    /// @param workspace The chat's workspace.
    /// @param folder    The person's folder.
    /// @param asked     The call's explain: its feature, and optionally its source and day.
    /// @return The explanation.
    /// @throws WorkspaceException If there is no comparison to explain, or it has no such feature.
    static Explained explain(final SessionWorkspace workspace, final String folder, final Map<?, ?> asked) {
        final String given = NullSafe.trim(NullSafe.get(asked.get(FEATURE_KEY), String::valueOf));
        if (given.isEmpty()) {
            throw new WorkspaceException(CompareActivityTool.EXPLAIN_ARG + " needs a " + FEATURE_KEY + " (e.g. "
                                         + ActivityScoring.EVENTS + "), as a finding names it.");
        }
        final Map<String, Object> saved = read(workspace, folder);
        final String feature = featureNamed(saved, given);
        final Unit unit = Unit.valueOf(String.valueOf(saved.get("unit")));
        final LocalDate baselineFrom = LocalDate.parse(String.valueOf(saved.get("baselineFrom")));
        final LocalDate baselineTo = LocalDate.parse(String.valueOf(saved.get("baselineTo")));
        final LocalDate windowFrom = LocalDate.parse(String.valueOf(saved.get("windowFrom")));
        final LocalDate windowTo = LocalDate.parse(String.valueOf(saved.get("windowTo")));
        final Map<String, Object> source = source(saved, feature, NullSafe.get(asked.get(SOURCE_KEY),
                String::valueOf));
        final String sourceName = String.valueOf(source.get("source"));
        if (!featuresOf(source).contains(feature)) {
            throw new WorkspaceException("The source '" + sourceName + "' has no feature '" + given + "': its "
                                         + "features are " + String.join(", ", featuresOf(source)) + ".");
        }
        final List<Map<String, Object>> findings = NullSafe.list(maps(source.get("findings"))).stream()
                .filter(finding -> feature.equals(finding.get("feature")))
                .toList();
        final Map<String, Object> features = map(source.get("features"));
        final List<String> steps = new ArrayList<>();
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("source", sourceName);
        out.put("feature", feature);
        if (saved.get(ScoringProfile.KEY) instanceof final Map<?, ?> scoring) {
            out.put(ScoringProfile.KEY, scoring);
            if (!"default".equals(scoring.get("profile"))) {
                // Scored under a skill's profile: said first, with how it differs from the default.
                NullSafe.consume(scoring.get(ScoringProfile.LINE_KEY), line -> steps.add(String.valueOf(line)));
            }
        }
        final boolean scoredHere = ScoringProfile.scoredBy(saved.get(ScoringProfile.KEY), feature);
        out.put("compared", "window " + windowFrom + " to " + windowTo.minusDays(1) + " against " + baselineFrom
                            + " to " + baselineTo.minusDays(1) + ", by " + unit.word());
        if (!features.containsKey(feature)) {
            // Not a daily feature: its findings' workings say how it was scored.
            steps.add(ActivityScoring.label(feature) + " isn't a daily feature, so it is explained by its findings' "
                      + "workings.");
            out.put("flagged", !findings.isEmpty());
        } else {
            final Map<LocalDate, Double> series = series(map(features.get(feature)));
            final Map<LocalDate, Status> status = status(map(source.get("status")));
            final Map<LocalDate, Double> population = series(map(source.get("population")));
            final String dayAsked = NullSafe.get(asked.get(DAY_KEY), String::valueOf);
            final double threshold = threshold(saved, feature);
            final boolean flagged = unit == Unit.DAY
                    ? explainDay(feature, series, status, population, windowFrom, windowTo, dayAsked, findings,
                    steps, out, threshold)
                    : explainWindow(feature, unit, series, held(map(source.get("held")), feature), population,
                            baselineFrom, baselineTo, windowFrom, windowTo, dayAsked, findings, steps, out,
                            threshold);
            out.put("flagged", flagged && scoredHere);
        }
        if (!scoredHere) {
            // The arithmetic as the method would run it, but the profile leaves the feature out.
            steps.add("Not flagged: " + ActivityScoring.label(feature) + " isn't scored under this profile, so its "
                      + "findings are left out.");
        }
        final List<String> others = findings.stream()
                .filter(finding -> !"day".equals(finding.get("kind")) && !"week".equals(finding.get("kind"))
                                   && !"month".equals(finding.get("kind")))
                .map(finding -> finding.get("kind") + " " + finding.get("window") + ": " + finding.get("evidence")
                                + (NullSafe.isBlankString(String.valueOf(finding.get("workings")))
                        ? ""
                        : " [" + finding.get("workings") + "]"))
                .toList();
        if (!others.isEmpty()) {
            out.put("other_findings", others);
        }
        out.put("steps", steps);
        return new Explained(text(out, steps, others), out);
    }

    // A day of the window (the day asked, else the feature's largest day finding, else the day of largest |z|),
    // against its previous same weekdays; true if it is flagged.
    private static boolean explainDay(final String feature,
                                      final Map<LocalDate, Double> series,
                                      final Map<LocalDate, Status> status,
                                      final Map<LocalDate, Double> population,
                                      final LocalDate windowFrom,
                                      final LocalDate windowTo,
                                      final String dayAsked,
                                      final List<Map<String, Object>> findings,
                                      final List<String> steps,
                                      final Map<String, Object> out,
                                      final double threshold) {
        // The window's days scored, for the largest |z| where nothing is flagged.
        LocalDate largestDay = null;
        double largest = -1;
        int scoredDays = 0;
        for (LocalDate d = windowFrom; d.isBefore(windowTo); d = d.plusDays(1)) {
            final Double value = series.get(d);
            if (value == null) {
                continue;
            }
            scoredDays++;
            final Optional<Score> score = ActivityStatistics.robustZ(value, ActivityScoring.sameWeekday(series, d));
            if (score.isPresent() && Math.abs(score.get().z()) > largest) {
                largest = Math.abs(score.get().z());
                largestDay = d;
            }
        }
        final LocalDate day = dayAsked != null
                ? day(dayAsked, windowFrom, windowTo)
                : findings.stream()
                        .filter(finding -> "day".equals(finding.get("kind")))
                        .map(finding -> LocalDate.parse(String.valueOf(finding.get("window"))))
                        .findFirst()
                        .orElse(largestDay != null
                                ? largestDay
                                : windowFrom);
        out.put("day", day.toString());
        if (largestDay != null && dayAsked == null) {
            steps.add("Of the window's " + scoredDays + " scored days, the largest |robust z| was "
                      + ActivityScoring.round(largest) + ", on " + largestDay + ".");
        }
        final String weekday = day.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.UK);
        final Double value = series.get(day);
        if (value == null) {
            steps.add(weekday + " " + day + " isn't scored: " + statusText(status.get(day)) + ".");
            return false;
        }
        steps.add(ActivityScoring.label(feature) + " on " + weekday + " " + day + ": "
                  + ActivityScoring.shown(feature, value) + ".");
        final List<String> baseline = new ArrayList<>();
        final List<Double> values = new ArrayList<>();
        for (int week = 1; week <= ActivityScoring.SAME_WEEKDAY_WEEKS; week++) {
            final LocalDate d = day.minusWeeks(week);
            final Double v = series.get(d);
            if (v == null) {
                baseline.add(d + " not scored (" + statusText(status.get(d)) + ")");
            } else {
                baseline.add(d + " " + ActivityScoring.shown(feature, v));
                values.add(v);
            }
        }
        steps.add("Baseline: the " + ActivityScoring.SAME_WEEKDAY_WEEKS + " previous " + weekday + "s: "
                  + String.join("; ", baseline) + ".");
        return scored(feature, value, values, ActivityScoring.othersScore(feature, population, day),
                population.get(day), own(findings).stream().anyMatch(finding -> "day".equals(finding.get("kind"))
                                                                              && day.toString().equals(finding.get(
                        "window"))), threshold, steps);
    }

    // A window (week or month) of the window against the baseline's of the same length; true if it is flagged.
    private static boolean explainWindow(final String feature,
                                         final Unit unit,
                                         final Map<LocalDate, Double> all,
                                         final HeldDays held,
                                         final Map<LocalDate, Double> population,
                                         final LocalDate baselineFrom,
                                         final LocalDate baselineTo,
                                         final LocalDate windowFrom,
                                         final LocalDate windowTo,
                                         final String dayAsked,
                                         final List<Map<String, Object>> findings,
                                         final List<String> steps,
                                         final Map<String, Object> out,
                                         final double threshold) {
        final Map<LocalDate, Double> series = held == null
                ? all
                : held.only(all);
        if (held != null) {
            steps.add(String.join(", ", held.fields()) + " held over only part of the days: scored over those "
                      + "days alone.");
        }
        final List<Block> windows = ActivityScoring.blocks(windowFrom, windowTo, unit);
        final List<Block> baseBlocks = ActivityScoring.blocks(baselineFrom, baselineTo, unit);
        final List<String> baseline = new ArrayList<>();
        final List<Double> values = new ArrayList<>();
        final List<Double> others = new ArrayList<>();
        for (final Block block : baseBlocks) {
            final Double v = ActivityScoring.aggregate(feature, series, block);
            baseline.add(block.label() + " " + (v == null
                    ? "not scored (fewer than " + ActivityScoring.MIN_WINDOW_DAYS + " days scored)"
                    : ActivityScoring.shown(feature, v)));
            if (v != null) {
                values.add(v);
            }
            NullSafe.consume(ActivityScoring.aggregate(ActivityScoring.EVENTS, population, block), others::add);
        }
        Block window = windows.getFirst();
        if (dayAsked != null) {
            final LocalDate day = day(dayAsked, windowFrom, windowTo);
            window = windows.stream().filter(block -> !day.isBefore(block.from()) && day.isBefore(block.to()))
                    .findFirst().orElse(window);
        } else {
            final Optional<Block> withFinding = windows.stream()
                    .filter(block -> findings.stream().anyMatch(finding -> String.valueOf(finding.get("window"))
                            .startsWith(block.from().toString())))
                    .findFirst();
            window = withFinding.orElse(window);
        }
        out.put("window", window.label());
        final Double value = ActivityScoring.aggregate(feature, series, window);
        if (value == null) {
            steps.add("The " + unit.word() + " " + window.label() + " isn't scored: fewer than "
                      + ActivityScoring.MIN_WINDOW_DAYS + " of its days were scored.");
            return false;
        }
        steps.add(ActivityScoring.label(feature) + " in the " + unit.word() + " " + window.label() + ": "
                  + ActivityScoring.shown(feature, value) + ".");
        steps.add("Baseline: the baseline's " + unit.word() + "s: " + String.join("; ", baseline) + ".");
        final Double othersValue = ActivityScoring.aggregate(ActivityScoring.EVENTS, population, window);
        final Optional<Score> othersScore = othersValue == null
                ? Optional.empty()
                : ActivityStatistics.robustZ(othersValue, others.stream().mapToDouble(Double::doubleValue)
                        .toArray());
        final String label = window.label();
        return scored(feature, value, values, othersScore, othersValue, own(findings).stream()
                .anyMatch(finding -> String.valueOf(finding.get("window")).contains(label)
                                     || String.valueOf(finding.get("window")).startsWith(label.split(" to ")[0])),
                threshold, steps);
    }

    // The arithmetic of one value against its baseline's values, step by step, each guard's outcome, and whether it
    // was flagged (as the comparison found it).
    private static boolean scored(final String feature,
                                  final double value,
                                  final List<Double> baselineValues,
                                  final Optional<Score> others,
                                  final Double othersValue,
                                  final boolean found,
                                  final double threshold,
                                  final List<String> steps) {
        final double[] baseline = baselineValues.stream().mapToDouble(Double::doubleValue).toArray();
        if (baseline.length < ActivityStatistics.MIN_BASELINE) {
            steps.add("Only " + baseline.length + " baseline value(s) scored, fewer than "
                      + ActivityStatistics.MIN_BASELINE + ": no score is given. Not flagged.");
            return false;
        }
        final double median = ActivityStatistics.median(baseline);
        final double mad = ActivityStatistics.mad(baseline);
        final double[] sorted = baseline.clone();
        Arrays.sort(sorted);
        steps.add("Median of the " + baseline.length + " values (" + joined(feature, sorted) + "): "
                  + ActivityScoring.shown(feature, median) + ".");
        final double[] deviations = Arrays.stream(baseline).map(v -> Math.abs(v - median)).sorted().toArray();
        steps.add("Absolute deviations from it (" + joined(null, deviations) + "); their median, the MAD: "
                  + ActivityScoring.round(mad) + ".");
        final Score score = ActivityStatistics.robustZ(value, baseline).orElseThrow();
        final double difference = value - median;
        switch (score.basis()) {
            case MAD -> steps.add("Robust z = (" + ActivityScoring.round(value) + " − " + ActivityScoring.round(median)
                                  + ") / (" + ActivityStatistics.MAD_SCALE + " × " + ActivityScoring.round(mad)
                                  + ") = " + ActivityScoring.round(score.z()) + ".");
            case MEAN_AD -> steps.add("The MAD is 0, so the spread is the mean absolute deviation ("
                                      + ActivityScoring.round(ActivityStatistics.meanAd(baseline)) + ") × "
                                      + ActivityStatistics.MEAN_AD_SCALE + ": robust z = "
                                      + ActivityScoring.round(difference) + " / "
                                      + ActivityScoring.round(ActivityStatistics.MEAN_AD_SCALE
                                                              * ActivityStatistics.meanAd(baseline)) + " = "
                                      + ActivityScoring.round(score.z()) + ".");
            case CONSTANT -> steps.add("The baseline is constant, so the value scores " + ActivityScoring.round(
                    score.z()) + " (" + (difference == 0
                    ? "the same value"
                    : "any other value scores " + ActivityScoring.round(ActivityStatistics.CONSTANT_BASELINE_Z))
                                       + ").");
        }
        final boolean past = Math.abs(score.z()) >= threshold;
        steps.add("|z| " + ActivityScoring.round(Math.abs(score.z())) + (past
                ? " is at least"
                : " is under") + " the threshold of " + ActivityScoring.round(threshold) + ".");
        final List<Workings.Guard> guards = new ArrayList<>(ActivityScoring.changeGuards(feature,
                Math.abs(difference), median));
        final boolean shared = others.isPresent() && othersValue != null
                               && ActivityScoring.sharedShift(value, score, othersValue, others.get());
        guards.add(ActivityScoring.sourceGuard(feature, others, shared));
        guards.forEach(guard -> steps.add("Guard, " + guard.name() + ": " + guard.outcome() + (guard.passed()
                ? "."
                : " (stops it being the person's finding).")));
        final Optional<Workings.Guard> failed = guards.stream().filter(guard -> !guard.passed()).findFirst();
        final boolean flagged = past && failed.isEmpty();
        if (flagged || found) {
            steps.add("Flagged: a finding scored " + ActivityScoring.round(ActivityScoring.capped(score.z()))
                      + " (|z|, at most " + ActivityScoring.round(ActivityScoring.MAX_Z) + ").");
        } else if (past && failed.get().name().equals(ActivityScoring.SOURCE_WIDE)) {
            steps.add("Not the person's: the source's change, listed apart and never ranked.");
        } else {
            steps.add("Not flagged: " + (past
                    ? "the " + failed.orElseThrow().name() + " guard"
                    : "|z| under the threshold") + ".");
        }
        return flagged || found;
    }

    // The threshold a feature's findings needed in the comparison: as saved (the default for one saved before the
    // threshold was), a guard's at most the default.
    private static double threshold(final Map<String, Object> saved, final String feature) {
        final Object given = saved.get(THRESHOLD_KEY);
        final double threshold = given instanceof final Number number
                ? number.doubleValue()
                : ActivityScoring.Z_THRESHOLD;
        return ScoringProfile.isGuard(feature)
                ? Math.min(threshold, ActivityScoring.Z_THRESHOLD)
                : threshold;
    }

    // The person's own findings, not the source's.
    private static List<Map<String, Object>> own(final List<Map<String, Object>> findings) {
        return findings.stream().filter(finding -> !Boolean.TRUE.equals(finding.get("sourceWide"))).toList();
    }

    private static String joined(final String feature, final double[] values) {
        final List<String> out = new ArrayList<>();
        for (final double value : values) {
            out.add(feature == null
                    ? ActivityScoring.round(value)
                    : ActivityScoring.shown(feature, value));
        }
        return String.join(", ", out);
    }

    private static String statusText(final Status status) {
        if (status == null) {
            return "outside the period";
        }
        return switch (status) {
            case SCORED -> "scored, with no value of the feature (a time of day on a day with no activity)";
            case NO_SOURCE_DATA -> "the source held no data that day, for anyone";
            case LEAVE -> "leave given";
            case EXCEPTION -> "an approved exception given";
            case QUIET_RUN -> "in a run of at least " + ActivityScoring.QUIET_RUN_DAYS + " quiet days";
        };
    }

    private static LocalDate day(final String given, final LocalDate windowFrom, final LocalDate windowTo) {
        final LocalDate day;
        try {
            day = LocalDate.parse(given.strip());
        } catch (final RuntimeException e) {
            throw new WorkspaceException(CompareActivityTool.EXPLAIN_ARG + "'s " + DAY_KEY + " '" + given
                                         + "' isn't a date (yyyy-MM-dd).");
        }
        if (day.isBefore(windowFrom) || !day.isBefore(windowTo)) {
            throw new WorkspaceException(CompareActivityTool.EXPLAIN_ARG + "'s " + DAY_KEY + " " + day + " isn't in "
                                         + "the window compared (" + windowFrom + " to " + windowTo.minusDays(1)
                                         + ").");
        }
        return day;
    }

    private static Map<String, Object> source(final Map<String, Object> saved,
                                              final String feature,
                                              final String asked) {
        final List<Map<String, Object>> sources = NullSafe.list(maps(saved.get("sources")));
        if (!NullSafe.isBlankString(asked)) {
            return sources.stream()
                    .filter(source -> asked.strip().equalsIgnoreCase(String.valueOf(source.get("source"))))
                    .findFirst()
                    .orElseThrow(() -> new WorkspaceException(CompareActivityTool.EXPLAIN_ARG + "'s " + SOURCE_KEY
                                                              + " '" + asked + "' wasn't compared: "
                                                              + String.join(", ", sources.stream()
                            .map(source -> String.valueOf(source.get("source"))).toList()) + "."));
        }
        return sources.stream()
                .filter(source -> map(source.get("features")).containsKey(feature)
                                  || NullSafe.list(maps(source.get("findings"))).stream()
                                          .anyMatch(finding -> feature.equals(finding.get("feature"))))
                .findFirst()
                .orElseThrow(() -> new WorkspaceException("No source compared has the feature '" + feature
                                                          + "': its features are " + String.join(", ",
                        sources.stream().flatMap(source -> map(source.get("features")).keySet().stream())
                                .distinct().toList()) + "."));
    }

    // The feature a call names: as a finding or the source's features name it, else (any case) its name or the label
    // the result shows it by (e.g. "Events in the category Job Search"); as given where none matches.
    private static String featureNamed(final Map<String, Object> saved, final String given) {
        final List<String> names = NullSafe.list(maps(saved.get("sources"))).stream()
                .flatMap(source -> featuresOf(source).stream())
                .distinct()
                .toList();
        if (names.contains(given)) {
            return given;
        }
        return names.stream()
                .filter(name -> name.equalsIgnoreCase(given) || ActivityScoring.label(name).equalsIgnoreCase(given))
                .findFirst()
                .orElse(given);
    }

    // A source's daily features, then the features its findings name.
    private static List<String> featuresOf(final Map<String, Object> source) {
        final Set<String> names = new LinkedHashSet<>(map(source.get("features")).keySet());
        NullSafe.list(maps(source.get("findings"))).forEach(finding -> NullSafe.consume(finding.get("feature"),
                name -> names.add(String.valueOf(name))));
        return List.copyOf(names);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> read(final SessionWorkspace workspace, final String folder) {
        final WorkspacePath path = WorkspacePath.parse(folder + FILE);
        if (workspace.find(path).isEmpty()) {
            throw new WorkspaceException("No comparison of this person in the chat to explain: run compare_activity "
                                         + "for them first (" + CompareActivityTool.EXPLAIN_ARG + " reads what it "
                                         + "scored, with no new query).");
        }
        try {
            return (Map<String, Object>) JsonUtil.readValue(Files.readString(workspace.localFile(path),
                    StandardCharsets.UTF_8), Map.class);
        } catch (final IOException | RuntimeException e) {
            LOGGER.debug(() -> "Unable to read " + path, e);
            throw new WorkspaceException("What the last comparison scored (" + path + ") can't be read: run "
                                         + "compare_activity for the person again.");
        }
    }

    private static Map<String, Double> byDay(final Map<LocalDate, Double> series) {
        final Map<String, Double> out = new TreeMap<>();
        series.forEach((date, value) -> out.put(date.toString(), value));
        return out;
    }

    private static Map<LocalDate, Double> series(final Map<String, Object> byDay) {
        final Map<LocalDate, Double> out = new TreeMap<>();
        byDay.forEach((date, value) -> {
            if (value instanceof final Number number) {
                out.put(LocalDate.parse(date), number.doubleValue());
            }
        });
        return out;
    }

    private static Map<LocalDate, Status> status(final Map<String, Object> byDay) {
        final Map<LocalDate, Status> out = new TreeMap<>();
        byDay.forEach((date, value) -> out.put(LocalDate.parse(date), Status.valueOf(String.valueOf(value))));
        return out;
    }

    private static HeldDays held(final Map<String, Object> held, final String feature) {
        if (!(held.get(feature) instanceof final List<?> list) || list.size() < 3) {
            return null;
        }
        return new HeldDays(List.of(String.valueOf(list.get(2))), list.get(0) == null
                ? null
                : LocalDate.parse(String.valueOf(list.get(0))), list.get(1) == null
                ? null
                : LocalDate.parse(String.valueOf(list.get(1))));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(final Object value) {
        return value instanceof final Map<?, ?> map
                ? (Map<String, Object>) map
                : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(final Object value) {
        return value instanceof final List<?> list
                ? (List<Map<String, Object>>) list
                : List.of();
    }

    // The explanation as the chat's result says it.
    private static String text(final Map<String, Object> out, final List<String> steps, final List<String> others) {
        final StringBuilder sb = new StringBuilder("How ").append(ActivityScoring.label(String.valueOf(
                out.get(FEATURE_KEY))).toLowerCase(Locale.ROOT)).append(" in ").append(out.get(SOURCE_KEY))
                .append(" was scored (").append(out.get("compared")).append("), from what the comparison read, "
                                                                        + "with no new query:\n");
        for (int i = 0; i < steps.size(); i++) {
            sb.append(i + 1).append(". ").append(steps.get(i)).append('\n');
        }
        if (!others.isEmpty()) {
            sb.append("\nIts other findings:\n");
            others.forEach(line -> sb.append("- ").append(line).append('\n'));
        }
        sb.append("\n").append(CompareResult.INDICATORS);
        return sb.toString();
    }


    // --------------------------------------------------------------------------------


    /// An explanation.
    ///
    /// @param text       As the chat's result says it.
    /// @param structured As the JSON result gives it.
    record Explained(String text, Map<String, Object> structured) {

    }
}
