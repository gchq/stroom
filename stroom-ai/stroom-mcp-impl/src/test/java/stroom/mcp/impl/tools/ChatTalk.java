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

import stroom.ai.impl.tools.ChatPlace;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

/// A Stroom AI chat's conversation for the tools' tests, as [ChatPlace] reads it: what the user and the agent say
/// in it, in order, each moving the chat on one place.
final class ChatTalk implements ChatPlace {

    private long latest = 1;
    private final List<Long> said = new ArrayList<>();
    private final List<Long> replied = new ArrayList<>();
    private final List<Long> fromTheUser = new ArrayList<>();

    /// The agent writes to the user: an answer, or an interim reply in an earlier step.
    void agentReplies() {
        latest++;
        said.add(latest);
        replied.add(latest);
    }

    /// The user asks a question, or steers the run.
    void userAsks() {
        latest++;
        said.add(latest);
        fromTheUser.add(latest);
    }

    /// A tool call and its result, nothing said.
    void anotherCall() {
        latest++;
    }

    @Override
    public OptionalLong now() {
        return OptionalLong.of(latest);
    }

    @Override
    public boolean quietSince(final long since, final String callId) {
        return said.stream().noneMatch(at -> at > since);
    }

    @Override
    public boolean repliedSince(final long since) {
        return replied.stream().anyMatch(at -> at > since);
    }

    @Override
    public boolean userSpokeSince(final long since) {
        return fromTheUser.stream().anyMatch(at -> at > since);
    }
}
