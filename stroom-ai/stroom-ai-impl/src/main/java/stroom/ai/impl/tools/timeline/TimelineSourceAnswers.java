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

import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/// The user's answers to the timeline's sources form, kept in the chat's workspace by whose timeline it was (the
/// person or entity, in any case), so a later call for them naming no sources isn't asked again (chat 202,
/// 2026-11-30). The call that asked isn't given it: made again after each of its forms is answered, it is given
/// its own answers by the chat, and says how they were chosen as before. A new chat has its own workspace, so asks
/// afresh; the file survives a node restart.
final class TimelineSourceAnswers {

    /// The file the chat's answers are kept in.
    static final String FILE = "/outputs/timelines/source-answers.json";

    private static final String KIND = "kind";
    private static final String INDEXES = "indexes";
    private static final String SAID = "said";
    private static final String CALL = "call";

    private TimelineSourceAnswers() {
        // Static only.
    }

    /// @param workspace The chat's workspace, or null.
    /// @param who       Whose timeline: the person id or entity.
    /// @param callId    The call's id: an answer it gave itself, before it was made again, isn't found.
    /// @return The user's answer for them in an earlier call of the chat; null for none (or one that can't be read).
    static TimelineSourceChoice.Answer find(final SessionWorkspace workspace, final String who, final String callId) {
        if (NullSafe.isBlankString(who)) {
            return null;
        }
        final Object entry = read(workspace).get(key(who));
        if (!(entry instanceof final Map<?, ?> map) || (callId != null && callId.equals(map.get(CALL)))) {
            return null;
        }
        try {
            final TimelineSourceChoice.Answer.Kind kind = TimelineSourceChoice.Answer.Kind.valueOf(
                    String.valueOf(map.get(KIND)));
            final List<String> indexes = new ArrayList<>();
            if (map.get(INDEXES) instanceof final List<?> list) {
                list.forEach(item -> NullSafe.consume(item, one -> indexes.add(String.valueOf(one))));
            }
            return new TimelineSourceChoice.Answer(kind, indexes, String.valueOf(map.get(SAID)));
        } catch (final IllegalArgumentException e) {
            return null;
        }
    }

    /// Keeps the user's answer for them, in place of any earlier one.
    ///
    /// @param workspace The chat's workspace, or null (nothing kept).
    /// @param who       Whose timeline: the person id or entity.
    /// @param answer    The user's answer, or null (nothing kept).
    /// @param callId    The id of the call that asked, or null.
    static void keep(final SessionWorkspace workspace,
                     final String who,
                     final TimelineSourceChoice.Answer answer,
                     final String callId) {
        if (workspace == null || answer == null || NullSafe.isBlankString(who)) {
            return;
        }
        final Map<String, Object> all = read(workspace);
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put(KIND, answer.kind().name());
        entry.put(INDEXES, answer.indexes());
        entry.put(SAID, answer.said());
        NullSafe.consume(callId, id -> entry.put(CALL, id));
        all.put(key(who), entry);
        try {
            workspace.write(WorkspacePath.parse(FILE), JsonUtil.writeValueAsString(all, true), null);
        } catch (final RuntimeException e) {
            // Not kept: a later call asks again.
        }
    }

    private static String key(final String who) {
        return who.strip().toLowerCase(Locale.ROOT);
    }

    private static Map<String, Object> read(final SessionWorkspace workspace) {
        final WorkspacePath path = WorkspacePath.parse(FILE);
        if (workspace == null || workspace.find(path).isEmpty()) {
            return new LinkedHashMap<>();
        }
        try {
            final Object json = JsonUtil.readValue(String.join("\n", workspace.readLines(path, 0,
                    Integer.MAX_VALUE)), Map.class);
            final Map<String, Object> out = new LinkedHashMap<>();
            if (json instanceof final Map<?, ?> map) {
                map.forEach((key, value) -> out.put(String.valueOf(key), value));
            }
            return out;
        } catch (final RuntimeException e) {
            return new LinkedHashMap<>();
        }
    }
}
