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

package stroom.ai.impl.tools.query;

import stroom.ai.api.AiService;
import stroom.ai.impl.TabSnapshots;
import stroom.ai.impl.TabSnapshots.StoredTabSnapshot;
import stroom.ai.shared.AiAttachmentStatus;
import stroom.ai.shared.AiAttachmentType;
import stroom.ai.shared.AiChatAttachment;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiMessageType;
import stroom.ai.shared.AiTabSearch;
import stroom.ai.shared.DashboardTableContext;
import stroom.dashboard.shared.DashboardDoc;
import stroom.dashboard.shared.DashboardSearchRequest;
import stroom.dashboard.shared.Search;
import stroom.docref.DocRef;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.TimeRange;
import stroom.util.json.JsonUtil;

import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/// For tests: a dashboard table or a dashboard attached to a chat, as a person tool finds them
/// ([AttachedSources]); the user can use each data source attached.
public final class AttachedFixture {

    private final int chatId;
    private final DataSourceAccess dataSourceAccess;
    private final AiService aiService = Mockito.mock(AiService.class);
    private final TabSnapshots tabSnapshots = Mockito.mock(TabSnapshots.class);
    private final AttachedSources sources;

    /// @param chatId           The chat attached to.
    /// @param dataSourceAccess The tool's (a mock): each data source attached is made usable.
    public AttachedFixture(final int chatId, final DataSourceAccess dataSourceAccess) {
        this.chatId = chatId;
        this.dataSourceAccess = dataSourceAccess;
        Mockito.when(aiService.getAttachmentsByChatId(chatId)).thenReturn(List.of());
        Mockito.when(tabSnapshots.forLatestQuestion(chatId)).thenReturn(Optional.empty());
        this.sources = new AttachedSources(() -> tabSnapshots, () -> aiService, dataSourceAccess, null);
    }

    /// @return What finds the attachments.
    public AttachedSources sources() {
        return sources;
    }

    /// Attaches a dashboard table.
    ///
    /// @param source     Its data source.
    /// @param conditions Its query's conditions, or null for none.
    /// @param from       Its time range's start, or null.
    /// @param to         Its time range's end, or null.
    /// @return This.
    public AttachedFixture table(final DocRef source,
                                 final ExpressionOperator conditions,
                                 final String from,
                                 final String to) {
        Mockito.when(dataSourceAccess.canUse(source)).thenReturn(true);
        final Search.Builder search = Search.builder().dataSourceRef(source).expression(conditions);
        if (from != null || to != null) {
            search.timeRange(new TimeRange("Table's", from, to));
        }
        final DashboardTableContext table = new DashboardTableContext("Table", null, DashboardSearchRequest.builder()
                .search(search.build())
                .build());
        Mockito.when(aiService.getAttachmentsByChatId(chatId)).thenReturn(List.of(new AiChatAttachment(11, chatId,
                0L, 0L, AiAttachmentStatus.READY, AiAttachmentType.DASHBOARD, "Table", 1, false, null)));
        Mockito.when(aiService.getAttachmentContextJson(11)).thenReturn(Optional.of(JsonUtil.writeValueAsString(
                table)));
        attachedWithQuestion(aiService, chatId, 11);
        return this;
    }

    /// Makes a chat's messages the attachments given, then the question they were attached with: its latest.
    ///
    /// @param aiService     The chat's service (a mock).
    /// @param chatId        The chat.
    /// @param attachmentIds The attachments, in the order attached.
    public static void attachedWithQuestion(final AiService aiService, final int chatId, final int... attachmentIds) {
        final List<AiChatMessage> messages = new ArrayList<>();
        for (final int attachmentId : attachmentIds) {
            messages.add(message(messages.size() + 1, chatId, AiMessageType.ATTACHMENT, attachmentId));
        }
        messages.add(message(messages.size() + 1, chatId, AiMessageType.USER_MESSAGE, null));
        Mockito.when(aiService.getMessages(chatId)).thenReturn(messages);
    }

    /// @param id           The message's id.
    /// @param chatId       Its chat.
    /// @param type         Its type.
    /// @param attachmentId Its attachment (an ATTACHMENT's), or null.
    /// @return A chat message.
    public static AiChatMessage message(final int id,
                                        final int chatId,
                                        final AiMessageType type,
                                        final Integer attachmentId) {
        return new AiChatMessage(id, chatId, 0L, type, attachmentId, type.name(), 1, null);
    }

    /// Attaches a dashboard, each source searched by one of its tables.
    ///
    /// @param dashboardSources Its data sources.
    /// @return This.
    public AttachedFixture dashboard(final DocRef... dashboardSources) {
        final List<AiTabSearch> searches = new ArrayList<>();
        for (final DocRef source : dashboardSources) {
            Mockito.when(dataSourceAccess.canUse(source)).thenReturn(true);
            searches.add(new AiTabSearch("Table " + source.getName(), "table-" + searches.size(),
                    new DashboardTableContext("d", null, DashboardSearchRequest.builder()
                            .search(Search.builder().dataSourceRef(source).build())
                            .build()), null, List.of(), null, false));
        }
        Mockito.when(tabSnapshots.forLatestQuestion(chatId)).thenReturn(Optional.of(new StoredTabSnapshot(1, 1,
                new DocRef(DashboardDoc.TYPE, "dashboard-uuid", "A dashboard"), "/", "A dashboard", null, false,
                null, null, 0L, List.of(), searches, null)));
        return this;
    }
}
