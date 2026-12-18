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

package stroom.query;

import stroom.dashboard.impl.DashboardStore;
import stroom.dashboard.shared.DashboardConfig;
import stroom.dashboard.shared.DashboardDoc;
import stroom.docref.DocRef;
import stroom.docstore.api.UpgradeTasks;
import stroom.query.api.TimeRange;
import stroom.query.impl.QueryStore;
import stroom.query.impl.StroomQLChecker;
import stroom.query.impl.StroomQLChecker.Fix;
import stroom.query.impl.StroomQLChecker.Report;
import stroom.query.impl.StroomQLFixStartup;
import stroom.query.shared.QueryDoc;
import stroom.test.AbstractCoreIntegrationTest;

import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestStroomQLCheckerIntegration extends AbstractCoreIntegrationTest {

    @Inject
    private StroomQLChecker checker;
    @Inject
    private QueryStore queryStore;
    @Inject
    private DashboardStore dashboardStore;
    @Inject
    private StroomQLFixStartup startup;
    @Inject
    private UpgradeTasks upgradeTasks;

    /// The fixes of saved documents are listed without changing them, then made and saved, and then there is
    /// nothing left to fix.
    @Test
    void testFixSavedDocuments() {
        final DocRef queryRef = queryStore.createDocument("Logons");
        queryStore.writeDocument(queryStore.readDocument(queryRef).copy()
                .query("from Logons select UserId")
                .timeRange(new TimeRange("Range", "'day() - 1d'", "now()"))
                .build());
        final DocRef dashboardRef = dashboardStore.createDocument("Logons");
        dashboardStore.writeDocument(dashboardStore.readDocument(dashboardRef).copy()
                .dashboardConfig(DashboardConfig.builder()
                        .timeRange(new TimeRange("Range", null, "\"now()\""))
                        .build())
                .build());

        final Report listed = checker.fix(false);

        assertThat(fixesOf(listed, queryRef, dashboardRef)).containsExactlyInAnyOrder(
                new Fix(queryRef, "time range", "from 'day() - 1d'", "from day() - 1d"),
                new Fix(dashboardRef, "time range", "to \"now()\"", "to now()"));
        assertThat(queryStore.readDocument(queryRef).getTimeRange().getFrom()).isEqualTo("'day() - 1d'");

        final Report made = checker.fix(true);

        assertThat(fixesOf(made, queryRef, dashboardRef)).isEqualTo(fixesOf(listed, queryRef, dashboardRef));
        final QueryDoc query = queryStore.readDocument(queryRef);
        assertThat(query.getTimeRange()).isEqualTo(new TimeRange("Range", "day() - 1d", "now()"));
        assertThat(query.getQuery()).isEqualTo("from Logons select UserId");
        final DashboardDoc dashboard = dashboardStore.readDocument(dashboardRef);
        assertThat(dashboard.getDashboardConfig().getTimeRange()).isEqualTo(new TimeRange("Range", null, "now()"));
        assertThat(fixesOf(checker.fix(true), queryRef, dashboardRef)).isEmpty();
    }

    /// The fixes at start-up are bound and run, and are then no longer due.
    @Test
    void testStartup() {
        startup.run();

        assertThat(upgradeTasks.isDue("stroomql-fix")).isFalse();
    }

    private static List<Fix> fixesOf(final Report report, final DocRef... docs) {
        final Set<DocRef> wanted = Set.of(docs);
        return report.fixes().stream().filter(fix -> wanted.contains(fix.doc())).toList();
    }
}
