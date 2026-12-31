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

    /// The upgrade of saved queries is not in this build, so a fix of saved documents lists no fix and changes
    /// none of them, whether or not it is asked to save.
    @Test
    void testFixChangesNoSavedDocument() {
        final DocRef queryRef = queryStore.createDocument("Logons");
        queryStore.writeDocument(queryStore.readDocument(queryRef).copy()
                .query("from Logons select UserId")
                .timeRange(new TimeRange("Range", "'startOfDay() - 1d'", "now()"))
                .build());
        final DocRef dashboardRef = dashboardStore.createDocument("Logons");
        dashboardStore.writeDocument(dashboardStore.readDocument(dashboardRef).copy()
                .dashboardConfig(DashboardConfig.builder()
                        .timeRange(new TimeRange("Range", null, "\"now()\""))
                        .build())
                .build());

        for (final boolean save : new boolean[]{false, true}) {
            final Report report = checker.fix(save);

            assertThat(fixesOf(report, queryRef, dashboardRef)).isEmpty();
            final QueryDoc query = queryStore.readDocument(queryRef);
            assertThat(query.getTimeRange()).isEqualTo(new TimeRange("Range", "'startOfDay() - 1d'", "now()"));
            assertThat(query.getQuery()).isEqualTo("from Logons select UserId");
            final DashboardDoc dashboard = dashboardStore.readDocument(dashboardRef);
            assertThat(dashboard.getDashboardConfig().getTimeRange())
                    .isEqualTo(new TimeRange("Range", null, "\"now()\""));
        }
    }

    /// Start-up is bound and runs, and leaves the task of the fixes as it was, as the upgrade is not in this build.
    @Test
    void testStartup() {
        final boolean due = upgradeTasks.isDue("stroomql-fix");

        startup.run();

        assertThat(upgradeTasks.isDue("stroomql-fix")).isEqualTo(due);
    }

    private static List<Fix> fixesOf(final Report report, final DocRef... docs) {
        final Set<DocRef> wanted = Set.of(docs);
        return report.fixes().stream().filter(fix -> wanted.contains(fix.doc())).toList();
    }
}
