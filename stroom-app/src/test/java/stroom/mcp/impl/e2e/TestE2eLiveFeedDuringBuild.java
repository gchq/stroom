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
import stroom.meta.api.MetaProperties;
import stroom.meta.shared.Status;
import stroom.security.api.SecurityContext;

import jakarta.inject.Inject;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Live-data review (part A, 2026-12-02): an onboarding build on an existing feed while new streams keep arriving on
/// it, through the REAL tools on a real Stroom.
@SuppressWarnings("unchecked")
class TestE2eLiveFeedDuringBuild extends AbstractE2eTest {

    private static final String FEED = "E2E-LIVE-FEED";

    @Inject
    private Store streamStore;
    @Inject
    private SecurityContext securityContext;

    // The catalogue is checked against the streams the plan's next names (the survey's example streams) and keeps
    // them; a later read-on over new streams of the same kinds leaves the catalogue done, and build_translation_xslt
    // given no stream_ids checks the save against the catalogue's streams (seen in the review: the newest streams
    // the survey named, which the catalogue never judged).
    @Test
    void aTranslationSavedAfterNewStreamsArriveIsCheckedOnTheRecordsTheCatalogueJudged() {
        createFeed("live-src", FEED);
        for (int stream = 0; stream < 3; stream++) {
            upload(FEED, lines(stream));
        }
        json("start_build", args("build", "live", "feeds", List.of(FEED)));
        json("survey_feed", args("feed", FEED, "build", "live"));
        final Map<String, Object> before = json("build_status", args("build", "live"));
        final List<Object> catalogueStreams = new ArrayList<>((List<Object>) map(map(map(before, "next"), "call"),
                "arguments").get("stream_ids"));
        surveyAndCatalogue("live");

        // New streams of the same kinds arrive, and the survey reads on.
        for (int stream = 3; stream < 9; stream++) {
            upload(FEED, lines(stream));
        }
        final Map<String, Object> readOn = json("survey_feed", args("feed", FEED, "build", "live"));
        assertThat(readOn).as("read on: %s", readOn).containsEntry("new_shapes", 0);
        final Map<String, Object> after = json("build_status", args("build", "live"));
        assertThat(map(after, "steps")).as("catalogue after a read-on of known kinds")
                .containsEntry("catalogue", "done");

        final Map<String, Object> arguments = args("build", "live", "feeds", List.of(FEED), "name",
                FEED + "-Events", "schema_version", VERSION, "mapping", mapping());
        Map<String, Object> saved = json("build_translation_xslt", arguments);
        while ("needs_review".equals(saved.get("status"))) {
            arguments.put("reviewed", saved.get("review_id"));
            saved = json("build_translation_xslt", arguments);
        }
        final String checkedOn = strings(saved, "warnings").stream()
                .filter(warning -> warning.startsWith("sample: checked against the build's sample streams"))
                .findFirst()
                .orElse("");
        assertThat(checkedOn).as("the save's check, the catalogue's streams being %s", catalogueStreams)
                .isEqualTo("sample: checked against the build's sample streams " + catalogueStreams
                           + " (neither sample nor stream_ids was given)");
    }

    // A raw stream still being written (Locked) in a survey window is left out, not tried (seen in the review: tried,
    // failed, kept unreadable and never read once written, Stroom's refusal said as a processing output's); once
    // written, the window's next call reads it.
    @Test
    void aStreamStillBeingWrittenIsReadOnceWritten() {
        createFeed("live-src2", FEED + "-2");
        upload(FEED + "-2", lines(0));
        upload(FEED + "-2", lines(1));
        final Target open = openTarget(FEED + "-2");
        final long locked = open.getMeta().getId();
        assertThat(status(locked)).isEqualTo(Status.LOCKED);
        json("start_build", args("build", "live2", "feeds", List.of(FEED + "-2")));

        final Map<String, Object> first = json("survey_feed", args("feed", FEED + "-2", "build", "live2",
                "latest_hours", 24));
        close(open);
        assertThat(status(locked)).isEqualTo(Status.UNLOCKED);
        final Map<String, Object> again = json("survey_feed", args("feed", FEED + "-2", "build", "live2",
                "latest_hours", 24));

        final SoftAssertions soft = new SoftAssertions();
        soft.assertThat(ids(first, "streams_read")).as("left out while written: %s", first).doesNotContain(locked);
        soft.assertThat(first).containsEntry("being_written", 1).doesNotContainKey("unreadable");
        soft.assertThat(jsonOf(first)).as("a raw stream being received is no processing's output")
                .doesNotContain("wait_for_processing");
        soft.assertThat(ids(again, "streams_read")).as("read once written: %s", again).contains(locked);
        soft.assertAll();
    }

    private Target openTarget(final String feed) {
        return securityContext.asProcessingUserResult(() -> {
            final Target target = streamStore.openTarget(MetaProperties.builder()
                    .feedName(feed)
                    .typeName(StreamTypeNames.RAW_EVENTS)
                    .createMs(System.currentTimeMillis())
                    .build());
            try (final OutputStreamProvider provider = target.next()) {
                try (final OutputStream data = provider.get()) {
                    data.write(lines(2).getBytes(StandardCharsets.UTF_8));
                }
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
            return target;
        });
    }

    private void close(final Target target) {
        securityContext.asProcessingUser(() -> {
            try {
                target.close();
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    // JSON lines of logins and logouts.
    private static String lines(final int stream) {
        final StringBuilder out = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            out.append("{\"ts\": \"2026-11-20T09:%02d:%02d.000Z\", \"user\": \"u%d\", \"action\": \"%s\"}\n"
                    .formatted(stream, i, i, i % 2 == 0
                            ? "login"
                            : "logout"));
        }
        return out.toString();
    }

    private static Map<String, Object> mapping() {
        final Map<String, Object> mapping = new LinkedHashMap<>(TestE2eSourceTypeGroups.jsonValue("""
                {"input": "json", "json_layout": "lines",
                 "common": [{"path": "EventTime/TimeCreated", "field": "ts"},
                            {"path": "EventSource/System/Name", "value": "Live"},
                            {"path": "EventSource/System/Environment", "value": "Test"},
                            {"path": "EventSource/Generator", "value": "Live"},
                            {"path": "EventSource/Device/Name", "value": "Live"},
                            {"path": "EventSource/User/Id", "field": "user"}],
                 "events": [{"name": "auth",
                             "fields": [{"path": "EventDetail/TypeId", "field": "action"},
                                        {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                                        {"path": "EventDetail/Authenticate/User/Id", "field": "user"}]}]}"""));
        return mapping;
    }
}
