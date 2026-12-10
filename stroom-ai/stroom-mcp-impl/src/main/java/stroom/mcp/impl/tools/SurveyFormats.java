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

import stroom.ai.impl.tools.sample.RecordSplitter;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// The one decision of what formats a survey call reads its records as, seeded from the survey's state and shared
/// with the workers that read its streams (review #3, 2026-12-04: it was spread over the stream fetches, the
/// survey's format for weak parts and the survey doc's merge).
///
/// **Every part is read in its own format** (decided by the user, 2026-12-04: a format per source type): a feed
/// whose sources write different envelopes (JSON arrays and delimited lines, say) has each part read as it is
/// written, never skipped for being of another format than the survey's first. The survey's format (its state's
/// `format`) is the format of the first part read whose records the survey counts (within a build's scope, the
/// group's), or the group's format kept from an earlier call; [#formats()] counts the records read of each.
///
/// **Weak parts** (decided 2026-12-03): a part's format told only by how its lines compare (delimited, or no format:
/// unknown text) from fewer than [#FORMAT_LINES] lines is weakly decided. Such parts are held until the survey has
/// that many lines (or a part of a line format told surely), the line format decided over them together, and each
/// read as it where its lines split so. Seen in eval case 142 (2026-12-03): a first part of two lines, each with
/// " - " as often, read as delimited, and every later part of one line ("unknown text, not delimited") skipped, its
/// rarer kinds of event never seen.
///
/// **For the workers**: the line format the first stream with records was split by ([#known()]), which later
/// streams' lines are split by where they read the same way, and whether that stream's first part was a JSON array
/// ([#arrays()]), so a later stream's part can be read as whole events at once rather than its head read first. Both
/// are fixed once told, on the call's own thread before any worker starts, so the survey is the same however many
/// workers read.
final class SurveyFormats {

    /// The fewest lines a format told by how its lines compare is decided over.
    static final int FORMAT_LINES = 10;

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SurveyFormats.class);
    // Formats told by how a part's lines compare, not by each line's own syntax (JSON, XML, syslog, CEF...).
    private static final Set<String> COMPARED = Set.of(RecordSplitter.DELIMITED, RecordSplitter.UNKNOWN_TEXT);

    // The lines of the parts held, to decide the line format over.
    private final List<String> lines = new ArrayList<>();
    // The records read of each format, in the order first read.
    private final Map<String, Long> formats = new LinkedHashMap<>();
    private boolean settled;
    private String lineFormat;
    private RecordSplitter.Detected detected;
    private int readAs;
    // The survey's format: seeded from its state (a group's), else the first part's whose records it counts.
    private String format;
    // For the workers: fixed once the first stream with records is read.
    private boolean told;
    private RecordSplitter.Detected known;
    private boolean arrays;

    /// @param seeded The survey's format kept from an earlier call where it is the call's own (a build's group's
    ///               format), or null to take the first part's whose records the call counts.
    SurveyFormats(final String seeded) {
        this.format = seeded;
    }

    /// @param chunk A part's records.
    /// @return Whether its format is weakly decided: told by how its lines compare, from fewer than
    /// [#FORMAT_LINES] lines, each record one line and no header.
    static boolean weak(final RecordSplitter.Chunk chunk) {
        return chunk != null
               && COMPARED.contains(chunk.format())
               && chunk.records().size() < FORMAT_LINES
               && chunk.header() == null
               && chunk.records().stream().noneMatch(record -> record.indexOf('\n') >= 0);
    }

    /// Learns, from the first stream to give records, what the workers split later streams by.
    ///
    /// @param hasRecords  Whether the stream gave records.
    /// @param itsDetected The line format it was split by, or null for text not of lines.
    /// @param array       Whether its first part with records was a JSON array.
    void learn(final boolean hasRecords, final RecordSplitter.Detected itsDetected, final boolean array) {
        if (told || !hasRecords) {
            return;
        }
        told = true;
        known = itsDetected;
        arrays = array;
    }

    /// @return Whether the workers' line format has been learnt ([#learn]).
    boolean told() {
        return told;
    }

    /// @return The line format later streams' lines are split by where they read the same way, or null.
    RecordSplitter.Detected known() {
        return known;
    }

    /// @return Whether the first stream with records began as a JSON array: a later part is read as whole events at
    /// once, its head not read first.
    boolean arrays() {
        return arrays;
    }

    /// @return Whether the line format weak parts are read as is decided.
    boolean settled() {
        return settled;
    }

    /// Holds a weakly-decided part's lines, to decide the line format over.
    ///
    /// @param chunk The part's records.
    void hold(final RecordSplitter.Chunk chunk) {
        lines.addAll(chunk.records());
    }

    /// @return Whether enough lines are held to decide the line format over.
    boolean enoughLines() {
        return lines.size() >= FORMAT_LINES;
    }

    /// Decides the line format over the lines held together.
    void settleOverLines() {
        settled = true;
        if (lines.isEmpty()) {
            return;
        }
        try {
            final RecordSplitter.Split split = RecordSplitter.splitFor(String.join("\n", lines), lines.size(),
                    false, null);
            detected = split.detected();
            lineFormat = split.chunk().format();
        } catch (final RuntimeException e) {
            // Lines that split no way together: each part read as it reads on its own.
            LOGGER.debug("No format over the survey's lines together: {}", e.getMessage());
        }
    }

    /// Decides the line format as a part of a format told surely reads.
    ///
    /// @param chunk       That part's records.
    /// @param itsDetected The line format it was split by, or null for text not of lines.
    void settleBy(final RecordSplitter.Chunk chunk, final RecordSplitter.Detected itsDetected) {
        settled = true;
        lineFormat = chunk.format();
        detected = itsDetected != null && lineFormat.equals(itsDetected.format())
                ? itsDetected
                : null;
    }

    /// @param chunk A part's records (null when it gave none).
    /// @return The part read as the decided line format where it is weakly decided as another and its lines split
    /// so; else as it was, in its own format.
    RecordSplitter.Chunk asLines(final RecordSplitter.Chunk chunk) {
        if (loneHeader(chunk)) {
            return loneLineAsRecord(chunk);
        }
        if (!settled || lineFormat == null || detected == null || !weak(chunk) || chunk.format().equals(lineFormat)
            || Boolean.TRUE.equals(detected.info().get("has_header"))
            || detected.info().get("header_directive") != null) {
            return chunk;
        }
        try {
            final RecordSplitter.Chunk read = RecordSplitter.splitLinesAs(chunk.records(), detected,
                    chunk.records().size());
            if (read.records().size() != chunk.records().size()) {
                return chunk;
            }
            readAs++;
            return read;
        } catch (final RuntimeException e) {
            // Its lines don't split as the decided line format's: read in its own.
            LOGGER.debug("A part not read as {}: {}", lineFormat, e.getMessage());
            return chunk;
        }
    }

    // Whether a part's one line was read as a header, with no record under it: alone, nothing tells it from one.
    private static boolean loneHeader(final RecordSplitter.Chunk chunk) {
        return chunk != null && chunk.header() != null && chunk.records().isEmpty()
               && chunk.header().indexOf('\n') < 0;
    }

    // A part's lone line, read as a header, read as a record where the decided line format is the part's and has no
    // header (seen 2026-12-04: a stream's first part of one record, read as a header, and the survey counted one
    // record short); a header where the format has one, as a file of only its header is.
    private RecordSplitter.Chunk loneLineAsRecord(final RecordSplitter.Chunk chunk) {
        if (!settled || detected == null || !chunk.format().equals(lineFormat)
            || Boolean.TRUE.equals(detected.info().get("has_header"))
            || detected.info().get("header_directive") != null) {
            return chunk;
        }
        try {
            final RecordSplitter.Chunk read = RecordSplitter.splitLinesAs(List.of(chunk.header()), detected, 1);
            if (read.records().size() != 1) {
                return chunk;
            }
            readAs++;
            return read;
        } catch (final RuntimeException e) {
            LOGGER.debug("A lone line not read as {}: {}", lineFormat, e.getMessage());
            return chunk;
        }
    }

    /// @return How many parts were read as the decided line format, too short to tell their own.
    int readAs() {
        return readAs;
    }

    /// @return The line format weak parts are read as, or null.
    String lineFormat() {
        return lineFormat;
    }

    /// Counts a part's records the survey read, in the part's format.
    ///
    /// @param partFormat The part's format.
    /// @param records    Its records the survey counts (within a build's scope, the scope's).
    void read(final String partFormat, final long records) {
        if (records <= 0) {
            return;
        }
        if (format == null) {
            format = partFormat;
        }
        formats.merge(partFormat, records, Long::sum);
    }

    /// @return The survey's format: the group's kept from an earlier call, else the first part's whose records the
    /// call counted; null before any.
    String format() {
        return format;
    }

    /// @return The records read of each format, in the order first read.
    Map<String, Long> formats() {
        return formats;
    }

    /// @return Whether the call read records of more than one format.
    boolean mixed() {
        return formats.size() > 1;
    }
}
