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

import stroom.ai.api.ElasticIndexTemplates;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.indexing.IndexTemplates;
import stroom.ai.impl.tools.indexing.IndexTemplates.NamedTemplate;
import stroom.ai.impl.tools.indexing.TemplateMappings;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.docref.DocRef;
import stroom.pipeline.shared.PipelineDoc;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Supplier;

/// How an index template is agreed with the user, for propose_index_template and check_index_template: shown right
/// above a short form that confirms it, in one call where forms can be asked (without forms, a needs_review round),
/// then kept with the pipeline (its description) as the
/// agreed one, which create_processor_filter asks the user to confirm is committed to the cluster. Nothing is written
/// to Elasticsearch: the user's cluster admin commits the template.
class TemplateReviews {

    // What Elasticsearch adds to an index template it returns.
    private static final Set<String> ADDED_BY_ELASTICSEARCH = Set.of("created_date_millis", "modified_date_millis");

    /// The answer to whether the template is committed that has the tool read the cluster.
    static final String COMMITTED = "Committed, check it";
    /// The answer to whether the template is committed that waits for the user to say it is.
    static final String NOT_YET = "Not yet";
    /// The answer that has the tool read the cluster again, where the template wasn't on it when last read.
    static final String CHECK_AGAIN = "Check again";
    /// The answer, while the template isn't agreed yet, that agrees it and waits for the user to say it is committed.
    static final String APPROVE_NOT_YET = "Approve it, not committed yet";
    /// The last answer to whether the template is committed: to say, typed, what to change in it.
    static final String CHANGE_IT = "Change it";
    /// The most times one call asks the user whether the template is committed, the first question included: the
    /// cluster is read again on each answer that it is, and the call ends once it is there or the asks run out.
    static final int MAX_COMMIT_ASKS = 5;

    // The agreed template's component templates, as Dev Tools requests, kept with it.
    static final String COMPONENT_REQUESTS = "component_requests";
    // The keys of a template tool's result said first, in this order: whether the template is on the cluster.
    /// The agreed template's key for the name of the user's own template committed in its place, checked to fit.
    static final String COMMITTED_AS = "committed_as";
    /// The result's key for how the user's own template, applying in the agreed one's place, maps the plan's fields.
    static final String TEMPLATE_FIT = "template_fit";
    private static final List<String> CLUSTER_STATUS_FIRST = List.of("on_cluster", "committed", "committed_template",
            TEMPLATE_FIT, "agreed", "cluster");

    private final Consent consent;
    private final IndexingMemory memory;
    private final PipelineDocs pipelineDocs;
    private final WriteGuard guard;
    private final IndexTemplateAgreements agreements;
    private final ClusterTemplates clusterTemplates;
    private final Supplier<Instant> clock;

    /// @param consent          Asks the user to confirm.
    /// @param memory           Keeps the template shown, by its review id.
    /// @param pipelineDocs     Reads and saves the pipeline.
    /// @param guard            Checks the pipeline is the build's own.
    /// @param agreements       Digests the pipeline's indexing XSLT.
    /// @param clusterTemplates Reads which template applies to the index on the cluster.
    @Inject
    TemplateReviews(final Consent consent,
                    final IndexingMemory memory,
                    final PipelineDocs pipelineDocs,
                    final WriteGuard guard,
                    final IndexTemplateAgreements agreements,
                    final ClusterTemplates clusterTemplates) {
        this(consent, memory, pipelineDocs, guard, agreements, clusterTemplates, Instant::now);
    }

    /// As the injected constructor, with the clock given, for tests.
    TemplateReviews(final Consent consent,
                    final IndexingMemory memory,
                    final PipelineDocs pipelineDocs,
                    final WriteGuard guard,
                    final IndexTemplateAgreements agreements,
                    final ClusterTemplates clusterTemplates,
                    final Supplier<Instant> clock) {
        this.consent = consent;
        this.memory = memory;
        this.pipelineDocs = pipelineDocs;
        this.guard = guard;
        this.agreements = agreements;
        this.clusterTemplates = clusterTemplates;
        this.clock = clock;
    }

    /// The index template's request for the cluster admin is shown with the form right under it, in one call: the user
    /// approves it there, saying whether it is committed yet, or types what to change. Once approved it is kept with
    /// the pipeline as the agreed one, which create_processor_filter asks them to confirm is committed to the cluster.
    ///
    /// @param call           The call, whose forms are its own.
    /// @param context        The call's context.
    /// @param action         The tool asking.
    /// @param pipelineUuid   The indexing pipeline.
    /// @param destination    Where it writes (`index name`, `cluster`).
    /// @param name           The template's name.
    /// @param body           Its body.
    /// @param components     The component templates it composes, by name.
    /// @param notes          What the template's parts came from, shown under it.
    /// @param reviewed       The review id given, or null.
    /// @param fromPlan       True if the template was built from the field plan alone (no example): kept with it,
    ///                       so a later plan change builds it again.
    /// @return The round to return (needs_review where no form can be asked, changes_asked where the user typed what
    /// to change), else the answer to whether it is committed, where the form asked it.
    /// @throws ToolRefusal if the pipeline isn't the build's own, or the user declines.
    Agreement agree(final ToolCall call,
                                        final ToolCallContext context,
                                        final String action,
                                        final String pipelineUuid,
                                        final Map<String, Object> destination,
                                        final String name,
                                        final Map<String, Object> body,
                                        final Map<String, ?> components,
                                        final List<String> notes,
                                        final Object reviewed,
                                        final boolean fromPlan) {
        final PipelineDoc doc = pipelineDocs.read(pipelineUuid);
        guard.checkInBuild(context.session(), new DocRef(PipelineDoc.TYPE, doc.getUuid(), doc.getName()));
        final String devTools = IndexTemplates.devTools(name, body);
        final String digest = agreements.indexingXsltDigest(pipelineUuid);
        final Map<String, Object> kept = KeptMapping.readAgreedTemplate(doc.getDescription()).orElse(Map.of());
        if (sameAsAgreed(kept, name, body, destination, components, digest)) {
            // Already agreed, as it is: otherwise the template the user had agreed is checked again once committed, and
            // they are asked to review and confirm it a second time.
            return Agreement.NONE;
        }
        memory.showTemplate(devTools);
        // Where a form can be asked, the template is shown right above it in this call (in Stroom AI's chat; over /mcp
        // the call stops once to show it), never a review round of its own.
        final boolean forms = context.userQuestions().canAsk();
        if (!forms && !Consent.wasReviewed(reviewed, devTools)) {
            // Passed on only with this template's id, as promote_build's layout is (so reviewed=true from the start
            // doesn't pass it).
            final String reviewId = Consent.reviewId(devTools);
            final Map<String, Object> round = new LinkedHashMap<>();
            round.put("status", "needs_review");
            round.put("dev_tools", devTools);
            round.put("review_id", reviewId);
            // Stroom AI's chat shows dev_tools itself, with the notes (otherwise, told to print it, then call again
            // without waiting, the agent calls again, and the form asks the user to confirm a template never shown).
            final String show = context.session() != null && context.session().isChat()
                    ? "The index template (dev_tools), with the notes on what came from where, is shown to the user "
                      + "in the chat, as it is: don't repeat, restyle or describe it. Now"
                    : "Show the user this index template before anything else, in your reply (not in your "
                      + "thinking, which they may not see): dev_tools as a json code block, exactly as it is "
                      + "(a form can't show it readably), with the notes on what came from where, and say it "
                      + "is not to go on the cluster until they've confirmed it. Then, in the same turn, "
                      + "without waiting for a reply,";
            round.put("hint", show + " call " + action + " again with the same arguments plus "
                              + "reviewed='" + reviewId + "' (this template's review_id); "
                              + (ToolName.CHECK_INDEX_TEMPLATE.id().equals(action)
                    ? "the template itself may be left out, and component templates given before are kept: don't "
                      + "retype them"
                    : "component templates given before are kept: don't send them again")
                              + ". The form that opens is where they confirm it or say what to change. Ending the "
                              + "turn after showing it lets the user commit the template before it is agreed."
                              + Consent.reviewNote(reviewed));
            return new Agreement(Optional.of(round), Optional.empty());
        }
        // The request and its form in one: approving it says whether it is committed yet, so no template review of
        // its own comes first.
        final Optional<String> answer = askCommit(call, context, action, name, devTools, destination.get("cluster"),
                true, null, 1);
        if (answer.isEmpty()) {
            // The form couldn't be shown: the template confirmed on its own, as where no commit form can be.
            consent.requireShown(call, context.formTitled("Index template"), shown(name, devTools, notes),
                    Consent.Request.confirmation(action, "Use Elasticsearch index template '" + name + "' for index '"
                                                         + destination.get("index name") + "' (cluster "
                                                         + destination.get("cluster") + ")",
                            summary(name, body)).boundTo(devTools));
        } else if (isChanges(answer.get())) {
            return new Agreement(Optional.of(changesAsked(action, answer.get())), Optional.empty());
        }
        final Map<String, Object> agreed = new LinkedHashMap<>();
        agreed.put("name", name);
        agreed.put("index", destination.get("index name"));
        agreed.put("cluster", destination.get("cluster"));
        agreed.put("component_templates", new ArrayList<>(new TreeSet<>(components.keySet())));
        // Those it composes, as given: a later session checks it without asking the user for them again.
        agreed.put(COMPONENT_REQUESTS, IndexExamples.asRequests(composedComponents(body, components)));
        agreed.put("agreed", clock.get().truncatedTo(ChronoUnit.SECONDS).toString());
        agreed.put("dev_tools", devTools);
        // The template built from the plan, confirmed again as it is (check_index_template with its review id),
        // stays one built from the plan.
        if (fromPlan || (JsonValues.truthy(kept.get(IndexTemplateAgreements.FROM_PLAN))
                         && IndexTemplateAgreements.sameRequest(kept, devTools))) {
            agreed.put(IndexTemplateAgreements.FROM_PLAN, true);
        }
        IndexTemplateAgreements.putDigests(kept, agreed, digest);
        pipelineDocs.write(doc.copy().description(KeptMapping.withAgreedTemplate(doc.getDescription(), agreed))
                .build());
        return new Agreement(Optional.empty(), answer.map(given -> APPROVE_NOT_YET.equals(given)
                ? NOT_YET
                : given));
    }

    // Whether an answer to the commit form is what to change (typed, or Change it with nothing typed).
    private static boolean isChanges(final String answer) {
        return !COMMITTED.equals(answer) && !APPROVE_NOT_YET.equals(answer) && !NOT_YET.equals(answer);
    }

    // The round where the user asked for changes before agreeing the template: nothing agreed, the agent to make
    // them and call again, which shows the changed request with its form.
    private static Map<String, Object> changesAsked(final String action, final String changes) {
        final Map<String, Object> round = new LinkedHashMap<>();
        round.put("status", "changes_asked");
        round.put("agreed", false);
        final boolean said = !CHANGE_IT.equals(changes);
        if (said) {
            round.put("changes", changes);
        }
        round.put("hint", (said
                ? "The user asked for changes to the index template (changes): it is not agreed. Make them"
                : "The user wants the index template changed but didn't say how: it is not agreed. Ask them what "
                  + "to change in the chat, then make the changes")
                          + " (the field plan with " + ToolName.DRAFT_INDEX_MAPPING.id() + " where a field's mapping "
                          + "changes, else check_index_template with the changed template), then call " + action
                          + " again: the changed request is shown with its form. Nothing goes on the cluster before "
                          + "then.");
        return round;
    }

    /// What the user reviews right above the confirmation form: the template as a Dev Tools request, in a code block
    /// (a form can't show it readably), and the notes on what came from where.
    ///
    /// @param name     The template's name.
    /// @param devTools The template as a Dev Tools request.
    /// @param notes    What its parts came from.
    /// @return The template and its notes, as Markdown.
    static String shown(final String name, final String devTools, final List<String> notes) {
        final StringBuilder out = new StringBuilder("Index template '").append(name)
                .append("', as a Dev Tools request (not to go on the cluster until you've confirmed it).");
        // The notes before the request, each a line of its own, the form's details after it.
        NullSafe.list(notes).stream()
                .filter(NullSafe::isNonBlankString)
                .forEach(note -> out.append("\n\n").append(Character.toUpperCase(note.strip().charAt(0)))
                        .append(note.strip().substring(1)).append(note.strip().endsWith(".")
                                ? ""
                                : "."));
        return out.append("\n\n```\n").append(devTools.strip()).append("\n```").toString();
    }

    /// @param result A template tool's result.
    /// @return Its notes on what the template's parts came from (`from_example`, `notes`, `data_stream`).
    static List<String> notesOf(final Map<String, Object> result) {
        final List<String> notes = new ArrayList<>();
        for (final String key : List.of("from_example", "notes", "data_stream")) {
            final Object value = result.get(key);
            if (value instanceof final String text) {
                notes.add(text);
            } else {
                notes.addAll(JsonValues.strings(value));
            }
        }
        return notes;
    }

    /// The index template already agreed for the pipeline's index, which answers whether the user has an example
    /// (otherwise propose_index_template called again after the template was agreed asks for the example once more).
    /// Its request is kept for the session under its review id, so check_index_template can be given that id rather
    /// than the template.
    ///
    /// @param pipelineUuid The indexing pipeline.
    /// @param destination  Where it writes (`index name`, `cluster`).
    /// @return The template agreed for this index and cluster; empty when none is, or it was agreed for another
    /// index or cluster (renamed since).
    Optional<Agreed> agreedFor(final String pipelineUuid, final Map<String, Object> destination) {
        final PipelineDoc doc = pipelineDocs.read(pipelineUuid);
        final Map<String, Object> kept = KeptMapping.readAgreedTemplate(doc.getDescription()).orElse(Map.of());
        final String devTools = kept.get("dev_tools") == null
                ? ""
                : String.valueOf(kept.get("dev_tools"));
        if (devTools.isBlank()
            || !Objects.equals(kept.get("index"), destination.get("index name"))
            || !Objects.equals(kept.get("cluster"), destination.get("cluster"))) {
            return Optional.empty();
        }
        memory.showTemplate(devTools);
        final boolean xsltChanged = !IndexTemplateAgreements.agreedDigests(kept)
                .contains(agreements.indexingXsltDigest(pipelineUuid));
        // The user's own template committed in its place, or one they committed of their own, is never built again.
        final boolean fromPlan = JsonValues.truthy(kept.get(IndexTemplateAgreements.FROM_PLAN))
                                 && kept.get(COMMITTED_AS) == null && !JsonValues.truthy(kept.get("by_user"));
        return Optional.of(new Agreed(String.valueOf(kept.get("name")), Consent.reviewId(devTools),
                kept.get("agreed") == null
                        ? null
                        : String.valueOf(kept.get("agreed")), xsltChanged, fromPlan,
                IndexTemplateAgreements.agreedBody(kept), JsonValues.strings(kept.get("component_templates")),
                JsonValues.strings(kept.get(COMPONENT_REQUESTS))));
    }

    /// @param pipelineUuid The indexing pipeline.
    /// @return The component templates kept with the template agreed for it, as Dev Tools requests; none when no
    /// template is agreed, or it was agreed before they were kept.
    List<String> agreedComponents(final String pipelineUuid) {
        final PipelineDoc doc = pipelineDocs.read(pipelineUuid);
        final Map<String, Object> kept = KeptMapping.readAgreedTemplate(doc.getDescription())
                .orElse(Map.of());
        return JsonValues.strings(kept.get(COMPONENT_REQUESTS));
    }

    /// The template agreed for the pipeline, when the review id given is its own: check_index_template's reviewed=
    /// stands for it in a session that was never shown it. It is kept for the session under that id.
    ///
    /// @param pipelineUuid The indexing pipeline.
    /// @param reviewed     The review id given, or null.
    /// @return The agreed template's request; empty when none is agreed, or the id is another's.
    Optional<String> agreedTemplate(final String pipelineUuid, final Object reviewed) {
        if (reviewed == null) {
            return Optional.empty();
        }
        final PipelineDoc doc = pipelineDocs.read(pipelineUuid);
        final Object devTools = KeptMapping.readAgreedTemplate(doc.getDescription())
                .orElse(Map.of())
                .get("dev_tools");
        if (devTools == null || String.valueOf(devTools).isBlank()
            || !Consent.reviewId(String.valueOf(devTools)).equals(String.valueOf(reviewed).strip()
                .toLowerCase(Locale.ROOT))) {
            return Optional.empty();
        }
        memory.showTemplate(String.valueOf(devTools));
        return Optional.of(String.valueOf(devTools));
    }

    /// The template in a few short lines, for the confirmation form: the user reviews the whole request, with its
    /// notes, in the chat first (a form can show it as one long unformatted line, and an invalid template be agreed).
    /// With every field, note and component template in it, the form would run to 2,000 characters and the client
    /// decline it as too long. The answer is bound to exactly what was shown by its review id, which the form doesn't
    /// show ([Consent.Request#boundTo]).
    ///
    /// @param name The template's name.
    /// @param body Its body.
    /// @return The form's details.
    static Map<String, Object> summary(final String name, final Map<String, Object> body) {
        final Map<String, Object> mappings = body.get("template") instanceof final Map<?, ?> template
                                             && template.get("mappings") instanceof final Map<?, ?> found
                ? castMap(found)
                : Map.of();
        final long fields = TemplateMappings.readMappingFields(body).values().stream()
                .filter(spec -> spec.get("type") != null && !"object".equals(spec.get("type")))
                .count();
        final Object given = body.get("index_patterns");
        final List<String> patterns = given instanceof final List<?> list
                ? list.stream().map(String::valueOf).toList()
                : given == null
                        ? List.of()
                        : List.of(String.valueOf(given));
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("index template", name);
        details.put("applies to", String.join(", ", patterns)
                                  + (body.get("priority") != null
                ? " (priority " + body.get("priority") + ")"
                : "")
                                  + (body.containsKey("data_stream")
                ? ", as a data stream"
                : ""));
        if (body.get("composed_of") instanceof final List<?> composed && !composed.isEmpty()) {
            details.put("composed of", String.join(", ", composed.stream().map(String::valueOf).toList()));
        }
        details.put("fields mapped here", fields);
        final String dynamic = String.valueOf(mappings.get("dynamic") == null
                ? "None"
                : mappings.get("dynamic")).toLowerCase(Locale.ROOT);
        details.put("unmapped fields", switch (dynamic) {
            case "false" -> "kept in _source, not searchable";
            case "strict" -> "refused";
            case "runtime" -> "runtime fields";
            default -> "mapped by Elasticsearch as documents bring them";
        });
        return details;
    }

    /// The review to return, with what the agent shows alongside it: what to do first, the template after. A review
    /// reply of 10,000 characters can be shown cut short by the client, and the template never put to the user. The
    /// fields written are in the template.
    ///
    /// @param gate   The round to return.
    /// @param result The tool's result so far.
    /// @return The round, with the result's key parts.
    static Map<String, Object> asking(final Map<String, Object> gate, final Map<String, Object> result) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", gate.get("status"));
        out.put("hint", gate.get("hint") + " If the user corrects the template instead, check_index_template with "
                        + "their version: it is confirmed there (component templates given before are kept).");
        gate.forEach((key, value) -> {
            if (!"status".equals(key) && !"hint".equals(key)) {
                out.put(key, value);
            }
        });
        for (final String key : List.of("compatible", "blocking", "pipeline_changes", "template_name", "index",
                ProposeIndexTemplateTool.MERGED_PLANS, "cluster", ProposeIndexTemplateTool.EXISTING_INDEX,
                "self_check", "from_example", "notes", "component_templates")) {
            if (result.containsKey(key)) {
                Object value = result.get(key);
                if ("self_check".equals(key) && value instanceof final Map<?, ?> check) {
                    final Map<String, Object> shorter = new LinkedHashMap<>();
                    check.forEach((name, part) -> {
                        if (!"fields_written".equals(name)) {
                            shorter.put(String.valueOf(name), part);
                        }
                    });
                    value = shorter;
                }
                out.put(key, value);
            }
        }
        return out;
    }

    /// Refuses a template name that is the example's own (or one of its components'): committed, it would replace the
    /// sibling source's template, e.g. a template made under another index's name and for its indices.
    ///
    /// @param name       The template's name.
    /// @param given      The template_name given, or null.
    /// @param example    The example's own name, or null.
    /// @param components The component templates' names.
    /// @throws ToolRefusal for one of their names.
    static void refuseTheirName(final String name,
                                final String given,
                                final String example,
                                final List<String> components) {
        if (NullSafe.isNonEmptyString(name) && name.equals(example)) {
            throw new ToolRefusal("'" + name + "' is the example index template's own name: committed, this template "
                                  + "would replace it, and the sibling source's index would follow this one. "
                                  + (NullSafe.isNonEmptyString(given)
                    ? "Leave template_name out (the new index's name is used), or give a name of its own."
                    : "The index name is the example's: rename_index to the new index's own name."));
        }
        if (NullSafe.isNonEmptyString(name) && components.contains(name)) {
            throw new ToolRefusal("'" + name + "' is a component template's name, not a name for this index "
                                  + "template: leave template_name out (the new index's name is used), or give a name "
                                  + "of its own.");
        }
    }

    /// The template applying to the pipeline's index on the cluster, where it is the one given: the user's own,
    /// committed already (read back from the cluster, say), and not the one agreed for the pipeline. Agreed again
    /// under the index's name, it would be offered to the cluster admin as a second template, whose request clashes
    /// with the one applying (the same patterns, at the same priority).
    ///
    /// @param pipelineUuid The indexing pipeline.
    /// @param destination  Where the pipeline writes.
    /// @param body         The template given, read.
    /// @return What was read of the cluster, where the template applying is the one given (the same body, but for
    /// the times Elasticsearch adds, and a number given where it returns a string); else empty.
    Optional<ClusterTemplates.OnCluster> appliesAsGiven(final String pipelineUuid,
                                                        final Map<String, Object> destination,
                                                        final Map<String, Object> body) {
        final ClusterTemplates.OnCluster onCluster = clusterTemplates.read(destination, pipelineUuid);
        if (onCluster.state() != ClusterTemplates.State.APPLIES || NullSafe.isBlankString(onCluster.body())) {
            return Optional.empty();
        }
        final Object agreedName = KeptMapping.readAgreedTemplate(pipelineDocs.read(pipelineUuid).getDescription())
                .map(agreed -> agreed.get("name"))
                .orElse(null);
        if (onCluster.applies().equals(agreedName)) {
            // The agreed template, committed: afterAgreement says so.
            return Optional.empty();
        }
        final Map<String, Object> applying;
        try {
            applying = IndexTemplates.parseTemplate(onCluster.body()).body();
        } catch (final IllegalArgumentException e) {
            return Optional.empty();
        }
        return comparable(applying, true).equals(comparable(body, true))
                ? Optional.of(onCluster)
                : Optional.empty();
    }

    /// The result of checking a template that is the one applying on the cluster ([#appliesAsGiven]): committed,
    /// so nothing is agreed, and no request is offered to commit it.
    ///
    /// @param result      The check's result.
    /// @param onCluster   What was read of the cluster.
    /// @param destination Where the pipeline writes.
    /// @return The result, with `committed_template`, `on_cluster` and the hint.
    static Map<String, Object> committedAsGiven(final Map<String, Object> result,
                                                final ClusterTemplates.OnCluster onCluster,
                                                final Map<String, Object> destination) {
        result.put("committed_template", onCluster.applies());
        result.put("on_cluster", "'" + onCluster.applies() + "' is committed to cluster " + destination.get("cluster")
                                 + " and applies to '" + destination.get("index name") + "' ("
                                 + onCluster.readVia() + "): it is the template given");
        result.put("hint", "This is the index template already on the cluster for the index, committed: nothing to "
                           + "agree or commit, and no request for the cluster admin. To index with it as it is: "
                           + ToolName.CREATE_PROCESSOR_FILTER.id() + " with "
                           + CreateProcessorFilterTool.TEMPLATE_COMMITTED_BY_USER_ARG + "=true (its form asks the "
                           + "user to confirm). Tell the user any pipeline_changes or notes first.");
        return clusterStatusFirst(result);
    }

    // A template's JSON, compared as Elasticsearch keeps it: every value as text (a number given where it returns a
    // string), and, at the top, without the times it adds.
    private static Object comparable(final Object value, final boolean top) {
        if (value instanceof final Map<?, ?> map) {
            final Map<String, Object> out = new TreeMap<>();
            map.forEach((key, child) -> {
                final String name = String.valueOf(key);
                if (!top || !ADDED_BY_ELASTICSEARCH.contains(name)) {
                    out.put(name, comparable(child, false));
                }
            });
            return out;
        }
        if (value instanceof final List<?> list) {
            return list.stream().map(child -> comparable(child, false)).toList();
        }
        return String.valueOf(value);
    }

    /// Once the user has agreed the template: whether it is on the cluster yet (read through the index's Elastic Index
    /// doc), and when it isn't known to be, its request shown for the cluster admin to copy (no button), and the user
    /// asked in a form whether it is committed: on [#COMMITTED] the cluster is read again here (as check_index_template
    /// would), so no agent goes on as though it were without the check. Where no form can be shown, the agent is told
    /// to ask in the chat.
    ///
    /// @param call         The call.
    /// @param context      The call's context.
    /// @param action       The tool asking, e.g. `propose_index_template`.
    /// @param result       The tool's result, with `dev_tools`.
    /// @param pipelineUuid The indexing pipeline.
    /// @param name         The template's name.
    /// @param destination  Where the pipeline writes.
    /// @param streamIds    The Events streams the template was checked over.
    /// @param answered     The answer to whether it is committed given in this call as the template was agreed
    ///                     ([Agreement#answered]), or empty to ask it.
    /// @return The result, with `on_cluster`, the hint, and the request in `user_actions` where no form could ask.
    @SuppressWarnings("checkstyle:ParameterNumber")
    Map<String, Object> afterAgreement(final ToolCall call,
                                       final ToolCallContext context,
                                       final String action,
                                       final Map<String, Object> result,
                                       final String pipelineUuid,
                                       final String name,
                                       final Map<String, Object> destination,
                                       final List<Long> streamIds,
                                       final Optional<String> answered) {
        return clusterStatusFirst(settled(call, context, action, result, pipelineUuid, name, destination, streamIds,
                answered));
    }

    /// The result with whether the template is on the cluster first (`on_cluster`, `committed`,
    /// `committed_template`, `agreed`, `cluster`), then the rest as it was: saved to a file for its size, the
    /// result's first lines say it, not its 200th (the template and its request come before it otherwise).
    ///
    /// @param result A template tool's result.
    /// @return A copy, its cluster status first.
    static Map<String, Object> clusterStatusFirst(final Map<String, Object> result) {
        final Map<String, Object> out = new LinkedHashMap<>();
        CLUSTER_STATUS_FIRST.stream()
                .filter(result::containsKey)
                .forEach(key -> out.put(key, result.get(key)));
        result.forEach(out::putIfAbsent);
        return out;
    }

    // As afterAgreement, before its cluster status is put first.
    @SuppressWarnings("checkstyle:ParameterNumber")
    private Map<String, Object> settled(final ToolCall call,
                                        final ToolCallContext context,
                                        final String action,
                                        final Map<String, Object> result,
                                        final String pipelineUuid,
                                        final String name,
                                        final Map<String, Object> destination,
                                        final List<Long> streamIds,
                                        final Optional<String> answered) {
        final String devTools = NullSafe.string((String) result.get("dev_tools"));
        final Object cluster = destination.get("cluster");
        final Object index = destination.get("index name");
        final ClusterTemplates.OnCluster onCluster = clusterTemplates.read(destination, pipelineUuid);
        if (committed(onCluster, name)) {
            return committed(result, name, cluster, index, onCluster);
        }
        result.put("on_cluster", onClusterSaid(onCluster, name, cluster, index));
        if (onCluster.state() == ClusterTemplates.State.APPLIES && onCluster.matches(name)) {
            result.put("hint", "The user agreed this index template and it is on the cluster, but another applies "
                               + "over it (on_cluster): tell the user, and index only once they say which is meant.");
            return result;
        }
        // Kept for the session, so check_index_template can be given its review id rather than the template.
        memory.showTemplate(devTools);
        final String check = ToolName.CHECK_INDEX_TEMPLATE.id() + " with reviewed='" + Consent.reviewId(devTools)
                             + "' and events_stream_ids=" + streamIds;
        final String agreed = "The user agreed this index template; it is kept with the pipeline. ";
        final String notBefore = " Don't create_processor_filter before it is on the cluster.";
        // Asked with the request right above it, unless asked as the template was agreed in this call.
        final Optional<String> answer = answered.isPresent()
                ? answered
                : askCommit(call, context, action, name, devTools, cluster, false, null, 1);
        if (answer.isEmpty()) {
            // No form: the request for the cluster admin to copy comes with the result, never a button.
            withCommitAction(result, new DocRef(PipelineDoc.TYPE, pipelineUuid), name, destination);
            result.put("hint", agreed + "Its request (dev_tools) is shown for the cluster admin to copy "
                               + "(user_actions). Ask the user whether the cluster admin has committed it ('"
                               + COMMITTED
                               + "' (recommended) or '" + NOT_YET + "'). On '" + COMMITTED + "': " + check
                               + ", which reads the cluster; on '" + NOT_YET + "', wait for them to say it is."
                               + notBefore);
            return result;
        }
        if (NOT_YET.equals(answer.get())) {
            result.put("committed", "not yet, as the user said");
            result.put("hint", agreed + "The user said it isn't committed yet: wait for them to say it is, then "
                               + check + " (it shows the request again, with the question)." + notBefore);
            return result;
        }
        if (isChanges(answer.get())) {
            result.put("committed", "not yet: the user asked for changes");
            result.putAll(changesAsked(action, answer.get()));
            result.remove("status");
            result.put("agreed", "the template before the changes; the changed one is agreed once its form is "
                                 + "answered");
            return result;
        }
        // Checked here, as the user asked: the cluster read again. The agreed template by its name first; else the
        // template applying in its place, the user's own committed by hand, checked against the plan (with its
        // component templates); one that doesn't fit is shown above the same question, asked again. While the
        // cluster shows neither, the user is asked again in the same call whether to check again (the admin may not
        // have finished), up to the most asks.
        ClusterTemplates.OnCluster now = clusterTemplates.read(destination, pipelineUuid);
        for (int asks = 1; asks <= MAX_COMMIT_ASKS && !committed(now, name); asks++) {
            final Optional<TemplateFit.Fit> fit = fitInstead(now, name, pipelineUuid);
            if (fit.isPresent() && fit.get().fits()) {
                result.remove(UserActionEntries.USER_ACTIONS);
                recordCommittedAs(pipelineUuid, now.applies());
                return committedInstead(result, name, cluster, index, now, fit.get());
            }
            if (asks == MAX_COMMIT_ASKS) {
                break;
            }
            final Optional<String> again;
            if (fit.isPresent()) {
                again = askCommit(call, context, action, name, devTools, cluster, false,
                        misfitBlock(fit.get(), now.applies(), name, index), asks + 1);
            } else if (notThereYet(now, name)) {
                again = askCheckAgain(call, context, action, onClusterSaid(now, name, cluster, index), asks + 1);
            } else {
                break;
            }
            if (again.isEmpty()) {
                break;
            }
            if (NOT_YET.equals(again.get())) {
                result.put("on_cluster", onClusterSaid(now, name, cluster, index));
                fit.ifPresent(misfit -> result.put(TEMPLATE_FIT, fitSaid(misfit)));
                result.put("committed", "not yet, as the user said");
                result.put("hint", agreed + "The user said it isn't committed yet: wait for them to say it is, then "
                                   + check + "." + notBefore);
                return result;
            }
            // What to change is typed only where the question whether it is committed was asked again.
            if (fit.isPresent() && isChanges(again.get())) {
                result.put("committed", "not yet: the user asked for changes");
                result.putAll(changesAsked(action, again.get()));
                result.remove("status");
                result.put("agreed", "the template before the changes; the changed one is agreed once its form "
                                     + "is answered");
                return result;
            }
            now = clusterTemplates.read(destination, pipelineUuid);
        }
        if (committed(now, name)) {
            result.remove(UserActionEntries.USER_ACTIONS);
            return committed(result, name, cluster, index, now);
        }
        final Optional<TemplateFit.Fit> misfit = fitInstead(now, name, pipelineUuid);
        if (misfit.isPresent()) {
            result.put("on_cluster", "'" + now.applies() + "' applies to '" + index + "' on cluster " + cluster
                                     + " in place of the agreed '" + name + "', and maps fields of the plan "
                                     + "otherwise (template_fit)");
            result.put(TEMPLATE_FIT, fitSaid(misfit.get()));
            result.put("committed", "the user's own template applies, but doesn't fit the plan (template_fit)");
            result.put("hint", agreed + "The index template applying to the index, '" + now.applies() + "', maps "
                               + "fields of the plan otherwise (template_fit.refused): tell the user, and hold "
                               + "indexing until the cluster admin changes it or its component templates to map them "
                               + "as the plan does, or commits the agreed template over it; then " + check + "."
                               + notBefore);
            return result;
        }
        result.put("on_cluster", onClusterSaid(now, name, cluster, index));
        result.put("committed", "the user said it is, but the cluster doesn't show it (on_cluster)");
        result.put("hint", agreed + "The user said it is committed, but the cluster doesn't show it (on_cluster): "
                           + "tell them what on_cluster says; once they say it is there, " + check + "."
                           + notBefore);
        return result;
    }

    // Whether the cluster was read and doesn't hold the template yet: checking again may find it once the admin has
    // committed it (not where the cluster can't be read, or holds it under another that applies over it).
    private static boolean notThereYet(final ClusterTemplates.OnCluster onCluster, final String name) {
        return onCluster.state() == ClusterTemplates.State.NONE
               || (onCluster.state() == ClusterTemplates.State.APPLIES && !onCluster.matches(name));
    }

    // How the template applying to the index in the agreed one's place (the user's own, committed by hand) maps the
    // agreed template's fields; empty where none applies in its place, either can't be read, or it maps none of
    // them explicitly (a catch-all template, more likely one the user never meant for the index than their own).
    private Optional<TemplateFit.Fit> fitInstead(final ClusterTemplates.OnCluster onCluster,
                                                 final String name,
                                                 final String pipelineUuid) {
        if (onCluster.several()) {
            return fitEach(onCluster, name, pipelineUuid);
        }
        if (onCluster.state() != ClusterTemplates.State.APPLIES || name.equals(onCluster.applies())
            || NullSafe.isBlankString(onCluster.body())) {
            return Optional.empty();
        }
        final Map<String, Object> agreed = KeptMapping.readAgreedTemplate(pipelineDocs.read(pipelineUuid)
                .getDescription()).orElse(Map.of());
        final Optional<TemplateMappings.Mapping> planned = agreedFields(agreed);
        final Optional<TemplateMappings.Mapping> theirs = appliedFields(onCluster);
        if (planned.isEmpty() || theirs.isEmpty()) {
            return Optional.empty();
        }
        final List<String> unread = new ArrayList<>();
        onCluster.components().stream()
                .filter(component -> component.status() != ElasticIndexTemplates.Status.OK
                                     || component.body() == null)
                .forEach(component -> unread.add(component.name() + " (" + NullSafe.nonBlankStringElse(
                        component.message(), component.status().name()) + ")"));
        final TemplateFit.Fit fit = TemplateFit.compare(planned.get(), theirs.get(), unread);
        final boolean mapsAny = planned.get().fields().keySet().stream().anyMatch(theirs.get().fields()::containsKey);
        return mapsAny
                ? Optional.of(fit)
                : Optional.empty();
    }

    /// Where several templates apply, each to some of the indices an index name with variables writes to (one per
    /// retention, say): each other than the agreed one checked against the agreed template's explicit fields as a
    /// single template applying in its place is, and what each says put together, each line naming its template
    /// and indices.
    ///
    /// @param onCluster    What was read for each index ([ClusterTemplates.OnCluster#each()]).
    /// @param name         The agreed template's name.
    /// @param pipelineUuid The indexing pipeline the agreed template is kept with.
    /// @return What the templates' fit says, each line prefixed `'template' ('index', ...): `; empty where none but
    /// the agreed one applies, or none of the others can be checked.
    Optional<TemplateFit.Fit> fitEach(final ClusterTemplates.OnCluster onCluster,
                                              final String name,
                                              final String pipelineUuid) {
        final Map<String, List<String>> indicesOf = new LinkedHashMap<>();
        final Map<String, ClusterTemplates.OnCluster> readOf = new LinkedHashMap<>();
        onCluster.each().forEach((index, read) -> {
            if (read.applies() != null && !name.equals(read.applies())) {
                indicesOf.computeIfAbsent(read.applies(), key -> new ArrayList<>()).add(index);
                readOf.putIfAbsent(read.applies(), read);
            }
        });
        final List<String> refused = new ArrayList<>();
        final List<String> noted = new ArrayList<>();
        final List<String> dynamic = new ArrayList<>();
        final List<String> unchecked = new ArrayList<>();
        final List<String> unread = new ArrayList<>();
        boolean any = false;
        for (final Map.Entry<String, ClusterTemplates.OnCluster> entry : readOf.entrySet()) {
            final Optional<TemplateFit.Fit> fit = fitInstead(entry.getValue(), name, pipelineUuid);
            if (fit.isEmpty()) {
                continue;
            }
            any = true;
            final String where = "'" + entry.getKey() + "' (" + String.join(", ", indicesOf.get(entry.getKey())
                    .stream().map(index -> "'" + index + "'").toList()) + "): ";
            fit.get().refused().forEach(line -> refused.add(where + line));
            fit.get().noted().forEach(line -> noted.add(where + line));
            fit.get().dynamic().forEach(line -> dynamic.add(where + line));
            fit.get().unchecked().forEach(line -> unchecked.add(where + line));
            fit.get().unread().forEach(line -> unread.add(where + line));
        }
        return any
                ? Optional.of(new TemplateFit.Fit(refused, noted, dynamic, unchecked, unread))
                : Optional.empty();
    }

    /// The agreed template's mapping, composed with the component templates kept with it (one not kept, such as
    /// ecs@mappings, maps nothing explicitly).
    ///
    /// @param agreed The agreed template, as kept with the indexing pipeline; empty for none.
    /// @return Its mapping; empty for none, the user's own template, or one that won't parse.
    static Optional<TemplateMappings.Mapping> agreedFields(final Map<String, Object> agreed) {
        if (agreed.isEmpty() || JsonValues.truthy(agreed.get("by_user"))) {
            return Optional.empty();
        }
        try {
            final NamedTemplate parsed = IndexTemplates.parseTemplate(String.valueOf(agreed.get("dev_tools")));
            final Map<String, Map<String, Object>> components = IndexTemplates.parseComponentTemplates(
                    JsonValues.strings(agreed.get(COMPONENT_REQUESTS)));
            return Optional.ofNullable(parsed).map(template -> composedMapping(template.body(), components));
        } catch (final IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    // The applying template's mapping, composed with the component templates read.
    private static Optional<TemplateMappings.Mapping> appliedFields(final ClusterTemplates.OnCluster onCluster) {
        try {
            final Map<String, Object> body = JsonValues.map(ToolJson.loads(onCluster.body()));
            if (body == null) {
                return Optional.empty();
            }
            final Map<String, Map<String, Object>> components = new LinkedHashMap<>();
            for (final ElasticIndexTemplates.ComponentTemplate component : onCluster.components()) {
                if (component.status() == ElasticIndexTemplates.Status.OK && component.body() != null
                    && JsonValues.map(ToolJson.loads(component.body())) instanceof final Map<String, Object> read) {
                    components.put(component.name(), read);
                }
            }
            return Optional.of(composedMapping(body, components));
        } catch (final RuntimeException e) {
            return Optional.empty();
        }
    }

    // A template's mapping composed with the components given (those not given left out).
    private static TemplateMappings.Mapping composedMapping(final Map<String, Object> body,
                                                            final Map<String, Map<String, Object>> components) {
        final Map<String, Object> put = body.get("index_template") instanceof final Map<?, ?> inner
                ? JsonValues.map(inner)
                : body;
        final TemplateMappings.Composed composed = TemplateMappings.compose(put, components);
        return TemplateMappings.readMapping(JsonValues.mapAt(JsonValues.mapAt(composed.body(), "template"),
                "mappings"));
    }

    // Keeps with the agreed template the name of the user's own committed in its place, checked to fit: indexing
    // goes on with it, and nothing offers the agreed one to commit as well (it would clash with theirs).
    private void recordCommittedAs(final String pipelineUuid, final String theirs) {
        final PipelineDoc doc = pipelineDocs.read(pipelineUuid);
        final Map<String, Object> agreed = new LinkedHashMap<>(KeptMapping.readAgreedTemplate(doc.getDescription())
                .orElse(Map.of()));
        if (agreed.isEmpty()) {
            return;
        }
        agreed.put(COMMITTED_AS, theirs);
        pipelineDocs.write(doc.copy().description(KeptMapping.withAgreedTemplate(doc.getDescription(), agreed))
                .build());
    }

    // The result once the user's own template, applying in the agreed one's place, is checked to fit: indexing next.
    @SuppressWarnings("checkstyle:ParameterNumber")
    private static Map<String, Object> committedInstead(final Map<String, Object> result,
                                                        final String name,
                                                        final Object cluster,
                                                        final Object index,
                                                        final ClusterTemplates.OnCluster onCluster,
                                                        final TemplateFit.Fit fit) {
        result.put("on_cluster", "'" + onCluster.applies() + "' is committed to cluster " + cluster + " and applies "
                                 + "to '" + index + "' in place of the agreed '" + name + "' ("
                                 + onCluster.readVia() + "): it maps the plan's fields as agreed");
        result.put("committed_template", onCluster.applies());
        result.put(TEMPLATE_FIT, fitSaid(fit));
        result.put("hint", "The user's own index template '" + onCluster.applies() + "' applies to the index and "
                           + "maps the plan's fields as agreed (template_fit): create_processor_filter next; its "
                           + "approval starts indexing. Tell the user template_fit's notes"
                           + (fit.dynamic().isEmpty() && fit.unchecked().isEmpty()
                ? "."
                : ": verify_index checks the fields it leaves to the cluster once the sample is indexed."));
        return result;
    }

    /// How a template applying in the agreed one's place maps the plan's fields, as a result says it.
    ///
    /// @param fit The comparison.
    /// @return `refused`, `noted`, `mapped_dynamically`, `not_checked` and `components_not_read`, each where any.
    static Map<String, Object> fitSaid(final TemplateFit.Fit fit) {
        final Map<String, Object> out = new LinkedHashMap<>();
        putIfAny(out, "refused", fit.refused());
        putIfAny(out, "noted", fit.noted());
        if (!fit.dynamic().isEmpty()) {
            out.put("mapped_dynamically", "not mapped by their template, so by the cluster's dynamic rules as "
                                          + "documents bring them; verify_index checks them once the sample is "
                                          + "indexed: " + String.join(", ", fit.dynamic()));
        }
        if (!fit.unchecked().isEmpty()) {
            out.put("not_checked", "not mapped by the templates read, and a component template couldn't be read; "
                                   + "verify_index checks them once the sample is indexed: "
                                   + String.join(", ", fit.unchecked()));
        }
        putIfAny(out, "components_not_read", fit.unread());
        return out;
    }

    private static void putIfAny(final Map<String, Object> out, final String key, final List<String> values) {
        if (!values.isEmpty()) {
            out.put(key, values);
        }
    }

    /// What doesn't fit, shown above the request where the user's own template applies in the agreed one's place.
    ///
    /// @param fit    The comparison.
    /// @param theirs The template applying.
    /// @param name   The agreed template's name.
    /// @param index  The index.
    /// @return Markdown: a heading, the fields and why, and what the cluster admin can do.
    static String misfitBlock(final TemplateFit.Fit fit, final String theirs, final String name, final Object index) {
        final StringBuilder out = new StringBuilder("### Index template '").append(theirs)
                .append("' doesn't fit the plan\n\n'").append(theirs).append("' applies to '").append(index)
                .append("' in place of the agreed '").append(name).append("', and maps these fields otherwise:\n\n");
        fit.refused().forEach(line -> out.append("- ").append(line).append('\n'));
        out.append("\nThe cluster admin changes '").append(theirs).append("' or its component templates to map "
                                                                       + "them as the plan does, or commits the "
                                                                       + "agreed template below over it; then answer "
                                                                       + "below.");
        return out.toString();
    }

    // Whether the template is the one applying to the index on the cluster.
    private static boolean committed(final ClusterTemplates.OnCluster onCluster, final String name) {
        return onCluster.state() == ClusterTemplates.State.APPLIES && name.equals(onCluster.applies());
    }

    // The result once the template is on the cluster: indexing next.
    private static Map<String, Object> committed(final Map<String, Object> result,
                                                 final String name,
                                                 final Object cluster,
                                                 final Object index,
                                                 final ClusterTemplates.OnCluster onCluster) {
        result.put("on_cluster", "'" + name + "' is committed to cluster " + cluster + " and applies to '" + index
                                 + "' (" + onCluster.readVia() + ")");
        result.put("hint", "The user agreed this index template, it is kept with the pipeline, and it is on the "
                           + "cluster (on_cluster): create_processor_filter next; its approval starts indexing.");
        return result;
    }

    // What the cluster shows of the template, where it isn't the one applying to the index.
    private static String onClusterSaid(final ClusterTemplates.OnCluster onCluster,
                                        final String name,
                                        final Object cluster,
                                        final Object index) {
        return switch (onCluster.state()) {
            case APPLIES -> onCluster.matches(name)
                    ? "'" + name + "' is on cluster " + cluster + ", but '" + onCluster.applies() + "' applies to '"
                      + index + "' over it (a higher priority): the cluster admin decides which is meant"
                    : "'" + name + "' is not on cluster " + cluster + " yet: '" + onCluster.applies()
                      + "' applies to '" + index + "' now";
            case NONE -> "no index template matching '" + index + "'" + onCluster.uncoveredSaid() + " is on cluster "
                         + cluster + " yet";
            case UNKNOWN -> "not known: " + onCluster.why();
        };
    }

    // The request for the cluster admin to run, shown right above the form asking whether it is committed (in Stroom
    // AI's chat in this call; over /mcp the call stops once to show it), so it can be committed before the user
    // answers. The answer: COMMITTED, APPROVE_NOT_YET (agreeing) or NOT_YET, else what to change as typed (CHANGE_IT
    // where nothing was); empty where no form can be shown (the agent then asks in the chat).
    // Asked again (ask past 1) where the template applying in the agreed one's place doesn't fit: what doesn't is
    // shown above the request (above), and the question has the count in it, each ask its own question.
    @SuppressWarnings("checkstyle:ParameterNumber")
    private Optional<String> askCommit(final ToolCall call,
                                       final ToolCallContext context,
                                       final String action,
                                       final String name,
                                       final String devTools,
                                       final Object cluster,
                                       final boolean agreeing,
                                       final String above,
                                       final int ask) {
        final String question = ask > 1
                ? "Has the cluster admin changed their templates, or committed index template '" + name
                  + "' over them, on cluster " + cluster + "? (" + ask + " of " + MAX_COMMIT_ASKS + ")"
                : "Has the cluster admin committed index template '" + name + "' to cluster " + cluster + "?"
                  + (agreeing
                        ? " Either of the first two answers approves the template shown above."
                        : "");
        if (NullSafe.isBlankString(devTools) || consent.takesChatAnswer(context, action, question)) {
            return Optional.empty();
        }
        final ToolCallContext titled = context.formTitled("Commit the index template");
        final String detail = above == null
                ? commitBlock(devTools, cluster)
                : above + "\n\n" + commitBlock(devTools, cluster);
        ShownAgain.showFirst(call, titled, consent, null, null, null, detail,
                        context.startedMs(), "a short form asks the user whether it is committed")
                .ifPresent(showing -> {
                    throw ShownAgain.stop(context, showing);
                });
        final Consent.OpenQuestion asked = new Consent.OpenQuestion("Committed to the cluster?", List.of(COMMITTED,
                agreeing
                        ? APPROVE_NOT_YET
                        : NOT_YET), CHANGE_IT, "What to change");
        final Optional<String> answer = consent.chooseOrTypeEach(call, titled, action, question,
                        Map.of("commit", asked))
                .map(answers -> answers.get("commit"))
                .filter(NullSafe::isNonBlankString);
        if (answer.isEmpty()) {
            consent.askInChat(context, action, question);
        }
        return answer;
    }

    /// The request for the cluster admin, as shown right above the form asking whether it is committed: a heading,
    /// a line for the admin, and the request in a code block (the chat scrolls a long one).
    ///
    /// @param devTools The template as a Dev Tools request.
    /// @param cluster  The cluster it goes on.
    /// @return The request, as Markdown.
    static String commitBlock(final String devTools, final Object cluster) {
        return "### Commit the index template\n\nFor the cluster admin to run in Dev Tools on cluster " + cluster
               + ", then answer below:\n\n```\n" + devTools.strip() + "\n```\n\nTemplates of your own may be "
               + "committed instead: the one applying to the index is checked against these fields.";
    }

    // Whether to read the cluster again, asked where it didn't show the template the user said is committed; empty
    // where no form can be shown. Each ask its own question (the count in it), as a chat making the call again gives
    // each form's answer by its question.
    private Optional<String> askCheckAgain(final ToolCall call,
                                           final ToolCallContext context,
                                           final String action,
                                           final String onCluster,
                                           final int ask) {
        final String question = "Not on the cluster yet: " + onCluster + ". Check again once the cluster admin has "
                                + "committed it? (" + ask + " of " + MAX_COMMIT_ASKS + ")";
        return consent.choose(call, context.formTitled("Commit the index template"), action, question,
                List.of(CHECK_AGAIN, NOT_YET), "Check again?");
    }

    /// The agreed template's request, shown for the cluster admin to copy.
    ///
    /// @param result      The tool's result, with `dev_tools`.
    /// @param pipeline    The indexing pipeline the template is for.
    /// @param name        The template's name.
    /// @param destination Where the pipeline writes.
    /// @return The result, with the request in `user_actions`.
    static Map<String, Object> withCommitAction(final Map<String, Object> result,
                                                final DocRef pipeline,
                                                final String name,
                                                final Map<String, Object> destination) {
        final Map<String, Object> request = UserActionEntries.esRequest("commit-template",
                NullSafe.string((String) result.get("dev_tools")), "Commit the agreed index template '" + name
                                                                   + "' to cluster " + destination.get("cluster"),
                pipeline);
        return UserActionEntries.withEntries(result, Collections.singletonList(request));
    }

    // Whether the template kept with the pipeline is this one, for the same index, cluster and components, agreed
    // for this code (now or before).
    private static boolean sameAsAgreed(final Map<String, Object> kept,
                                        final String name,
                                        final Map<String, Object> body,
                                        final Map<String, Object> destination,
                                        final Map<String, ?> components,
                                        final String digest) {
        final Object devTools = kept.get("dev_tools");
        if (devTools == null || String.valueOf(devTools).isEmpty()) {
            return false;
        }
        final NamedTemplate parsed;
        try {
            parsed = IndexTemplates.parseTemplate(String.valueOf(devTools));
        } catch (final IllegalArgumentException e) {
            return false;
        }
        final List<String> keptComponents = kept.get("component_templates") instanceof final List<?> list
                ? list.stream().map(String::valueOf).sorted().toList()
                : List.of();
        return Objects.equals(parsed.name(), name)
               && ToolJson.dumpsSortedKeys(parsed.body()).equals(ToolJson.dumpsSortedKeys(body))
               && Objects.equals(kept.get("index"), destination.get("index name"))
               && Objects.equals(kept.get("cluster"), destination.get("cluster"))
               && keptComponents.equals(components.keySet().stream().sorted().toList())
               && IndexTemplateAgreements.agreedDigests(kept).contains(digest);
    }

    // The component templates given that the template composes, with their bodies.
    private static Map<String, Map<String, Object>> composedComponents(final Map<String, Object> body,
                                                                       final Map<String, ?> components) {
        final List<String> composedOf = JsonValues.strings(body.get("composed_of"));
        final Map<String, Map<String, Object>> composed = new LinkedHashMap<>();
        components.forEach((name, component) -> {
            if (composedOf.contains(name) && component instanceof final Map<?, ?> map) {
                composed.put(name, castMap(map));
            }
        });
        return composed;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(final Map<?, ?> map) {
        return (Map<String, Object>) map;
    }


    // --------------------------------------------------------------------------------


    /// An index template already agreed for an indexing pipeline's index.
    ///
    /// @param name              The template's name.
    /// @param reviewId          The review id of its request, kept for the session.
    /// @param agreedAt          When it was agreed, or null.
    /// @param xsltChanged       Whether the indexing XSLT changed since it was agreed.
    /// @param fromPlan          Whether it was built from the field plan alone (and the user committed none of their
    ///                          own in its place): built again from the current plan.
    /// @param body              Its body (empty if its request won't parse).
    /// @param components        The component templates it composes, by name.
    /// @param componentRequests Those component templates as kept with it (Dev Tools requests).
    record Agreed(String name,
                  String reviewId,
                  String agreedAt,
                  boolean xsltChanged,
                  boolean fromPlan,
                  Map<String, Object> body,
                  List<String> components,
                  List<String> componentRequests) {

    }


    // --------------------------------------------------------------------------------


    /// What [#agree] came to.
    ///
    /// @param round    The round to return in place of going on, or empty.
    /// @param answered The answer to whether the template is committed ([#COMMITTED] or [#NOT_YET]), where the form
    ///                 agreeing it asked it; empty to ask it after.
    record Agreement(Optional<Map<String, Object>> round, Optional<String> answered) {

        /// Nothing returned and nothing answered: already agreed.
        static final Agreement NONE = new Agreement(Optional.empty(), Optional.empty());
    }
}
