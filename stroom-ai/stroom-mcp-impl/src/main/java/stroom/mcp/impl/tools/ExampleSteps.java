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

import stroom.ai.impl.tools.streams.SteppingWalks;
import stroom.pipeline.shared.stepping.StepLocation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// The survey's example records of the build's catalogued event types that step_sample steps directly when the
/// heads of the sample streams didn't step them (decided by the user, 2026-12-11: seen in a colleague's onboarding
/// test of a large positional feed, rare event types the survey had found were never stepped, and the verdict was
/// recorded clean all the same). Each event type not stepped is tried at up to [#MOST_TRIED] of its example records
/// in the sample streams, a round at a time (each type's first, then its second, ...), so the records stepped past
/// the call's limit are bounded by the catalogue's size.
///
/// An event type with an example record in the sample that still wasn't stepped is unproven: step_sample's verdict
/// is then `partial`, not recorded, unless the agent passes the types, once the user is told, to accept.
final class ExampleSteps {

    /// The most example records of one event type tried.
    static final int MOST_TRIED = 3;
    /// The result's key, on a `not_stepped` entry, for the example records tried.
    static final String EXAMPLE_RECORDS = "example_records";

    // Each event type's example records in the sample streams, by TypeId, in the order the survey judged them.
    private final Map<String, List<StepLocation>> inSample;
    // The record keys tried for each event type, by TypeId.
    private final Map<String, Set<String>> tried = new LinkedHashMap<>();
    // The record keys stepped (in this call, for any reason), and of those the ones that weren't in their stream.
    private final Set<String> reached = new LinkedHashSet<>();
    private final Set<String> notFound = new LinkedHashSet<>();
    // Whether the call's time ran out before every example to try was.
    private boolean stopped;

    private ExampleSteps(final Map<String, List<StepLocation>> inSample) {
        this.inSample = inSample;
    }

    /// @return Examples of no event type: nothing to step.
    static ExampleSteps none() {
        return new ExampleSteps(Map.of());
    }

    /// @param byType    The survey's example records of each catalogued event type, by TypeId.
    /// @param streamIds The sample streams: examples in any other are left out.
    /// @return The examples in the sample streams.
    static ExampleSteps of(final Map<String, List<StepLocation>> byType, final Collection<Long> streamIds) {
        final Map<String, List<StepLocation>> inSample = new LinkedHashMap<>();
        byType.forEach((typeId, locations) -> {
            final List<StepLocation> kept = locations.stream()
                    .filter(location -> streamIds.contains(location.getMetaId()))
                    .distinct()
                    .toList();
            if (!kept.isEmpty()) {
                inSample.put(typeId, kept);
            }
        });
        return new ExampleSteps(inSample);
    }

    /// @return True where no event type has an example record in the sample streams.
    boolean isEmpty() {
        return inSample.isEmpty();
    }

    /// The example records to step in one round: the `round`th of each event type not yet stepped, in stream
    /// order, each record once. A record already stepped (in a stream's head, say) is counted as tried for its event
    /// type, not stepped again.
    ///
    /// @param round      The round, from 0.
    /// @param notStepped The TypeIds of the event types not stepped yet.
    /// @param stepped    The keys of the records stepped so far.
    /// @return The records to step.
    List<StepLocation> round(final int round, final List<String> notStepped, final Set<String> stepped) {
        final Set<StepLocation> out = new LinkedHashSet<>();
        for (final String typeId : notStepped) {
            final List<StepLocation> locations = inSample.getOrDefault(typeId, List.of());
            if (round >= locations.size()) {
                continue;
            }
            final StepLocation location = locations.get(round);
            final String key = SteppingWalks.recordKey(location.getMetaId(), location);
            tried.computeIfAbsent(typeId, ignored -> new LinkedHashSet<>()).add(key);
            if (stepped.contains(key)) {
                reached.add(key);
            } else {
                out.add(location);
            }
        }
        return PipelineStepping.inStreamOrder(List.copyOf(out));
    }

    /// Notes an example record stepped.
    ///
    /// @param location The record.
    /// @param found    False if its stream didn't hold it.
    void reached(final StepLocation location, final boolean found) {
        final String key = SteppingWalks.recordKey(location.getMetaId(), location);
        reached.add(key);
        if (!found) {
            notFound.add(key);
        }
    }

    /// Notes that the call's time ran out before every example to try was stepped.
    void stopped() {
        stopped = true;
    }

    /// @param eventTypes The catalogued event types and those stepped.
    /// @return The TypeIds of the event types not stepped that have an example record in the sample, in the
    /// catalogue's order.
    List<String> unproven(final SteppedEventTypes eventTypes) {
        return eventTypes.notStepped().stream()
                .filter(inSample::containsKey)
                .toList();
    }

    /// Says, on each `not_stepped` entry of an unproven event type, why its example records didn't step it, in
    /// place of the search's reason, and lists them ([#EXAMPLE_RECORDS]).
    ///
    /// @param result   A step_sample result, with its `not_stepped`.
    /// @param unproven The unproven event types ([#unproven]).
    void explain(final Map<String, Object> result, final List<String> unproven) {
        if (!(result.get(SteppedEventTypes.NOT_STEPPED) instanceof final List<?> entries)) {
            return;
        }
        for (final Object entry : entries) {
            if (entry instanceof final Map<?, ?> map && unproven.contains(String.valueOf(map.get("type_id")))) {
                @SuppressWarnings("unchecked") final Map<String, Object> one = (Map<String, Object>) map;
                final String typeId = String.valueOf(map.get("type_id"));
                one.put("why", why(typeId));
                one.put(EXAMPLE_RECORDS, List.copyOf(tried.getOrDefault(typeId, Set.of())));
            }
        }
    }

    // Why an unproven event type's example records didn't step it.
    private String why(final String typeId) {
        final List<String> stepped = new ArrayList<>(tried.getOrDefault(typeId, Set.of()));
        stepped.retainAll(reached);
        final List<String> found = new ArrayList<>(stepped);
        found.removeAll(notFound);
        final String rest = stopped
                ? " (the call's time for stepping ran out before the rest)"
                : "";
        if (stepped.isEmpty()) {
            return "its example record from the survey wasn't reached: the call's time for stepping ran out first";
        }
        if (found.isEmpty()) {
            return "its example record(s) from the survey weren't found in their stream" + rest;
        }
        return "its example record(s) from the survey were stepped but wrote no event of it: the translation "
               + "gives them another TypeId, or passes them over" + rest;
    }
}
