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


package stroom.ai.impl.tools.workspace;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// Tests [JoinedValues]: several values in one cell, a comma or backslash in a value escaped so they split back.
class TestJoinedValues {

    @Test
    void valuesAreJoinedWithACommaAndSpaceTheirCommasAndBackslashesEscaped() {
        assertThat(JoinedValues.join(List.of("bob", "ann"))).isEqualTo("bob, ann");
        assertThat(JoinedValues.join(List.of("x, y", "C:\\temp", "p | q"))).isEqualTo("x\\, y, C:\\\\temp, p | q");
        assertThat(JoinedValues.join(List.of("one"))).isEqualTo("one");
        assertThat(JoinedValues.join(List.of())).isEmpty();
        assertThat(JoinedValues.join(null)).isEmpty();
        assertThat(JoinedValues.join(Arrays.asList("a", null, ""))).isEqualTo("a, , ");
    }

    @Test
    void aJoinedCellSplitsBackIntoItsValues() {
        for (final List<String> values : List.of(List.of("bob", "ann"), List.of("x, y", "C:\\temp", "p | q"),
                List.of("a\\,b", "\\", ",", " lead", "trail "), List.of("one"))) {
            assertThat(JoinedValues.split(JoinedValues.join(values))).isEqualTo(values);
        }
        assertThat(JoinedValues.split("")).isEmpty();
        assertThat(JoinedValues.split(null)).isEmpty();
        // Not joined this way: split by the rule, a lone trailing backslash kept.
        assertThat(JoinedValues.split("a,b,  c\\")).containsExactly("a", "b", " c\\");
    }
}
