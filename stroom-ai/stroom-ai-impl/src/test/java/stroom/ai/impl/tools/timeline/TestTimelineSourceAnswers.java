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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.FakeTabWorkspace;
import stroom.ai.impl.tools.timeline.TimelineSourceChoice.Answer;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// The user's answers to the timeline's sources form, kept for the chat by whose timeline it was.
class TestTimelineSourceAnswers {

    private static final Answer ALL = new Answer(Answer.Kind.ALL, List.of(), "all supported data sources");
    private static final Answer EVENTS = new Answer(Answer.Kind.CONFIRMED, List.of("uuid-events"),
            "the data sources matching their words 'events'");

    @TempDir
    private Path tempDir;

    @Test
    void anAnswerKeptIsFoundForTheSamePersonInAnyCaseAndNotForAnother() {
        final SessionWorkspace workspace = workspace(new FakeTabWorkspace(tempDir));

        TimelineSourceAnswers.keep(workspace, "QQuigley", EVENTS, "call-1");

        assertThat(TimelineSourceAnswers.find(workspace, " qquigley ", "call-2")).isEqualTo(EVENTS);
        assertThat(TimelineSourceAnswers.find(workspace, "bob", "call-2")).isNull();
    }

    @Test
    void theCallThatGaveTheAnswerIsntGivenItWhenMadeAgain() {
        final SessionWorkspace workspace = workspace(new FakeTabWorkspace(tempDir));

        TimelineSourceAnswers.keep(workspace, "pat", ALL, "call-1");

        assertThat(TimelineSourceAnswers.find(workspace, "pat", "call-1")).isNull();
        assertThat(TimelineSourceAnswers.find(workspace, "pat", "call-2")).isEqualTo(ALL);
    }

    @Test
    void aLaterAnswerForThePersonReplacesTheirEarlierOneAndLeavesOthersAlone() {
        final SessionWorkspace workspace = workspace(new FakeTabWorkspace(tempDir));
        TimelineSourceAnswers.keep(workspace, "pat", ALL, "call-1");
        TimelineSourceAnswers.keep(workspace, "bob", ALL, "call-1");

        TimelineSourceAnswers.keep(workspace, "pat", EVENTS, "call-1");

        assertThat(TimelineSourceAnswers.find(workspace, "pat", "call-2")).isEqualTo(EVENTS);
        assertThat(TimelineSourceAnswers.find(workspace, "bob", "call-2")).isEqualTo(ALL);
    }

    @Test
    void anotherChatsWorkspaceHoldsNoneOfThem() {
        TimelineSourceAnswers.keep(workspace(new FakeTabWorkspace(tempDir)), "pat", ALL, "call-1");

        assertThat(TimelineSourceAnswers.find(workspace(new FakeTabWorkspace(tempDir)), "pat", "call-2")).isNull();
    }

    @Test
    void nothingIsKeptOrFoundWithoutAWorkspaceAnAnswerOrAPerson() {
        final FakeTabWorkspace files = new FakeTabWorkspace(tempDir);
        final SessionWorkspace workspace = workspace(files);

        TimelineSourceAnswers.keep(null, "pat", ALL, "call-1");
        TimelineSourceAnswers.keep(workspace, "pat", null, "call-1");
        TimelineSourceAnswers.keep(workspace, " ", ALL, "call-1");

        assertThat(files.paths()).isEmpty();
        assertThat(TimelineSourceAnswers.find(null, "pat", "call-2")).isNull();
        assertThat(TimelineSourceAnswers.find(workspace, null, "call-2")).isNull();
    }

    @Test
    void aFileThatCantBeReadOrAnUnknownChoiceGivesNoAnswer() {
        final FakeTabWorkspace files = new FakeTabWorkspace(tempDir);
        final SessionWorkspace workspace = workspace(files);
        workspace.write(WorkspacePath.parse(TimelineSourceAnswers.FILE), "{\"pat\": {\"kind\": \"SOME\"}, "
                                                                          + "\"bob\": \"all\"}", null);

        assertThat(TimelineSourceAnswers.find(workspace, "pat", "call-2")).isNull();
        assertThat(TimelineSourceAnswers.find(workspace, "bob", "call-2")).isNull();

        workspace.write(WorkspacePath.parse(TimelineSourceAnswers.FILE), "not json", null);

        assertThat(TimelineSourceAnswers.find(workspace, "pat", "call-2")).isNull();
    }

    // A chat's workspace reading back what is written to it.
    private static SessionWorkspace workspace(final FakeTabWorkspace files) {
        Mockito.when(files.workspace().readLines(Mockito.anyInt(), Mockito.any(WorkspacePath.class),
                Mockito.anyLong(), Mockito.anyInt())).thenAnswer(invocation -> files.content(
                invocation.<WorkspacePath>getArgument(1).path()).orElse("").lines().toList());
        return new SessionWorkspace(files.workspace(), 1);
    }
}
