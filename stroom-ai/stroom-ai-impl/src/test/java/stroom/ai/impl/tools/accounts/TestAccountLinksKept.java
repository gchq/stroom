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

package stroom.ai.impl.tools.accounts;

import stroom.ai.impl.FakeTabWorkspace;
import stroom.ai.impl.tools.accounts.AccountLinksKept.By;
import stroom.ai.impl.tools.accounts.AccountLinksKept.Entry;
import stroom.ai.impl.tools.accounts.AccountLinksKept.Kept;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// The links kept for the chat: read back as written, the user's answer never replaced by the evidence's, and the
/// accounts linked to a person without those the user rejected.
class TestAccountLinksKept {

    private static final int CHAT = 1;

    @TempDir
    Path tempDir;

    private FakeTabWorkspace files;
    private SessionWorkspace workspace;

    @BeforeEach
    void setUp() {
        files = new FakeTabWorkspace(tempDir);
        Mockito.when(files.workspace().readLines(Mockito.anyInt(), Mockito.any(WorkspacePath.class),
                Mockito.anyLong(), Mockito.anyInt())).thenAnswer(invocation -> files.content(
                invocation.<WorkspacePath>getArgument(1).path()).orElse("").lines().toList());
        workspace = new SessionWorkspace(files.workspace(), CHAT);
    }

    @Test
    void linksAreKeptForTheChatAndReadBack() {
        AccountLinksKept.keep(workspace, List.of(
                new Entry("jsmith_a", "jsmith", true, By.USER, null),
                new Entry("ops7", "jsmith", true, By.EVIDENCE, "3 event(s) naming both")));

        final Kept kept = AccountLinksKept.read(workspace);

        assertThat(kept.entries()).containsExactly(new Entry("jsmith_a", "jsmith", true, By.USER, null),
                new Entry("ops7", "jsmith", true, By.EVIDENCE, "3 event(s) naming both"));
        assertThat(files.content(AccountLinksKept.FILE)).hasValueSatisfying(text -> assertThat(text)
                .contains("\"by\" : \"user\"", "\"by\" : \"evidence\""));
        assertThat(kept.answered("JSMITH_A", List.of("jsmith"))).isPresent();
        assertThat(kept.answered("ops7", List.of("jsmith"))).isEmpty();
        assertThat(kept.evidenced("ops7", List.of("jsmith"))).isPresent();
        assertThat(kept.linkedTo(List.of("jsmith"))).containsExactly("jsmith_a", "ops7");
        assertThat(kept.linkedTo(List.of("adoe"))).isEmpty();
    }

    @Test
    void theUsersAnswerIsNeverReplacedByTheEvidenceAndALaterAnswerReplacesAnEarlierOne() {
        AccountLinksKept.keep(workspace, List.of(new Entry("ops7", "jsmith", false, By.USER, null)));
        AccountLinksKept.keep(workspace, List.of(new Entry("ops7", "jsmith", true, By.EVIDENCE, "elevation")));

        assertThat(AccountLinksKept.read(workspace).entries()).containsExactly(new Entry("ops7", "jsmith", false,
                By.USER, null));
        assertThat(AccountLinksKept.read(workspace).linkedTo(List.of("jsmith"))).isEmpty();

        AccountLinksKept.keep(workspace, List.of(new Entry("ops7", "jsmith", true, By.USER, null)));

        assertThat(AccountLinksKept.read(workspace).linkedTo(List.of("jsmith"))).containsExactly("ops7");
    }

    @Test
    void nothingIsKeptWithoutAWorkspaceAndAnUnreadableFileIsNone() {
        AccountLinksKept.keep(null, List.of(new Entry("a", "b", true, By.USER, null)));
        assertThat(AccountLinksKept.read(null)).isEqualTo(Kept.NONE);
        assertThat(AccountLinksKept.read(workspace)).isEqualTo(Kept.NONE);

        workspace.write(WorkspacePath.parse(AccountLinksKept.FILE), "not json", null);

        assertThat(AccountLinksKept.read(workspace)).isEqualTo(Kept.NONE);
    }
}
