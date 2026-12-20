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

import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.FormPlaceholders;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiToolCategory;
import stroom.annotation.shared.AddAnnotationTable;
import stroom.annotation.shared.AddTag;
import stroom.annotation.shared.Annotation;
import stroom.annotation.shared.AnnotationEntry;
import stroom.annotation.shared.AnnotationEntryType;
import stroom.annotation.shared.AnnotationTag;
import stroom.annotation.shared.AnnotationTagType;
import stroom.annotation.shared.ChangeAssignedTo;
import stroom.annotation.shared.ChangeComment;
import stroom.annotation.shared.ChangeDescription;
import stroom.annotation.shared.ChangeSubject;
import stroom.annotation.shared.ChangeTitle;
import stroom.annotation.shared.CreateAnnotationRequest;
import stroom.annotation.shared.EventId;
import stroom.annotation.shared.LinkEvents;
import stroom.annotation.shared.RemoveTag;
import stroom.annotation.shared.SetTag;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.NullSafe;
import stroom.util.shared.UserRef;

import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/// `propose_annotation` - adds evidence to a case (an annotation, Stroom's case system), new or existing, under the
/// user's approval: a table the chat has (whole, or rows and columns picked as `table` picks them) as a table entry,
/// its events linked (those already linked skipped and counted), a comment, edits to the user's own comments, and
/// changes to the title, subject, status, assignee, description or tags. Several changes go in one proposal.
///
/// The change is summarised first, then put to the user in a short form bound to that summary by its digest
/// ([Consent#reviewId]): Approve, Discard (declining), or changes typed in the form for the agent to revise from, the
/// summary then shown again with a fresh form. In Stroom AI's chat the summary is shown in the chat and the form asked
/// in the same call, whether or not it is called with confirm; elsewhere the first call gives it back (`needs_showing`)
/// and the call with confirm asks the form, a summary shown long ago shown again before it. Nothing is written without
/// the approval, which is only ever given in a form: a client that can't show forms changes nothing ([FormsRequired]),
/// as for every other change in Stroom.
///
/// Stroom's own checks apply (the Annotations permission, Edit on the annotation changed), refused with Stroom's
/// reason; and two rules stricter than Stroom's: another user's comment is never changed, and no entry is deleted.
class ProposeAnnotationTool extends AbstractBuiltInTool {

    static final String ANNOTATION_ARG = "annotation";
    static final String TITLE_ARG = "title";
    static final String SUBJECT_ARG = "subject";
    static final String STATUS_ARG = "status";
    static final String ASSIGNEE_ARG = "assignee";
    static final String DESCRIPTION_ARG = "description";
    static final String ROWS_ARG = "rows";
    static final String COMMENT_ARG = "comment";
    static final String EDIT_COMMENTS_ARG = "edit_comments";
    static final String ADD_TAGS_ARG = "add_tags";
    static final String REMOVE_TAGS_ARG = "remove_tags";
    static final String CONFIRM_ARG = "confirm";
    // The confirming call, as a table's hint says it.
    private static final String CONFIRM_SAID = ToolName.PROPOSE_ANNOTATION.id() + " (the same arguments, " + CONFIRM_ARG
            + "=true)";
    static final String ANSWERED_ARG = "answered";
    /// The form's field the user approves in, or types their changes in.
    static final String CHANGES = "changes";
    /// The answer that approves.
    static final String APPROVE = "Approve";

    static final String NEEDS_SHOWING = "needs_showing";
    static final String CHANGES_ASKED = "changes_asked";
    static final String DONE = "done";

    private final AnnotationAccess access;
    private final Consent consent;
    private final AnnotationProposals proposals;

    /// @param access    Stroom's annotations, as the user.
    /// @param consent   Asks the user to approve.
    /// @param proposals The proposals shown to the user in each session.
    @Inject
    ProposeAnnotationTool(final AnnotationAccess access,
                          final Consent consent,
                          final AnnotationProposals proposals) {
        super(ToolName.PROPOSE_ANNOTATION);
        this.access = access;
        this.consent = consent;
        this.proposals = proposals;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CONTENT;
    }

    @Override
    public boolean isReadOnly() {
        // It writes to an annotation, once the user approves.
        return false;
    }

    @Override
    public boolean isDestructive() {
        // Every change adds an entry: Stroom keeps the old value of whatever is changed, and nothing is deleted.
        return false;
    }

    @Override
    public boolean confirmsItself() {
        // The user approves the change in a form before anything is written.
        return true;
    }

    @Override
    public boolean isUsable() {
        try {
            access.checkCanUse();
            return true;
        } catch (final ToolRefusal e) {
            return false;
        }
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .requires(AppPermission.ANNOTATIONS)
                .checksDocuments(DocumentPermission.EDIT)
                .note("An existing annotation is changed as the user, who needs Edit on it; only their own comments "
                      + "are edited, and nothing is deleted.")
                .build();
    }

    @Override
    public ToolDefinition definition() {
        final ObjectSchema rows = ObjectSchema.builder()
                .description("A table the chat has, added as a table entry (its columns as the table names them), "
                             + "its rows' events linked (StreamId and EventId columns, or a findings evidence "
                             + "list). At most 500 rows and 50 columns.")
                .addStringProperty("path", "The table in the workspace, e.g. a skill-findings.csv or a query's "
                                           + "results.")
                .addProperty("where", ArraySchema.builder()
                        .items(ObjectSchema.builder()
                                .addStringProperty("column", "The column.")
                                .addStringProperty("op", "As table's where: =, !=, <, >, contains, in, ...")
                                .addStringProperty("value", "The value.")
                                .required("column", "op")
                                .build())
                        .description("Conditions every row must meet, as table takes them.")
                        .build())
                .addProperty("select", stringArraySchema("The columns, in order (default all)."))
                .addIntegerProperty("limit", "The most rows.")
                .required("path")
                .build();
        final ObjectSchema edit = ObjectSchema.builder()
                .addIntegerProperty("entry", "The comment's entry, from read_annotation.")
                .addStringProperty("text", "Its new text.")
                .required("entry", "text")
                .build();
        return ToolDefinition.builder(toolName())
                .description("Add evidence to a case (a Stroom annotation), new or existing (find it first with "
                             + "read_annotation): rows of a table the chat has, their events linked, a comment, "
                             + "edits to the user's own comments, and changes to its fields, in one proposal. "
                             + "Called first, it gives back a summary for the user; called again with confirm=true, "
                             + "the user approves it in a short form (Stroom AI's chat shows the summary and asks at "
                             + "once), or types changes: revise and call again. "
                             + "Nothing is written without their approval. Never deletes.")
                .parameters(ObjectSchema.builder()
                        .addIntegerProperty(ANNOTATION_ARG, "An existing annotation's id; omit for a new one.")
                        .addStringProperty(TITLE_ARG, "A new annotation's title (required for one), or a new title.")
                        .addStringProperty(SUBJECT_ARG, "Its subject, or a new subject.")
                        .addStringProperty(STATUS_ARG, "Its status, or a new status: one of Stroom's.")
                        .addStringProperty(ASSIGNEE_ARG, "Who it is assigned to: a user's or group's name.")
                        .addStringProperty(DESCRIPTION_ARG, "Its description, or a new description.")
                        .addProperty(ROWS_ARG, rows)
                        .addStringProperty(COMMENT_ARG, "A comment to add, as the user asked or drafted from what "
                                                        + "the chat has, citing what it rests on.")
                        .addProperty(EDIT_COMMENTS_ARG, ArraySchema.builder().items(edit)
                                .description("The user's own comments to edit.").build())
                        .addProperty(ADD_TAGS_ARG, stringArraySchema("Labels or collections to add it to."))
                        .addProperty(REMOVE_TAGS_ARG, stringArraySchema("Labels or collections to take it out of."))
                        .addBooleanProperty(CONFIRM_ARG, "True once the summary (from the call without it) is shown: "
                                                         + "the user approves in a short form.")
                        .addBooleanProperty(ANSWERED_ARG, "True when what the user typed in the form was a question "
                                                          + "answered in the chat: the same proposal is put to them "
                                                          + "again.")
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        try {
            return JsonResults.of(propose(call, context));
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        } catch (final WorkspaceException e) {
            return JsonResults.refused(e.getMessage());
        }
    }

    private Map<String, Object> propose(final ToolCall call, final ToolCallContext context) {
        // When the call started, before its own work: a summary shown within SHOWN_FRESH_MS of it is in view.
        final long startedMs = proposals.now();
        access.checkCanUse();
        final AnnotationTimes times = AnnotationTimes.of(access.preferences(), context.localZoneId());
        final AnnotationProposal proposal = proposal(call, context, times);
        final String shown = proposal.summary(times);
        final String binding = proposal.binding(shown);
        final String digest = Consent.reviewId(binding);
        final Optional<String> changes = proposals.changes(context.session(), digest);
        if (changes.isPresent()) {
            if (!isTrue(argsMap(call).get(ANSWERED_ARG))) {
                throw new ToolRefusal("The user typed in this proposal's form: \"" + changes.get() + "\". Nothing "
                                      + "was written. Revise the proposal as they ask and call "
                                      + ToolName.PROPOSE_ANNOTATION.id() + " again "
                                      + "(the summary is shown again); if it was a question, answer it in the chat, "
                                      + "then call again with " + ANSWERED_ARG + "=true.");
            }
            if (proposals.notAnswered(context, digest)) {
                // Nothing written to the user since they typed in the form, as for the catalogue's sets.
                throw new ToolRefusal("The user typed in this proposal's form: \"" + changes.get() + "\", and "
                                      + "nothing has been said to them since. Answer their question in the chat "
                                      + "first, then call " + ToolName.PROPOSE_ANNOTATION.id() + " again with "
                                      + ANSWERED_ARG + "=true.");
            }
            proposals.forget(context.session(), digest);
        }
        // Stroom AI's chat shows the summary itself, right above its form, both in this call: otherwise the agent,
        // given a table to show, may end its turn before its form.
        final boolean inChat = context.userQuestions().canShow();
        if (!inChat && !isTrue(argsMap(call).get(CONFIRM_ARG))) {
            final Map<String, Object> result = showing(context, shown, "");
            proposals.shown(context, digest);
            return result;
        }
        if (!context.userQuestions().canAsk()) {
            // Approved only in a form, never by an id the model passes back (it could approve its own call): a
            // client that can't show forms, or a chat the user is away from, changes nothing.
            throw new ToolRefusal(FormsRequired.cannotAsk(context.session(), ToolName.PROPOSE_ANNOTATION.id(),
                    proposal.what()));
        }
        if (inChat) {
            // The form's details under the summary, one message.
            ShownAgain.shownInChat(call, context.formTitled("Annotation"), consent.withDetails(call, context, shown,
                    approval(proposal, binding)));
        } else if (!proposals.freshlyShown(context, digest, call.id(), startedMs)) {
            // Shown long ago, or not this one: shown again right before its form, marked as shown as late as can be.
            final String why = proposals.whyShownAgain(context, digest, call.id(), startedMs, CONFIRM_SAID)
                    .orElse("The summary is shown again, as the one the form would ask about isn't in view. ");
            // The form's details shown with the summary: the call made again asks the form at once (one stop).
            final Map<String, Object> result = showing(context, consent.withDetails(call, context, shown,
                    approval(proposal, binding)), why);
            proposals.shown(context, digest);
            return result;
        }
        proposals.asked(context.session(), digest, call.id());
        final Consent.Request request = approval(proposal, binding);
        try {
            consent.require(call, context.formTitled("Annotation"), request);
        } catch (final Consent.SentInstead e) {
            throw new ToolRefusal("The user sent a message instead of answering the form"
                                  + (NullSafe.isBlankString(e.sent())
                    ? ""
                    : ": \"" + e.sent().strip() + "\"") + ". Nothing was written. Read it first: revise the "
                                  + "proposal as they ask, or answer their question, then call "
                                  + ToolName.PROPOSE_ANNOTATION.id() + " again. "
                                  + "Only the form approves.");
        } catch (final ToolRefusal e) {
            if (Consent.notAgreed(request.summary(), ToolName.PROPOSE_ANNOTATION.id(), false).equals(e.getMessage())) {
                proposals.forget(context.session(), digest);
                throw new ToolRefusal("The user discarded it: nothing was written to " + proposal.named() + ".");
            }
            throw e;
        }
        final Consent.Change typed = consent.changes(context).get(CHANGES);
        if (typed != null && NullSafe.isNonBlankString(typed.theirs())
            && !APPROVE.equalsIgnoreCase(typed.theirs().strip())) {
            proposals.changesAsked(context, digest, typed.theirs().strip());
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("status", CHANGES_ASKED);
            result.put(CHANGES, typed.theirs().strip());
            result.put("hint", "The user typed this in the form instead of approving: nothing was written. Revise "
                               + "the proposal as they ask and call " + ToolName.PROPOSE_ANNOTATION.id()
                               + " again: the summary is shown again "
                               + "with a fresh form. If it is a question, answer it in the chat, then call again "
                               + "with " + ANSWERED_ARG + "=true.");
            return result;
        }
        proposals.forget(context.session(), digest);
        return written(proposal, times);
    }

    private static Map<String, Object> showing(final ToolCallContext context, final String shown, final String why) {
        final String form = "call " + ToolName.PROPOSE_ANNOTATION.id() + " again with the same arguments and "
                + CONFIRM_ARG + "=true: a short "
                            + "form asks the user to approve it, discard it or type changes.";
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", NEEDS_SHOWING);
        result.put("table", shown);
        // In Stroom AI's chat only while the user is away from it (no form can be asked then).
        result.put("hint", context.session() != null && context.session().isChat()
                ? why + "The chat shows the user this summary itself, as it is: don't repeat or restyle it. Then "
                  + form
                : why + "Show the user this summary in your reply, as it is, whole, then, in the same turn and without "
                  + "waiting for a reply (the form is what asks the user), " + form);
        return result;
    }

    // The form approving the proposal, bound to its summary as shown.
    private static Consent.Request approval(final AnnotationProposal proposal, final String binding) {
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("what is written", "the rows, events and text summarised in the chat, as they are");
        return Consent.Request.approval(ToolName.PROPOSE_ANNOTATION.id(), proposal.formLine(), details)
                // Approve a button, the user's changes typed under it; declining discards.
                .withSuggested(CHANGES, "Your answer", APPROVE)
                .withPlaceholder(CHANGES, FormPlaceholders.of(null, "your changes"))
                .boundTo(binding)
                // Only a pointer to the summary: left out under it.
                .withShownByTable("what is written");
    }

    // The proposal the call makes, checked: everything it names found, the user allowed to make it.
    private AnnotationProposal proposal(final ToolCall call,
                                        final ToolCallContext context,
                                        final AnnotationTimes times) {
        final Map<?, ?> args = argsMap(call);
        final Integer id = intArg(call, ANNOTATION_ARG);
        if (args.get(ANNOTATION_ARG) != null && id == null) {
            throw new ToolRefusal(ANNOTATION_ARG + " takes an annotation's id, a whole number (read_annotation "
                                  + "finds it).");
        }
        final Annotation existing = id == null
                ? null
                : access.get(id);
        if (existing != null && !access.canEdit(existing)) {
            throw new ToolRefusal("You do not have permission to edit annotation #" + existing.getId() + " '"
                                  + existing.getName() + "' (Edit on it), so nothing can be added to it.");
        }
        final String title = text(call, TITLE_ARG);
        if (existing == null && title == null) {
            throw new ToolRefusal("Give a new annotation's " + TITLE_ARG + ", or the id of an existing one as "
                                  + ANNOTATION_ARG + ".");
        }
        final String statusName = text(call, STATUS_ARG);
        final AnnotationTag status = statusName == null
                ? null
                : access.tag(AnnotationTagType.STATUS, statusName);
        final String assigneeName = text(call, ASSIGNEE_ARG);
        final UserRef assignee = assigneeName == null
                ? null
                : access.assignee(assigneeName);
        final AnnotationRows.Picked rows = rows(args.get(ROWS_ARG), context, times);
        final List<EventId> toLink = new ArrayList<>();
        int alreadyLinked = 0;
        if (rows != null) {
            final Set<EventId> linked = existing == null
                    ? Set.of()
                    : new HashSet<>(access.linkedEvents(existing));
            for (final EventId event : rows.events()) {
                if (linked.contains(event)) {
                    alreadyLinked++;
                } else {
                    toLink.add(event);
                }
            }
        }
        final String comment = NullSafe.get(text(call, COMMENT_ARG), times::inText);
        final List<AnnotationProposal.CommentEdit> edits = edits(args.get(EDIT_COMMENTS_ARG), existing, times);
        final AnnotationProposal proposal = new AnnotationProposal(existing,
                title,
                text(call, SUBJECT_ARG),
                status,
                assignee,
                text(call, DESCRIPTION_ARG),
                tags(call, ADD_TAGS_ARG),
                tags(call, REMOVE_TAGS_ARG),
                rows,
                toLink,
                alreadyLinked,
                comment,
                edits);
        if (proposal.isEmpty()) {
            throw new ToolRefusal("Nothing to add to or change in annotation #" + existing.getId() + ": give "
                                  + ROWS_ARG + ", " + COMMENT_ARG + ", " + EDIT_COMMENTS_ARG + " or a field to "
                                  + "change.");
        }
        if (existing == null && (!proposal.edits().isEmpty() || !proposal.removeTags().isEmpty())) {
            throw new ToolRefusal("A new annotation has no comments to edit, nor tags to take it out of.");
        }
        return proposal;
    }

    private static AnnotationRows.Picked rows(final Object given,
                                              final ToolCallContext context,
                                              final AnnotationTimes times) {
        if (given == null) {
            return null;
        }
        if (!(given instanceof final Map<?, ?> rows) || !(rows.get("path") instanceof final String path)
            || path.isBlank()) {
            throw new ToolRefusal(ROWS_ARG + " takes {\"path\": <a table in the workspace>, \"where\": [...], "
                                  + "\"select\": [...], \"limit\": n}.");
        }
        final SessionWorkspace workspace = context.workspace()
                .orElseThrow(() -> new ToolRefusal("This session has no workspace, so it has no tables to add."));
        final List<String> select = rows.get("select") instanceof final List<?> list
                ? list.stream().map(String::valueOf).toList()
                : NullSafe.isNonBlankString(NullSafe.get(rows.get("select"), String::valueOf))
                        ? List.of(String.valueOf(rows.get("select")).split("\\s*,\\s*"))
                        : List.of();
        final Integer limit = rows.get("limit") instanceof final Number number
                ? number.intValue()
                : null;
        return AnnotationRows.pick(workspace, WorkspacePath.parse(path.strip()), rows.get("where"), select, limit,
                times);
    }

    // The edits of comments asked for: each the user's own comment on the annotation, never another user's.
    private List<AnnotationProposal.CommentEdit> edits(final Object given,
                                                       final Annotation existing,
                                                       final AnnotationTimes times) {
        if (given == null) {
            return List.of();
        }
        if (!(given instanceof final List<?> list)) {
            throw new ToolRefusal(EDIT_COMMENTS_ARG + " takes a list of {\"entry\": <id>, \"text\": <new text>}.");
        }
        if (existing == null) {
            throw new ToolRefusal("A new annotation has no comments to edit.");
        }
        final List<AnnotationEntry> entries = access.entries(existing);
        final UserRef me = access.currentUser();
        final List<AnnotationProposal.CommentEdit> edits = new ArrayList<>();
        for (final Object item : list) {
            if (!(item instanceof final Map<?, ?> edit) || !(edit.get("entry") instanceof final Number entryId)
                || !(edit.get("text") instanceof final String text) || text.isBlank()) {
                throw new ToolRefusal(EDIT_COMMENTS_ARG + " takes a list of {\"entry\": <id>, \"text\": <new "
                                      + "text>}.");
            }
            final AnnotationEntry entry = entries.stream()
                    .filter(found -> Objects.equals(found.getId(), entryId.longValue()))
                    .findFirst()
                    .orElseThrow(() -> new ToolRefusal("Annotation #" + existing.getId() + " has no entry "
                                                       + entryId + "."));
            if (entry.getEntryType() != AnnotationEntryType.COMMENT) {
                throw new ToolRefusal("Entry " + entryId + " of annotation #" + existing.getId() + " isn't a comment "
                                      + "(it is " + entry.getEntryType().getDisplayValue() + "): only comments are "
                                      + "edited.");
            }
            if (!isMine(entry, me)) {
                throw new ToolRefusal("Entry " + entryId + " is a comment by "
                                      + NullSafe.get(entry.getEntryUser(), UserRef::toDisplayString)
                                      + ", not by you: another user's comment is never changed. Add a comment that "
                                      + "corrects it instead.");
            }
            edits.add(new AnnotationProposal.CommentEdit(entry.getId(),
                    NullSafe.get(entry.getEntryValue(), value -> value.asUiValue()), times.inText(text.strip())));
        }
        return edits;
    }

    /// @param entry An annotation's entry.
    /// @param user  The current user.
    /// @return True if the user made the entry.
    static boolean isMine(final AnnotationEntry entry, final UserRef user) {
        return entry.getEntryUser() != null && user != null
               && Objects.equals(entry.getEntryUser().getUuid(), user.getUuid());
    }

    // The labels and collections named, each found among Stroom's.
    private List<AnnotationTag> tags(final ToolCall call, final String name) {
        final List<String> names = stringListArg(call, name);
        if (names.isEmpty()) {
            return List.of();
        }
        final List<AnnotationTag> known = new ArrayList<>(access.tags(AnnotationTagType.LABEL));
        known.addAll(access.tags(AnnotationTagType.COLLECTION));
        final List<AnnotationTag> tags = new ArrayList<>();
        for (final String wanted : names) {
            final List<AnnotationTag> matching = known.stream()
                    .filter(tag -> tag.getName().equalsIgnoreCase(wanted.strip()))
                    .toList();
            if (matching.isEmpty()) {
                throw new ToolRefusal("There is no annotation label or collection '" + wanted + "'"
                                      + (known.isEmpty()
                        ? "."
                        : "; there are: " + String.join(", ", known.stream().map(AnnotationTag::getName)
                                .distinct().toList()) + "."));
            }
            if (matching.size() > 1) {
                throw new ToolRefusal("'" + wanted + "' is both a label and a collection: Stroom's tags can't be "
                                      + "told apart by name here.");
            }
            tags.add(matching.getFirst());
        }
        return tags;
    }

    // The change written, as the user approved it.
    private Map<String, Object> written(final AnnotationProposal proposal, final AnnotationTimes times) {
        final List<String> done = new ArrayList<>();
        final Annotation annotation;
        try {
            if (proposal.existing() == null) {
                annotation = access.create(new CreateAnnotationRequest(proposal.title(), proposal.subject(),
                        NullSafe.get(proposal.status(), AnnotationTag::getName), proposal.assignee(), null,
                        NullSafe.get(proposal.rows(), AnnotationRows.Picked::table), proposal.toLink(), null));
                done.add("created annotation #" + annotation.getId());
                if (proposal.description() != null) {
                    access.change(annotation, new ChangeDescription(proposal.description()));
                }
            } else {
                annotation = proposal.existing();
                if (proposal.rows() != null) {
                    access.change(annotation, new AddAnnotationTable(proposal.rows().table()));
                    done.add("added " + proposal.rows().rows().size() + " row(s)");
                }
                if (!proposal.toLink().isEmpty()) {
                    access.change(annotation, new LinkEvents(proposal.toLink()));
                    done.add("linked events");
                }
                fields(annotation, proposal, done);
            }
            if (proposal.comment() != null) {
                access.change(annotation, new ChangeComment(proposal.comment()));
                done.add("added the comment");
            }
            for (final AnnotationProposal.CommentEdit edit : proposal.edits()) {
                access.changeComment(annotation, edit.entry(), edit.text());
                done.add("edited comment " + edit.entry());
            }
            for (final AnnotationTag tag : proposal.addTags()) {
                access.change(annotation, new AddTag(tag));
            }
            for (final AnnotationTag tag : proposal.removeTags()) {
                access.change(annotation, new RemoveTag(tag));
            }
        } catch (final ToolRefusal e) {
            throw new ToolRefusal(e.getMessage() + (done.isEmpty()
                    ? " Nothing was written."
                    : " Written before that: " + String.join(", ", done) + "."));
        }
        final Set<EventId> linkedNow = new HashSet<>(access.linkedEvents(annotation));
        final long newlyLinked = proposal.toLink().stream().filter(linkedNow::contains).count();
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", DONE);
        final Map<String, Object> written = new LinkedHashMap<>();
        written.put("id", annotation.getId());
        written.put("title", proposal.existing() == null
                ? proposal.title()
                : NullSafe.nonBlankStringElse(proposal.title(), annotation.getName()));
        written.put("new", proposal.existing() == null);
        result.put("annotation", written);
        if (proposal.rows() != null) {
            result.put("rows_added", proposal.rows().rows().size());
        }
        result.put("events_linked", (int) newlyLinked);
        if (proposal.alreadyLinked() > 0) {
            result.put("events_already_linked", proposal.alreadyLinked());
        }
        if (newlyLinked < proposal.toLink().size()) {
            // Stroom links an event only where its stream is known.
            result.put("events_not_linked", proposal.toLink().size() - (int) newlyLinked);
        }
        result.put("comment_added", proposal.comment() != null);
        result.put("comments_edited", proposal.edits().size());
        result.put("hint", "Written as the user approved. Tell them in a line what was added to annotation #"
                           + annotation.getId() + (newlyLinked < proposal.toLink().size()
                ? ", and that " + (proposal.toLink().size() - newlyLinked) + " event(s) weren't linked: Stroom "
                  + "links an event only from a stream it holds"
                : "") + ". " + times.said());
        return result;
    }

    // An existing annotation's fields changed, each by Stroom's own change for it.
    private void fields(final Annotation annotation, final AnnotationProposal proposal, final List<String> done) {
        if (proposal.title() != null) {
            access.change(annotation, new ChangeTitle(proposal.title()));
            done.add("changed the title");
        }
        if (proposal.subject() != null) {
            access.change(annotation, new ChangeSubject(proposal.subject()));
            done.add("changed the subject");
        }
        if (proposal.status() != null) {
            access.change(annotation, new SetTag(proposal.status()));
            done.add("changed the status");
        }
        if (proposal.assignee() != null) {
            access.change(annotation, new ChangeAssignedTo(proposal.assignee()));
            done.add("changed the assignee");
        }
        if (proposal.description() != null) {
            access.change(annotation, new ChangeDescription(proposal.description()));
            done.add("changed the description");
        }
    }

    private String text(final ToolCall call, final String name) {
        return stringArg(call, name);
    }

    private static boolean isTrue(final Object value) {
        return Boolean.TRUE.equals(value) || "true".equalsIgnoreCase(String.valueOf(value).strip());
    }
}
