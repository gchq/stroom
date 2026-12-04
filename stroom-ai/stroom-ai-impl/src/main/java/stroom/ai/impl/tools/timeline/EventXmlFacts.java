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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.tools.timeline.EventXmlClassifier.Classified;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// What a timeline takes from events' Events XML, by `streamId:eventId`: each event's classification
/// ([EventXmlClassifier]) and its values at the paths asked ([EventXmlPaths]), never the XML itself. Worked out
/// once from an event's XML, so they can be kept with the chat ([TimelineXmlCache]) and an event's XML needn't be read
/// again.
final class EventXmlFacts {

    /// No event's XML read.
    static final EventXmlFacts NONE = new EventXmlFacts(Map.of());

    private final Map<String, Fact> facts;

    /// @param facts Each event's facts, by `streamId:eventId`.
    EventXmlFacts(final Map<String, Fact> facts) {
        this.facts = Collections.unmodifiableMap(new LinkedHashMap<>(facts));
    }

    /// @param xml       Events' XML, by `streamId:eventId`.
    /// @param pathLists The path lists whose values are wanted (each as [EventXmlPaths#value] reads it).
    /// @return The events' facts, worked out from their XML.
    static EventXmlFacts of(final Map<String, String> xml, final Collection<List<String>> pathLists) {
        final Map<String, Fact> facts = new LinkedHashMap<>();
        xml.forEach((key, text) -> facts.put(key, Fact.of(text, pathLists)));
        return new EventXmlFacts(facts);
    }

    /// @param key An event's `streamId:eventId`.
    /// @return True if its XML was read.
    boolean has(final String key) {
        return facts.containsKey(key);
    }

    /// @return True if no event's XML was read.
    boolean isEmpty() {
        return facts.isEmpty();
    }

    /// @return How many events' XML was read.
    int size() {
        return facts.size();
    }

    /// @return The events read, by `streamId:eventId`.
    Set<String> keys() {
        return facts.keySet();
    }

    /// @param key An event's `streamId:eventId`.
    /// @return What its XML classifies it as; empty if it wasn't read, or isn't an event with an EventDetail.
    Optional<Classified> classified(final String key) {
        final Fact fact = facts.get(key);
        return fact == null
                ? Optional.empty()
                : Optional.ofNullable(fact.classified());
    }

    /// @param key   An event's `streamId:eventId`.
    /// @param paths The paths, the most telling first, as asked when its facts were worked out.
    /// @return The first path's text the event holds; empty if it holds none, or it wasn't read.
    Optional<String> value(final String key, final List<String> paths) {
        final Fact fact = facts.get(key);
        return fact == null
                ? Optional.empty()
                : Optional.ofNullable(fact.values().get(pathsKey(paths)));
    }

    /// @param more Other events' facts.
    /// @return These and those, those kept where an event is in both.
    EventXmlFacts with(final EventXmlFacts more) {
        final Map<String, Fact> all = new LinkedHashMap<>(facts);
        all.putAll(more.facts);
        return new EventXmlFacts(all);
    }

    /// @param paths A path list.
    /// @return It as one key, as facts hold its value.
    static String pathsKey(final List<String> paths) {
        return String.join("|", paths);
    }


    // --------------------------------------------------------------------------------


    /// What one event's XML gives.
    ///
    /// @param classified What it classifies it as, or null if it isn't an event with an EventDetail.
    /// @param values     Its values at the path lists worked out, by [#pathsKey]: null where it holds none.
    record Fact(Classified classified, Map<String, String> values) {

        /// Copies the map, keeping its nulls.
        Fact {
            values = values == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }

        /// @param xml       One event's Events XML.
        /// @param pathLists The path lists whose values are wanted.
        /// @return Its facts.
        static Fact of(final String xml, final Collection<List<String>> pathLists) {
            final Map<String, String> values = new LinkedHashMap<>();
            for (final List<String> paths : pathLists) {
                values.put(pathsKey(paths), EventXmlPaths.value(xml, paths).orElse(null));
            }
            return new Fact(EventXmlClassifier.classify(xml).orElse(null), values);
        }

        /// @param pathLists Path lists.
        /// @return True if the values at every one were worked out.
        boolean holds(final Collection<List<String>> pathLists) {
            return pathLists.stream().allMatch(paths -> values.containsKey(pathsKey(paths)));
        }

        /// @param xml       The event's Events XML.
        /// @param pathLists More path lists whose values are wanted.
        /// @return These facts with the values at those not worked out yet.
        Fact withValues(final String xml, final Collection<List<String>> pathLists) {
            final Map<String, String> more = new LinkedHashMap<>(values);
            for (final List<String> paths : pathLists) {
                if (!more.containsKey(pathsKey(paths))) {
                    more.put(pathsKey(paths), EventXmlPaths.value(xml, paths).orElse(null));
                }
            }
            return new Fact(classified, more);
        }
    }
}
