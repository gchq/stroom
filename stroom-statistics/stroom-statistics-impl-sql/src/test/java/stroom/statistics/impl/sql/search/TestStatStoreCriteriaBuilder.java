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

package stroom.statistics.impl.sql.search;

import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.statistics.impl.sql.shared.StatisticStoreDoc;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestStatStoreCriteriaBuilder {

    @Test
    void conditionIsRefusedWithTheReason() {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(StatisticStoreDoc.FIELD_NAME_DATE_TIME, Condition.BETWEEN,
                        "2024-01-01T00:00:00.000Z,2024-01-02T00:00:00.000Z")
                .addItem(ExpressionCondition.builder()
                        .expression("lowerCase(user) = 'a'")
                        .fields(List.of("user"))
                        .build())
                .build();

        assertThatThrownBy(() -> StatStoreCriteriaBuilder.buildCriteria(
                StatisticStoreDoc.builder().uuid(UUID.randomUUID().toString()).build(),
                expression,
                DateTimeSettings.builder().build()))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("isn't a field compared with a value");
    }
}
