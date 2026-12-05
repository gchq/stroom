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
import stroom.ai.impl.tools.sample.RecordSplitter;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaRow;
import stroom.meta.shared.Status;
import stroom.query.api.ExpressionOperator;
import stroom.security.api.SecurityContext;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;

/// survey_feed's streams as the documented search reads them ([FeedParts], decided by the user 2026-12-05): listed
/// newest first below the oldest read, and each read to the survey's depth, its head and then windows further in,
/// with where each record is in its part.
class TestSurveyFeedToolFeedParts {

    private static final String FEED = "ACME-AUDIT";

    private final BuildWorld world = new BuildWorld();
    private final StreamReader streamReader = Mockito.mock(StreamReader.class);
    private final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    private final SurveyFeedTool tool = new SurveyFeedTool(streamReader, Mockito.mock(FeedNames.class), world.guard(),
            new SurveyDocuments(world.guard(), world.documentAccess, new DocumentWrites(world.documentAccess)),
            new Consent(() -> auditLog), new FewerStreams(Mockito.mock(SecurityContext.class)), world.documentAccess,
            auditLog, Mockito.mock(SourceTypeRegistries.class), world::records, () -> Mockito.mock(BuildPlan.class),
            AiConfig::new, Mockito.mock(SecurityContext.class));

    @Test
    void theStreamsAreListedNewestFirstBelowTheOldestRead() {
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean())).thenReturn(new ResultPage<>(List.of(
                new MetaRow(meta(4L), null, Map.of()), new MetaRow(meta(3L), null, Map.of()))));

        final List<Meta> listed = tool.newest(FEED, "Raw Events", 5L, 2);

        assertThat(listed).extracting(Meta::getId).containsExactly(4L, 3L);
        final ArgumentCaptor<ExpressionOperator> expression = ArgumentCaptor.forClass(ExpressionOperator.class);
        Mockito.verify(streamReader).find(expression.capture(), eq(2), eq(true));
        assertThat(String.valueOf(expression.getValue())).contains(FEED).contains("Raw Events").contains("5");
    }

    @Test
    void aPartsHeadAndItsWindowsFurtherInAreEachGivenWithWhereTheirRecordsAre() {
        Mockito.when(streamReader.meta(9L)).thenReturn(meta(9L));
        Mockito.when(streamReader.partCount(9L)).thenReturn(1);
        Mockito.when(streamReader.readHead(eq(9L), anyInt(), anyInt())).thenReturn(new StreamReader.RawHead(
                lines(0, 50, "LOGON"), true, 1));
        Mockito.when(streamReader.readWindows(eq(9L), eq(0), anyLong(), anyInt(), anyInt())).thenReturn(List.of(
                new StreamReader.Window(lines(5_000, 10, "LOGON") + line(5_010, "PWRESET"), 5_000, 400_000)));
        final List<FeedParts.PartRecords> given = new ArrayList<>();

        final FeedParts.Read read = tool.read(BuildToolCalls.context(), FEED, List.of(meta(9L)), null, given::add);

        assertThat(read.streamsRead()).containsExactly(9L);
        assertThat(read.stopped()).isFalse();
        assertThat(given).hasSize(2);
        assertThat(given.getFirst().chunk().records()).hasSize(50);
        assertThat(given.getFirst().location().applyAsLong(49)).isEqualTo(49);
        // The window's records where they are in the part: its first line's, on.
        final FeedParts.PartRecords window = given.get(1);
        assertThat(window.chunk().records()).hasSize(11);
        assertThat(window.chunk().records().get(10)).contains("PWRESET");
        assertThat(window.location().applyAsLong(10)).isEqualTo(5_010);
        assertThat(window.text(List.of(10))).isEqualTo(line(5_010, "PWRESET"));
    }

    @Test
    void aJsonArraysRecordsAreWrittenBackInTheirArray() {
        Mockito.when(streamReader.meta(9L)).thenReturn(meta(9L));
        Mockito.when(streamReader.partCount(9L)).thenReturn(1);
        Mockito.when(streamReader.readHead(eq(9L), anyInt(), anyInt())).thenReturn(new StreamReader.RawHead(
                "[{\"code\":\"LOGON\"},{\"code\":\"PWRESET\"}]", false, 1));
        final List<FeedParts.PartRecords> given = new ArrayList<>();

        tool.read(BuildToolCalls.context(), FEED, List.of(meta(9L)), null, given::add);

        assertThat(given).singleElement().satisfies(part -> {
            assertThat(part.chunk().format()).isEqualTo(RecordSplitter.JSON_ARRAY);
            assertThat(part.container()).isNotNull();
            assertThat(part.text(List.of(1)).strip()).isEqualTo("[{\"code\":\"PWRESET\"}]");
        });
    }

    private static Meta meta(final long id) {
        return Meta.builder().id(id).feedName(FEED).typeName("Raw Events").status(Status.UNLOCKED)
                .createMs(1_764_000_000_000L + id).build();
    }

    private static String lines(final int from, final int count, final String code) {
        return IntStream.range(from, from + count)
                .mapToObj(n -> line(n, code))
                .collect(Collectors.joining());
    }

    private static String line(final int n, final String code) {
        return "{\"n\":" + n + ",\"code\":\"" + code + "\"}\n";
    }
}
