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
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.time.ToolTimeZone;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/// What [PromoteBuildTool] shows the user before promoting: the layout to review in the chat, bound to its review id,
/// and the form of which streams a new version's filter reads.
class PromotionReview {

    // What a new version's filter reads, the recommended first.
    private static final List<String> BACKFILL_OPTIONS = List.of("From now on (recommended): streams arriving "
                                                                 + "after promotion",
            "Everything (backfill): existing streams too", "From a date: I'll give it");

    // What reading everything does, shown in the chat before the form asking which streams a new version reads.
    private static final String BACKFILL_DETAIL = "Enabled, a filter reading everything reprocesses the whole feed, so "
                                                  + "both versions' Events exist for its old data. A feed no earlier "
                                                  + "filter selects is read whole, its history too, whatever is "
                                                  + "chosen.";

    /// The key of each new filter's feeds' streams in the review: how many, how large, from when to when. Left out
    /// of what the review is known by, as a live feed's change from one call to the next.
    static final String FEED_STREAMS = "feed_streams";

    private final Consent consent;

    /// @param consent Asks the user which streams a new version's filter reads.
    PromotionReview(final Consent consent) {
        this.consent = consent;
    }

    /// What a new version's filter reads, as the user chooses at its promotion: from now on (the default, and
    /// without a form), everything (a backfill: enabled, it reprocesses the whole feed, so both versions' Events
    /// exist for old data), or from a date they give: a day in their Stroom time zone preference, so the filter
    /// reads from their midnight (decided by the user, 2026-11-28); the question and what is said name the zone.
    ///
    /// @param call    The call.
    /// @param context The call's context.
    /// @param build   The build promoted.
    /// @param zone    The user's Stroom time zone preference ([stroom.ai.impl.tools.time.UserTimeZones#preference]).
    /// @return What the new version's filter reads.
    Backfill backfill(final ToolCall call, final ToolCallContext context, final String build,
                      final ToolTimeZone zone) {
        final String question = "Build '" + build + "' promotes a new version of a promoted pipeline. Enabled, a "
                                + "filter reading everything reprocesses the whole feed, so both versions' Events "
                                + "exist for its old data (a feed no earlier filter selects is read whole, its "
                                + "history too, whatever is chosen). Which streams does the new version's filter "
                                + "read?";
        // What a backfill does shown in Stroom AI's chat above the form, its question short (decided by the user
        // 2026-12-17: form wording short, supporting detail in the chat before the form).
        final String asked = ShownAgain.message(call, context, consent, BACKFILL_DETAIL, "a short form asks the user "
                                                                                         + "which streams the new "
                                                                                         + "version's filter reads.",
                "Build '" + build + "' promotes a new version of a promoted pipeline. Which streams does the new "
                + "version's filter read?");
        final Optional<String> chosen = consent.choose(call, context.formTitled("Streams to read"),
                PromoteBuildTool.NAME, asked,
                BACKFILL_OPTIONS, "Which streams the new version's filter reads");
        if (chosen.isEmpty() || BACKFILL_OPTIONS.getFirst().equals(chosen.get())) {
            return new Backfill(false, null, "streams arriving from promotion on" + (chosen.isEmpty()
                    ? " (no form could be shown: the default)"
                    : " (as the user chose)"));
        }
        if (BACKFILL_OPTIONS.get(1).equals(chosen.get())) {
            return new Backfill(true, null, "every stream of the feed, existing ones too (a backfill, as the user "
                                            + "chose)");
        }
        final String dateQuestion = "From which date does the new version's filter read streams (yyyy-MM-dd, from "
                                    + "midnight in " + zone.label() + zone.source().said() + ")?" + noteSaid(zone);
        final String given = consent.answer(call, context.formTitled("Start date"), PromoteBuildTool.NAME, dateQuestion,
                        "From date", LocalDate.now(zone.zone()).toString(), new Consent.Another("Another date",
                                FormPlaceholders.of("yyyy-MM-dd", "another date")))
                .orElseThrow(() -> new ToolRefusal("Not promoted: ask the user from which date (yyyy-MM-dd, from "
                                                   + "midnight in " + zone.label() + ") the new version's filter "
                                                   + "reads, then call again"));
        final LocalDate date;
        try {
            date = LocalDate.parse(given.strip());
        } catch (final DateTimeParseException e) {
            throw new ToolRefusal("Not promoted: '" + given + "' is not a date (yyyy-MM-dd). Nothing was done.");
        }
        final long fromMs = date.atStartOfDay(zone.zone()).toInstant().toEpochMilli();
        return new Backfill(false, fromMs, "streams created from " + date + " on, from midnight in "
                                           + zone.label(fromMs, fromMs) + zone.source().said() + ", as the user chose"
                                           + noteSaid(zone));
    }

    // Why the zone isn't the user's preference, after what is said, or nothing.
    private static String noteSaid(final ToolTimeZone zone) {
        return zone.note() == null
                ? ""
                : " " + zone.note();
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

    /// The layout for the user to review, shown in the chat first: a list of moves crammed into a form was hard to
    /// read, and where things would go wasn't plain (asked for by the user). Passed on only with this layout's id
    /// (seen: reviewed=true on the first call, and the user approved a form whose layout was never shown).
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
        // The approval form is the user's one confirmation (decided by the user 2026-12-07; seen in chat 212: told
        // to ask them to confirm the layout in the chat first, the agent asked, and the form asked again). Shown
        // first all the same: the form takes only this layout's review_id.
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


    /// What a new version's filter reads: everything, else streams created from fromMs on (null: from the moment it
    /// is made); said as the result says it.
    ///
    /// @param everything True if it reads every stream of the feed.
    /// @param fromMs     The time it reads streams created from, or null.
    /// @param said       What it reads, as the result says it.
    record Backfill(boolean everything, Long fromMs, String said) {

    }
}
