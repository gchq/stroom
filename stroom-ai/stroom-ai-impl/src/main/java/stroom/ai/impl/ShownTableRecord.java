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

/// A table a tool showed the user in Stroom AI's chat right before the form it then asked in the same call, as
/// stored (as JSON) in a SHOWN_TABLE message (decided by the user 2026-12-16: table and form in one call, so the
/// agent can't end its turn between them).
///
/// @param kind  Always [#KIND].
/// @param tool  The tool that showed it.
/// @param id    What tells it apart within the turn ([stroom.ai.impl.tools.UserQuestions#formCallId] of the call's
///              id and the table's key): the call made again with the form's answer, or asking the form again,
///              finds it shown already. Null for a call with no id.
/// @param table The table, as Markdown.
public record ShownTableRecord(String kind,
                               String tool,
                               String id,
                               String table) {

    /// The kind every shown table's record has.
    public static final String KIND = "SHOWN_TABLE";
}
