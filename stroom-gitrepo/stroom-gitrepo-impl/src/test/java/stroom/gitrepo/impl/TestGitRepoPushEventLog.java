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

package stroom.gitrepo.impl;

import stroom.event.logging.api.StroomEventLoggingService;
import stroom.gitrepo.shared.GitRepoDoc;

import event.logging.Data;
import event.logging.EventAction;
import event.logging.ExportEventAction;
import event.logging.OtherObject;
import event.logging.Resource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

/// Tests the audit event for a scheduled Git push (gh-6200).
@ExtendWith(MockitoExtension.class)
class TestGitRepoPushEventLog {

    private static final GitRepoDoc GIT_REPO_DOC = GitRepoDoc.builder()
            .uuid("repo-uuid")
            .name("My repo")
            .url("https://someone:secret@git.example.com/content.git")
            .branch("main")
            .path("stroom/content")
            .build();

    @Mock
    private StroomEventLoggingService eventLoggingService;

    @Test
    void testSuccessfulPush() {
        new GitRepoPushEventLog(eventLoggingService).scheduledPush(GIT_REPO_DOC, "abc123", null);

        final ExportEventAction action = captureAction(
                "Scheduled push of Git repo \"My repo\" to https://git.example.com/content.git");

        assertThat(action.getSource().getObjects())
                .singleElement()
                .isInstanceOfSatisfying(OtherObject.class, object -> {
                    assertThat(object.getId()).isEqualTo("repo-uuid");
                    assertThat(object.getType()).isEqualTo(GitRepoDoc.TYPE);
                    assertThat(object.getName()).isEqualTo("My repo");
                });
        assertThat(action.getDestination().getObjects())
                .singleElement()
                .isInstanceOfSatisfying(Resource.class, resource ->
                        assertThat(resource.getURL()).isEqualTo("https://git.example.com/content.git"));
        assertThat(dataByName(action))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "Branch", "main",
                        "Path", "stroom/content",
                        "Commit", "abc123"));
        assertThat(action.getOutcome()).isNull();
    }

    @Test
    void testFailedPush() {
        new GitRepoPushEventLog(eventLoggingService)
                .scheduledPush(GIT_REPO_DOC, null, new RuntimeException("Remote refused"));

        final ExportEventAction action = captureAction(
                "Scheduled push of Git repo \"My repo\" to https://git.example.com/content.git");

        assertThat(dataByName(action)).doesNotContainKey("Commit");
        assertThat(action.getOutcome().isSuccess()).isFalse();
        assertThat(action.getOutcome().getDescription()).isEqualTo("Remote refused");
    }

    @Test
    void testLoggingErrorIsNotThrown() {
        doThrow(new RuntimeException("Logging broken"))
                .when(eventLoggingService)
                .log(anyString(), anyString(), any(EventAction.class));

        final GitRepoPushEventLog gitRepoPushEventLog = new GitRepoPushEventLog(eventLoggingService);
        assertThatCode(() -> gitRepoPushEventLog.scheduledPush(GIT_REPO_DOC, "abc123", null))
                .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource(value = {
            "https://user:pass@host/repo.git|https://host/repo.git",
            "https://user@host/repo.git|https://host/repo.git",
            "https://host/repo.git|https://host/repo.git",
            "https://host/path/with@sign.git|https://host/path/with@sign.git",
            "ssh://git@host:22/repo.git|ssh://host:22/repo.git",
            "git@github.com:org/repo.git|git@github.com:org/repo.git",
            "|"
    }, delimiter = '|')
    void testRemoveUserInfo(final String url, final String expected) {
        assertThat(GitRepoPushEventLog.removeUserInfo(url))
                .isEqualTo(expected == null ? "" : expected);
    }

    private ExportEventAction captureAction(final String expectedDescription) {
        final ArgumentCaptor<EventAction> actionCaptor = ArgumentCaptor.forClass(EventAction.class);
        verify(eventLoggingService).log(
                eq(GitRepoPushEventLog.TYPE_ID),
                eq(expectedDescription),
                actionCaptor.capture());
        assertThat(actionCaptor.getValue()).isInstanceOf(ExportEventAction.class);
        return (ExportEventAction) actionCaptor.getValue();
    }

    private static Map<String, String> dataByName(final ExportEventAction action) {
        return action.getData()
                .stream()
                .collect(Collectors.toMap(Data::getName, Data::getValue));
    }
}
