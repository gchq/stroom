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

import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.sample.RecordSplitter;
import stroom.meta.shared.Meta;

import java.util.List;
import java.util.Map;
import java.util.function.LongUnaryOperator;

/// A feed's streams listed newest first, and read as survey_feed reads a sample's streams: each part's head, then
/// windows further in where the part's records are a line each, as far as the part's size asks (the survey's depth,
/// [SurveyFeedTool]), within the call's time. What the documented search reads the whole feed through
/// ([DocumentedSearch]).
interface FeedParts {

    /// The most streams one call reads.
    int STREAMS_A_CALL = SurveyFeedTool.FIND_STREAMS;

    /// @param feed       The feed.
    /// @param streamType The stream type, e.g. `Raw Events`.
    /// @param below      Only streams of lower ids than this (the oldest read so far), or null for every one.
    /// @param most       The most streams listed.
    /// @return The streams, newest (highest id) first, those deleted or still being written left out.
    List<Meta> newest(String feed, String streamType, Long below, int most);

    /// Reads the streams at the survey's depth, in order, until the call's time is up.
    ///
    /// @param context         The call's context.
    /// @param feed            The feed.
    /// @param streams         The streams.
    /// @param sourceTypeField The source type field, where it is a part's meta attribute (`meta:<Attribute>`), laid
    ///                        over each record; else null or a record's field (nothing laid over).
    /// @param visitor         Takes each part's records read: its head, then each window.
    /// @return The streams read, and whether the call's time stopped the reading.
    Read read(ToolCallContext context, String feed, List<Meta> streams, String sourceTypeField, Visitor visitor);


    // --------------------------------------------------------------------------------


    /// Takes the records read from a part.
    interface Visitor {

        /// @param records Records read from a part: its head, or a window further in.
        void records(PartRecords records);
    }


    // --------------------------------------------------------------------------------


    /// Records read from a part of a stream.
    ///
    /// @param stream     The stream.
    /// @param part       The part, from 0.
    /// @param chunk      Its records, as split (their texts, and their structured views where the format has
    ///                   them).
    /// @param container  The container they are written back in ([RecordSplitter#inContainer]), or null for
    ///                   records that stand alone (a line each, under the chunk's header where it has one).
    /// @param partFields The part's meta attributes laid over each record (a `meta:` source type field), or none.
    /// @param location   A record's index in the part, by its index in the chunk.
    record PartRecords(long stream,
                       int part,
                       RecordSplitter.Chunk chunk,
                       String container,
                       Map<String, Object> partFields,
                       LongUnaryOperator location) {

        /// @param indexes Indexes of records in the chunk.
        /// @return Those records as a text the build's reading reads as the stream's: written back in their
        /// container, or a line each under the chunk's header.
        String text(final List<Integer> indexes) {
            final List<String> records = indexes.stream().map(index -> chunk.records().get(index)).toList();
            if (container != null) {
                return RecordSplitter.inContainer(container, records) + "\n";
            }
            return (chunk.header() == null
                    ? ""
                    : chunk.header() + "\n") + String.join("\n", records) + "\n";
        }
    }


    // --------------------------------------------------------------------------------


    /// What a call read.
    ///
    /// @param streamsRead The streams read (in part where the call's time ran out), in order.
    /// @param stopped     True when the call's time stopped the reading before every stream given was read.
    record Read(List<Long> streamsRead, boolean stopped) {

    }
}
