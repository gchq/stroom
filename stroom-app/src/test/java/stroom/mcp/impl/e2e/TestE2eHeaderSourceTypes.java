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

import stroom.data.shared.StreamTypeNames;
import stroom.data.store.api.OutputStreamProvider;
import stroom.data.store.api.Store;
import stroom.data.store.api.Target;
import stroom.mcp.impl.McpTestClient;
import stroom.meta.api.AttributeMap;
import stroom.meta.api.AttributeMapUtil;
import stroom.meta.api.MetaProperties;
import stroom.security.api.SecurityContext;

import io.modelcontextprotocol.spec.McpSchema.ElicitFormRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/// A feed that takes several kinds of log, each in its own format, told apart only by a part's receipt header (decided
/// by the user 2026-12-18: rare in real data, so tested end to end), surveyed through the REAL tools: firewall CEF, DNS
/// key=value and proxy JSON lines (synthetic, `aggregated/header-formats/`, made by its header-formats-generator.py),
/// a part a kind from a collector, each part's `LogType` header saying its kind and its `RemoteHost` the collector,
/// each collector sending every kind. The survey offers `meta:LogType` in its source type field form, with what its
/// values' parts hold, and never `meta:RemoteHost` (each of its values' parts in every format); the user's pick is
/// theirs. `meta:RemoteHost` given by the agent before the user was asked is only suggested. Over a feed whose parts
/// are all one format, no header is offered.
@SuppressWarnings("unchecked")
class TestE2eHeaderSourceTypes extends AbstractE2eTest {

    private static final String DATA = TestE2eSourceTypeGroups.SAMPLES + "header-formats/header-formats.json";
    private static final String FORM = "mixes several sources";
    private static final String LOG_TYPE = "meta:LogType (3 values)";

    @Inject
    private Store streamStore;
    @Inject
    private SecurityContext securityContext;

    @Test
    void theFormatBackedHeaderIsOfferedWithItsEvidenceNotTheCollectorsAndTheUsersPickRecordsTheirGroup() {
        final String feed = "E2E-HEADER-FORMATS";
        feedOf(feed, parts(false));
        final String build = "header-formats-1";
        json("start_build", args("build", build, "feeds", List.of(feed)));
        final int formsBefore = client.forms().size();
        client.answeringWith(sourceField(LOG_TYPE));

        final Map<String, Object> surveyed = json("survey_feed", args("feed", feed, "build", build));
        dump("survey_feed", surveyed);

        // The table shown first: the header with the parts of each value and what they hold; not the collectors'.
        assertThat(tablesShown()).last().asString()
                .contains("| meta:LogType | ", " 6 parts", "Parts with LogType = ", "firewall: all cef",
                        "dns: all key=value", "proxy: all json lines")
                .doesNotContain("RemoteHost", "ReceivedTime");
        final List<String> options = options(formsSince(formsBefore));
        assertThat(options).contains(LOG_TYPE).noneMatch(option -> option.startsWith("meta:RemoteHost"));
        // The user's pick, theirs; each part's records counted by its value.
        final Map<String, Object> sources = map(surveyed, "source_types");
        assertThat(sources).containsEntry("field", "meta:LogType").containsEntry("by", "user");
        assertThat(map(sources, "records_read_by_value")).containsOnlyKeys("firewall", "dns", "proxy");

        // The registry: a row a kind, the build's group the proxy's.
        final Map<String, Object> shown = json("record_source_types", args("build", build, "feed", feed));
        dump("record_source_types shown", shown);
        assertThat(strings(shown, "rows")).hasSize(3).anyMatch(row -> row.startsWith("proxy"))
                .anyMatch(row -> row.startsWith("dns")).anyMatch(row -> row.startsWith("firewall"));
        client.answeringWith(TestE2eSourceTypeGroups.scopeOf(List.of("proxy"), "Web proxy"));
        final Map<String, Object> written = json("record_source_types", args("build", build, "feed", feed,
                "reviewed", shown.get("review_id"), "group", "Web proxy"));
        dump("record_source_types", written);
        assertThat(strings(written, "scope")).containsExactly("proxy");
        assertThat(written.get("registry")).isNotNull();
        // The group surveyed alone: the proxy's parts, every one JSON lines.
        final Map<String, Object> group = json("survey_feed", args("feed", feed, "build", build));
        dump("survey_feed group", group);
        assertThat(group).containsEntry("format", "json lines").doesNotContainKey("formats");
    }

    @Test
    void theCollectorsHeaderGivenBeforeTheUserWasAskedIsOnlySuggestedInTheForm() {
        final String feed = "E2E-HEADER-DECOY";
        feedOf(feed, parts(false));
        final String build = "header-decoy-1";
        json("start_build", args("build", build, "feeds", List.of(feed)));
        final int formsBefore = client.forms().size();
        client.answeringWith(sourceField(LOG_TYPE));

        final Map<String, Object> surveyed = json("survey_feed", args("feed", feed, "build", build,
                "source_type_field", "meta:RemoteHost"));
        dump("survey_feed", surveyed);

        // The agent's header first, with what its values' parts hold (every format); the user's answer taken.
        final List<String> options = options(formsSince(formsBefore));
        assertThat(options).first().asString().startsWith("meta:RemoteHost");
        assertThat(options).contains(LOG_TYPE);
        assertThat(tablesShown()).last().asString().contains("| meta:RemoteHost | ",
                "Parts with RemoteHost = collector-0");
        assertThat(map(surveyed, "source_types")).containsEntry("field", "meta:LogType").containsEntry("by",
                "user");
    }

    @Test
    void noHeaderIsOfferedWherePartsOfEveryHeadersValuesAreOneFormat() {
        final String feed = "E2E-HEADER-ONE-FORMAT";
        feedOf(feed, parts(true));
        final String build = "header-one-format-1";
        json("start_build", args("build", build, "feeds", List.of(feed)));
        final int formsBefore = client.forms().size();
        final int tablesBefore = tablesShown().size();

        final Map<String, Object> surveyed = json("survey_feed", args("feed", feed, "build", build));
        dump("survey_feed", surveyed);

        // Every part JSON lines: LogType and RemoteHost tell no format apart, so no header is put to the user.
        assertThat(formsSince(formsBefore)).noneMatch(form -> form.message().contains(FORM));
        assertThat(tablesShown().subList(tablesBefore, tablesShown().size())).noneMatch(table -> table.contains(
                "meta:"));
        assertThat(String.valueOf(surveyed.get("source_types"))).doesNotContain("meta:");
    }

    // --- the steps ---

    // A user who answers the source type field form so, and agrees to everything else.
    private static Function<ElicitFormRequest, ElicitResult> sourceField(final String answer) {
        return form -> {
            final ElicitResult agreed = McpTestClient.agree(form);
            if (!form.message().contains(FORM)) {
                return agreed;
            }
            final Map<String, Object> content = new LinkedHashMap<>(agreed.content());
            content.put("answer", answer);
            return new ElicitResult(ElicitResult.Action.ACCEPT, content, null);
        };
    }

    // The options the source type field form offered.
    private static List<String> options(final List<ElicitFormRequest> forms) {
        final ElicitFormRequest asked = forms.stream()
                .filter(form -> form.message().contains(FORM))
                .findFirst()
                .orElseThrow();
        // Offered as choices since 4b84fad66ae (a last Another field option showing a box), no longer examples.
        return McpTestClient.choices((Map<?, ?>) ((Map<?, ?>) asked.requestedSchema().get("properties"))
                .get("answer"));
    }

    // The feed made, promoted, and its streams sent: a stream of parts each.
    private List<Long> feedOf(final String feed, final List<List<Map<String, Object>>> aggregates) {
        final String source = feed.toLowerCase() + "-src";
        createFeed(source, feed);
        final Map<String, Object> review = json("promote_build", args("build", source, "destinations",
                Map.of("Feed", "E2E Feeds/" + feed)));
        assertThat(review).as("the layout first: %s", review).containsEntry("status", "needs_review");
        final Map<String, Object> promoted = json("promote_build", args("build", source, "destinations",
                Map.of("Feed", "E2E Feeds/" + feed), "reviewed", review.get("review_id")));
        assertThat(promoted).as("promoted: %s", promoted).containsKey("promoted");
        final List<Long> streams = new ArrayList<>();
        aggregates.forEach(parts -> streams.add(sendParts(feed, parts)));
        return streams;
    }

    // --- the data ---

    // The streams of parts, each part's lines and headers; with oneFormat, every part's lines a proxy part's (JSON
    // lines), its headers kept.
    private static List<List<Map<String, Object>>> parts(final boolean oneFormat) {
        final List<List<Map<String, Object>>> aggregates = (List<List<Map<String, Object>>>) jsonResource(DATA)
                .get("streams");
        if (!oneFormat) {
            return aggregates;
        }
        final Object proxy = aggregates.stream().flatMap(List::stream)
                .filter(part -> "proxy".equals(((Map<String, Object>) part.get("meta")).get("LogType")))
                .findFirst()
                .orElseThrow()
                .get("lines");
        final List<List<Map<String, Object>>> out = new ArrayList<>();
        aggregates.forEach(parts -> out.add(parts.stream()
                .map(part -> Map.of("meta", part.get("meta"), "lines", proxy))
                .toList()));
        return out;
    }

    // One stream of parts, as a proxy aggregates them: each part its lines and its receipt headers.
    private long sendParts(final String feed, final List<Map<String, Object>> parts) {
        return securityContext.asProcessingUserResult(() -> {
            final MetaProperties properties = MetaProperties.builder()
                    .feedName(feed)
                    .typeName(StreamTypeNames.RAW_EVENTS)
                    .createMs(System.currentTimeMillis())
                    .build();
            try (final Target target = streamStore.openTarget(properties)) {
                for (final Map<String, Object> part : parts) {
                    try (final OutputStreamProvider provider = target.next()) {
                        try (final OutputStream data = provider.get()) {
                            data.write((String.join("\n", (List<String>) part.get("lines")) + "\n")
                                    .getBytes(StandardCharsets.UTF_8));
                        }
                        final AttributeMap attributes = new AttributeMap();
                        ((Map<String, Object>) part.get("meta")).forEach((key, value) -> attributes.put(key,
                                String.valueOf(value)));
                        attributes.put("Feed", feed);
                        try (final OutputStream meta = provider.get(StreamTypeNames.META)) {
                            AttributeMapUtil.write(attributes, meta);
                        }
                    }
                }
                return target.getMeta().getId();
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }
}
