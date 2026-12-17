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

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.AiConfig;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.sample.BinaryText;
import stroom.ai.impl.tools.sample.PartSampler;
import stroom.ai.impl.tools.sample.RecordSplitter;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.meta.shared.Meta;
import stroom.meta.shared.Status;
import stroom.security.api.SecurityContext;
import stroom.util.json.JsonUtil;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.StringReader;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// survey_feed over JSON lines some of whose records are longer than a stream's sample takes (chat audit records
/// holding a multi-megabyte base64 image, seen in testing 2026-12-03), and over a head of no whole record. Since
/// 2026-12-03 an image is read as its placeholder ([BinaryText]), so its record is read, its other fields seen.
class TestSurveyFeedToolLongRecords {

    private static final Random RANDOM = new Random(1203);
    private static final long STREAM = 7L;

    private final BuildWorld world = new BuildWorld();
    private final StreamReader streamReader = Mockito.mock(StreamReader.class);
    private final FeedNames feedNames = Mockito.mock(FeedNames.class);
    private final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
    private final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    private final Consent consent = new Consent(() -> auditLog);
    private final BuildPlan plan = Mockito.mock(BuildPlan.class);
    private final SurveyFeedTool tool;

    TestSurveyFeedToolLongRecords() {
        final SourceTypeRegistries registries = Mockito.mock(SourceTypeRegistries.class);
        Mockito.when(registries.registry(any(), anyString())).thenReturn(Optional.empty());
        tool = new SurveyFeedTool(streamReader, feedNames, world.guard(),
                new SurveyDocuments(world.guard(), world.documentAccess, new DocumentWrites(world.documentAccess)),
                consent, new FewerStreams(securityContext), world.documentAccess, auditLog, registries,
                world::records, () -> plan, AiConfig::new, Mockito.mock(SecurityContext.class));
        Mockito.when(plan.withNext(any(), any(), any())).thenAnswer(invocation -> invocation.getArgument(2));
        Mockito.when(world.documentAccess.canViewData()).thenReturn(true);
        Mockito.when(feedNames.resolve(anyString(), anyString(), any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean())).thenReturn(ResultPage.empty());
    }

    @Test
    @SuppressWarnings("unchecked")
    void jsonLinesWhoseFirstRecordHoldsAnImageAreReadEveryRecordTheImageShortened() {
        // The first record holds a 4 MB image: past the survey's 2,000,000-character read. Seen: no record read, and
        // the head called CEF; then (2026-12-03) the image records left out of the sample, their other fields with
        // them.
        final Map<String, Object> result = survey(jsonLines(30, 0));

        assertThat(result.get("format")).isEqualTo(RecordSplitter.JSON_LINES);
        assertThat(result.get("records_read")).isEqualTo(30);
        assertThat(notes(result)).noneMatch(note -> note.contains("left out"));
        final List<Map<String, Object>> shapes = (List<Map<String, Object>>) result.get("kinds");
        assertThat(shapes).anySatisfy(shape -> assertThat(String.valueOf(shape.get("example")))
                .contains("\"chat_id\":\"c-0000\"",
                        "data:image/png;base64,«binary:base64:image/png:3.0MB:4000000chars»"));
        // No image's bytes in what the model is shown.
        assertThat(String.valueOf(result)).hasSizeLessThan(100_000);
    }

    @Test
    void jsonLinesWithImagesAfterSomeShortRecordsAreReadEveryRecord() {
        // Seen: only the three records before the first image read, with no word why.
        final Map<String, Object> result = survey(jsonLines(30, 3));

        assertThat(result.get("records_read")).isEqualTo(30);
        assertThat(notes(result)).noneMatch(note -> note.contains("left out"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void eachExampleIsWhereItIsInThePartPastTheRecordsLeftOut() {
        // Every shape's first example after an image left out.
        final Map<String, Object> result = survey(jsonLines(30, 0));

        // Each shape's first example, and where it is.
        final List<Map<String, Object>> shapes = (List<Map<String, Object>>) result.get("kinds");
        assertThat(shapes).isNotEmpty().allSatisfy(shape -> {
            final String chatId = String.valueOf(JsonUtil.readValue(String.valueOf(shape.get("example")), Map.class)
                    .get("chat_id"));
            final Map<String, Object> location = ((List<Map<String, Object>>) shape.get("locations")).getFirst();
            assertThat(location.get("record")).isEqualTo(Integer.parseInt(chatId.substring(2)));
        });
    }

    @Test
    void recordsUnderTheLongestSampledAreReadAsBefore() {
        // 60 KB images: kept in the sample, so the survey's shapes and examples hold them.
        final Map<String, Object> result = survey(jsonLinesSmall(30));

        assertThat(result.get("records_read")).isEqualTo(30);
        assertThat((List<?>) result.get("kinds")).hasSize(2);
        assertThat(notes(result)).noneMatch(note -> note.contains("left out"));
    }

    @Test
    void aVeryLongJsonLineAmongMixedTextLinesIsLeftOutAndTheLinesPastItRead() {
        // Review #13 (2026-12-04): JSON lines past the cut were read so, but mixed text lines (syslog with JSON among
        // them) were read only to the line before the long one, the rest never seen and nothing said.
        final StringBuilder text = new StringBuilder();
        for (int i = 0; i < 30; i++) {
            if (i == 3) {
                text.append("{\"chat_id\": \"c-0003\", \"detail\": \"").append("words of a long answer ".repeat(
                        120_000)).append("\"}\n");
            } else if (i % 2 == 0) {
                text.append("<13>Oct 11 22:14:").append(10 + i).append(" host1 app[42]: user=u").append(i)
                        .append(" action=").append(i % 4 == 0
                                ? "login"
                                : "late_kind").append('\n');
            } else {
                text.append("{\"chat_id\": \"c-").append(i).append("\", \"level\": \"INFO\"}\n");
            }
        }

        final Map<String, Object> result = survey(text.toString());

        assertThat(result.get("records_read")).isEqualTo(29);
        assertThat(String.valueOf(result.get("kinds"))).contains("late_kind");
        assertThat(notes(result)).anyMatch(note -> note.contains("left out"));
    }

    @Test
    void aTextLineLongerThanTheReadIsLeftOutAndTheLinesPastItRead() {
        // A first line longer than the read, then short ones: no whole record in the head, and not CEF.
        final String text = "x".repeat(2_500_000) + "\n" + "short line one\nshort line two\n";

        final Map<String, Object> result = survey(text);

        assertThat(String.valueOf(result)).doesNotContain("cef");
        // Read on past it as lines (review #13, 2026-12-04), the long line left out and said.
        assertThat(result.get("records_read")).isEqualTo(2);
        assertThat(notes(result)).anyMatch(note -> note.contains("1 event over 100,000 characters left out of the "
                                                                 + "sample (largest 2,500,000 characters)"));
    }

    @Test
    void aTextOfNoLineEndAtAllSaysItsRecordIsLongerThanTheRead() {
        final Map<String, Object> result = survey("x".repeat(2_500_000));

        assertThat(String.valueOf(result)).doesNotContain("cef");
        assertThat(String.valueOf(result)).contains("its first record is longer than the read (2,000,000 characters, "
                                                    + "with no line end): no whole record was read");
    }

    @Test
    void aRecordsIndexInItsPartCountsTheLinesLeftOutBeforeIt() {
        assertThat(SurveyFeedTool.inPart(0, List.of())).isZero();
        assertThat(SurveyFeedTool.inPart(5, List.of())).isEqualTo(5);
        assertThat(SurveyFeedTool.inPart(0, List.of(0L))).isEqualTo(1);
        assertThat(SurveyFeedTool.inPart(2, List.of(3L, 8L))).isEqualTo(2);
        assertThat(SurveyFeedTool.inPart(3, List.of(3L, 8L))).isEqualTo(4);
        assertThat(SurveyFeedTool.inPart(7, List.of(3L, 8L))).isEqualTo(9);
        assertThat(SurveyFeedTool.inPart(3, List.of(0L, 1L, 2L))).isEqualTo(6);
    }

    @SuppressWarnings("unchecked")
    private static List<String> notes(final Map<String, Object> result) {
        return ((List<Map<String, Object>>) result.getOrDefault("per_stream", List.of())).stream()
                .filter(entry -> entry.get("note") != null)
                .map(entry -> String.valueOf(entry.get("note")))
                .toList();
    }

    @Test
    void aHeldMessageListingWordColonValueItemsIsSaidUnread() {
        // A case management feed's audit messages (2026-12-09): colon items with no space read by no pairs reading,
        // said so the model knows, with an example.
        final StringBuilder text = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            final String event = "{\"logger_name\": \"Audit\", \"message\": \"Case is Viewed: ViewedBy:u" + i
                                 + "@example.com, CaseID:T-" + i + ", CaseType:Enquiry\"}";
            text.append("{\"time\": \"2026-12-09T10:00:0").append(i).append(".000Z\", \"event\": ")
                    .append(JsonUtil.writeValueAsString(event)).append("}\n");
        }

        final Map<String, Object> result = survey(text.toString());

        assertThat(JsonValues.strings(result.get(SurveyFeedTool.UNREAD_ITEMS))).singleElement()
                .satisfies(note -> assertThat(note).startsWith("'event>message' holds items written word:value")
                        .contains("ViewedBy:u").contains("no pairs reading reads such an item"));
    }

    @Test
    void aRareMessageListingWordColonValueItemsOutsideTheExamplesIsSaidUnread() {
        // The audit messages are a few among thousands of the same shape (2026-12-09): never among the shape's kept
        // examples, which once alone were looked at, so nothing was said of them.
        final Map<String, Object> result = survey(auditFeed(3_000, 1_000));

        assertThat(JsonValues.strings(result.get(SurveyFeedTool.UNREAD_ITEMS))).singleElement()
                .satisfies(note -> assertThat(note).startsWith("'event>message' holds items written word:value")
                        .contains("in at least 3 values read (e.g. 'ViewedBy:u500@example.com"));
    }

    @Test
    void aFeedOfManyRecordsListingNoItemsSaysNothingOfThem() {
        assertThat(survey(auditFeed(3_000, 0))).doesNotContainKey(SurveyFeedTool.UNREAD_ITEMS);
    }

    @Test
    void theValuesLookedAtAreCappedWhereEveryRecordListsItems() {
        // Every record from the 500th lists items: the note looks at no more than UnreadItems' 500 values of a field.
        final Map<String, Object> result = survey(auditFeed(3_000, 1));

        assertThat(JsonValues.strings(result.get(SurveyFeedTool.UNREAD_ITEMS))).singleElement()
                .satisfies(note -> assertThat(note).contains("in at least 500 values read (e.g."));
    }

    @Test
    void recordsListingNoWordColonValueItemsSayNothingOfThem() {
        assertThat(survey(jsonLinesSmall(30))).doesNotContainKey(SurveyFeedTool.UNREAD_ITEMS);
    }

    // A case management feed's lines: each an `event` holding JSON, its message plain words, but every `every`th
    // from the 500th (none where 0) an audit message listing word:value items.
    private static String auditFeed(final int count, final int every) {
        final StringBuilder text = new StringBuilder();
        for (int i = 0; i < count; i++) {
            final String message = every > 0 && i >= 500 && (i - 500) % every == 0
                    ? "Case is Viewed: ViewedBy:u" + i + "@example.com, CaseID:T-" + i + ", CaseType:Enquiry"
                    : "Request " + i + " served in " + (i % 97) + " ms";
            final String event = "{\"logger_name\": \"Audit\", \"message\": " + JsonUtil.writeValueAsString(message)
                                 + "}";
            text.append("{\"time\": \"2026-12-09T10:").append(String.format("%02d:%02d", i / 60 % 60, i % 60))
                    .append(".000Z\", \"event\": ").append(JsonUtil.writeValueAsString(event)).append("}\n");
        }
        return text.toString();
    }

    private Map<String, Object> survey(final String text) {
        final Meta meta = Meta.builder().id(STREAM).feedName("CHAT-AUDIT").typeName("Raw Events")
                .status(Status.UNLOCKED).createMs(1_760_000_000_000L).build();
        Mockito.when(streamReader.meta(STREAM)).thenReturn(meta);
        // As StreamReader.readHead reads a part: its binary data shortened (BinaryText), cut at the most characters,
        // back to a line end.
        final String shortened = BinaryText.shorten(text);
        Mockito.when(streamReader.readHead(eq(STREAM), anyInt(), anyInt())).thenAnswer(invocation -> {
            final int maxChars = invocation.getArgument(2);
            if (shortened.length() <= maxChars) {
                return new StreamReader.RawHead(shortened, false, 1);
            }
            String head = shortened.substring(0, maxChars);
            final int lineEnd = head.lastIndexOf('\n');
            if (lineEnd >= 0) {
                head = head.substring(0, lineEnd + 1);
            }
            return new StreamReader.RawHead(head, true, 1);
        });
        Mockito.when(streamReader.samplePart(eq(STREAM), anyInt(), any())).thenAnswer(invocation ->
                PartSampler.sample(() -> new StringReader(text), invocation.getArgument(2), () -> false));
        Mockito.when(streamReader.partSize(eq(STREAM), anyInt())).thenReturn((long) text.length());
        final ToolCall call = BuildToolCalls.call(SurveyFeedTool.NAME, "{\"stream_ids\": [7]}");
        final ToolResult result = ShownFirst.execute(tool, call, BuildToolCalls.context());
        if (result.isError()) {
            return Map.of("error", result.text());
        }
        return new LinkedHashMap<>(JsonUtil.readValue(result.text(), Map.class));
    }

    private static String jsonLines(final int count, final int firstImageAt) {
        final StringBuilder text = new StringBuilder();
        for (int i = 0; i < count; i++) {
            final boolean image = i >= firstImageAt && (i - firstImageAt) % 5 == 0;
            text.append(record(i, image
                    ? dataUri(3_000_000)
                    : null)).append('\n');
        }
        return text.toString();
    }

    private static String jsonLinesSmall(final int count) {
        final StringBuilder text = new StringBuilder();
        for (int i = 0; i < count; i++) {
            text.append(record(i, i % 5 == 1
                    ? dataUri(45_000)
                    : null)).append('\n');
        }
        return text.toString();
    }

    private static String record(final int i, final String uri) {
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("timestamp", String.format("2026-12-03T09:00:%02d.000Z", i % 60));
        record.put("user", Map.of("id", "u" + (i % 4), "email", "user" + (i % 4) + "@example.org"));
        record.put("chat_id", String.format("c-%04d", i));
        if (uri != null) {
            record.put("messages", List.of(Map.of("role", "user", "content", "What is this?",
                    "files", List.of(Map.of("type", "image", "name", "shot.png", "url", uri)))));
        } else if (i % 5 == 3) {
            record.put("request", Map.of("method", "POST", "content_type", "application/x-www-form-urlencoded",
                    "body", "name=Alice+Smith&email=alice%40example.org&file=" + "QUJD".repeat(50) + "%3D%3D"));
        } else {
            record.put("messages", List.of(Map.of("role", "user", "content", "hello " + i)));
        }
        return JsonUtil.writeValueAsString(record, false);
    }

    private static String dataUri(final int bytes) {
        final byte[] raw = new byte[bytes];
        RANDOM.nextBytes(raw);
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(raw);
    }
}
