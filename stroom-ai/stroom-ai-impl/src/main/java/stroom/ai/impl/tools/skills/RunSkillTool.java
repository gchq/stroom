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

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.McpElicitations;
import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.ToolArgs;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolDescription;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolStoppedException;
import stroom.ai.impl.tools.ToolTables;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.propose.ProposeCodeChangeTool;
import stroom.ai.impl.tools.skills.SkillCatalogue.Listed;
import stroom.ai.impl.tools.skills.SkillJudgement.Result;
import stroom.ai.impl.tools.skills.SkillRunPlan.PlannedCall;
import stroom.ai.impl.tools.skills.SkillRunPlan.Way;
import stroom.ai.impl.tools.timeline.FindingsCompleteness;
import stroom.ai.impl.workspace.Findings;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.TableEngine;
import stroom.ai.impl.workspace.TableEngine.Format;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.security.shared.DocumentPermission;
import stroom.task.api.TaskTerminatedException;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// `run_skill` - runs a saved skill for each person in a list or a table's column (e.g. `compare_activity`'s
/// population screen's top N), one of two ways by the skill ([SkillRunPlan]): a
/// skill whose steps are all explicit calls runs by code, each person's calls made as written (at most
/// [#MAX_CODE_PEOPLE] people a call); a skill with a judgement step runs its calls by code and then asks the model,
/// outside the chat, to apply the judgement steps to that person's results alone (at most [#MAX_MODEL_PEOPLE]).
///
/// * The cost is shown first, as characterisation's is: in the chat a short form; where none can be shown (over
///   MCP, or a chat the user is away from) the call is refused with the estimate unless it gives `run_anyway`.
/// * Each step's call is made as a direct call would be ([SkillStepCalls]): the user's tool policies, the consent
///   rules, the guard and the audit; one that could change anything or would need the user's approval is refused,
///   and the whole run with it before any call is made.
/// * Each person's run writes their findings (the [Findings] convention) to a folder of their own; once everyone
///   has run, all of them are gathered into one `skill-findings.csv`, with a `summary.csv` of a row per person (how
///   their run went, their findings by indicator).
/// * Stoppable between people and inside each run (the chat's Stop, an MCP client's cancel): a stop says how far it
///   got, and writes the summary (the people not reached said) but no gathered file, so a part is never read as the
///   whole; so does the time limit.
public class RunSkillTool extends AbstractBuiltInTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(RunSkillTool.class);

    static final String NAME_ARG = "name";
    static final String FOLDER_ARG = "folder";
    static final String PEOPLE_ARG = "people";
    static final String TABLE_ARG = "table";
    static final String COLUMN_ARG = "column";
    static final String FIRST_ARG = "first";
    static final String ARGUMENTS_ARG = "arguments";
    static final String PERSON_PARAMETER_ARG = "person_parameter";
    static final String RUN_ANYWAY_ARG = "run_anyway";

    /// The most people a code run takes in a call.
    static final int MAX_CODE_PEOPLE = 25;
    /// The most people a model run takes in a call.
    static final int MAX_MODEL_PEOPLE = 10;
    /// The form's key.
    static final String FORM = "run";
    /// Run it.
    static final String RUN = "Run it";
    /// Don't.
    static final String DONT_RUN = "Don't run it";
    /// Where each run's files go.
    static final String RUNS_DIR = "/outputs/skill-runs/";
    /// The most lines of a file a person's run wrote that the model is given.
    private static final int MAX_FILE_LINES = 200;
    private static final DateTimeFormatter DIR_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final SkillCatalogue catalogue;
    private final DocumentAccess documentAccess;
    private final SkillStepCalls stepCalls;
    private final Provider<AiAuditLog> auditLogProvider;

    /// @param catalogue        Finds the skill.
    /// @param documentAccess   Logs the skill's doc as read.
    /// @param stepCalls        Makes each step's call as a direct call is made.
    /// @param auditLogProvider Audits each person's model judgement.
    @Inject
    RunSkillTool(final SkillCatalogue catalogue,
                 final DocumentAccess documentAccess,
                 final SkillStepCalls stepCalls,
                 final Provider<AiAuditLog> auditLogProvider) {
        super(ToolName.RUN_SKILL);
        this.catalogue = catalogue;
        this.documentAccess = documentAccess;
        this.stepCalls = stepCalls;
        this.auditLogProvider = auditLogProvider;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CORE;
    }

    @Override
    public boolean usesRunSlot() {
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .checksDocuments(DocumentPermission.VIEW)
                .note("The skill's doc is checked for View. Each step's call is checked as a direct call of its "
                      + "tool is: the tool policies, the consent rules and the tool's own permissions; a call "
                      + "that could change anything is never made.")
                .build();
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(ToolDescription.builder()
                        .general("Runs a saved skill for each person in a list or a table's column (e.g. a "
                                 + "population screen's top N), the way the skill's steps allow: by code (every "
                                 + "step an explicit call, made as written, at most " + MAX_CODE_PEOPLE
                                 + " people) or by the model (its calls by code, then its judgement steps "
                                 + "applied to each person's results alone, at most " + MAX_MODEL_PEOPLE
                                 + ").")
                        .chatOnly(" " + ToolName.CHECK_SKILL.id() + "'s 'runs' line says which.")
                        .general(" Only calls that read are made, each as a direct call is (policies, consent, "
                                 + "audit). The cost is asked first. Each person's " + Findings.FILE_NAME
                                 + " is gathered into one, with a summary.csv row per person.")
                        .build())
                .parameters(ObjectSchema.builder()
                        .addStringProperty(NAME_ARG, "The skill's name.")
                        .addStringProperty(FOLDER_ARG, "The folder of its skills doc, where two share a name.")
                        .addProperty(PEOPLE_ARG, stringArraySchema("The people, e.g. [\"P1001\", \"P1002\"]; or "
                                                                   + "give table."))
                        .addStringProperty(TABLE_ARG, "A table holding the people, e.g. a screen's "
                                                      + "people-ranked.csv.")
                        .addStringProperty(COLUMN_ARG, "The table's column of people (default person).")
                        .addIntegerProperty(FIRST_ARG, "Only the first N people, in order.")
                        .addProperty(ARGUMENTS_ARG, ObjectSchema.builder()
                                .description("The skill's other parameters, by name, the same for everyone.")
                                .build())
                        .addStringProperty(PERSON_PARAMETER_ARG, "The skill's parameter each person is given as "
                                                                 + "(default person).")
                        .addBooleanProperty(RUN_ANYWAY_ARG, "True where the user has agreed to the cost "
                                                            + "estimate and no form can be shown.")
                        .required(NAME_ARG)
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall request, final ToolCallContext context) {
        try {
            return run(request, context);
        } catch (final ToolTimeoutException e) {
            throw e;
        } catch (final WorkspaceException e) {
            return ToolResult.text("Error: " + e.getMessage());
        } catch (final ToolRefusal e) {
            // E.g. the user sent a message in place of answering the form.
            return ToolResult.text(e.getMessage());
        }
    }

    private ToolResult run(final ToolCall request, final ToolCallContext context) {
        final SessionWorkspace workspace = context.requireWorkspace(ToolName.RUN_SKILL.id());
        final String name = NullSafe.trim(stringArg(request, NAME_ARG));
        if (NullSafe.isBlankString(name)) {
            return ToolResult.text("Error: give the skill's name.");
        }
        final Listed listed = find(request, context, name);
        if (listed == null) {
            return ToolResult.text("Error: no skill named '" + name + "' that you can read. Find it with "
                                   + ToolName.FIND_SKILLS.id() + ".");
        }
        final String skillName = listed.skill().name();
        documentAccess.logView(context.session(), listed.doc(), "Skill '" + skillName + "' run by the "
                + ToolName.RUN_SKILL.id()
                                                                + " tool");
        final SkillRunPlan plan = SkillRunPlan.of(listed.skill());
        if (plan.way() == Way.NONE) {
            return ToolResult.text("Not run: '" + skillName + "' can't be run for each person: "
                                   + String.join("; ", plan.problems()) + ". " + ToolName.CHECK_SKILL.id()
                                   + " says what to fix.");
        }
        final String personParameter = NullSafe.nonBlankStringElse(NullSafe.trim(stringArg(request,
                PERSON_PARAMETER_ARG)), SkillRunPlan.PERSON);
        if (!plan.uses(personParameter)) {
            return ToolResult.text("Not run: no call of '" + skillName + "' uses {" + personParameter + "}, so "
                                   + "every person's run would be the same. Give person_parameter, the skill's "
                                   + "parameter each person is given as.");
        }
        final List<String> people = people(request, workspace);
        final int cap = plan.way() == Way.CODE
                ? MAX_CODE_PEOPLE
                : MAX_MODEL_PEOPLE;
        if (people.size() > cap) {
            return ToolResult.text("Not run: " + people.size() + " people, more than the " + cap + " a call a "
                                   + (plan.way() == Way.CODE
                    ? "code"
                    : "model") + " run takes. Give " + FIRST_ARG + "=" + cap + " (or fewer people), and call "
                                   + "again for the rest.");
        }
        final Map<String, Object> given = new LinkedHashMap<>();
        skillArguments(request).forEach((key, value) -> given.put(String.valueOf(key), value));
        if (given.containsKey(personParameter)) {
            return ToolResult.text("Error: " + personParameter + " is given each person in turn; leave it out of "
                                   + ARGUMENTS_ARG + ".");
        }
        final Map<String, Object> withPerson = new LinkedHashMap<>(given);
        withPerson.put(personParameter, people.getFirst());
        final SkillParameters.Bound bound = SkillParameters.bind(listed.skill(), withPerson);
        if (!bound.missing().isEmpty()) {
            return ToolResult.text("Error: '" + skillName + "' needs " + String.join(", ", bound.missing().stream()
                    .map(SkillDoc.Parameter::name).toList()) + " in " + ARGUMENTS_ARG + ".");
        }
        final List<String> unknown = bound.unknown().stream().filter(each -> !each.equals(personParameter)).toList();
        if (!unknown.isEmpty()) {
            return ToolResult.text("Error: '" + skillName + "' has no parameter " + String.join(", ", unknown)
                                   + ". Its parameters: " + String.join(", ", listed.skill().parameters().stream()
                    .map(SkillDoc.Parameter::name).toList()) + ".");
        }
        // Each call checked as it would be made for the first person: a refusal is the same for everyone, so
        // nothing is run.
        for (final PlannedCall call : plan.calls()) {
            final String arguments = SkillRunPlan.arguments(call, values(bound, personParameter,
                    people.getFirst()));
            final Optional<String> refused = stepCalls.refusal(context, call.tool(), arguments);
            if (refused.isPresent()) {
                return ToolResult.text("Not run: step " + call.step() + "'s call of " + call.tool() + " "
                                       + refused.get() + " Nothing was run.");
            }
        }
        final ModelSideCalls sideCalls = context.sideCalls();
        if (plan.way() == Way.MODEL && !sideCalls.available()) {
            return ToolResult.text("Not run: '" + skillName + "' has judgement steps (" + String.join(", ",
                    plan.judgementSteps().stream().map(String::valueOf).toList()) + "), which a model applies, "
                                   + "and there is none to ask: " + sideCalls.via() + ".");
        }
        final String estimate = estimate(plan, people, sideCalls);
        final String agreed = confirm(request, context, estimate, skillName, people);
        if (agreed == null) {
            return ToolResult.text("Not run: the user chose not to run it (" + estimate + "). Nothing was run.");
        }
        if (agreed.startsWith("Not run:")) {
            return ToolResult.text(agreed);
        }
        return runAll(context, workspace, listed.doc(), plan, bound, personParameter, people, agreed);
    }

    // Runs everyone, then gathers their findings; a stop or the time limit ends it, said, with no gathered file.
    private ToolResult runAll(final ToolCallContext context,
                              final SessionWorkspace workspace,
                              final DocRef skillDoc,
                              final SkillRunPlan plan,
                              final SkillParameters.Bound bound,
                              final String personParameter,
                              final List<String> people,
                              final String agreed) {
        final String skillName = plan.skill().name();
        final String dir = runDir(workspace, SkillDoc.slug(skillName));
        final List<List<String>> summary = new ArrayList<>();
        final List<List<String>> gathered = new ArrayList<>();
        final String runs = plan.way() == Way.CODE
                ? "code"
                : "model";
        int done = 0;
        int capped = 0;
        try {
            for (final String person : people) {
                checkStop(context);
                context.progress().report("Running '" + skillName + "' for " + person + " (" + (done + 1)
                                          + " of " + people.size() + ")");
                final PersonRun run = runPerson(context, skillDoc, plan, bound, personParameter, person);
                if (!run.findings().isEmpty()) {
                    SkillRunFindings.writeGathered(workspace, WorkspacePath.parse(dir + "/" + personFolder(done,
                            person) + "/" + Findings.FILE_NAME), run.findings());
                }
                gathered.addAll(run.findings());
                capped += run.capped();
                summary.add(SkillRunFindings.summaryRow(run.findings(), person, run.status(), run.detail()));
                done++;
                if (run.refusal() != null) {
                    return ended(workspace, dir, summary, people, done, "refused", "Stopped at " + person
                                                                                 + ": " + run.refusal()
                                                                                 + " The people after them "
                                                                                 + "weren't run.");
                }
            }
        } catch (final ToolTimeoutException e) {
            // Not a stop: the run carries on, told how far this got.
            return ended(workspace, dir, summary, people, done, "time limit", "Ended at the time limit after "
                                                                              + done + " of " + people.size()
                                                                              + " people.");
        } catch (final TaskTerminatedException e) {
            throw new ToolStoppedException(endedText(workspace, dir, summary, people, done, "stopped",
                    "Stopped after " + done + " of " + people.size() + " people" + (done < people.size()
                            ? " (part way through " + people.get(done) + ")"
                            : "") + "."));
        }
        final WorkspacePath gatheredPath = WorkspacePath.parse(dir + "/" + Findings.FILE_NAME);
        SkillRunFindings.writeGathered(workspace, gatheredPath, gathered);
        final WorkspacePath summaryPath = WorkspacePath.parse(dir + "/" + SkillRunFindings.SUMMARY_FILE);
        SkillRunFindings.writeSummary(workspace, summaryPath, summary);
        final long failed = summary.stream().filter(row -> !"ran".equals(row.get(1))).count();
        return ToolResult.text("Ran '" + skillName + "' (runs: " + runs + ") for " + people.size() + " people "
                               + "(" + agreed + "): " + gathered.size() + " finding(s)" + (failed > 0
                ? ", " + failed + " person's run(s) failed (summary.csv says why)"
                : "") + (capped > 0
                ? ", " + capped + " of them citing events of an incomplete timeline, so at most "
                  + FindingsCompleteness.CAP + " confidence with their " + Findings.WHY + " naming what is missing"
                : "") + ". " + gatheredPath + " gathers every person's findings; " + summaryPath + " has a row "
                               + "each. Findings are indicators for an analyst to weigh, never conclusions.\n\n"
                               + ToolTables.preview(SkillRunFindings.SUMMARY_COLUMNS, summary, people.size()));
    }

    // One person's run: their calls as written, by code, then (a model run) the judgement steps by the model.
    private PersonRun runPerson(final ToolCallContext context,
                                final DocRef skillDoc,
                                final SkillRunPlan plan,
                                final SkillParameters.Bound bound,
                                final String personParameter,
                                final String person) {
        final String skillName = plan.skill().name();
        final SessionWorkspace stepWorkspace = context.requireWorkspace(ToolName.RUN_SKILL.id()).forAnotherCall();
        final ToolCallContext stepContext = context.forStepCall(stepWorkspace);
        final Map<String, String> values = values(bound, personParameter, person);
        final List<Result> results = new ArrayList<>();
        for (final PlannedCall call : plan.calls()) {
            checkStop(context);
            final String arguments = SkillRunPlan.arguments(call, values);
            final SkillStepCalls.Outcome outcome = stepCalls.call(stepContext, call.tool(), arguments,
                    ToolName.RUN_SKILL.id() + " '" + skillName + "' for " + person + ", step " + call.step());
            if (outcome.refused()) {
                return new PersonRun("refused", "step " + call.step() + " (" + call.tool() + "): "
                                                + firstLine(outcome.text()), List.of(),
                        "step " + call.step() + "'s call of " + call.tool() + " was refused: "
                        + firstLine(outcome.text()));
            }
            if (!outcome.ran()) {
                return new PersonRun("failed", "step " + call.step() + " (" + call.tool() + "): "
                                               + firstLine(outcome.text()), List.of(), null);
            }
            results.add(new Result("Step " + call.step() + ": " + call.tool() + " " + arguments, outcome.text()));
        }
        final List<List<String>> findings = new ArrayList<>();
        final List<WorkspacePath> written = stepWorkspace.written();
        try {
            for (final WorkspacePath path : written) {
                if (Findings.isFindings(path)) {
                    findings.addAll(SkillRunFindings.read(stepWorkspace, path, person, skillName));
                }
            }
        } catch (final WorkspaceException e) {
            return new PersonRun("failed", "its " + Findings.FILE_NAME + ": " + firstLine(e.getMessage()),
                    List.of(), null);
        }
        String judgedNote = null;
        if (plan.way() == Way.MODEL) {
            checkStop(context);
            for (final WorkspacePath path : written) {
                results.add(new Result("File " + path + " (written by the calls)",
                        String.join("\n", stepWorkspace.readLines(path, 0, MAX_FILE_LINES))));
            }
            final ModelSideCalls.Question question = SkillJudgement.question(plan, person,
                    SkillParameters.substitute(NullSafe.string(plan.skill().sections().get(SkillDoc.STEPS)),
                            values),
                    SkillParameters.substitute(plan.skill().output(), values), results);
            // Each judgement audited, as the person's results go to the model outside the chat's conversation. The
            // model is named once the call has ended: a side-call model found unavailable during it is passed over
            // for the chat's.
            try {
                // An answer that can't be read as findings is asked again once.
                final List<Map<String, Object>> read = context.sideCalls().askReadable(question,
                        SkillJudgement::read);
                final SkillJudgement.Judged judged = SkillJudgement.findings(read, person, skillName,
                        question.user());
                findings.addAll(judged.rows());
                judgedNote = judged.note().orElse(null);
                auditLogProvider.get().modelJudgement(context.session(), skillDoc, ToolName.RUN_SKILL.id(), skillName,
                        person, context.sideCalls().via(),
                        judged.rows().size() + " finding(s)" + judged.note().map(note -> "; " + note).orElse(""),
                        true);
            } catch (final ModelSideCalls.SideCallException e) {
                return judgementFailed(context, skillDoc, skillName, person, context.sideCalls().via(),
                        "the model gave no judgement: " + firstLine(e.getMessage()));
            } catch (final Findings.NotKept e) {
                return judgementFailed(context, skillDoc, skillName, person, context.sideCalls().via(),
                        "the model's findings weren't kept: " + firstLine(e.getMessage()));
            }
        }
        // Findings citing an incomplete timeline's events carry at most medium confidence, saying why, whether
        // the calls or the model wrote them.
        final FindingsCompleteness.Capped capped = FindingsCompleteness.of(stepWorkspace).cap(Findings.COLUMNS,
                findings);
        return new PersonRun("ran", plan.calls().size() + " call(s)" + (plan.way() == Way.MODEL
                ? " and the model's judgement"
                : "") + (judgedNote == null
                ? ""
                : "; " + judgedNote) + capped.note().map(note -> "; " + note).orElse(""), capped.rows(), null,
                capped.marked());
    }

    // A person's model judgement that failed: audited, and their run failed saying why.
    private PersonRun judgementFailed(final ToolCallContext context,
                                      final DocRef skillDoc,
                                      final String skillName,
                                      final String person,
                                      final String via,
                                      final String why) {
        auditLogProvider.get().modelJudgement(context.session(), skillDoc, ToolName.RUN_SKILL.id(), skillName, person,
                via, why, false);
        return new PersonRun("failed", why, List.of(), null);
    }

    // A run that didn't reach everyone: its summary written, the people not reached said, and no gathered file.
    private ToolResult ended(final SessionWorkspace workspace,
                             final String dir,
                             final List<List<String>> summary,
                             final List<String> people,
                             final int done,
                             final String status,
                             final String said) {
        return ToolResult.text(endedText(workspace, dir, summary, people, done, status, said));
    }

    private String endedText(final SessionWorkspace workspace,
                             final String dir,
                             final List<List<String>> summary,
                             final List<String> people,
                             final int done,
                             final String status,
                             final String said) {
        final List<List<String>> rows = new ArrayList<>(summary);
        for (int i = done; i < people.size(); i++) {
            rows.add(SkillRunFindings.summaryRow(List.of(), people.get(i), "not run: " + status, null));
        }
        final WorkspacePath summaryPath = WorkspacePath.parse(dir + "/" + SkillRunFindings.SUMMARY_FILE);
        // An MCP client's cancel interrupts the thread, which would close the file as it is written: the
        // interrupt is put back once the summary is.
        final boolean interrupted = Thread.interrupted();
        try {
            SkillRunFindings.writeSummary(workspace, summaryPath, rows);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to write the summary of a run that didn't reach everyone", e);
            return said + " Neither a gathered " + Findings.FILE_NAME + " nor the summary was written; the "
                   + "findings of those it ran are in their own folders under " + dir + ". Don't take them for "
                   + "the whole run's.";
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        return said + " No gathered " + Findings.FILE_NAME + " was written, as the run didn't reach everyone: the "
               + "findings of those it ran are in their own folders under " + dir + ", and " + summaryPath
               + " says who was run and who wasn't. Don't take these findings for the whole run's.";
    }

    // Shows the cost first, as characterisation does: a form in the chat; elsewhere only run_anyway runs it.
    // Gives what the result says of it, a refusal starting "Not run:", or null if the user chose not to run it.
    private static String confirm(final ToolCall request,
                                  final ToolCallContext context,
                                  final String estimate,
                                  final String skillName,
                                  final List<String> people) {
        final boolean runAnyway = ToolArgs.flag(request, RUN_ANYWAY_ARG);
        if (!context.session().isChat() || !context.userQuestions().canAsk()) {
            return runAnyway
                    ? "run as run_anyway asked: " + estimate
                    : "Not run: " + estimate + ". Ask the user; call again with " + RUN_ANYWAY_ARG + "=true if "
                      + "they agree.";
        }
        final Map<String, Object> field = new LinkedHashMap<>();
        field.put("type", "string");
        field.put("title", "Run it?");
        field.put("enum", List.of(RUN, DONT_RUN));
        field.put("default", RUN);
        final Map<String, Object> form = new LinkedHashMap<>();
        form.put("type", "object");
        form.put("properties", Map.of(FORM, field));
        form.put("required", List.of(FORM));
        final String question = estimate + ". Run it?";
        final String key = FORM + "-" + ProposeCodeChangeTool.sha256(skillName + "\n" + String.join("\n", people))
                .substring(0, 12);
        final ElicitResult answer = context.formTitled("Run the skill").userQuestions().ask(ToolName.RUN_SKILL.id(),
                UserQuestions.formCallId(request.id(), key),
                question, form);
        McpElicitations.unlessSentInstead(answer, "Run '" + skillName + "'?", ToolName.RUN_SKILL.id(), "");
        final String chosen = answer.action() == ElicitResult.Action.ACCEPT
                ? String.valueOf(NullSafe.map(answer.content()).get(FORM))
                : DONT_RUN;
        return RUN.equals(chosen)
                ? "run as the user chose: " + estimate
                : null;
    }

    // What the run will cost, in words.
    static String estimate(final SkillRunPlan plan, final List<String> people, final ModelSideCalls sideCalls) {
        final int calls = plan.calls().size();
        final List<String> tools = plan.calls().stream().map(PlannedCall::tool).distinct().toList();
        final StringBuilder sb = new StringBuilder("'").append(plan.skill().name()).append("' for ")
                .append(people.size()).append(" people (").append(String.join(", ", people.stream().limit(5)
                        .toList())).append(people.size() > 5
                        ? ", ..."
                        : "").append(") runs by ").append(plan.way() == Way.CODE
                        ? "code"
                        : "the model").append(": ").append(calls).append(" call(s) a person (")
                .append(String.join(", ", tools)).append("), ").append(calls * people.size())
                .append(" in all, made as written");
        if (plan.way() == Way.MODEL) {
            sb.append(", then one model call a person (").append(people.size()).append(" in all, to ")
                    .append(sideCalls.via()).append("), each given that person's results only (up to about ")
                    .append(SkillJudgement.MAX_CONTEXT_CHARS / 4).append(" tokens) to apply judgement step(s) ")
                    .append(String.join(", ", plan.judgementSteps().stream().map(String::valueOf).toList()));
        } else {
            sb.append("; no model calls");
        }
        return sb.toString();
    }

    // The people: the list given, else the table's column, distinct, in order, the first N if asked.
    private List<String> people(final ToolCall request, final SessionWorkspace workspace) {
        final Set<String> people = new LinkedHashSet<>(stringListArg(request, PEOPLE_ARG));
        final String table = NullSafe.trim(stringArg(request, TABLE_ARG));
        if (people.isEmpty() && NullSafe.isNonBlankString(table)) {
            final WorkspacePath path = WorkspacePath.parse(table);
            if (workspace.find(path).isEmpty()) {
                throw new WorkspaceException("there is no file " + path + ".");
            }
            final String column = NullSafe.nonBlankStringElse(NullSafe.trim(stringArg(request, COLUMN_ARG)),
                    SkillRunPlan.PERSON);
            final TableEngine.Result result = TableEngine.run(workspace.localFile(path), Format.forPath(path),
                    new TableEngine.Query(List.of(column), List.of(), List.of(), List.of(), false, false,
                            List.of(), null));
            result.rows().stream()
                    .map(row -> NullSafe.string(row.getFirst()).strip())
                    .filter(value -> !value.isEmpty())
                    .forEach(people::add);
        }
        if (people.isEmpty()) {
            throw new WorkspaceException("give the people (" + PEOPLE_ARG + "), or a table of them (" + TABLE_ARG
                                         + ", and its " + COLUMN_ARG + ").");
        }
        final Integer first = intArg(request, FIRST_ARG);
        if (first != null && first < 1) {
            throw new WorkspaceException(FIRST_ARG + " must be 1 or more.");
        }
        return people.stream()
                .limit(first == null
                        ? Long.MAX_VALUE
                        : first)
                .toList();
    }

    private Listed find(final ToolCall request, final ToolCallContext context, final String name) {
        final String folder = NullSafe.trim(stringArg(request, FOLDER_ARG));
        final DocRef wantedFolder = NullSafe.isBlankString(folder)
                ? null
                : documentAccess.findFolder(folder).orElse(null);
        final List<DocRef> contextFolders = context.session().chatId().isPresent()
                ? catalogue.contextFolders(context.session().chatId().getAsInt())
                : List.of();
        return catalogue.readable(contextFolders).stream()
                .filter(skill -> skill.skill().name().equalsIgnoreCase(name)
                                 || SkillDoc.slug(skill.skill().name()).equals(SkillDoc.slug(name)))
                .filter(skill -> wantedFolder == null || skill.folder().equals(wantedFolder))
                .min(Comparator.comparingInt(skill -> skill.near() < 0
                        ? Integer.MAX_VALUE
                        : skill.near()))
                .orElse(null);
    }

    // The skill's own parameters' values, as the call gives them.
    private static Map<?, ?> skillArguments(final ToolCall request) {
        final Object value = argsMap(request).get(ARGUMENTS_ARG);
        if (value instanceof final Map<?, ?> map) {
            return map;
        }
        if (value instanceof final String text && text.strip().startsWith("{")) {
            try {
                return JsonUtil.readValue(text, Map.class);
            } catch (final RuntimeException e) {
                throw new WorkspaceException(ARGUMENTS_ARG + " isn't a JSON object.");
            }
        }
        return Map.of();
    }

    private static Map<String, String> values(final SkillParameters.Bound bound,
                                              final String personParameter,
                                              final String person) {
        final Map<String, String> values = new LinkedHashMap<>(bound.values());
        values.put(personParameter, person);
        return values;
    }

    // A folder for this run's files, named by the skill and the time, unused.
    private static String runDir(final SessionWorkspace workspace, final String slug) {
        final String base = RUNS_DIR + NullSafe.nonBlankStringElse(slug, "skill") + "-"
                            + DIR_TIME.format(Instant.now().atZone(ZoneOffset.UTC));
        for (int n = 1; ; n++) {
            final String dir = n == 1
                    ? base
                    : base + "-" + n;
            if (workspace.list(WorkspacePath.parse(dir)).isEmpty()) {
                return dir;
            }
        }
    }

    private static String personFolder(final int index, final String person) {
        return String.format("%02d-%s", index + 1, SkillRunFindings.folderName(person));
    }

    private static void checkStop(final ToolCallContext context) {
        ToolDeadline.checkStop();
        if (context.stopped().getAsBoolean()) {
            throw new TaskTerminatedException();
        }
    }

    private static String firstLine(final String text) {
        final String value = NullSafe.string(text).strip();
        final int end = value.indexOf('\n');
        final String line = end < 0
                ? value
                : value.substring(0, end);
        return line.length() > 300
                ? line.substring(0, 299) + "…"
                : line;
    }


    // --------------------------------------------------------------------------------


    /// One person's run.
    ///
    /// @param status   How it went: ran, failed or refused.
    /// @param detail   What the summary says of it.
    /// @param findings Their findings, in the convention's column order.
    /// @param refusal  Why the run stopped here (a call refused), or null.
    private record PersonRun(String status, String detail, List<List<String>> findings, String refusal,
                             int capped) {

        private PersonRun(final String status,
                          final String detail,
                          final List<List<String>> findings,
                          final String refusal) {
            this(status, detail, findings, refusal, 0);
        }
    }
}
