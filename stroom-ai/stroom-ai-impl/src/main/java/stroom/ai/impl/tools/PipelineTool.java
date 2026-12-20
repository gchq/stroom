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

package stroom.ai.impl.tools;

import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.query.CurrentResultsTool;
import stroom.ai.impl.tools.query.FetchEventsTool;
import stroom.ai.impl.tools.query.SearchEventsTool;
import stroom.ai.impl.tools.workspace.GrepTool;
import stroom.ai.impl.tools.workspace.JqTool;
import stroom.ai.impl.tools.workspace.TableTool;
import stroom.ai.impl.tools.workspace.XPathTool;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiToolCategory;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import jakarta.inject.Inject;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * {@code pipeline} - runs several data tool steps (grep, jq, xpath, table) one after another, each working on the
 * file the step before wrote, so intermediate results never enter the conversation. The steps are given as a JSON
 * array of tool calls, never as a command string, and each is checked as if called on its own.
 */
public class PipelineTool extends AbstractWorkspaceTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(PipelineTool.class);

    static final String STEPS_ARG = "steps";
    static final String PREVIOUS = "$prev";
    static final int MAX_STEPS = 10;

    private final Map<String, AbstractWorkspaceTool> tools;
    private final CurrentResultsTool currentResultsTool;

    /// @param workspace The chats' workspaces, which the tool reads and writes.
    /// @param grepTool           The grep step.
    /// @param jqTool             The jq step.
    /// @param xPathTool          The xpath step.
    /// @param tableTool          The table step.
    /// @param fetchEventsTool    The fetch_events step.
    /// @param searchEventsTool   The search_events step.
    /// @param currentResultsTool The current_results step.
    @Inject
    public PipelineTool(final ChatWorkspace workspace,
                        final GrepTool grepTool,
                        final JqTool jqTool,
                        final XPathTool xPathTool,
                        final TableTool tableTool,
                        final FetchEventsTool fetchEventsTool,
                        final SearchEventsTool searchEventsTool,
                        final CurrentResultsTool currentResultsTool) {
        super(ToolName.PIPELINE, workspace);
        this.currentResultsTool = currentResultsTool;
        this.tools = Map.of(
                ToolName.GREP.id(), grepTool,
                ToolName.JQ.id(), jqTool,
                ToolName.XPATH.id(), xPathTool,
                ToolName.TABLE.id(), tableTool,
                ToolName.FETCH_EVENTS.id(), fetchEventsTool,
                ToolName.SEARCH_EVENTS.id(), searchEventsTool,
                ToolName.CURRENT_RESULTS.id(), currentResultsTool);
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CORE;
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(ToolDescription.builder()
                        .general("Runs data tool steps one after another, each on the file the step before wrote, "
                                 + "so intermediate results stay out of the conversation.")
                        .chatOnly(" Each step is {\"tool\": one of grep, jq, xpath, table, fetch_events, "
                                  + "search_events or current_results, \"args\": the tool's arguments}, e.g. "
                                  + "current_results with with_event_ids (only as the first step, with no path), then "
                                  + "fetch_events, then search_events by XPath, then table to count the distinct "
                                  + "values.")
                        .general(" Steps after the first work on the previous step's output unless their args give "
                                 + "a path")
                        .chatOnly("; leave out \"out\" in steps")
                        .general(".")
                        .chatOnly(" Give out to write the final result to a file.")
                        .build())
                .parameters(ObjectSchema.builder()
                        .addProperty(STEPS_ARG, ArraySchema.builder()
                                .items(ObjectSchema.builder()
                                        .addEnumProperty("tool", List.of(ToolName.GREP.id(), ToolName.JQ.id(),
                                        ToolName.XPATH.id(),
                                                ToolName.TABLE.id(), ToolName.FETCH_EVENTS.id(),
                                                        ToolName.SEARCH_EVENTS.id(),
                                                ToolName.CURRENT_RESULTS.id()),
                                                "The tool.")
                                        .addProperty("args", ObjectSchema.builder()
                                                .description("The tool's arguments.")
                                                .build())
                                        .required("tool", "args")
                                        .build())
                                .description("The steps, at most " + MAX_STEPS + ".")
                                .build())
                        .addStringProperty(OUT_ARG, ToolDescription.builder()
                                .chatOnly("A file in /outputs/ to write the final result to.")
                                .build())
                        .required(STEPS_ARG)
                        .build())
                .build();
    }

    /// A pipeline of workspace steps has the time of one workspace tool call, as before; one with a step that may
    /// take longer (taking a snapshot of results, or fetching events) has the longest of its steps' limits.
    @Override
    protected Duration timeLimit(final ToolCall request, final ToolCallContext context) {
        Duration limit = timeLimit(context);
        try {
            for (final Step step : steps(request)) {
                final Duration stepLimit = step.toolImpl().timeLimit(context);
                if (stepLimit != null && stepLimit.compareTo(limit) > 0) {
                    limit = stepLimit;
                }
            }
        } catch (final WorkspaceException e) {
            // The steps are reported as wrong when run.
            LOGGER.debug(() -> "Invalid pipeline steps: " + e.getMessage());
        }
        return limit;
    }

    @Override
    protected ToolResult run(final ToolCall request, final ToolCallContext context) {
        final SessionWorkspace workspace = sessionWorkspace(context);
        final List<Step> steps = steps(request);
        final WorkspacePath out = outArg(request);
        final String runDir = "/outputs/pipeline/" + UUID.randomUUID().toString().substring(0, 8) + "/";
        final List<WorkspacePath> intermediate = new ArrayList<>();
        final StringBuilder log = new StringBuilder();
        String previous = null;
        try {
            for (int i = 0; i < steps.size(); i++) {
                final Step step = steps.get(i);
                final boolean last = i == steps.size() - 1;
                if (ToolName.CURRENT_RESULTS.id().equals(step.tool())) {
                    if (i > 0) {
                        throw new WorkspaceException("current_results can only be the first step.");
                    }
                    final CurrentResultsTool.Outcome outcome = currentResultsTool.outcome(stepRequest(request,
                            step, step.args()), context);
                    if (outcome.path() == null || last) {
                        // A snapshot that couldn't be taken stops the pipeline, saying why.
                        return ToolResult.text(log.append(outcome.text()).toString());
                    }
                    // The snapshot is a tab file, kept with the chat, not an intermediate file.
                    previous = outcome.path();
                    log.append("Step 1 (current_results): ").append(outcome.text().lines().findFirst().orElse(""))
                            .append('\n');
                    continue;
                }
                final Map<String, Object> args = new LinkedHashMap<>(step.args());
                final Object path = args.get(PATH_ARG);
                if (previous != null && (path == null || PREVIOUS.equals(path))) {
                    args.put(PATH_ARG, previous);
                } else if (path == null || PREVIOUS.equals(path)) {
                    throw new WorkspaceException("Step 1 needs a path.");
                }
                if (last) {
                    if (out != null) {
                        args.put(OUT_ARG, out.path());
                    } else {
                        args.remove(OUT_ARG);
                    }
                } else if (args.get(OUT_ARG) instanceof final String own && !own.isBlank()) {
                    // A step's own out is kept, and is what the next step reads. Replaced by a file of the run's,
                    // a later step reading it by name would find nothing.
                    previous = WorkspacePath.parse(own).path();
                    args.put(OUT_ARG, previous);
                } else {
                    final WorkspacePath stepOut = WorkspacePath.parse(runDir + "step-" + (i + 1) + extension(step));
                    args.put(OUT_ARG, stepOut.path());
                    intermediate.add(stepOut);
                    previous = stepOut.path();
                }
                final ToolCall stepRequest = stepRequest(request, step, args);
                final ToolResult result;
                try {
                    result = step.toolImpl().run(stepRequest, context);
                } catch (final WorkspaceException e) {
                    throw new WorkspaceException("Step " + (i + 1) + " (" + step.tool() + ") failed: "
                                                 + e.getMessage());
                }
                if (last) {
                    return ToolResult.text(log.append(result.text()).toString());
                }
                // A file of the run's own is deleted at the end: the log says where it went, not its name (a step
                // file the log named would be gone when the agent read it).
                String said = result.text().lines().findFirst().orElse("");
                if (!intermediate.isEmpty() && intermediate.getLast().path().equals(previous)) {
                    said = said.replace(previous, "step " + (i + 2) + "'s input");
                }
                log.append("Step ").append(i + 1).append(" (").append(step.tool()).append("): ").append(said)
                        .append('\n');
            }
            return ToolResult.text(log.toString().strip());
        } finally {
            for (final WorkspacePath path : intermediate) {
                if (workspace.find(path).isPresent()) {
                    workspace.delete(path);
                }
            }
        }
    }

    private static ToolCall stepRequest(final ToolCall request,
                                                    final Step step,
                                                    final Map<String, Object> args) {
        return new ToolCall(request.id(), step.tool(), JsonUtil.writeValueAsString(args, false));
    }

    private List<Step> steps(final ToolCall request) {
        final Map<?, ?> args;
        try {
            args = JsonUtil.readValue(request.arguments(), Map.class);
        } catch (final RuntimeException e) {
            throw new WorkspaceException("The arguments are not valid JSON.");
        }
        if (args == null || !(args.get(STEPS_ARG) instanceof final List<?> list) || list.isEmpty()) {
            throw new WorkspaceException("Give the steps, as a list of {\"tool\": ..., \"args\": {...}}.");
        }
        if (list.size() > MAX_STEPS) {
            throw new WorkspaceException("A pipeline may have at most " + MAX_STEPS + " steps.");
        }
        final List<Step> steps = new ArrayList<>();
        for (final Object item : list) {
            if (!(item instanceof final Map<?, ?> map) || !(map.get("args") instanceof final Map<?, ?> stepArgs)) {
                throw new WorkspaceException("Each step must be {\"tool\": ..., \"args\": {...}}.");
            }
            final String tool = String.valueOf(map.get("tool"));
            final AbstractWorkspaceTool toolImpl = tools.get(tool);
            if (toolImpl == null) {
                throw new WorkspaceException("'" + tool + "' cannot be a pipeline step. Use grep, jq, xpath, "
                                             + "table, fetch_events, search_events or current_results.");
            }
            final Map<String, Object> copy = new LinkedHashMap<>();
            stepArgs.forEach((key, value) -> copy.put(String.valueOf(key), value));
            steps.add(new Step(tool, toolImpl, copy));
        }
        return steps;
    }

    private static String extension(final Step step) {
        return switch (ToolName.of(step.tool()).orElse(null)) {
            case TABLE, SEARCH_EVENTS -> ".csv";
            case FETCH_EVENTS -> ".xml";
            case JQ -> ".jsonl";
            case null, default -> ".txt";
        };
    }

    private record Step(String tool, AbstractWorkspaceTool toolImpl, Map<String, Object> args) {

    }
}
