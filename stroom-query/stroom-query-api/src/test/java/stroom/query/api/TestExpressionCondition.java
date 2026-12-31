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

package stroom.query.api;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class TestExpressionCondition {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Feed = TEST_FEED          | Feed, TEST_FEED | true",
            "Feed!=TEST_FEED           | Feed, TEST_FEED | true",
            "Size > Other              | Size, Other     | true",
            "lowerCase(Feed) = Other   | Feed, Other     | false",
            "Feed = concat(A)          | Feed, A         | false",
            "lowerCase(Feed) = 'a'     | Feed            | false"})
    void refusalHintsThatTextIsWrittenInQuotesWhereAFieldIsComparedWithAName(final String expression,
                                                                             final String fields,
                                                                             final boolean hint) {
        final String[] names = fields.split(", ");
        final String message = ExpressionCondition.builder()
                .expression(expression)
                .fields(Arrays.asList(names))
                .build()
                .notSearchableMessage();

        assertThat(message).startsWith("The condition '" + expression + "' isn't a field compared with a value");
        if (hint) {
            assertThat(message).endsWith(". If '" + names[1] + "' is text, and not a field, it is written in "
                                         + "quotes, as '" + names[1] + "'");
        } else {
            assertThat(message).doesNotContain("written in quotes");
        }
    }
}
