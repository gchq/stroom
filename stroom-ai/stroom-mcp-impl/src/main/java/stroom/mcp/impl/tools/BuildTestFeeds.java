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

import stroom.feed.shared.FeedDoc;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/// A build's test feeds, found as promotion finds them ([PromotionTidyUp#testDocs]): its own feeds named as the tools
/// name one ([OutputFeeds#TEST_FEED]), or recorded as the Events output of the feeds the build works from (not a
/// source type group's own output feed). A test feed is never promoted and is tidied up after promotion, so a
/// document promoted with its name in it names a feed production doesn't have: [#named] finds the names a text holds.
class BuildTestFeeds {

    private final BuildFacts facts;
    private final BuildRecords records;

    /// @param facts   Lists the build's documents and the feeds it works from.
    /// @param records Says which of the build's feeds are recorded as test feeds.
    @Inject
    BuildTestFeeds(final BuildFacts facts, final BuildRecords records) {
        this.facts = facts;
        this.records = records;
    }

    /// @param build A build's name.
    /// @return The names of its test feeds, in the plan's order; empty when it has none.
    List<String> names(final String build) {
        return facts.buildDocs(build).stream()
                .filter(doc -> isTestFeed(records, build, doc))
                .map(doc -> String.valueOf(doc.get("name")))
                .toList();
    }

    /// @param build A build's name.
    /// @return The existing feeds it works from, its test feeds' production feeds ([BuildFacts#buildSourceFeeds]).
    List<String> productionFeeds(final String build) {
        return facts.buildSourceFeeds(build, facts.buildDocs(build));
    }

    /// Whether one of a build's documents is a test feed: a feed, not a working copy, named as the tools name a test
    /// feed or recorded as the Events output of the feeds the build works from (not a group's own output feed).
    ///
    /// @param records Says what the build's record says of the document.
    /// @param build   The build.
    /// @param doc     One of its documents, as the plan lists them (`type`, `uuid`, `name`, `working_copy_of`).
    /// @return True if it is a test feed.
    static boolean isTestFeed(final BuildRecords records, final String build, final Map<String, Object> doc) {
        if (!FeedDoc.TYPE.equals(doc.get("type")) || doc.get("working_copy_of") != null) {
            return false;
        }
        final boolean named = String.valueOf(doc.get("name")).toUpperCase(Locale.ROOT)
                .endsWith(OutputFeeds.TEST_FEED);
        if (named) {
            return true;
        }
        final Map<String, Object> entry = records.entry(build, String.valueOf(doc.get("uuid")));
        return entry.get(BuildFeeds.OUTPUT_FOR) != null && entry.get(BuildFeeds.GROUP_OUTPUT) == null;
    }

    /// The test feeds a text names: each name whole (not as part of a longer name), in any case.
    ///
    /// @param text  A document's text (null is taken as empty).
    /// @param names The build's test feeds' names.
    /// @return Those the text names, in the order given; empty when it names none.
    static List<String> named(final String text, final Collection<String> names) {
        final String said = NullSafe.string(text);
        return names.stream()
                .filter(name -> !name.isBlank())
                .filter(name -> Pattern.compile("(?<![A-Za-z0-9_-])" + Pattern.quote(name) + "(?![A-Za-z0-9_-])",
                        Pattern.CASE_INSENSITIVE).matcher(said).find())
                .distinct()
                .toList();
    }

    /// @param production The feeds the build works from (its test feeds' production feeds); may be empty.
    /// @return What to name instead of a test feed: the production feed(s) by name where known.
    static String nameInstead(final List<String> production) {
        return production.isEmpty()
                ? "the production feed the pipeline reads"
                : "the production feed" + (production.size() == 1
                        ? ""
                        : "s") + " the pipeline reads ('" + String.join("', '", production) + "')";
    }
}
