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

package stroom.mcp.impl.e2e;

import stroom.ai.impl.AiDao;
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.tools.BuiltInTools;
import stroom.ai.impl.tools.SessionLimits;
import stroom.ai.impl.tools.StroomTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolRunContext;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.ToolStoppedException;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.mcp.impl.e2e.InsiderDataset.Source;
import stroom.util.json.JsonUtil;

import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The chat's Stop during `compare_activity`'s population screen on the insider-risk dataset ([InsiderDataset], as
/// [TestE2eInsiderScreen] screens it), the tool called as the chat calls a built-in tool: in a run whose stop flag
/// the user sets, interrupting nothing. Set while the people are scored, the screen ends at once as stopped after N
/// of M people and ranks no one; set while a page of its aggregates by person is read, the page is cancelled and the
/// pages read are kept; set while its aggregates of everyone are read (by parallel workers), it ends as stopped with
/// no one scored.
class TestE2eInsiderScreenStop extends AbstractInsiderE2eTest {

    @Inject
    private BuiltInTools builtInTools;
    @Inject
    private ChatWorkspace chatWorkspace;
    @Inject
    private AiDao aiDao;

    @Test
    void theChatsStopWhileThePeopleAreScoredEndsTheScreenPromptlyAndRanksNoOne() {
        final Loaded loaded = load(TestE2eInsiderScreen.OPTIONS, false);
        final AtomicInteger inScoring = new AtomicInteger();
        final AtomicLong stoppedAt = new AtomicLong();
        final BooleanSupplier stop = () -> {
            if (calledFrom("stroom.ai.impl.tools.compare.ActivityScoring") && inScoring.incrementAndGet() > 500) {
                stoppedAt.compareAndSet(0, System.nanoTime());
                return true;
            }
            return stoppedAt.get() != 0;
        };

        final int chatId = chatId();
        assertThatThrownBy(() -> screen(loaded, chatId, stop))
                .isInstanceOf(ToolStoppedException.class)
                .hasMessageMatching("The population screen stopped after scoring \\d+ of \\d+ people in .*, as "
                                    + "their pages were read: nothing was ranked, as a ranking of some of the "
                                    + "people isn't the screen's\\. The pages already read are kept .*");
        final long stoppedFor = System.nanoTime() - stoppedAt.get();
        assertThat(stoppedFor).as("nanoseconds from the Stop to the end").isLessThan(2_000_000_000L);
        final SessionWorkspace workspace = new SessionWorkspace(chatWorkspace, chatId);
        assertThat(asUser(admin, () -> workspace.find(WorkspacePath.parse(
                "/outputs/compare/population/people-ranked.csv")))).isEmpty();
    }

    @Test
    void theChatsStopWhileTheAggregatesAreReadEndsTheScreenWithNoOneScored() {
        final Loaded loaded = load(TestE2eInsiderScreen.OPTIONS, false);
        // Asked by the workers before each slice of the aggregates of everyone: set once a few have been run.
        final AtomicInteger asked = new AtomicInteger();
        final BooleanSupplier stop = () -> calledFrom("stroom.ai.impl.tools.compare.IndexAggregates", "runOne")
                                           && asked.incrementAndGet() > 5;

        assertThatThrownBy(() -> screen(loaded, chatId(), stop))
                .isInstanceOf(ToolStoppedException.class)
                .hasMessageContaining("stopped while its aggregates were read: no one was scored or ranked");
    }

    @Test
    void theChatsStopWhileAPageIsReadCancelsItAndKeepsThePagesRead() {
        final Loaded loaded = load(TestE2eInsiderScreen.OPTIONS, false);
        // Set once the pages are being read (asked while a page is in flight, and between pages).
        final AtomicInteger pages = new AtomicInteger();
        final AtomicLong stoppedAt = new AtomicLong();
        final BooleanSupplier stop = () -> {
            // The pages' own classes are nested (ScreenPages$Merged, $FreshSource...). Asked a few times a page and
            // once a person: set once some pages have been read (the first few asks come before any is).
            if (calledFromClassesOf("stroom.ai.impl.tools.compare.ScreenPages") && pages.incrementAndGet() > 60) {
                stoppedAt.compareAndSet(0, System.nanoTime());
                return true;
            }
            return stoppedAt.get() != 0;
        };

        final int chatId = chatId();
        assertThatThrownBy(() -> screen(loaded, chatId, stop))
                .isInstanceOf(ToolStoppedException.class)
                .hasMessageContaining("as their pages were read: nothing was ranked")
                .hasMessageContaining("so a re-run resumes from them");
        assertThat(System.nanoTime() - stoppedAt.get()).as("nanoseconds from the Stop to the end")
                .isLessThan(2_000_000_000L);
        final SessionWorkspace workspace = new SessionWorkspace(chatWorkspace, chatId);
        assertThat(asUser(admin, () -> workspace.find(WorkspacePath.parse(
                "/outputs/compare/population/pages/index.json")))).isPresent();
        assertThat(asUser(admin, () -> workspace.find(WorkspacePath.parse(
                "/outputs/compare/population/people-ranked.csv")))).isEmpty();
    }

    private ToolResult screen(final Loaded loaded, final int chatId, final BooleanSupplier stop) {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("scope", "population");
        arguments.put("window_from", "2026-06-01");
        arguments.put("window_to", "2026-09-30");
        arguments.put("baseline_from", "2025-12-01");
        arguments.put("time_zone", InsiderDataset.ZONE.getId());
        arguments.put("sources", List.of(Source.values()).stream().filter(loaded.indexes()::containsKey)
                .map(loaded::index).toList());
        final StroomTool tool = builtInTools.tool("compare_activity").orElseThrow();
        final ToolCallContext context = ToolCallContext.builder(ToolSession.chat(chatId))
                .workspace(new SessionWorkspace(chatWorkspace, chatId))
                .userQuestions(UserQuestions.NONE)
                .limits(SessionLimits.lookedUp(AiWorkspaceConfig::new))
                .runContext(new ToolRunContext(null, null, stop))
                .build();
        return asUser(admin, () -> tool.execute(new ToolCall("e2e-stop", "compare_activity",
                JsonUtil.writeValueAsString(arguments, false)), context));
    }

    private int chatId() {
        return asUser(admin, () -> aiDao.createSessionChat(admin, "e2e-stop-" + System.nanoTime()).getId());
    }

    // True if the stop is asked from within a class's code.
    private static boolean calledFrom(final String className) {
        return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                frame.getClassName().equals(className)));
    }

    // True if the stop is asked from within a class's code or a class nested in it.
    private static boolean calledFromClassesOf(final String className) {
        return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                frame.getClassName().equals(className) || frame.getClassName().startsWith(className + "$")));
    }

    // True if the stop is asked from within a method of a class.
    private static boolean calledFrom(final String className, final String method) {
        return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                frame.getClassName().equals(className) && frame.getMethodName().equals(method)));
    }
}
