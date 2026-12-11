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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The survey's example records of the build's catalogued event types that step_sample steps directly when the
/// heads of the sample streams didn't step them (decided by the user, 2026-12-11: seen in a colleague's onboarding
/// test of a large positional feed, rare event types the survey had found were never stepped, and the verdict was
/// recorded clean all the same). Each event type not stepped is tried at up to [#MOST_TRIED] of its example records
/// in the sample streams, a round at a time (each type's first, then its second, ...), so the records stepped past
/// the call's limit are bounded by the catalogue's size.
///
/// An event type whose example record was stepped is covered, whatever the record wrote: it went through the
/// pipeline, and any error it met counts in the verdict (decided by the user, 2026-12-12: an existing feed's own
/// pipeline writes its own TypeIds, `login` for the catalogue's `Authenticate-Login`, and its rare records were
/// stepped, yet the verdict was partial). What its examples wrote is said ([#STEPPED_AT_EXAMPLE]), not blocking.
/// One with an example record in the sample none of which could be stepped (the call's time ran out first, or the
/// record wasn't in its stream) is unproven: step_sample's verdict is then `partial`, not recorded, unless the agent
/// passes the types, once the user is told, to accept.
final class ExampleSteps {

    /// The most example records of one event type tried.
    static final int MOST_TRIED = 3;
    /// The result's key, on a `not_stepped` entry, for the example records tried.
    static final String EXAMPLE_RECORDS = "example_records";
    /// The result's key for the event types not stepped whose example records were: what each record wrote.
    static final String STEPPED_AT_EXAMPLE = "stepped_at_example";

    private static final Pattern TYPE_ID = Pattern.compile(
            "<(?:[\\w.-]+:)?TypeId(?:\\s[^>]*)?>\\s*([^<]*?)\\s*</(?:[\\w.-]+:)?TypeId>");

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
    /// @return The TypeIds of the event types not stepped that have an example record in the sample none of which
    /// could be stepped, in the catalogue's order.
    List<String> unproven(final SteppedEventTypes eventTypes) {
        return eventTypes.notStepped().stream()
                .filter(typeId -> inSample.containsKey(typeId) && steppedOf(typeId).isEmpty())
                .toList();
    }

    /// @param eventTypes The catalogued event types and those stepped.
    /// @return The TypeIds of the event types not stepped whose example records were stepped, in the catalogue's
    /// order: covered, as their records went through the pipeline.
    Set<String> atExample(final SteppedEventTypes eventTypes) {
        final Set<String> out = new LinkedHashSet<>();
        eventTypes.notStepped().stream()
                .filter(typeId -> inSample.containsKey(typeId) && !steppedOf(typeId).isEmpty())
                .forEach(out::add);
        return out;
    }

    /// Says, on each `not_stepped` entry of an unproven event type, why its example records couldn't be stepped,
    /// in place of the search's reason, and lists them ([#EXAMPLE_RECORDS]); moves each event type stepped at its
    /// examples from `not_stepped` to [#STEPPED_AT_EXAMPLE], with what each of its example records wrote.
    ///
    /// @param result A step_sample result, with its `not_stepped`.
    /// @param wrote  What each record stepped wrote, by its key ([#wrote(String, boolean)]).
    void explain(final Map<String, Object> result, final Map<String, String> wrote) {
        if (!(result.get(SteppedEventTypes.NOT_STEPPED) instanceof final List<?> entries)) {
            return;
        }
        final List<Object> left = new ArrayList<>();
        final List<Map<String, Object>> atExample = new ArrayList<>();
        for (final Object entry : entries) {
            final String typeId = entry instanceof final Map<?, ?> map
                    ? String.valueOf(map.get("type_id"))
                    : null;
            if (typeId == null || !inSample.containsKey(typeId)) {
                left.add(entry);
                continue;
            }
            final List<String> stepped = steppedOf(typeId);
            if (stepped.isEmpty()) {
                @SuppressWarnings("unchecked") final Map<String, Object> one = (Map<String, Object>) entry;
                one.put("why", why(typeId));
                one.put(EXAMPLE_RECORDS, List.copyOf(tried.getOrDefault(typeId, Set.of())));
                left.add(one);
                continue;
            }
            final Map<String, Object> one = new LinkedHashMap<>();
            one.put("type_id", typeId);
            one.put("title", ((Map<?, ?>) entry).get("title"));
            final Map<String, String> records = new LinkedHashMap<>();
            stepped.forEach(key -> records.put(key, wrote.getOrDefault(key, "stepped")));
            one.put("records", records);
            atExample.add(one);
        }
        if (left.isEmpty()) {
            result.remove(SteppedEventTypes.NOT_STEPPED);
        } else {
            result.put(SteppedEventTypes.NOT_STEPPED, left);
        }
        if (!atExample.isEmpty()) {
            result.put(STEPPED_AT_EXAMPLE, atExample);
        }
    }

    /// @param output     What a record's step wrote at the pipeline's output element.
    /// @param passedOver True if a source type group's pipeline passed it over.
    /// @return What it wrote, plainly: `TypeId login`, `an event with no TypeId`, `no event`, or `passed over`.
    static String wrote(final String output, final boolean passedOver) {
        if (passedOver) {
            return "passed over (another source type's record)";
        }
        final Set<String> typeIds = new LinkedHashSet<>();
        final Matcher matcher = TYPE_ID.matcher(output == null
                ? ""
                : output);
        while (matcher.find()) {
            typeIds.add(matcher.group(1));
        }
        if (!typeIds.isEmpty()) {
            return "TypeId " + String.join(", ", typeIds);
        }
        return EventXml.countEvents(output) > 0
                ? "an event with no TypeId"
                : "no event";
    }

    // The example records of an event type that were stepped and found in their streams.
    private List<String> steppedOf(final String typeId) {
        final List<String> stepped = new ArrayList<>(tried.getOrDefault(typeId, Set.of()));
        stepped.retainAll(reached);
        stepped.removeAll(notFound);
        return stepped;
    }

    // Why an unproven event type's example records couldn't be stepped.
    private String why(final String typeId) {
        final List<String> stepped = new ArrayList<>(tried.getOrDefault(typeId, Set.of()));
        stepped.retainAll(reached);
        if (stepped.isEmpty()) {
            return "its example record from the survey wasn't reached: the call's time for stepping ran out first";
        }
        return "its example record(s) from the survey weren't found in their stream" + (stopped
                ? " (the call's time for stepping ran out before the rest)"
                : "");
    }
}
