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

import stroom.mcp.impl.McpTestClient;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import io.modelcontextprotocol.spec.McpSchema.ElicitFormRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/// The plan's catalogue step taken as an agent and user would who take the draft's seed as it is, through any MCP
/// client: shared by the e2e suites ([AbstractE2eTest#cataloguedAsSeeded]) and the onboarding suite outside their
/// package. Written against the `catalogue_event_types` contract (stroom-ai/DESIGN.md, Event type catalogue,
/// Contracts).
public final class CatalogueSteps {

    /// The status of catalogue_event_types' documented step, which asks for the agent's alignment.
    static final String DOCUMENTED_STEP = "documented_step";
    /// The status of catalogue_event_types asking for descriptions drawing on the vendor's, for merged event types
    /// whose description differs from it.
    static final String DOCUMENTED_DESCRIPTIONS = "documented_descriptions";
    /// The argument giving the agent's alignment of the documentation.
    static final String DOCUMENTED_ALIGNMENT = "documented_alignment";
    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(CatalogueSteps.class);

    /// The tool that catalogues a source's event types.
    public static final String CATALOGUE = "catalogue_event_types";

    // How many confirmation rounds a catalogue may take (sets of ten, then the catch-all).
    private static final int MAX_ROUNDS = 80;
    // The form asking whether a catalogue of no event types goes on, and its answer that it does (as
    // CatalogueEventTypesTool asks it).
    private static final String NONE_CATALOGUED = "No event types are catalogued";
    private static final String ALL_TO_CATCH_ALL = "Yes: go on, every record translated as the catch-all says";

    private CatalogueSteps() {
        // Static only.
    }

    /// The draft's seed taken as it is: the seed's event types added, each the check says may be several (and so
    /// can't be confirmed) said to be one, every set confirmed in its form, then the catch-all.
    ///
    /// @param mcp     The client (one that shows forms, or not: a `needs_review` round is answered with its review
    ///                id).
    /// @param build   The build.
    /// @param streams The sample streams.
    /// @return The last catalogue_event_types answer (its `next` the plan's following step).
    public static Map<String, Object> cataloguedAsSeeded(final McpTestClient mcp,
                                                         final String build,
                                                         final List<?> streams) {
        return cataloguedAsSeeded(mcp, build, streams, null);
    }

    /// As [#cataloguedAsSeeded(McpTestClient, String, List)], answering the check's `unplaced` as an agent would:
    /// an event type whose action element needs a User (an Authenticate, say) is given the records' user field at
    /// `User/Id` (the seed's event types are recorded one by one, and the seed places nothing
    /// there).
    ///
    /// @param mcp       The client.
    /// @param build     The build.
    /// @param streams   The sample streams.
    /// @param userField The records' field holding the user, or null to place nothing.
    /// @return The last catalogue_event_types answer (its `next` the plan's following step).
    @SuppressWarnings("unchecked")
    public static Map<String, Object> cataloguedAsSeeded(final McpTestClient mcp,
                                                         final String build,
                                                         final List<?> streams,
                                                         final String userField) {
        final Map<String, Object> listed = mcp.json(CATALOGUE, args("build", build, "stream_ids", streams));
        dump("listed", listed);
        assertThat(listed.get("evidence")).as("the evidence of %s", listed).isInstanceOf(Map.class);
        final Object seed = ((Map<String, Object>) listed.get("evidence")).get("seed");
        assertThat(seed).as("the draft's seed in %s", listed).isInstanceOf(List.class);
        final List<Map<String, Object>> proposals = new ArrayList<>();
        for (final Map<String, Object> seeded : (List<Map<String, Object>>) seed) {
            final Map<String, Object> proposal = new LinkedHashMap<>(seeded);
            proposal.put("op", "add");
            proposals.add(proposal);
        }
        if (!proposals.isEmpty()) {
            final Map<String, Object> checked = mcp.json(CATALOGUE, args("build", build, "stream_ids", streams,
                    "proposals", proposals));
            dump("seeded", checked);
            final List<Map<String, Object>> saidToBeOne = new ArrayList<>();
            for (final Map<String, Object> several : severalOf(checked)) {
                saidToBeOne.add(args("op", "change", "type_id", several.get("type_id"), "one_type_because",
                        "E2E: taken as the draft seeded it"));
            }
            Map<String, Object> last = checked;
            if (!saidToBeOne.isEmpty()) {
                last = mcp.json(CATALOGUE, args("build", build, "stream_ids", streams, "proposals", saidToBeOne));
            }
            final List<Map<String, Object>> placed = userPlaced(last, proposals, userField);
            if (!placed.isEmpty()) {
                dump("placed", mcp.json(CATALOGUE, args("build", build, "stream_ids", streams, "proposals",
                        placed)));
            }
        }
        return confirmedCatalogue(mcp, build);
    }

    /// Every set of the build's catalogue put to the user (`confirm=true`) until the catch-all is confirmed: each
    /// form answered by the client's user, a `needs_review` answered with its review id, the catch-all agreed with
    /// a reason (asked only when some records are uncatalogued; with none, it stands with no form).
    ///
    /// @param mcp   The client.
    /// @param build The build.
    /// @return The last answer.
    public static Map<String, Object> confirmedCatalogue(final McpTestClient mcp, final String build) {
        // A catalogue of no event types (every record the catch-all's) goes on as the test means it: the form asking
        // whether it should is answered so; every other form as the client would.
        final Function<ElicitFormRequest, ElicitResult> was = mcp.answering();
        mcp.answeringWith(form -> String.valueOf(form.message()).contains(NONE_CATALOGUED)
                ? AbstractE2eTest.choosing(ALL_TO_CATCH_ALL).apply(form)
                : was.apply(form));
        try {
            return confirmedInRounds(mcp, build);
        } finally {
            mcp.answeringWith(was);
        }
    }

    // Every set confirmed in turn, then the catch-all.
    private static Map<String, Object> confirmedInRounds(final McpTestClient mcp, final String build) {
        Object reviewed = null;
        Object alignment = null;
        for (int round = 0; round < MAX_ROUNDS; round++) {
            final Map<String, Object> result = mcp.json(CATALOGUE, args("build", build, "confirm", true,
                    "reviewed", reviewed, "catch_all", Map.of("allow_unknown",
                            "E2E: records no event type recognises are kept as Unknown"), DOCUMENTED_ALIGNMENT,
                    alignment));
            final String status = String.valueOf(result.get("status"));
            reviewed = null;
            // The documented step: nothing of the documentation aligned (a test means no more of it).
            alignment = DOCUMENTED_STEP.equals(status)
                    ? Map.of()
                    : null;
            if (DOCUMENTED_STEP.equals(status) || DOCUMENTED_DESCRIPTIONS.equals(status)) {
                // Asked for descriptions drawing on the vendor's: none suggested, the user's form follows.
                continue;
            }
            if ("needs_review".equals(status)) {
                reviewed = result.get("review_id");
            } else if (!"needs_confirmation".equals(status) && !confirmsAgain(result)) {
                dump("confirmed", result);
                assertThat(status).as("the catalogue confirmed: %s", result).isEqualTo("confirmed");
                return result;
            }
        }
        throw new AssertionError("The catalogue of " + build + " still asked after " + MAX_ROUNDS + " rounds");
    }

    /// @param result A catalogue_event_types answer.
    /// @return The event types its check says may be several and that can't be confirmed so (blocking).
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> severalOf(final Map<String, Object> result) {
        if (!(result.get("check") instanceof final Map<?, ?> check)
            || !(check.get("several") instanceof final List<?> several)) {
            return List.of();
        }
        return ((List<Map<String, Object>>) several).stream()
                .filter(each -> Boolean.TRUE.equals(each.get("blocking")))
                .toList();
    }

    // The changes placing the user at User/Id in each event type the check says needs a User: its seeded placements
    // kept (a change's placements replace the list); none without a user field.
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> userPlaced(final Map<String, Object> result,
                                                        final List<Map<String, Object>> proposals,
                                                        final String userField) {
        if (userField == null || !(result.get("check") instanceof final Map<?, ?> check)
            || !(check.get("unplaced") instanceof final List<?> unplaced)) {
            return List.of();
        }
        final List<Map<String, Object>> out = new ArrayList<>();
        final List<Object> done = new ArrayList<>();
        for (final Map<String, Object> problem : (List<Map<String, Object>>) unplaced) {
            final Object typeId = problem.get("type_id");
            if (done.contains(typeId) || !String.valueOf(problem.get("problem")).contains("needs one of User")) {
                continue;
            }
            done.add(typeId);
            final List<Object> placements = new ArrayList<>();
            proposals.stream()
                    .filter(proposal -> typeId != null && typeId.equals(proposal.get("type_id")))
                    .findFirst()
                    .ifPresent(proposal -> {
                        if (proposal.get("placements") instanceof final List<?> seeded) {
                            placements.addAll(seeded);
                        }
                    });
            placements.add(Map.of("path", "User/Id", "field", userField));
            out.add(args("op", "change", "type_id", typeId, "placements", placements));
        }
        return out;
    }

    // Whether an answer's next is to confirm the build's catalogue again (its next set, or the catch-all).
    private static boolean confirmsAgain(final Map<String, Object> result) {
        return result.get("next") instanceof final Map<?, ?> next
               && next.get("call") instanceof final Map<?, ?> call
               && CATALOGUE.equals(call.get("tool"))
               && call.get("arguments") instanceof final Map<?, ?> arguments
               && Boolean.TRUE.equals(arguments.get("confirm"));
    }

    // Keys and values, in turn, nulls left out.
    private static Map<String, Object> args(final Object... pairs) {
        final Map<String, Object> args = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                args.put((String) pairs[i], pairs[i + 1]);
            }
        }
        return args;
    }

    private static void dump(final String step, final Object result) {
        LOGGER.info(() -> LogUtil.message("{} {}: {}", CATALOGUE, step, JsonUtil.writeValueAsString(result, true)));
    }
}
