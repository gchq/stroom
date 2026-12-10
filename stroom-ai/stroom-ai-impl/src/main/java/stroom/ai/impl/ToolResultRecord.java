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

package stroom.ai.impl;

import stroom.ai.impl.downloads.DownloadOffer;

import java.util.List;
import java.util.Map;

/// The result of a tool call, as stored (as JSON) in a TOOL_RESULT message.
///
/// @param callId     The model's id for the call.
/// @param tool       The tool's name, as the model saw it.
/// @param error      True if the call failed or was not run.
/// @param text       What the model was given: the whole result, or a stub if it was too large.
/// @param path       The workspace file holding the whole result, if it was too large to give in full.
/// @param chars      The length of the whole result.
/// @param durationMs  How long the call took.
/// @param userActions Steps that are the user's, checked by Stroom, to show as buttons, or null if none.
/// @param charts      The Mermaid block of each chart the text gives the model a marker of, by the chart's id, for
///                    the chat to draw where the model puts the marker in its answer
///                    ([stroom.ai.shared.AiChartMarkers]), or null if none.
/// @param downloads   The files the call offered for download, for the chat to show as cards where the model puts
///                    the offer's marker in its answer ([stroom.ai.shared.AiDownloadMarkers]), and to serve from
///                    when the user downloads them, or null if none.
public record ToolResultRecord(String callId,
                               String tool,
                               boolean error,
                               String text,
                               String path,
                               long chars,
                               long durationMs,
                               List<UserActionRecord> userActions,
                               Map<String, String> charts,
                               DownloadOffer downloads) {

    /// A result with charts and no files offered.
    ///
    /// @param callId      The model's id for the call.
    /// @param tool        The tool's name, as the model saw it.
    /// @param error       True if the call failed or was not run.
    /// @param text        What the model was given.
    /// @param path        The workspace file holding the whole result, if it was too large to give in full.
    /// @param chars       The length of the whole result.
    /// @param durationMs  How long the call took.
    /// @param userActions Steps that are the user's, or null if none.
    /// @param charts      The Mermaid block of each chart the text gives a marker of, by id, or null if none.
    public ToolResultRecord(final String callId,
                            final String tool,
                            final boolean error,
                            final String text,
                            final String path,
                            final long chars,
                            final long durationMs,
                            final List<UserActionRecord> userActions,
                            final Map<String, String> charts) {
        this(callId, tool, error, text, path, chars, durationMs, userActions, charts, null);
    }

    /// A result with no charts.
    ///
    /// @param callId      The model's id for the call.
    /// @param tool        The tool's name, as the model saw it.
    /// @param error       True if the call failed or was not run.
    /// @param text        What the model was given.
    /// @param path        The workspace file holding the whole result, if it was too large to give in full.
    /// @param chars       The length of the whole result.
    /// @param durationMs  How long the call took.
    /// @param userActions Steps that are the user's, or null if none.
    public ToolResultRecord(final String callId,
                            final String tool,
                            final boolean error,
                            final String text,
                            final String path,
                            final long chars,
                            final long durationMs,
                            final List<UserActionRecord> userActions) {
        this(callId, tool, error, text, path, chars, durationMs, userActions, null, null);
    }
}
