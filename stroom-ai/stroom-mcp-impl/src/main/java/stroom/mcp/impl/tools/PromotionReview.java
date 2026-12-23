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

import stroom.ai.impl.tools.sample.ToolJson;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/// What [PromoteBuildTool] shows the user before promoting: the layout to review in the chat, bound to its review id,
/// and what each promoted pipeline goes on processing.
class PromotionReview {

    /// The key of each new filter's feeds' streams in the review: how many, how large, from when to when. Left out
    /// of what the review is known by, as a live feed's change from one call to the next.
    static final String FEED_STREAMS = "feed_streams";

    // The approval's details the layout itself shows: the build, its folders, where each role goes, the tidy-up.
    private static final Set<String> IN_THE_LAYOUT = Set.of("build", "layout", "folders",
            "folder for each kind of document", "tidy-up after promotion");
    // The approval's detail of what each promoted pipeline goes on processing.
    private static final String PROCESSING = "what each pipeline will process";
    // The approval's detail of how every new filter reads, said under processing already where it is there.
    private static final String NEW_FILTERS = "new filters";

    private PromotionReview() {
        // Static methods only.
    }

    /// The layout as the user sees it right above the approval form: a heading, then the layout as a nested list of
    /// folders ([PromotionLayout#promotionList]), never a tree drawn in a code block, which a screen reader reads as
    /// noise.
    ///
    /// @param build  The build.
    /// @param listed The layout, as a nested list of folders, with its notes.
    /// @return The layout, as Markdown, after a sentence saying what promoting does (so the form's title heads it).
    static String layoutShown(final String build, final String listed) {
        return "Promoting build '" + build + "' moves its documents into the folders below and creates its processing "
               + "filters, turned off.\n\n#### Where the build's documents will go\n\n" + listed.strip();
    }

    /// The layout as the user sees it right above the approval form, then the approval's other details, each under
    /// a heading of its own, once: what the layout already shows (the build, its folders, where each role goes, the
    /// tidy-up) isn't listed again under it.
    ///
    /// @param build   The build.
    /// @param listed  The layout, as a nested list of folders, with its notes.
    /// @param details The approval's details, by label, e.g. `what each pipeline will process`: a list or a line each.
    /// @return The layout and the sections, as Markdown.
    static String layoutShown(final String build, final String listed, final Map<String, Object> details) {
        final StringBuilder sb = new StringBuilder(layoutShown(build, listed));
        final List<String> processing = details.get(PROCESSING) instanceof final List<?> list
                ? list.stream().map(String::valueOf).toList()
                : List.of();
        details.forEach((label, value) -> {
            if (IN_THE_LAYOUT.contains(label)
                || (NEW_FILTERS.equals(label) && processing.stream().anyMatch(line -> line.contains(
                    String.valueOf(value))))) {
                return;
            }
            final List<String> lines = value instanceof final List<?> list
                    ? list.stream().map(String::valueOf).toList()
                    : List.of(String.valueOf(value));
            if (lines.isEmpty()) {
                return;
            }
            sb.append("\n\n#### ").append(Character.toUpperCase(label.charAt(0))).append(label.substring(1))
                    .append("\n\n");
            sb.append(String.join("\n", lines.stream().map(line -> "- " + line).toList()));
        });
        return sb.toString();
    }

    /// The digest of everything a review shows but its hint (which says what to do next).
    ///
    /// @param review The review shown.
    /// @return Its digest.
    static String shownDigest(final Map<String, Object> review) {
        final Map<String, Object> shown = new TreeMap<>(review);
        shown.remove("hint");
        shown.remove(FEED_STREAMS);
        return Consent.reviewId(ToolJson.dumpsSortedKeys(shown));
    }

    /// What the latest layout shown for a build is remembered under, in the chat's workspace.
    ///
    /// @param build The build.
    /// @return What it is remembered under.
    static String shownTarget(final String build) {
        return "promotion:" + build;
    }

    /// The layout for the user to review, shown in the chat first: a list of moves crammed into a form is hard to
    /// read, and where things would go isn't plain. Passed on only with this layout's id (otherwise reviewed=true on
    /// the first call would let the user approve a form whose layout was never shown).
    ///
    /// @param build     The build.
    /// @param tree      The layout, as a tree of folders.
    /// @param bound     What the approval is bound to: its review id is this digest's.
    /// @param warnings  What the layout warns of.
    /// @param processed What each promoted pipeline goes on processing.
    /// @param roots     Where each role goes.
    /// @param rolesHint What changes where a role's documents go, or null.
    /// @param reviewed  The review id the call gave, if any.
    /// @return The review result.
    static Map<String, Object> review(final String build,
                                      final String tree,
                                      final String bound,
                                      final List<String> warnings,
                                      final List<String> processed,
                                      final List<PromotionRoleRoots.RoleRoot> roots,
                                      final String rolesHint,
                                      final Object reviewed) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "needs_review");
        result.put("build", build);
        result.put("layout", tree);
        result.put("review_id", Consent.reviewId(bound));
        if (!warnings.isEmpty()) {
            result.put("warnings", warnings);
        }
        if (!processed.isEmpty()) {
            result.put("processing_after_promotion", processed);
        }
        final List<Map<String, Object>> locations = new ArrayList<>();
        for (final PromotionRoleRoots.RoleRoot root : roots) {
            final Map<String, Object> location = new LinkedHashMap<>();
            location.put("role", root.role());
            location.put("folder", root.folder());
            location.put("why", root.why());
            location.put("options", root.options());
            locations.add(location);
        }
        if (!locations.isEmpty()) {
            result.put("role_locations", locations);
        }
        final boolean asked = roots.stream().allMatch(root -> !root.toAsk());
        // The approval form is the user's one confirmation (told to ask them to confirm the layout in the chat first,
        // the agent would ask, and the form ask again). Shown first all the same: the form takes only this layout's
        // review_id.
        result.put("hint", "Show the user the layout in your reply exactly as it is (a code block), with any "
                           + "warnings and the processing after promotion"
                           + (asked
                ? ". Then, in the same turn, without asking them anything or waiting for a reply,"
                : ". First ask them where each role's documents go (role_locations: the first option is proposed, "
                  + "the others are the feed's own folder or a folder the user names): their answer goes in "
                  + "destinations keyed by the role, then show the tree again; once it is settled, without "
                  + "asking them anything else,")
                           + " call promote_build again with the same destinations and reviewed='"
                           + Consent.reviewId(bound) + "' (this layout's review_id): its approval form is where "
                           + "they approve it or say what to change. If they change something (a folder: "
                           + "destinations by type or document uuid; a role's location: destinations keyed by the "
                           + "role, e.g. {'Indexing': '/Elastic Indices'}), call again with their changes and no "
                           + "reviewed: the new layout is shown the same way"
                           + (rolesHint == null
                ? "."
                : ". " + rolesHint) + Consent.reviewNote(reviewed));
        return result;
    }


    // --------------------------------------------------------------------------------
}
