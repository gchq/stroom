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

import stroom.query.api.Column;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.IncludeExcludeFilter;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValString;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

class TestValFilter {

    // The include and exclude of a column that totals are ignored, and told of, as it has no value before the rows
    // are grouped, while those of other columns keep or leave out the values as they are found.
    @Test
    void includeAndExcludeOfAColumnThatTotalsAreIgnored() {
        final Column name = Column.builder()
                .id("name")
                .name("name")
                .expression("${name}")
                .filter(IncludeExcludeFilter.builder().includes("^a").build())
                .build();
        final Column count = Column.builder()
                .id("count")
                .name("count")
                .expression("count()")
                .filter(IncludeExcludeFilter.builder().includes("^5$").build())
                .build();
        final FieldIndex fieldIndex = new FieldIndex();
        final CompiledColumns compiledColumns = CompiledColumns.create(
                new ExpressionContext(), List.of(name, count), fieldIndex, Collections.emptyMap());
        final List<Column> ignored = new ArrayList<>();

        final Predicate<Val[]> predicate = ValFilter.create(
                ExpressionOperator.builder().build(),
                compiledColumns,
                null,
                new ExpressionPredicateFactory(),
                Collections.emptyMap(),
                null,
                ConditionErrors.logged("test"),
                ignored::add);

        assertThat(ignored).containsExactly(count);
        assertThat(predicate.test(new Val[]{ValString.create("abc")})).isTrue();
        assertThat(predicate.test(new Val[]{ValString.create("bcd")})).isFalse();
        assertThat(ValFilter.ignoredMessage(count))
                .contains("'count'")
                .contains("having");
    }
}
