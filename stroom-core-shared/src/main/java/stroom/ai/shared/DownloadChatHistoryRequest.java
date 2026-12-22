/*
 * Copyright 2024 Crown Copyright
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

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.Objects;

@JsonInclude(Include.NON_NULL)
@JsonPropertyOrder(alphabetic = true)
public class DownloadChatHistoryRequest {

    @JsonProperty
    private final int chatId;
    @JsonProperty
    private final boolean includeDataContexts;
    @JsonProperty
    private final boolean includeActivity;
    @JsonProperty
    private final boolean includeDebugDetail;

    @JsonCreator
    public DownloadChatHistoryRequest(@JsonProperty("chatId") final Integer chatId,
                                      @JsonProperty("includeDataContexts") final Boolean includeDataContexts,
                                      @JsonProperty("includeActivity") final Boolean includeActivity,
                                      @JsonProperty("includeDebugDetail") final Boolean includeDebugDetail) {
        this.chatId = Objects.requireNonNullElse(chatId, 0);
        this.includeDataContexts = Objects.requireNonNullElse(includeDataContexts, false);
        this.includeActivity = Objects.requireNonNullElse(includeActivity, false);
        this.includeDebugDetail = Objects.requireNonNullElse(includeDebugDetail, false);
    }

    public int getChatId() {
        return chatId;
    }

    /**
     * If true, DASHBOARD_DATA, QUERY_DATA, and TABLE_DATA messages are included
     * in the exported Markdown file in addition to the conversation messages.
     */
    public boolean isIncludeDataContexts() {
        return includeDataContexts;
    }

    /**
     * If true, the model's reasoning, its tool calls and their results, and memory changes are included too.
     */
    public boolean isIncludeActivity() {
        return includeActivity;
    }

    /// @return True if the chat's debug detail is included too: the request detail of each question and each summary
    /// of earlier steps, as stored (DEBUG_DETAIL messages), with the model's reasoning, its tool calls and their
    /// results as [#isIncludeActivity] gives them.
    public boolean isIncludeDebugDetail() {
        return includeDebugDetail;
    }
}
