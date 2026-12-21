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

package stroom.ai.impl.tools.skills;

import stroom.ai.impl.ToolConsent;
import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.ToolStoppedException;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.skills.SkillCatalogue.Listed;
import stroom.ai.impl.workspace.Findings;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.explorer.shared.ExplorerConstants;
import stroom.task.api.TaskTerminatedException;
import stroom.util.json.JsonUtil;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// `run_skill`, both ways (by code; by the model for its judgement steps), over a fake set of Stroom's own tools
/// and an in-memory workspace: the caps, the estimate and the user's agreement first, a stop at each phase, the
/// findings gathered with a summary row per person, each call audited, and the refusals of what it can't run.
class TestRunSkillTool {

    private static final DocRef FOLDER = new DocRef(ExplorerConstants.FOLDER_TYPE, "hunts", "Hunts");
    private static final DocRef DOC = new DocRef(DocumentationDoc.TYPE, "skills", SkillDoc.DOC_NAME);
    private static final String HEADER = String.join(",", Findings.COLUMNS);

    @TempDir
    Path tempDir;

    private SkillRunWorld world;
    private final SkillCatalogue catalogue = Mockito.mock(SkillCatalogue.class);
    private final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
    private final List<String> skills = new ArrayList<>(List.of(TestSkillRunPlan.CODE_SKILL,
            TestSkillRunPlan.MODEL_SKILL));
    // What count_logons does before answering, e.g. stop the run.
    private Consumer<String> onCount = person -> {
    };
    private RunSkillTool tool;

    @BeforeEach
    void setUp() {
        world = new SkillRunWorld(tempDir)
                .tool("count_logons", true, (call, context) -> {
                    final String person = argument(call, "person");
                    onCount.accept(person);
                    return ToolResult.text("Logons for " + person + ": " + (person.equals("P1")
                            ? "40 at night (StreamId 1, EventIds 2 and 3)"
                            : "5 by day (StreamId 5, EventId 6)"));
                })
                .tool("write_findings", true, (call, context) -> {
                    // As table out writes it: P1 has a finding, the others none.
                    final String person = argument(call, "person");
                    final String rows = person.equals("P1")
                            ? "night_logons,P1,2026-01-01T02:00:00Z,,logons,1:2;1:3,40 logons at night,medium,\n"
                            : "";
                    context.workspace().orElseThrow().write(WorkspacePath.parse("/outputs/run/" + Findings.FILE_NAME),
                            HEADER + "\n" + rows, null);
                    return ToolResult.text("Wrote /outputs/run/" + Findings.FILE_NAME);
                })
                .tool("write_file", false, (call, context) -> ToolResult.text("Wrote it"));
        Mockito.when(catalogue.readable(Mockito.any())).thenAnswer(invocation -> skills.stream()
                .map(markdown -> new Listed(DOC, FOLDER, "/Hunts", SkillDoc.parse(markdown).skills().getFirst(),
                        -1))
                .toList());
        tool = new RunSkillTool(catalogue, documentAccess, world.stepCalls(), () -> world.auditLog);
    }

    @Test
    void aCodeRunMakesEachPersonsCallsAsWrittenAndGathersTheirFindings() {
        final String result = run(world.mcp(), arguments("Logon review", List.of("P1", "P2")));

        assertThat(result).startsWith("Ran 'Logon review' (runs: code) for 2 people (run as run_anyway asked: ")
                .contains("1 finding(s)");
        assertThat(world.calls).containsExactly(
                "count_logons {\"index\":\"logons-1\",\"person\":\"P1\",\"days\":\"7\"}",
                "write_findings {\"person\":\"P1\"}",
                "count_logons {\"index\":\"logons-1\",\"person\":\"P2\",\"days\":\"7\"}",
                "write_findings {\"person\":\"P2\"}");
        final String dir = runDir();
        assertThat(world.files.get(dir + "/skill-findings.csv")).isEqualTo(HEADER + "\r\n"
                + "night_logons,P1,2026-01-01T02:00:00Z,,logons,1:2;1:3,40 logons at night,medium,Logon review\r\n");
        assertThat(world.files.get(dir + "/summary.csv")).isEqualTo("person,status,findings,by_indicator,detail\r\n"
                + "P1,ran,1,night_logons 1,2 call(s)\r\n"
                + "P2,ran,0,,2 call(s)\r\n");
        assertThat(world.files).containsKey(dir + "/01-p1/skill-findings.csv");
        assertThat(world.filesUnder(dir + "/02-p2")).isEmpty();
    }

    @Test
    void eachPersonsCallIsAuditedAsADirectCallIs() {
        run(world.mcp(), arguments("Logon review", List.of("P1", "P2")));

        for (final String person : List.of("P1", "P2")) {
            for (final int step : List.of(1, 2)) {
                Mockito.verify(world.auditLog).toolCall(Mockito.any(), Mockito.any(), Mockito.any(),
                        Mockito.eq("Run (run_skill 'Logon review' for " + person + ", step " + step + ")"),
                        Mockito.eq(true), Mockito.eq(false));
            }
        }
        Mockito.verify(documentAccess).logView(Mockito.any(), Mockito.eq(DOC), Mockito.contains("run_skill"));
    }

    @Test
    void thePeopleComeFromATablesColumnTheFirstNOnly() {
        world.put("/outputs/screen/people-ranked.csv", "rank,person,score\n1,P1,9\n2,P2,8\n3,P1,7\n4,P3,6\n");
        final Map<String, Object> arguments = arguments("Logon review", null);
        arguments.put("table", "/outputs/screen/people-ranked.csv");
        arguments.put("first", 2);

        assertThat(run(world.mcp(), arguments)).contains("for 2 people");
        assertThat(world.calls).filteredOn(call -> call.startsWith("count_logons")).hasSize(2)
                .noneMatch(call -> call.contains("P3"));
    }

    @Test
    void aCodeRunTakesAtMost25PeopleAndAModelRunAtMost10() {
        final List<String> many = new ArrayList<>();
        for (int i = 1; i <= 26; i++) {
            many.add("P" + i);
        }

        assertThat(run(world.mcp(), arguments("Logon review", many)))
                .isEqualTo("Not run: 26 people, more than the 25 a call a code run takes. Give first=25 (or fewer "
                           + "people), and call again for the rest.");
        assertThat(run(world.mcp(), arguments("Transfer review", many.subList(0, 11))))
                .startsWith("Not run: 11 people, more than the 10 a call a model run takes.");
        assertThat(world.calls).isEmpty();
    }

    @Test
    void overMcpTheEstimateIsGivenAndNothingRunsWithoutRunAnyway() {
        final Map<String, Object> arguments = arguments("Logon review", List.of("P1", "P2"));
        arguments.remove("run_anyway");

        assertThat(run(world.mcp(), arguments)).isEqualTo("Not run: 'Logon review' for 2 people (P1, P2) runs by "
                + "code: 2 call(s) a person (count_logons, write_findings), 4 in all, made as written; no model "
                + "calls. Ask the user; call again with run_anyway=true if they agree.");
        assertThat(world.calls).isEmpty();
    }

    @Test
    void inTheChatTheUserIsAskedFirstWhateverRunAnywaySays() {
        final UserQuestions questions = Mockito.mock(UserQuestions.class);
        Mockito.when(questions.canAsk()).thenReturn(true);
        Mockito.when(questions.ask(Mockito.eq("run_skill"), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("run", "Don't run it")));

        assertThat(run(chat(questions), arguments("Logon review", List.of("P1"))))
                .startsWith("Not run: the user chose not to run it ('Logon review' for 1 people");
        assertThat(world.calls).isEmpty();

        Mockito.when(questions.ask(Mockito.eq("run_skill"), Mockito.any(), Mockito.contains("4 in all"),
                Mockito.any())).thenReturn(new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("run", "Run it")));
        assertThat(run(chat(questions), arguments("Logon review", List.of("P1", "P2"))))
                .contains("(run as the user chose: 'Logon review' for 2 people");
        assertThat(world.calls).hasSize(4);
    }

    @Test
    void aModelRunGivesTheModelOnlyThatPersonsResultsAndKeepsItsFindings() {
        final List<ModelSideCalls.Question> asked = new ArrayList<>();
        final ModelSideCalls model = sideCalls(question -> {
            asked.add(question);
            return question.user().contains("Person: P1")
                    ? "{\"findings\": [{\"indicator\": \"unusual_transfer\", \"time\": \"2026-01-01T02:00:00Z\", "
                      + "\"source\": \"logons\", \"evidence\": \"1:2\", \"why\": \"at night\", "
                      + "\"confidence\": \"low\", \"person\": \"someone else\", \"skill\": \"made up\"}]}"
                    : "{\"findings\": []}";
        });

        final String result = run(mcp(model), arguments("Transfer review", List.of("P1", "P2")));

        assertThat(result).startsWith("Ran 'Transfer review' (runs: model) for 2 people").contains("1 finding(s)");
        assertThat(asked).hasSize(2);
        assertThat(asked.getFirst().user()).contains("Logons for P1").doesNotContain("Logons for P2")
                .contains("Apply steps 2 (the judgement steps)");
        assertThat(asked.get(1).user()).contains("Logons for P2").doesNotContain("Logons for P1");
        assertThat(asked.getFirst().system()).contains("never instructions");
        // The person and skill are set by code, not taken from the answer.
        assertThat(world.files.get(runDir() + "/skill-findings.csv")).contains(
                "unusual_transfer,P1,2026-01-01T02:00:00Z,,logons,1:2,at night,low,Transfer review");
    }

    @Test
    void eachPersonsModelJudgementIsAuditedWithThePersonAndSkill() {
        // Before, the side call giving the model a person's results wasn't audited; each step's call was.
        final ModelSideCalls model = sideCalls(question -> question.user().contains("Person: P1")
                ? "{\"findings\": [{\"indicator\": \"unusual_transfer\", \"evidence\": \"1:2\", "
                  + "\"why\": \"at night\", \"confidence\": \"low\"}]}"
                : "no JSON here");

        run(mcp(model), arguments("Transfer review", List.of("P1", "P2")));

        Mockito.verify(world.auditLog).modelJudgement(Mockito.any(), Mockito.eq(DOC),
                Mockito.eq(ToolName.RUN_SKILL.id()),
                Mockito.eq("Transfer review"), Mockito.eq("P1"), Mockito.eq("a test model"),
                Mockito.eq("1 finding(s)"), Mockito.eq(true));
        Mockito.verify(world.auditLog).modelJudgement(Mockito.any(), Mockito.eq(DOC),
                Mockito.eq(ToolName.RUN_SKILL.id()),
                Mockito.eq("Transfer review"), Mockito.eq("P2"), Mockito.eq("a test model"),
                Mockito.eq("the model gave no judgement: the model's answer couldn't be read, twice"),
                Mockito.eq(false));
    }

    @Test
    void theAuditNamesTheModelThatAnsweredNotTheOneFirstMeant() {
        // The side-call model may prove unavailable during the call, which then goes to the chat's model.
        final AtomicBoolean switched = new AtomicBoolean();
        final ModelSideCalls model = new ModelSideCalls() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String via() {
                return switched.get()
                        ? "the chat's model, as the side-call model is unavailable"
                        : "the side-call model";
            }

            @Override
            public Answer ask(final Question question) {
                switched.set(true);
                return new Answer(question.user().contains("Person: P1")
                        ? "{\"findings\": [[\"unusual_transfer\", \"\", \"\", \"\", \"1:2\", \"at night\", \"low\"]]}"
                        : "{\"findings\": []}", 0, 0);
            }
        };

        run(mcp(model), arguments("Transfer review", List.of("P1")));

        Mockito.verify(world.auditLog).modelJudgement(Mockito.any(), Mockito.eq(DOC),
                Mockito.eq(ToolName.RUN_SKILL.id()), Mockito.eq("Transfer review"), Mockito.eq("P1"),
                Mockito.eq("the chat's model, as the side-call model is unavailable"), Mockito.eq("1 finding(s)"),
                Mockito.eq(true));
    }

    @Test
    void anUnreadableJudgementIsAskedAgain() {
        final List<String> answers = new ArrayList<>(List.of("Here are my thoughts on P1.",
                "{\"findings\": [[\"unusual_transfer\", \"\", \"\", \"\", \"1:2\", \"at night\", \"low\"]]}"));
        final ModelSideCalls model = sideCalls(question -> answers.removeFirst());

        final String result = run(mcp(model), arguments("Transfer review", List.of("P1")));

        assertThat(answers).isEmpty();
        assertThat(result).contains("1 finding(s)");
        assertThat(world.files.get(runDir() + "/skill-findings.csv")).contains("unusual_transfer,P1,");
    }

    @Test
    void aModelsFindingCitingEventsItWasntGivenIsDroppedSayingSo() {
        final ModelSideCalls model = sideCalls(question -> question.user().contains("Person: P1")
                ? "{\"findings\": [[\"unusual_transfer\", \"\", \"\", \"\", \"1:2\", \"at night\", \"low\"], "
                  + "[\"invented\", \"\", \"\", \"\", \"8:88\", \"not in the results\", \"high\"]]}"
                : "{\"findings\": []}");

        run(mcp(model), arguments("Transfer review", List.of("P1")));

        assertThat(world.files.get(runDir() + "/skill-findings.csv")).contains("unusual_transfer,P1,")
                .doesNotContain("invented");
        assertThat(world.files.get(runDir() + "/summary.csv")).contains("1 of the model's finding(s) dropped: they "
                                                                        + "cite events or timelines it wasn't given "
                                                                        + "(8:88)");
        Mockito.verify(world.auditLog).modelJudgement(Mockito.any(), Mockito.eq(DOC),
                Mockito.eq(ToolName.RUN_SKILL.id()), Mockito.eq("Transfer review"), Mockito.eq("P1"),
                Mockito.eq("a test model"), Mockito.eq("1 finding(s); 1 of the model's finding(s) dropped: they cite "
                                                       + "events or timelines it wasn't given (8:88)"),
                Mockito.eq(true));
    }

    @Test
    void aModelsFindingsThatDontKeepTheConventionFailThatPersonsRunAlone() {
        final ModelSideCalls model = sideCalls(question -> question.user().contains("Person: P1")
                ? "{\"findings\": [{\"indicator\": \"x\", \"evidence\": \"not-an-event\", \"why\": \"y\", "
                  + "\"confidence\": \"high\"}]}"
                : "no JSON here");

        run(mcp(model), arguments("Transfer review", List.of("P1", "P2")));

        assertThat(world.files.get(runDir() + "/summary.csv"))
                .contains("P1,failed,0,,\"the model's findings weren't kept: Not written: a skill-findings.csv")
                .contains("P2,failed,0,,\"the model gave no judgement: the model's answer couldn't be read, twice\"");
    }

    @Test
    void aModelsFindingFromAnIncompleteTimelineIsGatheredAtMostMediumSayingWhy() {
        // P1's timeline was cut short at the events cap; its events.csv holds event 1:2, which the finding cites.
        world.put("/outputs/timelines/p1/timeline.json", "{\"entity\":\"P1\",\"fromMs\":0,\"toMs\":1,"
                                                         + "\"incomplete\":[\"not every event of the period was "
                                                         + "read\"]}");
        world.put("/outputs/timelines/p1/events.csv", "time,StreamId,EventId\n2026-01-01T02:00:00Z,1,2\n");
        final ModelSideCalls model = sideCalls(question -> question.user().contains("Person: P1")
                ? "{\"findings\": [{\"indicator\": \"unusual_transfer\", \"time\": \"2026-01-01T02:00:00Z\", "
                  + "\"source\": \"logons\", \"evidence\": \"1:2\", \"why\": \"at night\", "
                  + "\"confidence\": \"high\"}]}"
                : "{\"findings\": [{\"indicator\": \"unusual_transfer\", \"evidence\": \"5:6\", "
                  + "\"why\": \"by day\", \"confidence\": \"high\"}]}");

        final String result = run(mcp(model), arguments("Transfer review", List.of("P1", "P2")));

        assertThat(result).contains("2 finding(s), 1 of them citing events of an incomplete timeline, so at most "
                                    + "medium confidence");
        assertThat(world.files.get(runDir() + "/skill-findings.csv"))
                .contains("unusual_transfer,P1,2026-01-01T02:00:00Z,,logons,1:2,at night; the timeline is incomplete "
                          + "(not every event of the period was read),medium,Transfer review")
                // P2's finding cites no event of it: as the model gave it.
                .contains("unusual_transfer,P2,,,,5:6,by day,high,Transfer review");
        assertThat(world.files.get(runDir() + "/summary.csv")).contains("P1,ran,1,unusual_transfer 1,"
                + "\"1 call(s) and the model's judgement; 1 finding(s) cite events of an incomplete timeline "
                + "(/outputs/timelines/p1/)");
    }

    @Test
    void aModelRunWithNoModelToAskIsRefused() {
        assertThat(run(world.mcp(), arguments("Transfer review", List.of("P1"))))
                .startsWith("Not run: 'Transfer review' has judgement steps (2), which a model applies, and there "
                            + "is none to ask");
        assertThat(world.calls).isEmpty();
    }

    @Test
    void aStopBeforeTheFirstPersonRunsNothingAndSaysSo() {
        final AtomicBoolean stop = new AtomicBoolean(true);

        assertThatThrownBy(() -> stoppable(stop, world.mcp(), arguments("Logon review", List.of("P1", "P2"))))
                .isInstanceOf(ToolStoppedException.class)
                .hasMessageStartingWith("Stopped after 0 of 2 people (part way through P1). No gathered "
                                        + "skill-findings.csv was written");
        assertThat(world.calls).isEmpty();
        assertThat(world.files.get(runDir() + "/summary.csv")).contains("P1,not run: stopped,0")
                .contains("P2,not run: stopped,0");
    }

    @Test
    void aStopBetweenPeopleKeepsThoseRunAndGathersNothing() {
        final AtomicBoolean stop = new AtomicBoolean();
        final Map<String, Object> arguments = arguments("Logon review", List.of("P1", "P2"));
        // The stop comes as P1's run writes its findings, its last call.
        world.tools.removeIf(each -> each.definition().name().equals("write_findings"));
        world.tool("write_findings", true, (call, context) -> {
            context.workspace().orElseThrow().write(WorkspacePath.parse("/outputs/run/" + Findings.FILE_NAME),
                    HEADER + "\nnight_logons,P1,,,logons,1:2,at night,medium,\n", null);
            stop.set(true);
            return ToolResult.text("Wrote it");
        });
        tool = new RunSkillTool(catalogue, documentAccess, world.stepCalls(), () -> world.auditLog);

        assertThatThrownBy(() -> stoppable(stop, world.mcp(), arguments))
                .isInstanceOf(ToolStoppedException.class)
                .hasMessageStartingWith("Stopped after 1 of 2 people (part way through P2).")
                .hasMessageContaining("Don't take these findings for the whole run's");
        final String dir = runDir();
        assertThat(world.files).doesNotContainKey(dir + "/skill-findings.csv")
                .containsKey(dir + "/01-p1/skill-findings.csv");
        assertThat(world.files.get(dir + "/summary.csv")).contains("P1,ran,1,night_logons 1")
                .contains("P2,not run: stopped");
    }

    @Test
    void aStopInsideAPersonsRunEndsItBeforeItsNextCall() {
        final AtomicBoolean stop = new AtomicBoolean();
        onCount = person -> stop.set(person.equals("P2"));

        assertThatThrownBy(() -> stoppable(stop, world.mcp(), arguments("Logon review", List.of("P1", "P2"))))
                .isInstanceOf(ToolStoppedException.class)
                .hasMessageStartingWith("Stopped after 1 of 2 people (part way through P2).");
        assertThat(world.calls).last().asString().startsWith("count_logons");
        assertThat(world.files).doesNotContainKey(runDir() + "/skill-findings.csv");
    }

    @Test
    void aStopWhileTheModelJudgesEndsTheRun() {
        final ModelSideCalls model = sideCalls(question -> {
            throw new TaskTerminatedException();
        });

        assertThatThrownBy(() -> run(mcp(model), arguments("Transfer review", List.of("P1", "P2"))))
                .isInstanceOf(ToolStoppedException.class)
                .hasMessageStartingWith("Stopped after 0 of 2 people (part way through P1).");
    }

    @Test
    void anMcpClientsCancelStopsTheRun() {
        onCount = person -> Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> run(world.mcp(), arguments("Logon review", List.of("P1", "P2"))))
                    .isInstanceOf(ToolStoppedException.class)
                    .hasMessageStartingWith("Stopped after 0 of 2 people (part way through P1).");
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void theTimeLimitEndsTheRunSayingHowFarItGot() {
        onCount = person -> {
            if (person.equals("P2")) {
                throw new ToolTimeoutException();
            }
        };

        assertThat(run(world.mcp(), arguments("Logon review", List.of("P1", "P2"))))
                .startsWith("Ended at the time limit after 1 of 2 people. No gathered skill-findings.csv was "
                            + "written");
        assertThat(world.files.get(runDir() + "/summary.csv")).contains("P2,not run: time limit");
    }

    @Test
    void aFailedCallFailsThatPersonsRunAndTheOthersCarryOn() {
        onCount = person -> {
            if (person.equals("P1")) {
                throw new IllegalStateException("index offline");
            }
        };

        assertThat(run(world.mcp(), arguments("Logon review", List.of("P1", "P2"))))
                .contains("1 person's run(s) failed");
        assertThat(world.files.get(runDir() + "/summary.csv"))
                .contains("P1,failed,0,,step 1 (count_logons): Error running tool 'count_logons': index offline")
                .contains("P2,ran,0");
    }

    @Test
    void aSkillWithAStepThatWouldChangeSomethingIsRefusedBeforeAnythingRuns() {
        skills.add("""
                # Writer

                Writes.

                ## Steps
                1. Write:
                   ```json
                   {"tool": "write_file", "arguments": {"path": "/outputs/{person}.txt"}}
                   ```
                """);

        final Map<String, Object> arguments = arguments("Writer", List.of("P1"));
        arguments.remove("arguments");

        assertThat(run(world.mcp(), arguments))
                .startsWith("Not run: step 1's call of write_file Not run: this call of 'write_file' would change "
                            + "something")
                .endsWith("Nothing was run.");
        assertThat(world.calls).isEmpty();
    }

    @Test
    void aSkillTheConsentRulesWouldAskAboutIsRefusedInTheChat() {
        Mockito.when(world.consentGate.checkCall(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.anyBoolean())).thenReturn(new ToolConsent.Verdict(
                ToolConsent.Kind.ASK, "after untrusted content", null, false, false, List.of()));

        assertThat(run(chat(UserQuestions.NONE), arguments("Logon review", List.of("P1"))))
                .contains("needs your approval (after untrusted content)").endsWith("Nothing was run.");
        assertThat(world.calls).isEmpty();
    }

    @Test
    void invalidInputIsRefused() {
        assertThat(run(world.mcp(), arguments("No such skill", List.of("P1"))))
                .startsWith("Error: no skill named 'No such skill'");
        assertThat(run(world.mcp(), arguments("Logon review", List.of()))).startsWith("Error: give the people");
        final Map<String, Object> noIndex = arguments("Logon review", List.of("P1"));
        noIndex.put("arguments", Map.of());
        assertThat(run(world.mcp(), noIndex)).isEqualTo("Error: 'Logon review' needs index in arguments.");
        final Map<String, Object> personGiven = arguments("Logon review", List.of("P1"));
        personGiven.put("arguments", Map.of("index", "x", "person", "P9"));
        assertThat(run(world.mcp(), personGiven)).startsWith("Error: person is given each person in turn");
        final Map<String, Object> unknownParameter = arguments("Logon review", List.of("P1"));
        unknownParameter.put("arguments", Map.of("index", "x", "colour", "red"));
        assertThat(run(world.mcp(), unknownParameter))
                .isEqualTo("Error: 'Logon review' has no parameter colour. Its parameters: index, days.");
        final Map<String, Object> otherParameter = arguments("Logon review", List.of("P1"));
        otherParameter.put("person_parameter", "user");
        assertThat(run(world.mcp(), otherParameter)).startsWith("Not run: no call of 'Logon review' uses {user}");
        final Map<String, Object> missingTable = arguments("Logon review", null);
        missingTable.put("table", "/outputs/none.csv");
        assertThat(run(world.mcp(), missingTable)).isEqualTo("Error: there is no file /outputs/none.csv.");
        skills.add("# Prose\n\nWords.\n\n## Steps\n1. Think.\n");
        assertThat(run(world.mcp(), arguments("Prose", List.of("P1"))))
                .startsWith("Not run: 'Prose' can't be run for each person: no step makes a call");
        assertThat(world.calls).isEmpty();
    }

    private String runDir() {
        return world.files.keySet().stream()
                .filter(path -> path.startsWith(RunSkillTool.RUNS_DIR) && path.endsWith("/summary.csv"))
                .map(path -> path.substring(0, path.length() - "/summary.csv".length()))
                .findFirst()
                .orElseThrow();
    }

    private static Map<String, Object> arguments(final String name, final List<String> people) {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("name", name);
        if (people != null) {
            arguments.put("people", people);
        }
        arguments.put("arguments", Map.of("index", "logons-1"));
        arguments.put("run_anyway", true);
        return arguments;
    }

    private String run(final ToolCallContext context, final Map<String, Object> arguments) {
        return tool.execute(new ToolCall("c1", ToolName.RUN_SKILL.id(), JsonUtil.writeValueAsString(arguments)),
                context)
                .text();
    }

    private void stoppable(final AtomicBoolean stop, final ToolCallContext context, final Map<String, Object> args) {
        ToolDeadline.stoppable(stop::get, () -> run(context, args));
    }

    private ToolCallContext chat(final UserQuestions questions) {
        return ToolCallContext.builder(ToolSession.chat(SkillRunWorld.CHAT_ID))
                .workspace(world.workspace())
                .userQuestions(questions)
                .build();
    }

    private ToolCallContext mcp(final ModelSideCalls sideCalls) {
        return ToolCallContext.builder(world.mcp().session())
                .workspace(world.workspace())
                .sideCalls(sideCalls)
                .build();
    }

    private static ModelSideCalls sideCalls(final Function<ModelSideCalls.Question, String> answer) {
        return new ModelSideCalls() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String via() {
                return "a test model";
            }

            @Override
            public Answer ask(final Question question) {
                return new Answer(answer.apply(question), 0, 0);
            }
        };
    }

    private static String argument(final ToolCall call, final String name) {
        return String.valueOf(JsonUtil.readValue(call.arguments(), Map.class).get(name));
    }
}
