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

package stroom.widget.form.client;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestPendingInputs {

    @Test
    void testNothingWaitsWhileNothingIsPending() {
        final List<String> ran = new ArrayList<>();
        assertThat(PendingInputs.isPending()).isFalse();
        assertThat(PendingInputs.defer(() -> ran.add("ok"))).isFalse();
        assertThat(ran).isEmpty();
    }

    @Test
    void testAnActionWaitsUntilEveryCheckEnds() {
        final List<String> ran = new ArrayList<>();
        final Runnable first = PendingInputs.start();
        final Runnable second = PendingInputs.start();
        assertThat(PendingInputs.defer(() -> ran.add("ok"))).isTrue();

        first.run();
        assertThat(ran).isEmpty();
        // Ending a check twice doesn't end another
        first.run();
        assertThat(PendingInputs.isPending()).isTrue();

        second.run();
        assertThat(ran).containsExactly("ok");
        assertThat(PendingInputs.isPending()).isFalse();
    }

    @Test
    void testAnActionThatWaitsAgainIsRunOnceMore() {
        final List<String> ran = new ArrayList<>();
        final Runnable first = PendingInputs.start();
        final Runnable[] second = new Runnable[1];
        PendingInputs.defer(() -> {
            // The action wrote input that is now being checked, so it waits again
            if (second[0] == null) {
                second[0] = PendingInputs.start();
                PendingInputs.defer(() -> ran.add("ok"));
            }
        });
        first.run();
        assertThat(ran).isEmpty();
        second[0].run();
        assertThat(ran).containsExactly("ok");
    }

    @Test
    void testWhatIsTypedIsWrittenBeforeAnActionWaits() {
        final List<String> ran = new ArrayList<>();
        final Runnable[] check = new Runnable[1];
        // Writing what is typed starts its check, as a condition being edited does
        final Runnable removeWriter = PendingInputs.addWriter(() -> {
            if (check[0] == null) {
                check[0] = PendingInputs.start();
            }
        });
        try {
            assertThat(PendingInputs.defer(() -> ran.add("ok"))).isTrue();
            assertThat(ran).isEmpty();
            check[0].run();
            assertThat(ran).containsExactly("ok");
        } finally {
            removeWriter.run();
        }
        assertThat(PendingInputs.defer(() -> ran.add("again"))).isFalse();
    }

    // A writer that asks the server again each time, as for a condition it couldn't reach, would have an action wait
    // for ever if it were run again for the action that waited
    @Test
    void testAnActionThatWaitedDoesntWriteAgain() {
        final List<String> ran = new ArrayList<>();
        final List<Runnable> checks = new ArrayList<>();
        final Runnable removeWriter = PendingInputs.addWriter(() -> checks.add(PendingInputs.start()));
        try {
            final Runnable[] action = new Runnable[1];
            action[0] = () -> {
                if (!PendingInputs.defer(action[0])) {
                    ran.add("ok");
                }
            };
            action[0].run();
            assertThat(checks).hasSize(1);
            checks.get(0).run();
            assertThat(checks).hasSize(1);
            assertThat(ran).containsExactly("ok");
        } finally {
            removeWriter.run();
        }
    }
}
