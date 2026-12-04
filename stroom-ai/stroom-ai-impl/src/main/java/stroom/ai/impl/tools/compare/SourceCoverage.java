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

import stroom.ai.impl.tools.compare.ActivityProfiles.Day;
import stroom.ai.impl.tools.compare.ActivityProfiles.Population;
import stroom.ai.impl.tools.compare.ActivityScoring.SourceData;
import stroom.ai.impl.tools.compare.ActivityScoring.Spec;
import stroom.ai.impl.workspace.ToolDeadline;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/// A silenced sensor in `compare_activity` (decided by the user 2026-11-27): the share of the person's active days on
/// which each of their usual sources reports them, a daily feature ([#FEATURE]) scored as any other, so a drop while
/// the source still reports for others is a finding. A day counts for a source where the person was active in
/// another source and the source held data that day (a day it holds none, for anyone, is an outage, not scored, as
/// any feature's); its value is 1 where the source has the person's events, else 0, so a window's mean is the share.
/// A source is usual for the person where it reported them on at least [#USUAL_SHARE] of their active days in the
/// baseline (at least [#MIN_ACTIVE_DAYS] of them). With one source there is nothing to be active in elsewhere.
final class SourceCoverage {

    /// The feature's name.
    static final String FEATURE = "coverage";
    /// How the result names it.
    static final String LABEL = "Share of the person's active days (in other sources) this source reported them";
    /// The share of the person's active baseline days a source must report them on to be usual for them.
    static final double USUAL_SHARE = 0.5;
    /// The fewest active baseline days (in other sources) a source's usual share is judged on.
    static final int MIN_ACTIVE_DAYS = 10;

    private SourceCoverage() {
        // Static only.
    }

    /// Adds the feature to each source usual for the person.
    ///
    /// @param spec The periods.
    /// @param data Each source's aggregates.
    /// @return The sources' aggregates, the usual ones with the feature.
    static List<SourceData> apply(final Spec spec, final List<SourceData> data) {
        if (data.size() < 2) {
            return data;
        }
        final List<SourceData> out = new ArrayList<>(data);
        for (int i = 0; i < data.size(); i++) {
            final SortedMap<LocalDate, Double> series = series(spec, data, i);
            if (series != null) {
                final Map<String, SortedMap<LocalDate, Double>> extra = new LinkedHashMap<>(data.get(i).extra());
                extra.put(FEATURE, series);
                out.set(i, data.get(i).withExtra(extra));
            }
        }
        return out;
    }

    /// One source's coverage of the person's active days, from the baseline's start to the window's end.
    ///
    /// @param spec   The periods.
    /// @param data   Each source's aggregates.
    /// @param source The source, by its place.
    /// @return Each counted day's value (1 reported, 0 not); null if the source isn't usual for the person.
    static SortedMap<LocalDate, Double> series(final Spec spec, final List<SourceData> data, final int source) {
        final SourceData own = data.get(source);
        final SortedMap<LocalDate, Double> series = new TreeMap<>();
        int baselineDays = 0;
        int baselineReported = 0;
        for (LocalDate date = spec.baselineFrom(); date.isBefore(spec.windowTo()); date = date.plusDays(1)) {
            ToolDeadline.checkStop();
            if (!activeElsewhere(data, source, date) || !held(own, date)) {
                continue;
            }
            final boolean reported = active(own, date);
            series.put(date, reported
                    ? 1.0
                    : 0.0);
            if (date.isBefore(spec.baselineTo())) {
                baselineDays++;
                if (reported) {
                    baselineReported++;
                }
            }
        }
        return baselineDays >= MIN_ACTIVE_DAYS && baselineReported >= USUAL_SHARE * baselineDays
                ? series
                : null;
    }

    /// @param direction The change's direction.
    /// @return The obvious other reading of a change in the share.
    static String alternative(final double direction) {
        return direction < 0
                ? "The person worked where the source doesn't reach (another device, remote access, a new role), or "
                  + "its agent on their host stopped reporting (stopped, removed or broken) while it still reports "
                  + "for others: check the host's agent."
                : "The source reaching more of the person's work: a new agent or device, or a source that was "
                  + "missing them restored.";
    }

    // The person active that day in a source other than this one.
    private static boolean activeElsewhere(final List<SourceData> data, final int source, final LocalDate date) {
        for (int i = 0; i < data.size(); i++) {
            if (i != source && active(data.get(i), date)) {
                return true;
            }
        }
        return false;
    }

    private static boolean active(final SourceData data, final LocalDate date) {
        final Day day = data.days().get(date);
        return day != null && day.events() > 0;
    }

    // The source held data that day, for anyone (as a day is scored: by its population, else the person's own).
    private static boolean held(final SourceData data, final LocalDate date) {
        if (data.population().isEmpty()) {
            return data.days().containsKey(date);
        }
        final Population population = data.population().get(date);
        return population != null && population.events() > 0;
    }
}
