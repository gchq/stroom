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

import stroom.ai.impl.tools.compare.ActivityStatistics.Basis;
import stroom.ai.impl.tools.compare.ActivityStatistics.Score;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// How a finding was worked out (decided by the user 2026-11-27: explainable on request, never shown unless asked):
/// the baseline it was scored against (what it is and how many values), its median and median absolute deviation,
/// how the spread was estimated, the robust z and the threshold, and each guard checked with its outcome. Kept in the
/// finding's row of the findings file and in the JSON result, not in the chat's text.
///
/// @param baseline       What the baseline is, e.g. `the 8 previous Mondays scored`.
/// @param baselineValues How many values it holds.
/// @param median         Its median (for a shift, the level before it).
/// @param mad            Its median absolute deviation (unscaled), or NaN where none applies (a shift's pooled one).
/// @param spread         How the spread was estimated, in words, e.g. `MAD × 1.4826`.
/// @param z              The score before capping.
/// @param threshold      The score a finding needs.
/// @param guards         Each guard checked, with its outcome.
record Workings(String baseline,
                int baselineValues,
                double median,
                double mad,
                String spread,
                double z,
                double threshold,
                List<Guard> guards) {

    /// Copies the guards.
    Workings {
        guards = List.copyOf(guards);
    }

    /// @param baseline  What the baseline is.
    /// @param score     The robust z scored against it.
    /// @param threshold The score a finding needs (the default, or a skill's `## Scoring` threshold).
    /// @param guards    Each guard checked.
    /// @return The workings of a robust z.
    static Workings of(final String baseline, final Score score, final double threshold, final List<Guard> guards) {
        return new Workings(baseline, score.n(), score.median(), score.mad(), spread(score.basis()), score.z(),
                threshold, guards);
    }

    /// @param guard A guard checked after scoring (e.g. the population's).
    /// @return It with the guard too.
    Workings with(final Guard guard) {
        final List<Guard> more = new ArrayList<>(guards);
        more.add(guard);
        return new Workings(baseline, baselineValues, median, mad, spread, z, threshold, more);
    }

    /// @param basis How a robust z's spread was estimated.
    /// @return It in words, e.g. `MAD × 1.4826`.
    static String spread(final Basis basis) {
        return switch (basis) {
            case MAD -> "MAD × " + ActivityStatistics.MAD_SCALE;
            case MEAN_AD -> "the MAD is 0, so the mean absolute deviation × " + ActivityStatistics.MEAN_AD_SCALE;
            case CONSTANT -> "none: the baseline is constant, so any other value scores "
                             + ActivityScoring.round(ActivityStatistics.CONSTANT_BASELINE_Z);
        };
    }

    /// @param feature The finding's feature, so its values are shown in its units.
    /// @return It in one line, as the findings file's `workings` column holds it.
    String text(final String feature) {
        final StringBuilder sb = new StringBuilder("baseline: ").append(baseline).append(" (")
                .append(baselineValues).append(" values); median ").append(ActivityScoring.shown(feature, median));
        if (!Double.isNaN(mad)) {
            sb.append("; MAD ").append(ActivityScoring.round(mad));
        }
        sb.append("; spread ").append(spread).append("; robust z ").append(ActivityScoring.round(z))
                .append(" against a threshold of ").append(ActivityScoring.round(threshold)).append("; guards: ");
        final List<String> checked = new ArrayList<>();
        guards.forEach(guard -> checked.add(guard.name() + ": " + guard.outcome()));
        sb.append(String.join("; ", checked));
        return sb.toString();
    }

    /// @param feature The finding's feature.
    /// @return It as the JSON result gives it.
    Map<String, Object> json(final String feature) {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("baseline", baseline);
        map.put("baseline_values", baselineValues);
        map.put("median", ActivityScoring.shown(feature, median));
        if (!Double.isNaN(mad)) {
            map.put("mad", ActivityScoring.round(mad));
        }
        map.put("spread", spread);
        map.put("robust_z", ActivityScoring.round(z));
        map.put("threshold", threshold);
        map.put("guards", guards.stream().map(guard -> Map.<String, Object>of("guard", guard.name(), "outcome",
                guard.outcome(), "passed", guard.passed())).toList());
        return map;
    }


    // --------------------------------------------------------------------------------


    /// A guard checked, and its outcome.
    ///
    /// @param name    What it checks, e.g. `least change`.
    /// @param outcome What it found, e.g. `a change of 13, at least 10`.
    /// @param passed  True if it let the finding stand.
    record Guard(String name, String outcome, boolean passed) {

    }
}
