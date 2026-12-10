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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/// The one recorded sample a build's records are judged on when a call names no streams: the streams the
/// catalogue was checked against and kept, else the fewest of the survey's streams that hold every kind of event it
/// found within the catalogue's reading budget ([SampleCover#within]; decided by the user 2026-12-03, as the survey's
/// newest few missed most of a 24-hour sample's kinds), else the build's own sample streams. catalogue_event_types and
/// build_translation_xslt both read it, so a translation is checked on the records the catalogue judged. Seen in the
/// live-data review (2026-12-02): on an existing feed the catalogue read the survey's oldest streams and the
/// translation its newest, and once the survey read on, the translation was checked on streams the catalogue never
/// judged.
final class RecordedSample {

    private RecordedSample() {
        // Static methods only.
    }

    /// @param notes  The build's source notes, or null.
    /// @param plan   The build's plan: its own sample streams.
    /// @param builds The builds: their survey states.
    /// @param build  The build.
    /// @param most   The most of the build's own sample streams given.
    /// @param costs  What a stream costs to read, and the catalogue's budget ([SampleStreamTexts#costs()]; null for
    ///               no budget), asked for only where the survey's streams are picked.
    /// @return The streams: the catalogue's whole; none when the build has none of the three. The streams holding the
    /// records of documented event types the documented search found in the build's scope follow
    /// ([DocumentedTypes#joinedStreams]).
    static List<Long> streams(final Map<String, Object> notes,
                              final BuildPlan plan,
                              final TranslationBuilds builds,
                              final String build,
                              final int most,
                              final Supplier<SampleCover.Costs> costs) {
        final List<Long> picked = picked(notes, plan, builds, build, most, costs).streams();
        // The streams holding the records the documented search found in the build's scope join it (decided by the
        // user, 2026-12-05), so the translation is checked on them too.
        final List<Long> joined = DocumentedTypes.joinedStreams(notes).stream()
                .filter(stream -> !picked.contains(stream))
                .toList();
        if (picked.isEmpty() || joined.isEmpty()) {
            return picked;
        }
        final List<Long> out = new ArrayList<>(picked);
        out.addAll(joined);
        return out;
    }

    /// As [#streams], with which they are said.
    ///
    /// @param notes  The build's source notes, or null.
    /// @param plan   The build's plan: its own sample streams.
    /// @param builds The builds: their survey states.
    /// @param build  The build.
    /// @param most   The most of the build's own sample streams given.
    /// @param costs  What a stream costs to read, and the catalogue's budget (null for no budget), asked for only
    ///               where the survey's streams are picked.
    /// @return The streams, and, for the survey's, what they hold ([SampleCover.Read]; null for the others).
    static Picked picked(final Map<String, Object> notes,
                         final BuildPlan plan,
                         final TranslationBuilds builds,
                         final String build,
                         final int most,
                         final Supplier<SampleCover.Costs> costs) {
        final List<Long> catalogued = catalogueStreams(notes);
        if (!catalogued.isEmpty()) {
            return new Picked(catalogued, null);
        }
        // A survey's cover before the build's own newest streams (decided by the user 2026-12-03: a build that made
        // its own feed read its newest 5, and the survey's rarer kinds of event were never read).
        final List<Map<String, Object>> states = builds.surveyStatesInBuild(build);
        if (!states.isEmpty()) {
            final SampleCover.Read cover = SampleCover.within(states, null, costs.get());
            if (!cover.streams().isEmpty()) {
                return new Picked(cover.streams(), cover);
            }
        }
        return new Picked(plan.rawSampleStreams(build, most), null);
    }

    /// @param notes The build's source notes, or null.
    /// @return The streams the catalogue was last checked against and kept; none before it was.
    static List<Long> catalogueStreams(final Map<String, Object> notes) {
        if (notes == null) {
            return List.of();
        }
        return ids(JsonValues.listOrEmpty(CatalogueEventTypesTool.confirming(notes)
                .get(CatalogueEventTypesTool.STREAMS)));
    }

    private static List<Long> ids(final List<Object> values) {
        final List<Long> out = new ArrayList<>();
        for (final Object value : values) {
            try {
                final long id = (long) Double.parseDouble(String.valueOf(value));
                if (!out.contains(id)) {
                    out.add(id);
                }
            } catch (final NumberFormatException e) {
                // Not a stream id: left out.
            }
        }
        return out;
    }


    // --------------------------------------------------------------------------------


    /// A build's recorded sample.
    ///
    /// @param streams The streams.
    /// @param cover   How the survey's were picked, and the kinds of event read from their examples, or null for the
    ///                catalogue's or the build's own.
    record Picked(List<Long> streams, SampleCover.Read cover) {

        /// @return How the survey's were picked, said; null for the catalogue's or the build's own.
        Map<String, Object> said() {
            return cover == null
                    ? null
                    : cover.said();
        }
    }
}
