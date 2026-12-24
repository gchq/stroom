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

import stroom.test.common.EvalTest;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.opentest4j.TestAbortedException;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The evaluation set run with its reference solutions: for each of its cases (`eval/*.yaml`, [EvalCases]), the
/// case's own converter or Data Splitter and field mapping go through the REAL tools on a real Stroom the way an agent
/// would, with no model ([AbstractEvalTest#runReference]).
///
/// A case passes when its Events hold what it expects, they are indexed and found, and nothing else was found
/// wrong on the way. Each case's score is written to `build/eval-reference/<case>.json`. The full walk of every case
/// takes hours, so select the cases to run: `STROOM_EVAL_CASES=12,35` (or `-DtestEvalCases=12,35`) runs only those.
///
/// It is an [EvalTest], so the `test` task leaves it out: run it with the `evalTest` task, e.g.
/// `./gradlew :stroom-app:evalTest --tests '*TestE2eEvalReference' -DtestEvalCases=12,35`, with the database and
/// Elasticsearch settings in the environment as for any e2e test.
///
/// A case that starts from another (`setup`, [AbstractEvalTest#setUp]) has that case's reference run and promoted
/// first, then its own reference build on top, scored with what it changed of the setup's build.
///
/// A question (`kind: question`, cases 62 to 64, 71 to 75, 77 to 87, 111, 113, 124, 125 and 127) builds nothing:
/// its data is put in Stroom (an Elasticsearch index, a Lucene index, Data Connections, cases already open) and its
/// reference tool calls are made, e.g. ES|QL with
/// esql_query, a join with run_stroomql, a sequence with sequence_query, a user's timeline with activity_timeline
/// ([AbstractEvalTest#runQuestionReference]),
/// the answer scored against the one the case gives, worked out by `esql/proxy-uploads-generator.py` or by brute
/// force ([TestEvalCases]). A question on Elasticsearch is skipped without an Elasticsearch node.
///
/// A skill case (`kind: skill`, cases 88 to 96, 122, 123 and 129), and a chat case (`kind: chat`, cases 114 to 121, 126
/// and 128), runs in Stroom's own chat, where skills live: its setup (its data, its skills docs, the cases already
/// open, the user who chats, the chat's earlier turns) made, then its request asked of a scripted model making
/// the reference's calls ([AbstractEvalTest#runSkillReference]), and scored as an agent's chat is
/// ([EvalScore#scoreSkill]).
///
/// A build case indexing into Elasticsearch (`reference.elastic_index`, case 153) has its Events indexed into the
/// test node, the index template built from the user's example once they choose to paste it
/// ([AbstractEvalTest#elasticIndex]); skipped without an Elasticsearch node.
///
/// A flow case (`reference.flow`, case 142) carries one build through a longer chat: the user's follow-ups and
/// streams arriving during the build ([AbstractEvalTest#runFlowReference]).
///
/// A hand-written case (`setup: {hand_written: ...}`, case 97) has its feed's translation written by hand in Stroom
/// first, then its reference route from it ([AbstractEvalTest#runHandWrittenReference]). A CEF forwarder case
/// (`setup: {forwarding: ...}`, case 110) has its Events feed and forwarding template made first, then its reference
/// route sends the Events as CEF through the template ([AbstractEvalTest#runForwardingReference]).
///
/// A case whose build is promoted then has production at work, as the user would have it: the promotion's new
/// processor filters (made disabled) enabled, Stroom's processing run, and the Events the promoted pipelines made of
/// the feed's streams checked ([AbstractEvalTest#scoreProduction]), once everything else is scored.
///
/// `create_index_doc` adds the fields of the plan drafted for the index in the session, so nothing else sets them;
/// the processor filters aren't deleted after each case, as each case starts from an empty Stroom.
@EvalTest
class TestE2eEvalReference extends AbstractEvalTest {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestE2eEvalReference.class);

    private static final Path RESULTS = Path.of("build", "eval-reference");

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void theReferenceSolutionReachesIndexedEvents(final String id) {
        final Map<String, Object> evalCase = EvalCases.load(id);
        final EvalScore score = new EvalScore(id);
        final String tag = id.split("_", 2)[0];
        final String feed = "EVAL-" + tag;
        final long startMs = System.currentTimeMillis();
        if (!EvalCases.strings(evalCase.get("measure")).isEmpty()) {
            client.measureSaved();
        }
        // The case's own calls start here, or after its setup.
        int firstCall = client.called().size();
        try {
            if (EvalCases.isQuestion(evalCase)) {
                runQuestionReference(evalCase, score);
            } else if (EvalCases.isSkill(evalCase)) {
                runSkillReference(evalCase, score);
            } else if (EvalCases.forwarding(evalCase) != null) {
                runForwardingReference(evalCase, score, "eval-" + tag);
            } else if (EvalCases.isFlow(evalCase)) {
                runFlowReference(evalCase, score, "eval-" + tag, feed);
            } else if (EvalCases.handWritten(evalCase) != null) {
                runHandWrittenReference(evalCase, score, "eval-" + tag);
            } else {
                final Setup setup = setUp(evalCase, tag, feed);
                firstCall = client.called().size();
                runReference(evalCase, score, "eval-" + tag, feed, setup);
            }
            // Its promotion's filters enabled and production processing checked, once all else is scored.
            scoreProduction(score, client.called().subList(firstCall, client.called().size()));
        } catch (final TestAbortedException e) {
            // No Elasticsearch node for a question's index: skipped, not failed.
            throw e;
        } catch (final AssertionError | RuntimeException e) {
            // A step failing is the case's problem.
            LOGGER.info(() -> id + " failed at a step", e);
            score.problem(e.getClass().getSimpleName() + ": " + firstLines(e.getMessage()));
        }
        score.note("ran in " + (System.currentTimeMillis() - startMs) / 1000 + " s");
        try {
            noteSizes(evalCase, score);
        } catch (final RuntimeException e) {
            // Measuring is a note: it never fails a case.
            LOGGER.info(() -> id + " sizes not measured", e);
        }
        write(RESULTS, id, score.toMap());
        LOGGER.info(score::summary);
        assertThat(score.passed()).as(score.summary()).isTrue();
    }
}
