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
import java.util.List;
import java.util.Set;

/// The line format a survey reads its records as, decided over the survey's lines together (decided by the user,
/// 2026-12-03), not by its first part alone. A part's format told only by how its lines compare (delimited, or no
/// format: unknown text) from fewer than [#FORMAT_LINES] lines is weakly decided: such parts are held until the
/// survey has that many lines (or a part of a format told surely), the format decided over them together, and each
/// read as it. Once decided, a later part of a weakly-decided format is read as the survey's format, not skipped.
/// Seen in eval case 142 (2026-12-03): a first part of two lines, each with " - " as often, read as delimited, and
/// every later part of one line ("unknown text, not delimited") skipped, its rarer kinds of event never seen.
final class SurveyFormat {

    /// The fewest lines a format told by how its lines compare is decided over.
    static final int FORMAT_LINES = 10;

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SurveyFormat.class);
    // Formats told by how a part's lines compare, not by each line's own syntax (JSON, XML, syslog, CEF...).
    private static final Set<String> COMPARED = Set.of(RecordSplitter.DELIMITED, RecordSplitter.UNKNOWN_TEXT);

    // The lines of the parts held, to decide the format over.
    private final List<String> lines = new ArrayList<>();
    private boolean settled;
    private String format;
    private RecordSplitter.Detected detected;
    private int readAs;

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

    /// @return Whether the survey's format is decided.
    boolean settled() {
        return settled;
    }

    /// @return The survey's format once decided (null if it was decided over no lines).
    String format() {
        return format;
    }

    /// Holds a weakly-decided part's lines, to decide the format over.
    ///
    /// @param chunk The part's records.
    void hold(final RecordSplitter.Chunk chunk) {
        lines.addAll(chunk.records());
    }

    /// @return Whether enough lines are held to decide the format over.
    boolean enoughLines() {
        return lines.size() >= FORMAT_LINES;
    }

    /// Decides the format over the lines held together.
    void settleOverLines() {
        settled = true;
        if (lines.isEmpty()) {
            return;
        }
        try {
            final RecordSplitter.Split split = RecordSplitter.splitFor(String.join("\n", lines), lines.size(),
                    false, null);
            detected = split.detected();
            format = split.chunk().format();
        } catch (final RuntimeException e) {
            // Lines that split no way together: each part read as it reads on its own.
            LOGGER.debug("No format over the survey's lines together: {}", e.getMessage());
        }
    }

    /// Decides the format as a part of a format told surely reads.
    ///
    /// @param chunk       That part's records.
    /// @param itsDetected The line format it was split by, or null for text not of lines.
    void settleBy(final RecordSplitter.Chunk chunk, final RecordSplitter.Detected itsDetected) {
        settled = true;
        format = chunk.format();
        detected = itsDetected != null && format.equals(itsDetected.format())
                ? itsDetected
                : null;
    }

    /// @param chunk A part's records (null when it gave none).
    /// @return The part read as the survey's format where it is weakly decided as another and its lines split so;
    /// else as it was.
    RecordSplitter.Chunk asSurvey(final RecordSplitter.Chunk chunk) {
        if (!settled || format == null || detected == null || !weak(chunk) || chunk.format().equals(format)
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
            // Its lines don't split as the survey's: it reads as another format (said, and skipped).
            LOGGER.debug("A part not read as {}: {}", format, e.getMessage());
            return chunk;
        }
    }

    /// @return How many parts were read as the survey's format, too short to tell their own.
    int readAs() {
        return readAs;
    }
}
