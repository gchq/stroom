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

import stroom.documentation.shared.DocumentationDoc;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestStaleSaves {

    @Test
    void aStaleSaveIsMadeAgainUntilItIsSaved() {
        final AtomicInteger made = new AtomicInteger();

        final String saved = StaleSaves.retried("notes", () -> {
            if (made.incrementAndGet() < 3) {
                throw new RuntimeException("DocRef{uuid='n'} has been modified by another user");
            }
            return "saved";
        });

        assertThat(saved).isEqualTo("saved");
        assertThat(made).hasValue(3);
    }

    @Test
    void aSecondDocOfANameMadeOnAnotherNodeIsMadeAgainToo() {
        final AtomicInteger made = new AtomicInteger();

        StaleSaves.retried("notes", () -> {
            if (made.incrementAndGet() == 1) {
                throw new RuntimeException("A Documentation 'ACME - Source Notes' is already in build b");
            }
        });

        assertThat(made).hasValue(2);
    }

    @Test
    void anyOtherFailureOrTooManyStaleSavesIsGivenUp() {
        final AtomicInteger made = new AtomicInteger();

        assertThatThrownBy(() -> StaleSaves.retried("notes", () -> {
            made.incrementAndGet();
            throw new IllegalStateException("no store");
        })).hasMessage("no store");
        assertThat(made).hasValue(1);

        made.set(0);
        assertThatThrownBy(() -> StaleSaves.retried("notes", () -> {
            made.incrementAndGet();
            throw new RuntimeException("has been modified by another user");
        })).hasMessageContaining("modified by another user");
        assertThat(made).hasValue(StaleSaves.ATTEMPTS);
    }

    @Test
    void aChangeMadeWithinAnotherIsMadeAgainOnlyAsPartOfIt() {
        final AtomicInteger outer = new AtomicInteger();
        final AtomicInteger inner = new AtomicInteger();

        StaleSaves.retried("notes", () -> {
            outer.incrementAndGet();
            StaleSaves.retried("cache", () -> {
                if (inner.incrementAndGet() == 1) {
                    throw new RuntimeException("has been modified by another user");
                }
            });
        });

        assertThat(outer).hasValue(2);
        assertThat(inner).hasValue(2);
    }

    @Test
    void aDocIsSavedWithTheVersionFirstReadThenTheVersionItSaved() {
        final DocumentationDoc read = doc("v1");
        final DocumentationDoc newer = doc("v2");

        StaleSaves.retried("notes", () -> {
            StaleSaves.seen(read);
            StaleSaves.seen(newer);
            // Read again after another save: still saved as read first, so Stroom refuses it.
            assertThat(StaleSaves.asRead(newer).getVersion()).isEqualTo("v1");
            StaleSaves.saved(doc("v3"));
            assertThat(StaleSaves.asRead(doc("v3")).getVersion()).isEqualTo("v3");
        });
        // Outside a change: as it is.
        assertThat(StaleSaves.asRead(newer).getVersion()).isEqualTo("v2");
    }

    private static DocumentationDoc doc(final String version) {
        return DocumentationDoc.builder().uuid("n").name("Notes").version(version).build();
    }
}
