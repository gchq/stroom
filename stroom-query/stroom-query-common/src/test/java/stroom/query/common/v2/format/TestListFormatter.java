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

package stroom.query.common.v2.format;

import stroom.query.language.functions.Type;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestListFormatter {

    private final Formatter single = value -> value.toString() + "!";

    @Test
    void eachValueOfAListIsFormatted() {
        final ListFormatter formatter = ListFormatter.of(single);
        assertThat(formatter.format(ValList.create(Type.LONG, Arrays.asList(ValLong.create(1), ValNull.INSTANCE))))
                .isEqualTo("[1!, null]");
        assertThat(formatter.format(ValList.create(Type.LONG, List.of()))).isEqualTo("[]");
        assertThat(formatter.format(ValLong.create(2))).isEqualTo("2!");
    }

    // Whatever reads one value of a list at a time is given the formatter of one value.
    @Test
    void singleGivesTheFormatterOfOneValue() {
        assertThat(ListFormatter.single(ListFormatter.of(single))).isSameAs(single);
        assertThat(ListFormatter.single(single)).isSameAs(single);
    }
}
