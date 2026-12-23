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

import stroom.ai.impl.tools.FormPlaceholders;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.generation.ModuleChecks;
import stroom.ai.impl.tools.generation.SourceTypeModule;
import stroom.feed.shared.FeedDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/// Where each role of a build's documents goes at promotion: each role's root, from a destination, the user's
/// choice in a form (asked again while an answer is no folder) or a proposal, and the layout of the build's documents
/// in their role's and version's folders ([PromoteBuildTool]'s).
class PromotionRoleRoots {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(PromotionRoleRoots.class);

    // How a settled location is said in what an approval is bound to.
    private static final String SETTLED = "settled";

    // Why a role goes where a destination (or a location recorded but never chosen in a form) puts it.
    private static final String AS_GIVEN = "as given";
    // The last option of where a role goes: a folder the user types.
    private static final String OTHER_FOLDER = "Another folder (type it)";
    // The most times the form of where each role goes is asked in a call, while an answer is no folder.
    private static final int MAX_ROLE_ASKS = 3;

    private final BuildFacts facts;
    private final PromotionLayout layout;
    private final DocumentPlaces places;
    private final WriteGuard guard;
    private final BuildRecords buildRecords;
    private final Consent consent;
    private final DocumentAccess documentAccess;

    /// @param facts          Reads a pipeline's stage.
    /// @param layout         Lays the build's documents out in their role's and version's folders.
    /// @param places         Finds documents and production pipelines.
    /// @param guard          Resolves folders.
    /// @param buildRecords   Holds the role locations the user chose.
    /// @param consent        Asks the user where each role goes.
    /// @param documentAccess Reads the sibling feeds' folders.
    PromotionRoleRoots(final BuildFacts facts,
                       final PromotionLayout layout,
                       final DocumentPlaces places,
                       final WriteGuard guard,
                       final BuildRecords buildRecords,
                       final Consent consent,
                       final DocumentAccess documentAccess) {
        this.facts = facts;
        this.layout = layout;
        this.places = places;
        this.guard = guard;
        this.buildRecords = buildRecords;
        this.consent = consent;
        this.documentAccess = documentAccess;
    }

    /// The role a document is laid out under: its build role subfolder's, or for a pipeline at the build's top, its
    /// stage's. None for a feed (beside its source, never in a version's folder) or a working copy.
    ///
    /// @param doc The document, as the build lists it.
    /// @return Its role, or null.
    String roleOf(final Map<String, Object> doc) {
        if (FeedDoc.TYPE.equals(doc.get("type")) || doc.get("working_copy_of") != null) {
            return null;
        }
        if (doc.get("role") != null) {
            return String.valueOf(doc.get("role"));
        }
        if (PipelineDoc.TYPE.equals(doc.get("type"))) {
            final String stage = stageOrNone(String.valueOf(doc.get("uuid")));
            return stage == null
                    ? null
                    : PipelineShapes.STAGE_ROLES.get(stage);
        }
        return null;
    }

    /// An aggregated feed's module's role: a shared module's own (Common, Helpers), a group's XSLT its pipeline's; null
    /// for anything else.
    ///
    /// @param doc    The module, as the build lists it.
    /// @param marker Its mark, or null.
    /// @return Its role, or null.
    static String moduleRole(final Map<String, Object> doc, final ModuleChecks.Marker marker) {
        if (marker == null) {
            return null;
        }
        if (SourceTypeModule.COMMON.equals(marker.kind())) {
            return PromotionLayout.MODULE_ROLES.getFirst();
        }
        if (ModuleChecks.HELPERS.equals(marker.kind())) {
            return PromotionLayout.MODULE_ROLES.get(1);
        }
        if (SourceTypeModule.GROUP.equals(marker.kind())) {
            return NullSafe.nonBlankStringElse((String) doc.get("role"), WriteGuard.STAGE_ROLES.get("translation"));
        }
        return null;
    }

    /// Each role's root, for a build whose source's folder is known. Where forms can be shown, the user confirms each
    /// role's location in one form, the folder given (a destination keyed by the role, or the feed's own folder given
    /// for the feed), else the proposal, offered first, unless they chose it in a form in this build already (kept in
    /// the build's record with the folder their form offered first, so the approval's layout is the one reviewed).
    /// Without forms: a destination given, else what the user chose before, else the proposal (asked of the agent).
    /// The proposal: a new version's predecessor's root, else where the sibling feeds' pipelines of the role are,
    /// else the feed's own. A destination given replaces the choice recorded.
    ///
    /// @param call         The call.
    /// @param context      The call's context.
    /// @param build        The build.
    /// @param docs         The build's documents.
    /// @param plan         The layout's steps.
    /// @param destinations The destinations given.
    /// @param placed       What decides where the build's documents go.
    /// @param markers      The build's modules' marks, by UUID.
    /// @param asking       True if the user may be asked in a form now.
    /// @return Each role's root.
    List<RoleRoot> roleRoots(final ToolCall call,
                             final ToolCallContext context,
                             final String build,
                             final List<Map<String, Object>> docs,
                             final List<PromotionLayout.Step> plan,
                             final Map<String, String> destinations,
                             final PromoteBuildTool.Placed placed,
                             final Map<String, ModuleChecks.Marker> markers,
                             final boolean asking) {
        if (placed.source() == null || placed.source().own() == null) {
            return List.of();
        }
        final String feedFolder = placed.source().own();
        final String feedRoot = PromotionLayout.parentOf(feedFolder);
        final Set<String> roles = new LinkedHashSet<>();
        plan.stream()
                .filter(step -> PromotionLayout.MOVE.equals(step.action()) && isRole(WriteGuard.ROLES, step.role()))
                .forEach(step -> roles.add(step.role()));
        if (roles.isEmpty()) {
            return List.of();
        }
        final Map<String, String> byPredecessor = predecessorRoots(plan, feedFolder, placed.group());
        Map<String, String> bySiblings = null;
        final Map<String, String> proposals = new LinkedHashMap<>();
        final Map<String, String> whys = new LinkedHashMap<>();
        final Map<String, String> feedsOwn = new LinkedHashMap<>();
        for (final String role : roles) {
            String proposed = byPredecessor.get(role);
            String why = "proposed: where its earlier version is";
            if (proposed == null) {
                if (bySiblings == null) {
                    bySiblings = siblingRoots(feedFolder, placed.source().name());
                }
                proposed = bySiblings.get(role);
                why = "proposed: where the sibling feeds' " + role + " pipelines are";
            }
            if (proposed == null) {
                proposed = feedRoot;
                why = "proposed: the feed's own location";
            }
            proposals.put(role, proposed);
            whys.put(role, why);
            feedsOwn.put(role, feedRoot);
        }
        // Where each role is given to go: a destination keyed by the role, else the feed's own folder given for the
        // feed (so the user's correction, passed as {'Feed': <the feed's folder>}, doesn't leave their earlier choice
        // in place).
        final boolean feedsOwnGiven = feedsOwnFolderGiven(docs, destinations, placed.source());
        final Map<String, String> givenRoots = new LinkedHashMap<>();
        for (final String role : roles) {
            final String given = roleKeyed(destinations, role);
            if (given != null) {
                givenRoots.put(role, PromotionLayout.givenRoot(given, feedFolder));
            } else if (feedsOwnGiven) {
                givenRoots.put(role, feedRoot);
            }
        }
        // Where the forms can be shown, the user confirms each role's location in one, what was given (else the
        // proposal) offered first, unless they chose it in a form in this build already: an agent's destinations are
        // never taken as the user's choice.
        final boolean forms = asking && context.userQuestions().canAsk();
        final Map<String, Object> recorded = buildRecords.promotionRoots(build);
        final Set<String> checked = buildRecords.checkedPromotionRoots(build);
        final Map<String, String> chosenInForms = buildRecords.chosenPromotionRoots(build);
        final List<String> dropped = new ArrayList<>();
        final Map<String, Object> recordedRoots = new LinkedHashMap<>();
        for (final String role : roles) {
            Object chosen = recorded.get(role);
            final String recordedProblem = chosen instanceof final String root && !root.isBlank()
                                           && !checked.contains(role)
                    ? recordedFolderProblem(root)
                    : null;
            if (recordedProblem != null) {
                // Recorded before typed answers were checked (e.g. "System/feed's location"): never laid out as the
                // user's choice, but dropped and asked again.
                LOGGER.debug(() -> LogUtil.message("Role location {} for build {} dropped: {}", role, build,
                        recordedProblem));
                buildRecords.forgetPromotionRoot(build, role);
                dropped.add("The location recorded for " + role + ", '" + chosen + "', " + recordedProblem
                            + ": choose again.");
                chosen = null;
            }
            if (chosen instanceof final String root && !root.isBlank()) {
                recordedRoots.put(role, root);
            }
        }
        // What each role's form offers first: what was given, else a location recorded but not chosen in a form, else
        // the proposal.
        final Map<String, String> offered = new LinkedHashMap<>();
        final Map<String, String> offeredWhys = new LinkedHashMap<>();
        for (final String role : roles) {
            if (givenRoots.containsKey(role)) {
                offered.put(role, givenRoots.get(role));
                offeredWhys.put(role, roleKeyed(destinations, role) != null
                        ? AS_GIVEN
                        : AS_GIVEN + ": the feed's own folder");
            } else if (recordedRoots.get(role) instanceof final String root && !chosenInForms.containsKey(role)) {
                offered.put(role, PromotionLayout.ownRoot(root, feedFolder));
                offeredWhys.put(role, AS_GIVEN);
            } else {
                offered.put(role, proposals.get(role));
                offeredWhys.put(role, whys.get(role));
            }
        }
        // Each option shown as the folder it gives (otherwise "System/Feeds", the folder holding the feed's, is read as
        // the wrong place), as the layout puts the role's pipeline.
        final Map<String, String> proposedFolders = trialFolders(plan, proposals, placed, markers);
        final Map<String, String> ownFolders = trialFolders(plan, feedsOwn, placed, markers);
        final Map<String, String> offeredFolders = trialFolders(plan, offered, placed, markers);
        final List<RoleRoot> out = new ArrayList<>();
        final Map<String, Consent.OpenQuestion> questions = new LinkedHashMap<>();
        final Map<String, Map<String, String>> rootByLabel = new LinkedHashMap<>();
        for (final String role : roles) {
            final String proposed = proposals.get(role);
            final String given = givenRoots.get(role);
            final Object chosen = recordedRoots.get(role);
            final List<String> options = new ArrayList<>(List.of(proposedFolders.get(role)));
            if (!PromotionLayout.sameFolder(proposed, feedRoot)) {
                options.add(ownFolders.get(role));
            }
            // The user's choice in a form stands while what is given is the same folder, or the one their form
            // offered first.
            final String offeredWhenChosen = chosenInForms.get(role);
            final boolean userSettled = offeredWhenChosen != null && chosen instanceof final String root
                                        && (given == null || PromotionLayout.sameFolder(given, root)
                                            || PromotionLayout.sameFolder(given, offeredWhenChosen));
            if (given != null && !userSettled) {
                record(build, role, given, chosen);
            }
            if (userSettled) {
                out.add(new RoleRoot(role, PromotionLayout.ownRoot((String) chosen, feedFolder), "as you chose",
                        options, false, null));
            } else if (forms) {
                // Asked, what was given (or the proposal) offered first.
                final String first = offered.get(role);
                out.add(new RoleRoot(role, first, offeredWhys.get(role), options, true, null));
                final Map<String, String> labels = new LinkedHashMap<>();
                final Map<String, Consent.OptionNote> notes = new LinkedHashMap<>();
                addOption(labels, notes, offeredFolders.get(role), first, feedRoot, offeredWhys.get(role));
                addOption(labels, notes, proposedFolders.get(role), proposed, feedRoot, whys.get(role));
                addOption(labels, notes, ownFolders.get(role), feedRoot, feedRoot, null);
                questions.put(role, roleQuestion(role, feedFolder, labels, notes));
                rootByLabel.put(role, labels);
            } else if (given != null) {
                out.add(new RoleRoot(role, given, offeredWhys.get(role), options, false, null));
            } else if (chosen instanceof final String root) {
                out.add(new RoleRoot(role, PromotionLayout.ownRoot(root, feedFolder), "as you chose", options,
                        false, null));
            } else {
                out.add(new RoleRoot(role, proposed, whys.get(role), options, true, null));
                if (asking) {
                    final Map<String, String> labels = new LinkedHashMap<>();
                    final Map<String, Consent.OptionNote> notes = new LinkedHashMap<>();
                    addOption(labels, notes, proposedFolders.get(role), proposed, feedRoot, whys.get(role));
                    addOption(labels, notes, ownFolders.get(role), feedRoot, feedRoot, null);
                    questions.put(role, roleQuestion(role, feedFolder, labels, notes));
                    rootByLabel.put(role, labels);
                }
            }
        }
        if (!questions.isEmpty() && context.userQuestions().canShow()) {
            // The layout as proposed, shown right above the folder form, so no folder is chosen unseen.
            final Map<String, String> proposedRoots = new LinkedHashMap<>();
            out.forEach(root -> proposedRoots.put(root.role(), root.root()));
            final List<PromotionLayout.Step> trial = new ArrayList<>(plan);
            layOut(trial, proposedRoots, placed, markers);
            final String listed = layout.promotionList(trial.stream()
                    .filter(step -> PromotionLayout.MOVE.equals(step.action()))
                    .toList(), List.of(), Set.of(), path -> null);
            context.userQuestions().show(call.name(), call.id(), "proposed-layout-" + Consent.reviewId(listed),
                    "#### Where the build's documents would go, as proposed\n\n" + listed);
        }
        askRoleRoots(call, context, build, feedFolder, questions, rootByLabel, offered,
                feedKeyCoversRoles(docs, placed.source()), dropped).forEach((role, root) ->
                out.replaceAll(each -> each.role().equals(role)
                        ? new RoleRoot(role, root, "as you chose", each.options(), false, null)
                        : each));
        return out;
    }

    // An option of where a role goes, added once: a folder already offered (the one given, say, the same as the
    // proposal) isn't offered twice.
    private static void addOption(final Map<String, String> labels,
                                  final Map<String, Consent.OptionNote> notes,
                                  final String folder,
                                  final String root,
                                  final String feedRoot,
                                  final String why) {
        if (labels.values().stream().anyMatch(offered -> PromotionLayout.sameFolder(offered, root))) {
            return;
        }
        final String label = optionLabel(folder, root, feedRoot, why);
        labels.put(label, root);
        optionWhy(root, feedRoot, why).ifPresent(note -> notes.put(label, new Consent.OptionNote(note, null, null)));
    }

    // The question of where a role's documents go, its options as labelled.
    private static Consent.OpenQuestion roleQuestion(final String role,
                                                     final String feedFolder,
                                                     final Map<String, String> labels,
                                                     final Map<String, Consent.OptionNote> notes) {
        final String what = documentsOf(role);
        final String typedTitle = what + ", another folder: the full path, e.g. System/Elastic Indices/"
                                  + PromotionLayout.lastPart(feedFolder) + "/V1.0";
        return new Consent.OpenQuestion(what, new ArrayList<>(labels.keySet()), OTHER_FOLDER, typedTitle, notes,
                List.of(), null, null, null)
                .withPlaceholder(FormPlaceholders.of(null, "the full path of the folder"));
    }

    /// What a role's documents are, in words the user knows, as a folder form's field names them.
    ///
    /// @param role A role, e.g. `Indexing`.
    /// @return E.g. `Indexing pipeline and index`; the role itself for one not known.
    static String documentsOf(final String role) {
        return switch (NullSafe.string(role)) {
            case "Events" -> "Translation pipeline";
            case "Records" -> "Records pipeline";
            case "Indexing" -> "Indexing pipeline and index";
            case "CEF" -> "CEF pipeline";
            case "Reference" -> "Reference data pipeline";
            case "Common" -> "Common XSLT modules";
            case "Helpers" -> "Helper XSLT modules";
            default -> role;
        };
    }

    // Each role's root the user chose in a form, recorded with the folder the form offered first; none where the form
    // can't be shown. An answer that is no
    // folder (e.g. "feed's location" typed, taken for a folder) is never recorded nor used: the form is asked again,
    // saying why, and after MAX_ROLE_ASKS the call is refused.
    private Map<String, String> askRoleRoots(final ToolCall call,
                                             final ToolCallContext context,
                                             final String build,
                                             final String feedFolder,
                                             final Map<String, Consent.OpenQuestion> questions,
                                             final Map<String, Map<String, String>> rootByLabel,
                                             final Map<String, String> offered,
                                             final boolean feedKeyCovers,
                                             final List<String> dropped) {
        if (questions.isEmpty()) {
            return Map.of();
        }
        final String asked = "Choose where build '" + build + "''s documents go once it is promoted. The proposed "
                             + "folders follow the feed's folder; to use another, choose '" + OTHER_FOLDER
                             + "' and type its full path.";
        String intro = dropped.isEmpty()
                ? asked
                : String.join(" ", dropped) + " " + asked;
        for (int n = 1; n <= MAX_ROLE_ASKS; n++) {
            // Each round a form of its own: the same questions, only the intro changed, would be the same form,
            // given the answer just refused again.
            final Optional<Map<String, String>> answered = consent.chooseOrTypeEach(call,
                    context.formTitled("Promotion folders"),
                    ToolName.PROMOTE_BUILD.id(), intro, questions, n);
            if (answered.isEmpty()) {
                return Map.of();
            }
            final Map<String, String> chosen = new LinkedHashMap<>();
            final List<String> problems = new ArrayList<>();
            answered.get().forEach((role, answer) -> {
                final String root = rootByLabel.get(role).get(answer);
                final String problem = root != null
                        ? null
                        : typedFolderProblem(answer);
                if (root != null) {
                    chosen.put(role, root);
                } else if (problem == null) {
                    chosen.put(role, PromotionLayout.givenRoot(answer, feedFolder));
                } else {
                    problems.add(role + ": " + problem);
                }
            });
            if (problems.isEmpty()) {
                chosen.forEach((role, root) -> buildRecords.rememberChosenPromotionRoot(build, role, root,
                        offered.get(role)));
                return chosen;
            }
            LOGGER.debug(() -> LogUtil.message("Role locations for build {} not folders: {}", build, problems));
            if (n == MAX_ROLE_ASKS) {
                throw new ToolRefusal("The user's answers for where the build's documents go are not folders ("
                                      + String.join("; ", problems) + "): nothing was recorded or moved. Ask the "
                                      + "user in the chat which folder each role's documents go in. "
                                      + roleKeysHint(feedFolder, questions.keySet(), feedKeyCovers));
            }
            intro = "Not a folder: " + String.join("; ", problems) + ". " + asked + " (Asked again: " + (n + 1)
                    + " of " + MAX_ROLE_ASKS + ".)";
        }
        return Map.of();
    }

    // Why what the user typed for a role's location can't be used as a folder, or null if it can: a path (with a
    // '/'), or the name of a folder in System.
    private String typedFolderProblem(final String typed) {
        if (OTHER_FOLDER.equals(typed) || NullSafe.isBlankString(typed)) {
            return "'" + OTHER_FOLDER + "' was chosen, but no folder was typed";
        }
        try {
            if (typed.contains("/") || guard.resolveFolder(typed).missing().isEmpty()) {
                // A path, or a folder in System.
                WriteGuard.folderParts(typed);
                return null;
            }
        } catch (final ToolRefusal e) {
            // No folder: said below.
        }
        return "'" + typed + "' is no folder path (e.g. System/Elastic Indices), nor a folder in System";
    }

    // Why a role's location recorded can't be used as a folder, or null if it can: as a typed answer is checked
    // ([#typedFolderProblem]), read from System, as it was recorded.
    private String recordedFolderProblem(final String root) {
        final String path = root.strip();
        final String fromSystem = path.regionMatches(true, 0, "System/", 0, "System/".length())
                ? path.substring("System/".length())
                : path;
        return fromSystem.isBlank()
                ? null
                : typedFolderProblem(fromSystem) == null
                        ? null
                        : "is no folder path (e.g. System/Elastic Indices), nor a folder in System";
    }

    // A role's root recorded, replacing the one recorded before, where it differs.
    private void record(final String build, final String role, final String root, final Object recorded) {
        if (!(recorded instanceof final String before) || !PromotionLayout.sameFolder(before, root)) {
            buildRecords.rememberPromotionRoot(build, role, root);
        }
    }

    /// An option of where a role goes: the folder its pipeline goes in, with a short tag saying what it is (option
    /// labels short, why it is proposed said under it, [#optionWhy]).
    ///
    /// @param folder   The folder the role's pipeline goes in.
    /// @param root     The role's root it stands for.
    /// @param feedRoot The feed's own location.
    /// @param why      Why the root is proposed (`proposed: ...`), or null for none.
    /// @return The label, e.g. `System/Feeds/Acme/Indexing/V1.0 (proposed, under the feed's folder)`: a folder under
    /// the feed's is never called the feed's folder.
    static String optionLabel(final String folder,
                              final String root,
                              final String feedRoot,
                              final String why) {
        final String where;
        if (PromotionLayout.sameFolder(root, feedRoot)) {
            where = "under the feed's folder";
        } else if (why != null && why.contains("earlier version")) {
            where = "beside its earlier version";
        } else if (why != null && why.contains("sibling feeds")) {
            where = "beside the sibling feeds'";
        } else {
            where = null;
        }
        final boolean proposed = why != null && why.startsWith("proposed");
        if (where == null) {
            return folder;
        }
        return folder + " (" + (proposed
                ? "proposed, "
                : "") + where + ")";
    }

    /// Why a role's root is proposed, said under its option, where its label's tag doesn't say it all.
    ///
    /// @param root     The role's root proposed.
    /// @param feedRoot The feed's own location.
    /// @param why      Why it is proposed (`proposed: ...`), or null.
    /// @return One short sentence, e.g. `Where the sibling feeds' Indexing pipelines are.`; empty for the feed's
    /// own location proposed for want of another.
    static Optional<String> optionWhy(final String root, final String feedRoot, final String why) {
        if (why == null || why.endsWith("the feed's own location") || why.startsWith(AS_GIVEN)) {
            return Optional.empty();
        }
        final String reason = why.replace("proposed: ", "");
        return Optional.of(PromotionLayout.sameFolder(root, feedRoot)
                ? "The feed's own folder, " + reason + "."
                : Character.toUpperCase(reason.charAt(0)) + reason.substring(1) + ".");
    }

    // The folder each role's (first) pipeline goes in, its root as given: the layout tried on a copy of the plan.
    private Map<String, String> trialFolders(final List<PromotionLayout.Step> plan,
                                             final Map<String, String> rootByRole,
                                             final PromoteBuildTool.Placed placed,
                                             final Map<String, ModuleChecks.Marker> markers) {
        final List<PromotionLayout.Step> trial = new ArrayList<>(plan);
        layOut(trial, rootByRole, placed, markers);
        final Map<String, String> out = new LinkedHashMap<>();
        rootByRole.forEach((role, root) -> out.put(role, pipelineFolder(trial, role).orElseGet(() ->
                PromotionLayout.rolePath(placed.source().own(), root, placed.group() == null
                        ? null
                        : placed.group().name(), role, PromotionLayout.FIRST_VERSION))));
        return out;
    }

    // The folder a role's first pipeline moves to, as laid out.
    private static Optional<String> pipelineFolder(final List<PromotionLayout.Step> plan, final String role) {
        return plan.stream()
                .filter(step -> PromotionLayout.MOVE.equals(step.action()) && role.equals(step.role())
                                && PipelineDoc.TYPE.equals(step.doc().get("type")) && step.target() != null)
                .map(PromotionLayout.Step::target)
                .findFirst();
    }

    /// Each role's root with the folder its pipeline goes in, as laid out.
    ///
    /// @param roots Each role's root.
    /// @param plan  The layout's steps, laid out.
    /// @return Each role's root with its folder.
    static List<RoleRoot> withFolders(final List<RoleRoot> roots, final List<PromotionLayout.Step> plan) {
        return roots.stream()
                .map(root -> new RoleRoot(root.role(), root.root(), root.why(), root.options(), root.toAsk(),
                        pipelineFolder(plan, root.role()).orElse(root.root())))
                .toList();
    }

    // Whether the feed's own folder is given for a feed already in production: under its type, Feed, its name or its
    // document's uuid. Such a destination moves nothing, so it can only say where the roles go. A feed the build makes
    // is placed by it, so there it says nothing of the roles: a role key does.
    private boolean feedsOwnFolderGiven(final List<Map<String, Object>> docs,
                                        final Map<String, String> destinations,
                                        final PromoteBuildTool.Source source) {
        if (!feedKeyCoversRoles(docs, source)) {
            return false;
        }
        final Set<String> keys = new LinkedHashSet<>();
        keys.add(FeedDoc.TYPE.toLowerCase(Locale.ROOT));
        keys.add(source.name().toLowerCase(Locale.ROOT));
        places.named(FeedDoc.TYPE, source.name())
                .forEach(ref -> keys.add(NullSafe.string(ref.getUuid()).toLowerCase(Locale.ROOT)));
        return destinations.entrySet().stream()
                .anyMatch(entry -> keys.contains(entry.getKey().strip().toLowerCase(Locale.ROOT))
                                   && NullSafe.isNonBlankString(entry.getValue())
                                   && !entry.getValue().strip().equals("/")
                                   && PromotionLayout.sameFolder(entry.getValue(), source.own()));
    }

    /// Whether the build's source feed is in production, not one the build makes: the Feed key then says where the
    /// roles go.
    ///
    /// @param docs   The build's documents.
    /// @param source The build's source, or null.
    /// @return True if the Feed key says where the roles go.
    static boolean feedKeyCoversRoles(final List<Map<String, Object>> docs, final PromoteBuildTool.Source source) {
        return source != null && PromoteBuildTool.ofType(docs, FeedDoc.TYPE).stream()
                .noneMatch(doc -> source.name().equalsIgnoreCase(String.valueOf(doc.get("name"))));
    }

    /// What changes where a role's documents go, for the agent.
    ///
    /// @param feedFolder    The feed's folder.
    /// @param roles         The roles.
    /// @param feedKeyCovers True if the Feed key says where the roles go.
    /// @return The hint.
    static String roleKeysHint(final String feedFolder,
                               final Collection<String> roles,
                               final boolean feedKeyCovers) {
        return "To change where a role's documents go, call promote_build again with no reviewed and destinations "
               + "keyed by the role (" + String.join(", ", roles) + "): the folder to hold "
               + PromotionLayout.lastPart(feedFolder) + "/<version>, or the folder the layout showed for it; the "
               + "feed's own folder ('" + feedFolder + "') " + (feedKeyCovers
                ? "under Feed (or under a role) puts every role it covers"
                : "under a role puts it") + " in " + feedFolder + "/<Role>/<version>.";
    }

    /// Whether a role (or null) is one of these.
    ///
    /// @param roles The roles.
    /// @param role  The role, or null.
    /// @return True if it is one of them.
    static boolean isRole(final List<String> roles, final String role) {
        return role != null && roles.contains(role);
    }

    // A destination keyed by a role (any case), or null.
    private static String roleKeyed(final Map<String, String> destinations, final String role) {
        return destinations.entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(role) && NullSafe.isNonBlankString(entry.getValue()))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);
    }

    // The roots of the roles of the build's new versions, from their predecessors' folders.
    private Map<String, String> predecessorRoots(final List<PromotionLayout.Step> plan,
                                                 final String feedFolder,
                                                 final PromoteBuildTool.GroupPlace group) {
        final Map<String, String> out = new LinkedHashMap<>();
        for (final PromotionLayout.Step step : plan) {
            if (PromotionLayout.MOVE.equals(step.action()) && isRole(WriteGuard.ROLES, step.role())
                && PipelineDoc.TYPE.equals(step.doc().get("type"))) {
                layout.predecessorFolder(step.doc()).ifPresent(folder -> out.putIfAbsent(step.role(),
                        PromotionLayout.rootOf(PromotionLayout.predecessor(folder), feedFolder, group == null
                                ? null
                                : group.name())));
            }
        }
        return out;
    }

    // Where the sibling feeds' production pipelines of each role are (none in a build or a template another inherits
    // from). Never a reason for promotion to fail: without them, the feed's own location is proposed.
    private Map<String, String> siblingRoots(final String feedFolder, final String source) {
        try {
            final Set<String> siblings = new SourceFolders(guard, documentAccess).siblings(
                    PromotionLayout.parentOf(feedFolder), feedFolder, source);
            if (siblings.isEmpty()) {
                return Map.of();
            }
            final Map<String, PipelineIndex.Entry> pipelines = places.pipelines();
            final Set<String> parents = new LinkedHashSet<>();
            pipelines.values().forEach(entry -> {
                if (entry.parentUuid() != null) {
                    parents.add(entry.parentUuid());
                }
            });
            final String workspace = PipelineIndex.SYSTEM + "/" + guard.workspaceFolder();
            return PromotionLayout.siblingRoots(pipelines.values(), siblings, uuid -> {
                final String stage = stageOrNone(uuid);
                return stage == null
                        ? null
                        : PipelineShapes.STAGE_ROLES.get(stage);
            }, entry -> parents.contains(entry.uuid()) || entry.path().equals(workspace)
                        || entry.path().startsWith(workspace + "/"));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No sibling feeds' pipelines read for {}: {}", feedFolder,
                    e.getMessage()));
            return Map.of();
        }
    }

    /// Each document of a role put in its role's and version's folder (PromotionLayout.layOut), each role's root as
    /// chosen. What the layout warns of, for the user.
    ///
    /// @param plan       The layout's steps, laid out in place.
    /// @param rootByRole Each role's root.
    /// @param placed     What decides where the build's documents go.
    /// @param markers    The build's modules' marks, by UUID.
    /// @return What the layout warns of.
    List<String> layOut(final List<PromotionLayout.Step> plan,
                        final Map<String, String> rootByRole,
                        final PromoteBuildTool.Placed placed,
                        final Map<String, ModuleChecks.Marker> markers) {
        // The names a pipeline's name may hold whose version tokens are theirs.
        final List<String> held = Stream.concat(placed.sources().stream(), Stream.ofNullable(placed.source())
                .map(PromoteBuildTool.Source::name)).toList();
        return layout.layOut(plan, rootByRole, placed.source() == null
                ? null
                : placed.source().own(), placed.group() == null
                ? null
                : placed.group().name(), step -> groupOf(step, placed, markers), held);
    }

    // The source type group a document of a role is laid out under: a group XSLT's own (by its mark: another
    // group's, the build may hold), else the build's group's; null in a build of none.
    private static String groupOf(final PromotionLayout.Step step,
                                  final PromoteBuildTool.Placed placed,
                                  final Map<String, ModuleChecks.Marker> markers) {
        final ModuleChecks.Marker marker = markers.get(String.valueOf(step.doc().get("uuid")));
        if (marker != null && SourceTypeModule.GROUP.equals(marker.kind())
            && NullSafe.isNonBlankString(marker.name())) {
            return marker.name().strip().replace('/', '-');
        }
        return placed.group() != null && isRole(WriteGuard.ROLES, step.role())
                ? placed.group().name()
                : null;
    }

    /// What the layout says of each role's location, so the review (and the approval bound to it) covers them.
    ///
    /// @param roots Each role's root.
    /// @return The note, or empty if there are no roles.
    static String rootsNote(final List<RoleRoot> roots) {
        if (roots.isEmpty()) {
            return "";
        }
        return "\n\nWhere each kind of document goes:\n" + String.join("\n",
                roots.stream().map(root -> "- " + root.role() + ": " + root.folder() + " (" + root.why() + ")")
                        .toList());
    }

    /// What an approval is bound to of each role's location: as [#rootsNote] says it, a location settled (given, or
    /// chosen by the user) said alike whoever settled it, so the same locations given again keep the review id.
    ///
    /// @param roots Each role's root.
    /// @return The note, or empty if there are no roles.
    static String rootsBound(final List<RoleRoot> roots) {
        return rootsNote(roots.stream()
                .map(root -> root.toAsk()
                        ? root
                        : new RoleRoot(root.role(), root.root(), SETTLED, root.options(), false, root.folder()))
                .toList());
    }

    /// A pipeline's stage, or null for one Stroom can't load (a choice then made without it, not a failure).
    ///
    /// @param pipelineUuid The pipeline's UUID.
    /// @return Its stage, or null.
    String stageOrNone(final String pipelineUuid) {
        try {
            return facts.pipelineShape(pipelineUuid).stage();
        } catch (final PipelineUnreadableException e) {
            return null;
        }
    }


    // --------------------------------------------------------------------------------


    /// A role's root: the folder holding the feed's folder for that role (the feed's own location, or the feed's
    /// folder itself, keeps them in `<feed>/<Role>/<version>`; another, `<root>/<feed>/<version>`).
    ///
    /// @param role    The role, e.g. `Indexing`.
    /// @param root    The root chosen, from System.
    /// @param why     Where it came from, for the user.
    /// @param options The folders offered, as the role's pipeline would go in each: the proposal first, then the
    ///                feed's own folder where it differs (the user may name another).
    /// @param toAsk   True if it is the proposal, the user not asked yet.
    /// @param folder  The folder the role's pipeline goes in, as laid out; null until it is.
    record RoleRoot(String role, String root, String why, List<String> options, boolean toAsk, String folder) {

    }
}
