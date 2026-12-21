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

package stroom.query.client.component;

import stroom.query.client.ConditionItem;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestExpressionItemRenderer {

    @Test
    void conditionIsNamedByItsText() {
        assertThat(ExpressionItemRenderer.getName(null, new ConditionItem("lowerCase(Feed) = 'x'", List.of("Feed"))))
                .isEqualTo("lowerCase(Feed) = 'x', condition");
        assertThat(ExpressionItemRenderer.getName(null, new ConditionItem("", null)))
                .startsWith("New condition, condition, can't be kept: Must have a condition");
    }

    // An item that can't be kept says why in its name
    @Test
    void conditionThatCantBeReadSaysWhy() {
        final ConditionItem condition = new ConditionItem("a", List.of());
        condition.write("b(");
        condition.checked("b(", null, "Can't be read");
        assertThat(ExpressionItemRenderer.getName(null, condition))
                .isEqualTo("b(, condition, can't be kept: Can't be read");
    }
}
