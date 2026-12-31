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

package stroom.analytics.impl;

import stroom.analytics.shared.NotificationConfig;
import stroom.analytics.shared.NotificationDestinationType;
import stroom.analytics.shared.NotificationEmailDestination;
import stroom.analytics.shared.ReportDoc;
import stroom.analytics.shared.ReportSettings;
import stroom.dashboard.shared.DownloadSearchResultFileType;
import stroom.query.api.DestroyReason;
import stroom.query.api.SearchRequest;
import stroom.query.api.UserTimeZone;
import stroom.query.common.v2.CompletionState;
import stroom.query.common.v2.DataStore;
import stroom.query.common.v2.ExpressionContextFactory;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.common.v2.ResultStore;
import stroom.query.common.v2.ResultStoreManager;
import stroom.query.common.v2.ResultStoreManager.RequestAndStore;
import stroom.query.language.SearchRequestFactory;
import stroom.query.language.functions.UserTimeZoneUtil;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestReportExecutor {

    // Eight in the evening UTC on 1 July 2024, which is five in the morning of 2 July in Tokyo.
    private static final Instant EXECUTION_TIME = Instant.parse("2024-07-01T20:00:00Z");

    private final ResultStoreManager resultStoreManager = Mockito.mock(ResultStoreManager.class);
    private final EmailSender emailSender = Mockito.mock(EmailSender.class);

    // A report is searched and written with the settings of the request that its query was compiled into: in the
    // zone of the query's timezone clause where it has one, else in the zone of the report, else in UTC. The name
    // of its file has the time of the run in that zone, and its email is given the zone.
    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "none", value = {
            "from events timezone 'Asia/Tokyo' select Name|Europe/London|Asia/Tokyo|2024-07-02T05",
            "from events timezone 'Asia/Tokyo' select Name|none|Asia/Tokyo|2024-07-02T05",
            "from events select Name|Europe/London|Europe/London|2024-07-01T21",
            "from events select Name|none|UTC|2024-07-01T20"})
    void reportIsWrittenInTheZoneOfTheCompiledRequest(final String query,
                                                      final String reportZone,
                                                      final String expectedZone,
                                                      final String expectedFileTime,
                                                      @TempDir final Path tempDir) throws InterruptedException {
        final ReportDoc report = ReportDoc.builder()
                .uuid("report")
                .name("report")
                .query(query)
                .timeZone(reportZone == null
                        ? null
                        : UserTimeZone.fromId(reportZone))
                .reportSettings(ReportSettings.builder()
                        .fileType(DownloadSearchResultFileType.CSV)
                        .sendEmptyReports(true)
                        .build())
                .notifications(List.of(NotificationConfig.builder()
                        .uuid("notification")
                        .enabled(true)
                        .destinationType(NotificationDestinationType.EMAIL)
                        .destination(new NotificationEmailDestination("to@example.com", null, null, null, null))
                        .build()))
                .build();
        final ResultStore resultStore = Mockito.mock(ResultStore.class);
        final DataStore dataStore = Mockito.mock(DataStore.class);
        Mockito.when(dataStore.getCompletionState()).thenReturn(Mockito.mock(CompletionState.class));
        Mockito.when(resultStore.getData(SearchRequestFactory.TABLE_COMPONENT_ID)).thenReturn(dataStore);
        Mockito.when(resultStoreManager.getResultStore(Mockito.any()))
                .thenAnswer(invocation -> new RequestAndStore(invocation.getArgument(0), resultStore));
        Mockito.when(resultStoreManager.getSearchStore(Mockito.any())).thenReturn(resultStore);

        executor(tempDir).run(report, null, EXECUTION_TIME, EXECUTION_TIME, null, null, null);

        // The search is in the zone.
        final ArgumentCaptor<SearchRequest> searched = ArgumentCaptor.forClass(SearchRequest.class);
        Mockito.verify(resultStoreManager).getResultStore(searched.capture());
        assertThat(zoneOf(searched.getValue())).isEqualTo(ZoneId.of(expectedZone).normalized());
        assertThat(searched.getValue().getDateTimeSettings().getReferenceTime())
                .isEqualTo(EXECUTION_TIME.toEpochMilli());

        // What is written is in the zone.
        final ArgumentCaptor<ReportFile> reportFile = ArgumentCaptor.forClass(ReportFile.class);
        final ArgumentCaptor<ZoneId> emailZone = ArgumentCaptor.forClass(ZoneId.class);
        Mockito.verify(emailSender).sendReport(Mockito.eq(report), Mockito.any(), reportFile.capture(),
                Mockito.eq(EXECUTION_TIME), Mockito.eq(EXECUTION_TIME), emailZone.capture());
        assertThat(emailZone.getValue()).isEqualTo(ZoneId.of(expectedZone).normalized());
        assertThat(reportFile.getValue().file().getFileName().toString()).startsWith("report_" + expectedFileTime);

        Mockito.verify(resultStoreManager).destroy(Mockito.any(), Mockito.eq(DestroyReason.NO_LONGER_NEEDED));
    }

    private static ZoneId zoneOf(final SearchRequest searchRequest) {
        return UserTimeZoneUtil.getZoneId(searchRequest.getDateTimeSettings());
    }

    // An executor that compiles the text of a report's query, searches a store with no rows, and emails what it
    // writes.
    private ReportExecutor executor(final Path tempDir) {
        return new ReportExecutor(
                null,
                null,
                resultStoreManager,
                null,
                null,
                RuleZoneTestFactory.searchRequestFactory(),
                new ExpressionContextFactory(),
                new ExpressionPredicateFactory(),
                null,
                () -> tempDir,
                null,
                new NotificationStateService(),
                () -> emailSender,
                null,
                null,
                null,
                RuleTimeZones::new);
    }
}
