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

package stroom.ai.impl.tools.sample;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestFieldBlocks {

    @Test
    void theFirstRecordsFieldsAreOneBlock() {
        final FieldBlocks blocks = new FieldBlocks();

        final FieldBlocks.Placed placed = blocks.place(List.of("b", "a", "c"));

        assertThat(placed.blocks()).containsExactly(1);
        assertThat(placed.newFields()).isTrue();
        assertThat(placed.splits()).isEmpty();
        assertThat(blocks.fieldsOf(1)).containsExactly("a", "b", "c");
    }

    @Test
    void aRecordHavingSomeOfABlockSplitsItTheNewBlockTakingThePartItHas() {
        final FieldBlocks blocks = new FieldBlocks();
        blocks.place(List.of("a", "b", "c"));

        final FieldBlocks.Placed placed = blocks.place(List.of("a", "b"));

        assertThat(placed.blocks()).containsExactly(2);
        assertThat(placed.splits()).isEqualTo(Map.of(2, 1));
        assertThat(placed.newFields()).isFalse();
        assertThat(blocks.fieldsOf(1)).containsExactly("c");
        assertThat(blocks.fieldsOf(2)).containsExactly("a", "b");
    }

    @Test
    void fieldsAlwaysTogetherStayOneBlockWhateverTheOrder() {
        final FieldBlocks blocks = new FieldBlocks();
        blocks.place(List.of("x", "y", "id"));
        blocks.place(List.of("id"));
        blocks.place(List.of("y", "x", "id", "z"));

        assertThat(blocks.toState()).isEqualTo(List.of(List.of("x", "y"), List.of("id"), List.of("z")));
    }

    @Test
    void aBlocksNumberKeepsItsMeaningAcrossStates() {
        final FieldBlocks first = new FieldBlocks();
        first.place(List.of("a", "b"));
        first.place(List.of("a", "c"));

        final FieldBlocks again = FieldBlocks.of(first.toState(), first.untracked());
        final FieldBlocks.Placed placed = again.place(List.of("a", "b", "c"));

        assertThat(again.toState()).isEqualTo(first.toState());
        assertThat(placed.blocks()).isEqualTo(Set.of(1, 2, 3));
        assertThat(placed.newFields()).isFalse();
    }

    @Test
    void fieldsPastTheMostAreCountedNotPlaced() {
        final FieldBlocks blocks = new FieldBlocks();
        final List<String> many = new java.util.ArrayList<>();
        for (int i = 0; i < FieldBlocks.MOST_FIELDS + 5; i++) {
            many.add("f" + i);
        }

        final FieldBlocks.Placed placed = blocks.place(many);
        final FieldBlocks.Placed again = blocks.place(List.of("f0", "f" + (FieldBlocks.MOST_FIELDS + 1)));

        assertThat(blocks.untracked()).isEqualTo(5);
        assertThat(placed.newFields()).isTrue();
        assertThat(again.newFields()).isFalse();
        assertThat(blocks.blockOf("f" + (FieldBlocks.MOST_FIELDS + 1))).isNull();
    }
}
