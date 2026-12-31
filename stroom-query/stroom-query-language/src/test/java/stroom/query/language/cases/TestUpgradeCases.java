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

package stroom.query.language.cases;

import stroom.query.language.cases.CaseTable.Case;

import org.assertj.core.api.Assumptions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/// Runs the table of cases of what saved text becomes when Stroom is upgraded, `upgrade.md`.
///
/// Nothing rewrites saved text yet, so no case is due, and one that is due fails here. Stages 21 and 22 of
/// `stroom-query-language/docs/types-and-comparisons-plan.md` build the reader of old text and the rewrites, and
/// then run each case here: the saved text is rewritten, and what it becomes and how it is listed are compared with
/// the case. Until then this checks that each case is well made.
class TestUpgradeCases {

    private static final String SILENT = "silent";
    private static final String WARNING = "warning";
    private static final String ERROR = "error";
    private static final Set<String> OUTCOMES = Set.of(SILENT, WARNING, ERROR);
    private static final Set<String> PLACES = Set.of("any", "rule", "elsewhere");

    @TestFactory
    Stream<DynamicTest> upgradeCases() {
        return CaseTable.read("upgrade.md")
                .stream()
                .map(c -> DynamicTest.dynamicTest(c.name() + " in " + c.get("In"), () -> testCase(c)));
    }

    // Every case is read, due or not, so that a mistake in the table is found when it is written.
    @Test
    void everyCaseIsWellMade() {
        assertThat(CaseTable.read("upgrade.md")).isNotEmpty().allSatisfy(c -> {
            assertThat(c.get("Saved")).as(c.where()).isNotBlank();
            assertThat(c.get("Outcome")).as(c.where()).isIn(OUTCOMES);
            assertThat(c.get("In")).as(c.where()).isIn(PLACES);
            if (ERROR.equals(c.get("Outcome"))) {
                assertThat(c.get("Becomes")).as("%s: Text that is an error is left as it is", c.where()).isEmpty();
            } else {
                assertThat(c.get("Becomes")).as(c.where()).isNotBlank();
            }
        });
    }

    private static void testCase(final Case c) {
        Assumptions.assumeThat(c.isDue()).as(c.due()).isTrue();
        fail("%s: The case is due, but nothing rewrites saved text until stages 21 and 22, which run the cases of "
             + "this table", c.where());
    }
}
