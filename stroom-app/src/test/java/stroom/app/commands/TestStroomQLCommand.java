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

package stroom.app.commands;

import stroom.docref.DocRef;
import stroom.query.impl.StroomQLChecker.Finding;
import stroom.query.impl.StroomQLChecker.Fix;
import stroom.query.impl.StroomQLChecker.Report;
import stroom.query.impl.StroomQLChecker.Severity;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestStroomQLCommand {

    private static final DocRef DOC = new DocRef("Dashboard", "d1", "Logons");

    /// Each fix and each finding is a line, saying what it is in and where, under a count that says whether the
    /// fixes were made.
    @Test
    void testDescribe() {
        final Report report = new Report(
                List.of(new Fix(DOC, "time range", "from 'startOfDay()'", "from startOfDay()")),
                List.of(new Finding(DOC, null, Severity.ERROR, "It doesn't read"),
                        new Finding(null, "ViewContentProvider", Severity.WARNING, "Broken store")),
                false);

        assertThat(StroomQLCommand.describe(report, true)).containsExactly(
                "Fixes made: 1",
                "  Dashboard 'Logons' (d1), time range: from 'startOfDay()'  ->  from startOfDay()",
                "Found after the fixes: 2",
                "  ERROR Dashboard 'Logons' (d1): It doesn't read",
                "  WARNING ViewContentProvider: Broken store");
        assertThat(StroomQLCommand.describe(new Report(List.of(), List.of(), true), false)).containsExactly(
                "Fixes that --fix would make: 0",
                "Found once they are made: 0");
    }
}
