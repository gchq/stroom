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

package stroom.query.common.v2;

import stroom.query.api.ExpressionOperator;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValuesConsumer;
import stroom.query.language.functions.ref.LeftOut;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestConditionErrors {

    // A source whose rows are for a search counts what its where leaves out, for the search to report.
    @Test
    void aSourceForASearchCountsWhatItsWhereLeavesOut() {
        final LeftOut leftOut = new LeftOut();
        final ValuesConsumer search = new ValuesConsumer() {
            @Override
            public void accept(final Val[] values) {
            }

            @Override
            public LeftOut getLeftOut() {
                return leftOut;
            }
        };

        final ConditionErrors errors = ConditionErrors.where(search, ExpressionOperator.builder().build());
        errors.add("Can't compare text with a long");
        errors.add("Another");

        assertThat(leftOut.drain()).containsExactly(
                "Rows left out as the where condition was an error: 2, the first: Can't compare text with a long");
    }

    // Rows that aren't for a search have nowhere to be reported, so are logged, and not counted.
    @Test
    void aSourceNotForASearchLogsWhatItsWhereLeavesOut() {
        final ValuesConsumer notASearch = values -> {
        };

        final ConditionErrors errors = ConditionErrors.where(notASearch, ExpressionOperator.builder().build());
        errors.add("Can't compare text with a long");

        assertThat(notASearch.getLeftOut()).isNull();
    }
}
