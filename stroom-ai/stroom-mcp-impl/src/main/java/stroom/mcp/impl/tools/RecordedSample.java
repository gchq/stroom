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

/// The one recorded sample a build's records are judged on when a call names no streams: the streams the
/// catalogue was checked against and kept, else the build's own sample streams, else the fewest of the survey's
/// streams that hold every kind of event it found ([SampleCover], up to [#MOST_COVER]; decided by the user
/// 2026-12-03, as the survey's newest few missed most of a 24-hour sample's kinds). catalogue_event_types and
/// build_translation_xslt both read it, so a translation is checked on the records the catalogue judged. Seen in the
/// live-data review (2026-12-02): on an existing feed the catalogue read the survey's oldest streams and the
/// translation its newest, and once the survey read on, the translation was checked on streams the catalogue never
/// judged.
final class RecordedSample {

    /// The most of the survey's streams read to hold its kinds of event.
    static final int MOST_COVER = CatalogueReading.MOST_STREAM_IDS;

    private RecordedSample() {
        // Static methods only.
    }

    /// @param notes  The build's source notes, or null.
    /// @param plan   The build's plan: its own sample streams.
    /// @param builds The builds: their survey states.
    /// @param build  The build.
    /// @param most   The most of the build's own sample streams given.
    /// @return The streams: the catalogue's whole; none when the build has none of the three.
    static List<Long> streams(final Map<String, Object> notes,
                              final BuildPlan plan,
                              final TranslationBuilds builds,
                              final String build,
                              final int most) {
        return picked(notes, plan, builds, build, most).streams();
    }

    /// As [#streams], with which they are said.
    ///
    /// @param notes  The build's source notes, or null.
    /// @param plan   The build's plan: its own sample streams.
    /// @param builds The builds: their survey states.
    /// @param build  The build.
    /// @param most   The most of the build's own sample streams given.
    /// @return The streams, and, for the survey's, the shapes they hold ([SampleCover.Cover#said()]; null for the
    /// others).
    static Picked picked(final Map<String, Object> notes,
                         final BuildPlan plan,
                         final TranslationBuilds builds,
                         final String build,
                         final int most) {
        final List<Long> catalogued = catalogueStreams(notes);
        if (!catalogued.isEmpty()) {
            return new Picked(catalogued, null);
        }
        final List<Long> own = plan.rawSampleStreams(build, most);
        if (!own.isEmpty()) {
            return new Picked(own, null);
        }
        final List<Map<String, Object>> states = builds.surveyStatesInBuild(build);
        if (states.isEmpty()) {
            return new Picked(List.of(), null);
        }
        final SampleCover.Cover cover = SampleCover.of(states, MOST_COVER);
        return new Picked(cover.streams(), cover.streams().isEmpty()
                ? null
                : cover.said());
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
    /// @param said    How the survey's were picked ([SampleCover.Cover#said()]), or null for the catalogue's or the
    ///                build's own.
    record Picked(List<Long> streams, Map<String, Object> said) {

    }
}
