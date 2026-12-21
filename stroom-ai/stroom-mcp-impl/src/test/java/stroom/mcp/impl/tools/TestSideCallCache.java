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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.ModelSideCalls;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestSideCallCache {

    @Test
    void anAnswerIsKeptByItsKeyAndANullAnswerIsNot() {
        final SideCallCache<String> cache = new SideCallCache<>();
        final AtomicInteger asked = new AtomicInteger();

        assertThat(cache.get("a", key -> "answer " + asked.incrementAndGet())).isEqualTo("answer 1");
        assertThat(cache.get("a", key -> "answer " + asked.incrementAndGet())).isEqualTo("answer 1");
        assertThat(cache.get("b", key -> null)).isNull();
        assertThat(cache.get("b", key -> "answer " + asked.incrementAndGet())).isEqualTo("answer 2");
        assertThat(cache.size()).isEqualTo(2);
    }

    @Test
    void anAnswerNotToBeKeptIsUsedAndAskedAgainAndAFailureIsNeverKept() {
        final SideCallCache<String> cache = new SideCallCache<>();
        final AtomicInteger asked = new AtomicInteger();

        assertThat(cache.get("a", key -> "part " + asked.incrementAndGet(), answer -> false)).isEqualTo("part 1");
        assertThat(cache.get("a", key -> "part " + asked.incrementAndGet(), answer -> false)).isEqualTo("part 2");
        assertThatThrownBy(() -> cache.get("b", key -> {
            throw new ModelSideCalls.SideCallException("unreadable");
        })).isInstanceOf(ModelSideCalls.SideCallException.class);
        assertThat(cache.get("b", key -> "answer")).isEqualTo("answer");
        assertThat(cache.size()).isEqualTo(1);
    }

    @Test
    void theCacheIsClearedPastTheMostKept() {
        final SideCallCache<String> cache = new SideCallCache<>();
        for (int i = 0; i < SideCallCache.MOST_KEPT; i++) {
            cache.get("key " + i, key -> key);
        }
        assertThat(cache.size()).isEqualTo(SideCallCache.MOST_KEPT);

        cache.get("one more", key -> key);

        assertThat(cache.size()).isEqualTo(1);
    }
}
