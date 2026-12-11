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
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.annotation.shared.Annotation;
import stroom.annotation.shared.AnnotationTag;
import stroom.annotation.shared.AnnotationTagType;
import stroom.query.api.UserTimeZone;
import stroom.ui.config.shared.UserPreferences;
import stroom.util.shared.UserRef;

import org.mockito.Mockito;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;

/// What the annotation tools' tests work in: Stroom's annotations as the user sees them (a mock of
/// [AnnotationAccess]), a workspace whose tables are files in a folder, and the user's preferences (Canberra time,
/// minutes).
final class AnnotationWorld {

    static final UserRef ME = UserRef.builder().uuid("me-uuid").subjectId("analyst").displayName("analyst").build();
    static final UserRef OTHER = UserRef.builder().uuid("other-uuid").subjectId("lead").displayName("lead").build();
    static final AnnotationTag OPEN = AnnotationTag.builder().id(1).uuid("open").type(AnnotationTagType.STATUS)
            .name("Open").build();
    static final AnnotationTag CLOSED = AnnotationTag.builder().id(2).uuid("closed").type(AnnotationTagType.STATUS)
            .name("Closed").build();
    static final AnnotationTag LEAVERS = AnnotationTag.builder().id(3).uuid("leavers")
            .type(AnnotationTagType.COLLECTION).name("Leavers").build();

    final AnnotationAccess access = Mockito.mock(AnnotationAccess.class);
    private final Path folder;
    private final ChatWorkspace chats = Mockito.mock(ChatWorkspace.class);
    private final Map<String, Path> files = new HashMap<>();

    /// @param folder Where the workspace's tables are kept.
    AnnotationWorld(final Path folder) {
        this.folder = folder;
        Mockito.when(access.currentUser()).thenReturn(ME);
        Mockito.when(access.preferences()).thenReturn(UserPreferences.builder()
                .dateTimePattern("yyyy-MM-dd HH:mm")
                .timeZone(UserTimeZone.fromId("Australia/Canberra"))
                .build());
        Mockito.when(access.tags(AnnotationTagType.STATUS)).thenReturn(List.of(OPEN, CLOSED));
        Mockito.when(access.tags(AnnotationTagType.LABEL)).thenReturn(List.of());
        Mockito.when(access.tags(AnnotationTagType.COLLECTION)).thenReturn(List.of(LEAVERS));
        Mockito.when(access.tag(eq(AnnotationTagType.STATUS), any())).thenCallRealMethod();
        Mockito.when(chats.localFile(anyInt(), any(WorkspacePath.class))).thenAnswer(inv ->
                files.get(inv.getArgument(1, WorkspacePath.class).path()));
        Mockito.when(chats.tempFile()).thenAnswer(inv -> Files.createTempFile(folder, "tmp", ".csv"));
        Mockito.when(chats.write(anyInt(), any(WorkspacePath.class), any(Path.class), any())).thenAnswer(inv -> {
            final Path kept = Files.createTempFile(folder, "kept", ".csv");
            Files.copy(inv.getArgument(2, Path.class), kept, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            files.put(inv.getArgument(1, WorkspacePath.class).path(), kept);
            return 1;
        });
    }

    /// Puts a table in the workspace.
    ///
    /// @param path    Its path, e.g. `/outputs/skill-findings.csv`.
    /// @param content Its CSV.
    void table(final String path, final String content) {
        try {
            final Path file = Files.createTempFile(folder, "table", ".csv");
            Files.writeString(file, content, StandardCharsets.UTF_8);
            files.put(WorkspacePath.parse(path).path(), file);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// @param path A workspace file's path.
    /// @return Its content.
    String file(final String path) {
        try {
            return Files.readString(files.get(WorkspacePath.parse(path).path()), StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// @param id     Its id.
    /// @param title  Its title.
    /// @param status Its status.
    /// @return An annotation the user can view and edit.
    Annotation annotation(final long id, final String title, final AnnotationTag status) {
        final Annotation annotation = Annotation.builder()
                .uuid("annotation-" + id)
                .name(title)
                .id(id)
                .status(status)
                .assignedTo(OTHER)
                .subject("jsmith")
                .build();
        Mockito.when(access.get(id)).thenReturn(annotation);
        Mockito.when(access.canEdit(annotation)).thenReturn(true);
        return annotation;
    }

    /// @param user Who answers the forms.
    /// @return The context of a call from an MCP client whose forms the user answers, with the workspace.
    ToolCallContext mcp(final UserQuestions user) {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .userQuestions(user)
                .workspace(new SessionWorkspace(chats, 1))
                .build();
    }

    /// @param user Who answers the forms.
    /// @return The context of a call in a Stroom AI chat whose forms the user answers, with the workspace.
    ToolCallContext chat(final UserQuestions user) {
        return ToolCallContext.builder(ToolSession.chat(1))
                .userQuestions(user)
                .workspace(new SessionWorkspace(chats, 1))
                .build();
    }

    /// @param user Who answers the forms.
    /// @param talk The chat's conversation, as the call reads it.
    /// @return The context of a call in a Stroom AI chat whose forms the user answers, with the workspace, that
    /// knows where the chat stands.
    ToolCallContext chat(final UserQuestions user, final ChatPlace talk) {
        return ToolCallContext.builder(ToolSession.chat(1))
                .userQuestions(user)
                .workspace(new SessionWorkspace(chats, 1))
                .chatPlace(talk)
                .build();
    }

    /// @return The context of a call from an MCP client that can't show forms, with the workspace.
    ToolCallContext noForms() {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-2",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A plain client")))
                .workspace(new SessionWorkspace(chats, 1))
                .build();
    }
}
