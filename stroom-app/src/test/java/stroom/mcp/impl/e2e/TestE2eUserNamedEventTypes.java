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

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// An event type the user names in the chat that the build's sample has no record of:
/// proposed with `basis: user_named` (no documentation kept), it is put to the user as the
/// documentation's are, in plain words, and the whole feed searched for it, newest streams first; the records found
/// join the build's sample, so the catalogue counts them.
@SuppressWarnings("unchecked")
class TestE2eUserNamedEventTypes extends AbstractE2eTest {

    private static final String FEED = "E2E-USER-NAMED";
    private static final String BUILD = "user-named";
    private static final String NAMED = "Create-Archive";

    @Test
    void aTypeTheUserNamedAbsentFromTheSampleIsFoundByTheWholeFeedsSearch() {
        createFeed(BUILD, FEED);
        final List<Long> sample = List.of(upload(FEED, records(0, 40, false)));
        json("start_build", args("build", BUILD, "feeds", List.of(FEED)));
        json("survey_feed", args("feed", FEED, "build", BUILD, "stream_ids", sample));
        // A stream the sample doesn't hold, newer: the archives the user spoke of are only there.
        upload(FEED, records(40, 40, true));
        json(CATALOGUE, args("build", BUILD, "stream_ids", sample));

        final Map<String, Object> checked = proposed(BUILD, sample, List.of(
                type("Authenticate-Logon", "Authenticate", "agent_knowledge", "login"),
                type("Authenticate-Logoff", "Authenticate", "agent_knowledge", "logout"),
                type(NAMED, "Create", "user_named", "archive")));
        assertThat(checked).as("recorded: %s", checked.get("refused")).containsEntry("recorded", true);
        assertThat(strings(checked, "documented_unseen")).singleElement().asString()
                .startsWith(NAMED + ": named by the user, no record in the sample");

        // The sampled event types and the catch-all confirmed first; then the documented step, nothing aligned.
        for (int round = 0; round < 10; round++) {
            final Map<String, Object> step = json(CATALOGUE, args("build", BUILD, "stream_ids", sample, "confirm",
                    true, "catch_all", Map.of("allow_unknown", "E2E: kept as Unknown")));
            if (CatalogueSteps.DOCUMENTED_STEP.equals(step.get("status"))) {
                break;
            }
        }
        // The user asked, in plain words, and agreeing searches the feed.
        final List<String> asked = new ArrayList<>();
        client.answeringWith(form -> {
            asked.add(form.message());
            return McpTestClient.agree(form);
        });
        final Map<String, Object> searched = json(CATALOGUE, args("build", BUILD, "stream_ids", sample, "confirm",
                true, CatalogueSteps.DOCUMENTED_ALIGNMENT, Map.of()));
        dump("searched", searched);
        assertThat(asked).first().asString().startsWith("You named 1 event type(s) the build's sample has no record "
                                                        + "of (listed above).").doesNotContain("documentation");
        // The types named in the table shown before the short form.
        assertThat(tablesShown()).anySatisfy(table -> assertThat(table).startsWith("### You named 1 event type(s)")
                .contains(NAMED));
        assertThat(searched).containsEntry("status", "documented_searched");
        assertThat(list(searched, "documented")).singleElement()
                .satisfies(entry -> assertThat(entry).containsEntry("type_id", NAMED)
                        .containsEntry("found", "in the build's source types"));

        // The records found join the sample: the catalogue counts them.
        final Map<String, Object> listed = json(CATALOGUE, args("build", BUILD, "stream_ids", sample));
        final Map<String, Object> counts = map(map(listed, "check"), "counts");
        assertThat(((Number) ((Map<String, Object>) counts.get(NAMED)).get("records")).intValue()).isPositive();
    }

    // JSON lines of logins and logouts, with an archive every fourth record where asked.
    private static String records(final int first, final int count, final boolean archives) {
        final StringBuilder text = new StringBuilder();
        for (int i = first; i < first + count; i++) {
            final String action = archives && i % 4 == 0
                    ? "archive"
                    : i % 2 == 0
                            ? "login"
                            : "logout";
            text.append("{\"time\": \"2026-12-01T10:%02d:%02dZ\", \"action\": \"%s\", \"user\": \"u%d\"}\n"
                    .formatted(i / 60, i % 60, action, i % 7));
        }
        return text.toString();
    }

    private static Map<String, Object> type(final String typeId,
                                            final String eventDetail,
                                            final String basis,
                                            final String action) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("op", "add");
        out.put("type_id", typeId);
        out.put("title", typeId.replace('-', ' '));
        out.put("description", "A user's " + action + ".");
        out.put("event_detail", eventDetail);
        out.put("basis", basis);
        out.put("confidence", "high");
        out.put("placements", "Authenticate".equals(eventDetail)
                ? List.of(args("path", "Action", "value", "login".equals(action)
                        ? "Logon"
                        : "Logoff"), args("path", "User/Id", "field", "user"))
                : List.of(args("path", "Object/Id", "field", "user")));
        out.put("recognised_by", List.of(args("when", when("action", "equals", action), "names", List.of())));
        return out;
    }
}
