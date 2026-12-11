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

package stroom.ai.impl.tools;

import java.util.OptionalLong;

/// Where a Stroom AI chat stands when a tool is called, and what was said in it since an earlier place: lets a tool
/// tell whether something it showed the user (a table the chat shows itself) is still right above the form it is
/// about to ask, and whether the agent has written to the user since the user answered a form.
///
/// A place is the id of the chat's latest message at the time; places are only comparable within one chat. A call
/// made in no chat, or in one whose messages can't be read, has [#NONE]: its tools fall back on what they did
/// before (e.g. a time window).
public interface ChatPlace {

    /// For a call made in no chat whose messages can be read: no place known.
    ChatPlace NONE = new ChatPlace() {
        @Override
        public OptionalLong now() {
            return OptionalLong.empty();
        }

        @Override
        public boolean quietSince(final long since, final String callId) {
            return false;
        }

        @Override
        public boolean repliedSince(final long since) {
            return false;
        }
    };

    /// @return Where the chat stands now (the id of its latest message), or empty where it isn't known.
    OptionalLong now();

    /// @param since  A place [#now] gave earlier in the same chat.
    /// @param callId The id of the call asking (the model's id for it), or null.
    /// @return True if nothing was said in the chat since that place: no question, steer or message from the user,
    /// no answer or interim reply from the agent, and no form shown; what the agent wrote alongside the model's
    /// step that makes this call aside (it is shown with the call, right above anything the call asks). False where
    /// it can't be told.
    boolean quietSince(long since, String callId);

    /// @param since A place [#now] gave earlier in the same chat.
    /// @return True if the agent wrote to the user since that place (an answer, or an interim reply, the one
    /// alongside this call too). False where it can't be told.
    boolean repliedSince(long since);

    /// @param since A place [#now] gave earlier in the same chat.
    /// @return True if the user said something in the chat since that place (a question, or a message steering the
    /// run, one that put a form aside too). False where it can't be told.
    default boolean userSpokeSince(final long since) {
        return false;
    }
}
