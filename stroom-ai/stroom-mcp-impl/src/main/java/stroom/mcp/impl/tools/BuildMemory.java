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

import stroom.ai.impl.tools.ToolSession;
import stroom.util.shared.NullSafe;

import jakarta.inject.Singleton;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/// The build each session is working on, so tools called without `build` fall back to it; and the next steps' tools
/// each session's agent has been told how to find when its tool list lacks them ([#firstNamed]). A convenience only,
/// kept in this node's memory per session (a chat, or an MCP session): a call it can't help is told to name the build,
/// and the build itself is in Stroom; another node tells the agent once more.
@Singleton
class BuildMemory {

    /// The most sessions remembered: the least recently used are forgotten first.
    static final int MAX_SESSIONS = 10_000;

    private final Map<String, String> builds = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75F, true) {
                @Override
                protected boolean removeEldestEntry(final Map.Entry<String, String> eldest) {
                    return size() > MAX_SESSIONS;
                }
            });
    private final Map<String, Set<String>> named = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75F, true) {
                @Override
                protected boolean removeEldestEntry(final Map.Entry<String, Set<String>> eldest) {
                    return size() > MAX_SESSIONS;
                }
            });

    /// @param session A session.
    /// @param build   The build it is working on now, or null (nothing is remembered).
    void remember(final ToolSession session, final String build) {
        if (session != null && NullSafe.isNonBlankString(build)) {
            builds.put(key(session), build);
        }
    }

    /// @param session A session.
    /// @return The build it last worked on, if any.
    Optional<String> current(final ToolSession session) {
        return session == null
                ? Optional.empty()
                : Optional.ofNullable(builds.get(key(session)));
    }

    /// Marks a tool as named as a next step in a session.
    ///
    /// @param session A session, or null.
    /// @param tool    A tool's name.
    /// @return True the first time the tool is named in the session (and always without a session): what to say if
    /// it isn't in the agent's tool list is said then, not on every result naming it.
    boolean firstNamed(final ToolSession session, final String tool) {
        if (session == null) {
            return true;
        }
        return named.computeIfAbsent(key(session), k -> ConcurrentHashMap.newKeySet()).add(tool);
    }

    private static String key(final ToolSession session) {
        return session.kind() + ":" + session.id();
    }
}
