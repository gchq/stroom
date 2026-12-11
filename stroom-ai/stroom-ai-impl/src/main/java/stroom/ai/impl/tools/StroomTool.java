/*
 * Copyright 2016-2026 Crown Copyright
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

import stroom.ai.shared.AiToolCategory;

import java.time.Duration;

/// One of Stroom's own tools, as any agent may call it: the "Ask Stroom AI" chat, and clients over MCP.
/// It is Stroom's own contract, with nothing of langchain4j or of the chat in it: [LangChain4jTools] adapts it for
/// the chat's model, and each call is given a [ToolCallContext] with the session it is made in.
///
/// Add a new tool by implementing this interface and binding it in [BuiltInToolsModule]; [BuiltInTools] picks it
/// up automatically.
public interface StroomTool {

    /// @return The tool's name, description and input schema, as advertised to the model.
    ToolDefinition definition();

    /// @return What the tool is for, as tool policies grant it (see [AiToolCategory]).
    AiToolCategory category();

    /// Runs the tool.
    ///
    /// @param call    The call, including its JSON [ToolCall#arguments()].
    /// @param context The session the call is made in, and what the tool may use of it.
    /// @return The result to give the caller: its text, and any files and user actions that go with it. Return a
    /// plain explanatory text result on bad input rather than throwing - it is given to the model, which can
    /// correct itself.
    ToolResult execute(ToolCall call, ToolCallContext context);

    /// Whether the tool only reads or works things out. It maps to MCP's `readOnlyHint` tool annotation.
    ///
    /// @return True if the tool only reads or works things out, and cannot change anything. Only read-only tools
    /// may be used while the user is away (an unattended run). Defaults to true; override for any tool that
    /// changes something.
    default boolean isReadOnly() {
        return true;
    }

    /// Whether one call of the tool only reads, for a tool with some commands that change something and some that
    /// don't (e.g. memory's `read` and `write`). While the user is away, only calls that only read run.
    ///
    /// @param call The call, with its arguments.
    /// @return True if this call cannot change anything. Defaults to [#isReadOnly()].
    default boolean isReadOnly(final ToolCall call) {
        return isReadOnly();
    }

    /// Whether some calls of the tool only read, so a read-only tool policy still offers it, and refuses only the
    /// calls that change something.
    ///
    /// @return True if the tool, or some of its calls, cannot change anything. Defaults to [#isReadOnly()];
    /// override with true for a tool that overrides [#isReadOnly(ToolCall)].
    default boolean hasReadOnlyCalls() {
        return isReadOnly();
    }

    /// Whether a call of the tool that changes something may overwrite or delete what is already there, rather than
    /// only add to it. It maps to MCP's `destructiveHint` tool annotation, which clients use to decide how strongly
    /// to warn before a call; it is not used for a tool that only reads.
    ///
    /// @return True if a call that changes something may overwrite or delete. Defaults to true for any tool that
    /// can change something, including one with some calls that only read (e.g. build_translation_xslt saves over
    /// an XSLT by its uuid); override with false only for a tool whose every change adds something new.
    default boolean isDestructive() {
        return !isReadOnly();
    }

    /// Whether the tool's output could hold instructions planted by someone else. It maps to MCP's
    /// `openWorldHint` tool annotation.
    ///
    /// @return True if what the tool returns could hold instructions planted by someone other than the user (e.g.
    /// tool output, workspace files or Stroom data). Once a run has used such a tool, or the chat holds such a
    /// tool's result from an earlier run, changes it makes that outlive the chat need the user's approval; the
    /// results of a tool that returns false don't count. Defaults to true; override with false only for tools whose
    /// output holds nothing but Stroom's own fixed text, what the model gave the tool or the user's own answers
    /// (e.g. the time, or the chat's task list). A tool that names a document as Stroom holds it, or quotes data or
    /// errors from data, returns true.
    default boolean readsUntrustedContent() {
        return true;
    }

    /// Whether a call of the tool is heavy enough (e.g. a search) to take one of the user's run slots when it is
    /// made over MCP, as a chat run does, so outside clients can't run more at once than the chat may.
    ///
    /// @return True if a call takes a run slot. Defaults to false.
    default boolean usesRunSlot() {
        return false;
    }

    /// How long one call of the tool may take over MCP, given the session's limit for a call (the longer of its tool
    /// and query time limits). A limit of zero is none, and stays none.
    ///
    /// @param sessionLimit The session's limit for a call.
    /// @return The tool's limit for a call. Defaults to the session's; override for a tool that needs longer (e.g.
    /// one that waits on processing).
    default Duration callTimeLimit(final Duration sessionLimit) {
        return sessionLimit;
    }

    /// Whether the tool only makes sense in the "Ask Stroom AI" chat, e.g. as it works on the tab the user
    /// attached, the chat's history or its task list. Stroom's MCP endpoint never offers such a tool, whatever the
    /// user's tool policies say.
    ///
    /// @return True if the tool is only for the chat. Defaults to false.
    default boolean isChatOnly() {
        return false;
    }

    /// Whether the "Ask Stroom AI" chat offers the tool to the current user: false when they have nothing to use it
    /// on, so its definition isn't sent with every request for nothing (e.g. sequence_query for a user who can use no
    /// data source). It is asked as the user when a chat's run starts, and a true answer is kept for the rest of
    /// the chat ([BuiltInTools#isUsableInChat]), so it must be cheap: a look at documents and permissions, never a
    /// call to another system. Stroom's MCP endpoint offers the tool whatever it says, as the endpoint's server
    /// instructions are the same for every user.
    ///
    /// @return True if the user has something to use the tool on. Defaults to true.
    default boolean isUsable() {
        return true;
    }

    /// Whether the tool asks the user itself before every change it makes, with a form that says what it will do
    /// and lets them change it (see the build layer's `Consent`). Over MCP such a call isn't also approved as a
    /// whole first, so the user is asked once; in the chat, such a call isn't put on an approval card after the chat
    /// has read untrusted content either (see [#changesNeedApprovalAfterUntrustedContent()]).
    ///
    /// @return True if every change the tool makes is confirmed by the tool itself. Defaults to false.
    default boolean confirmsItself() {
        return false;
    }

    /// Whether a call of the tool can ask the user's consent in a form (the build layer's `Consent`), so its
    /// definition offers `shown_id` ([UserQuestions#SHOWN_ARG]): what a consent asks for once what it shows has been
    /// shown in the chat first. Seen in the Haiku eval (2026-12-12): a refusal asked for the call again with
    /// `shown_id`, which no schema listed, and the model made the call seven times without it.
    ///
    /// @return True if a call may ask the user's consent. Defaults to [#confirmsItself()].
    default boolean asksConsent() {
        return confirmsItself();
    }

    /// @return The definition a model or client is offered: [#definition()], with `shown_id` where the tool asks
    /// the user's consent ([#asksConsent()]).
    default ToolDefinition offeredDefinition() {
        return asksConsent()
                ? definition().withShownId()
                : definition();
    }

    /// Whether, in the "Ask Stroom AI" chat, a call of the tool that changes something (see
    /// [#isReadOnly(ToolCall)]) and that the tool doesn't confirm itself (see [#confirmsItself()]) needs the
    /// user's approval on an approval card once the chat has read untrusted content (see
    /// [#readsUntrustedContent()]), as that content could hold instructions planted to misuse the tool.
    ///
    /// @return False for a tool whose changes stay in the chat (e.g. its workspace files), or that asks the user
    /// itself about a change that outlives the chat in that case (memory). Defaults to true.
    default boolean changesNeedApprovalAfterUntrustedContent() {
        return true;
    }

    /// Whether the tool can only change what is in a build's folder (the build layer's `WriteGuard`): nothing
    /// outside it changes until `promote_build`, which asks the user itself. Such a call isn't approved as a whole
    /// first, over MCP or (once the chat has read untrusted content) on an approval card in the chat, as nothing it
    /// was told by what was read can make it change anything else.
    ///
    /// @return True if every change the tool makes stays in a build. Defaults to false.
    default boolean changesOnlyItsBuild() {
        return false;
    }

    /// @return True if the tool limits how much it returns itself (e.g. a page of a file), so its result is never
    /// saved to the workspace in place of being returned, which would only make another file to read.
    default boolean boundsItsOutput() {
        return false;
    }

    /// The permissions the tool needs, as metadata about it (e.g. for an MCP endpoint to say which tools a user
    /// can make use of). It is not shown to the model and enforces nothing: the tool makes its own checks when it
    /// is called, and is offered whatever the user's permissions.
    ///
    /// @return The app permissions the tool requires or that unlock parts of its output, and the document
    /// permissions it checks on what it reads. Defaults to [ToolPermissions#NONE]; override for any tool that
    /// checks a permission.
    default ToolPermissions permissions() {
        return ToolPermissions.NONE;
    }
}
