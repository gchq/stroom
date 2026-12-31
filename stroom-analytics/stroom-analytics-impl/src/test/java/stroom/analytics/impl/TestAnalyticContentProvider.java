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

import stroom.analytics.shared.AnalyticRuleDoc;
import stroom.analytics.shared.QueryLanguageVersion;
import stroom.analytics.shared.ReportDoc;
import stroom.docref.DocRef;
import stroom.query.api.TimeRange;
import stroom.query.check.SavedQueryContent;
import stroom.query.check.SavedQueryContent.Kind;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestAnalyticContentProvider {

    /// The query and time range of each rule and report are given, but not those of a rule written in Sigma.
    @Test
    void testRulesAndReports() {
        final DocRef stroomQlRule = new DocRef(AnalyticRuleDoc.TYPE, "r1", "StroomQL rule");
        final DocRef sigmaRule = new DocRef(AnalyticRuleDoc.TYPE, "r2", "Sigma rule");
        final DocRef report = new DocRef(ReportDoc.TYPE, "p1", "Report");

        final AnalyticRuleStore ruleStore = Mockito.mock(AnalyticRuleStore.class);
        Mockito.when(ruleStore.list()).thenReturn(List.of(stroomQlRule, sigmaRule));
        Mockito.when(ruleStore.readDocument(stroomQlRule)).thenReturn(AnalyticRuleDoc.builder()
                .uuid("r1")
                .languageVersion(QueryLanguageVersion.STROOM_QL_VERSION_0_1)
                .query("from a select b")
                .timeRange(new TimeRange("t", "startOfDay()", null))
                .build());
        Mockito.when(ruleStore.readDocument(sigmaRule)).thenReturn(AnalyticRuleDoc.builder()
                .uuid("r2")
                .languageVersion(QueryLanguageVersion.SIGMA)
                .query("title: x")
                .build());
        final ReportStore reportStore = Mockito.mock(ReportStore.class);
        Mockito.when(reportStore.list()).thenReturn(List.of(report));
        Mockito.when(reportStore.readDocument(report)).thenReturn(ReportDoc.builder()
                .uuid("p1")
                .query("from c select d")
                .build());

        final List<SavedQueryContent> contents = new ArrayList<>();
        new AnalyticContentProvider(ruleStore, reportStore).forEach(contents::add);

        // A rule or report with no time range is given All Time.
        assertThat(contents).extracting(SavedQueryContent::doc)
                .containsExactly(stroomQlRule, stroomQlRule, report, report);
        assertThat(contents).extracting(SavedQueryContent::kind)
                .containsExactly(Kind.QUERY, Kind.TIME_RANGE, Kind.QUERY, Kind.TIME_RANGE);
        assertThat(contents.get(1).timeRange().getFrom()).isEqualTo("startOfDay()");
        assertThat(contents.get(2).text()).isEqualTo("from c select d");
        Mockito.verify(ruleStore, Mockito.never()).writeDocument(Mockito.any());
        Mockito.verify(reportStore, Mockito.never()).writeDocument(Mockito.any());
    }

    /// A rule or report whose query or time range is fixed is saved with the rest of it as it was, and one that is
    /// left as it was, or is written in Sigma, isn't saved.
    @Test
    void testRewrite() {
        final DocRef rule = new DocRef(AnalyticRuleDoc.TYPE, "r1", "Rule");
        final DocRef sigmaRule = new DocRef(AnalyticRuleDoc.TYPE, "r2", "Sigma rule");
        final DocRef report = new DocRef(ReportDoc.TYPE, "p1", "Report");
        final AnalyticRuleStore ruleStore = Mockito.mock(AnalyticRuleStore.class);
        Mockito.when(ruleStore.list()).thenReturn(List.of(rule, sigmaRule));
        Mockito.when(ruleStore.readDocument(rule)).thenReturn(AnalyticRuleDoc.builder()
                .uuid("r1")
                .description("Logons")
                .query("from a select b")
                .timeRange(new TimeRange("t", "'2024-01-01T00:00:00Z'", null))
                .build());
        Mockito.when(ruleStore.readDocument(sigmaRule)).thenReturn(AnalyticRuleDoc.builder()
                .uuid("r2")
                .languageVersion(QueryLanguageVersion.SIGMA)
                .query("from a select b")
                .build());
        final ReportStore reportStore = Mockito.mock(ReportStore.class);
        Mockito.when(reportStore.list()).thenReturn(List.of(report));
        Mockito.when(reportStore.readDocument(report)).thenReturn(ReportDoc.builder()
                .uuid("p1")
                .query("from a select b")
                .build());

        new AnalyticContentProvider(ruleStore, reportStore).rewrite(content -> switch (content.kind()) {
            case QUERY -> content.withText("from a select c");
            case TIME_RANGE -> content.withTimeRange(new TimeRange("t", "2024-01-01T00:00:00Z", null));
            default -> content;
        });

        final ArgumentCaptor<AnalyticRuleDoc> savedRule = ArgumentCaptor.forClass(AnalyticRuleDoc.class);
        Mockito.verify(ruleStore).writeDocument(savedRule.capture());
        assertThat(savedRule.getValue().getUuid()).isEqualTo("r1");
        assertThat(savedRule.getValue().getDescription()).isEqualTo("Logons");
        assertThat(savedRule.getValue().getQuery()).isEqualTo("from a select c");
        assertThat(savedRule.getValue().getTimeRange().getFrom()).isEqualTo("2024-01-01T00:00:00Z");
        final ArgumentCaptor<ReportDoc> savedReport = ArgumentCaptor.forClass(ReportDoc.class);
        Mockito.verify(reportStore).writeDocument(savedReport.capture());
        assertThat(savedReport.getValue().getQuery()).isEqualTo("from a select c");
    }
}
