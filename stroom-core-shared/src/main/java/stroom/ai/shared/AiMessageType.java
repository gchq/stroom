/*
 * Copyright 2025 Crown Copyright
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

package stroom.ai.shared;

import stroom.util.shared.HasPrimitiveValue;
import stroom.util.shared.PrimitiveValueConverter;

public enum AiMessageType implements HasPrimitiveValue {
    USER_MESSAGE(0),
    AI_RESPONSE(1),
    WORKING(2),
    ERROR(3),
    DASHBOARD_DATA(4),
    QUERY_DATA(5),
    TABLE_DATA(6),
    ATTACHMENT(7),
    DEBUG_DETAIL(8),
    THINKING(9),
    /**
     * Something went wrong that did not stop the question being answered, e.g. an MCP tool server that
     * could not be reached. Shown to the user but not sent to the model.
     */
    WARNING(10),
    /**
     * A message the user sent while an agent run was working on their question, to steer it, which the run has
     * picked up (see {@link #QUEUED_STEER_MESSAGE}), or a note of something the user did with a button in the chat.
     * It belongs to the question's turn.
     */
    STEER_MESSAGE(11),
    /**
     * A tool the model called, as JSON (see {@code ToolCallRecord}).
     */
    TOOL_CALL(12),
    /**
     * The result of a tool call, as JSON (see {@code ToolResultRecord}). Large results are saved to a workspace
     * file and only a short stub is held here.
     */
    TOOL_RESULT(13),
    /**
     * A short record of a finished turn, built in code (question, tools used and their small results exactly,
     * files created, and the start of the answer), used in place of the turn once it has been compacted.
     */
    TURN_DIGEST(14),
    /**
     * A record of the chat being compacted, as JSON (see {@code CompactionRecord}): which turns the model now
     * sees as digests, and any summary of the oldest of them.
     */
    COMPACTION_SUMMARY(15),
    /**
     * A change the agent made to memory, as JSON (see {@code MemoryChange}), shown to the user as a card.
     */
    MEMORY_UPDATE(16),
    /**
     * Something the agent wants to do that needs the user's approval first, as JSON (see {@code MemoryChange}
     * for a memory change). Shown to the user as a card to accept or reject.
     */
    APPROVAL_REQUEST(17),
    /**
     * The answer so far, while the model is still writing it. Updated in place, and removed once the answer is
     * stored as an {@link #AI_RESPONSE}. Never sent to the model.
     */
    STREAMING_ANSWER(18),
    /**
     * The model's reasoning so far, while it is still thinking. Updated in place, and removed once the reasoning
     * is stored as a {@link #THINKING} message. Never sent to the model.
     */
    STREAMING_THINKING(19),
    /**
     * A form an MCP tool asked the user to fill in while it ran (MCP elicitation), as JSON (see
     * {@code ElicitationRecord}): the server's message and form, and once answered, the answer. The answer goes to
     * the MCP server, never to the model, so these messages are never sent to the model.
     */
    ELICITATION(20),
    /**
     * Up to three things the user might ask next, as a JSON array of strings, suggested after an answer. Shown as
     * links above the input while the answer is the latest thing in the chat; never shown in the conversation or
     * sent to the model.
     */
    SUGGESTIONS(21),
    /**
     * The agent's task list for the turn, as JSON ({@code {"tasks":[{"title":..,"status":..}]}}), written with its
     * task_list tool. The latest is shown above the input while its turn is the latest; never sent to the model
     * (the tool call and result are).
     */
    TASK_LIST(22),
    /**
     * What the model wrote alongside its tool calls, before they ran (e.g. what it is about to do, or text a
     * tool's result asked it to show the user). Shown to the user in its place in the conversation, e.g. above a
     * form the tool then asks them to fill in; never sent to the model (the tool call keeps it as its rationale).
     */
    INTERIM_RESPONSE(23),
    /**
     * A message the user sent while an agent run was working, waiting for the run's current step to finish. Shown
     * to the user as queued; never sent to the model as it is. When the run picks it up it becomes a
     * {@link #STEER_MESSAGE}.
     */
    QUEUED_STEER_MESSAGE(24),
    /**
     * A {@link #QUEUED_STEER_MESSAGE} the user has asked to send now, rather than when the run's current step
     * finishes: the run gives up waiting for a tool from an MCP server, and skips the rest of the step's tool calls,
     * to pick it up.
     */
    SEND_NOW_STEER_MESSAGE(25),
    /**
     * The skills a question was offered (those of the list given to the model that matched it), as JSON
     * ({@code {"offered":["name", ...]}}), so how skills are used can be read from the chats later. Never shown in
     * the conversation or sent to the model.
     */
    SKILLS_OFFERED(26),
    /**
     * A table a tool showed the user in the chat right before the form it then asked in the same call, as JSON
     * ({@code {"kind":..,"tool":..,"id":..,"table":..}}, see {@code ShownTableRecord}): shown as Markdown, as what
     * the agent says is; never sent to the model, which is given the call's result once the user has answered.
     */
    SHOWN_TABLE(27);

    /**
     * @return True if this is a message the user sent to steer a run that the run has yet to pick up.
     */
    public boolean isQueuedSteer() {
        return this == QUEUED_STEER_MESSAGE || this == SEND_NOW_STEER_MESSAGE;
    }

    /// How a [#DEBUG_DETAIL] message holding a summary of a run's earlier steps starts, followed by how many steps it
    /// is in place of. Such a message is kept for the chat's download and the database only: the chat doesn't show it.
    public static final String STEP_SUMMARY_START = "#### Summary of ";

    public static final PrimitiveValueConverter<AiMessageType> PRIMITIVE_VALUE_CONVERTER =
            PrimitiveValueConverter.create(AiMessageType.class, AiMessageType.values());

    private final byte primitiveValue;

    AiMessageType(final int primitiveValue) {
        this.primitiveValue = (byte) primitiveValue;
    }

    @Override
    public byte getPrimitiveValue() {
        return primitiveValue;
    }
}
