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

package stroom.ai.impl;

import org.apache.hc.core5.concurrent.Cancellable;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class TestModelCallCancellation {

    @Test
    void theCancellationIsCurrentOnlyWithinTheCall() {
        final ModelCallCancellation cancellation = new ModelCallCancellation();
        final AtomicReference<ModelCallCancellation> seen = new AtomicReference<>();

        cancellation.runWithin(() -> seen.set(ModelCallCancellation.current()));

        assertThat(seen.get()).isSameAs(cancellation);
        assertThat(ModelCallCancellation.current()).isNull();
    }

    @Test
    void cancellingAbortsTheRequestsBeingMade() {
        final ModelCallCancellation cancellation = new ModelCallCancellation();
        final Cancellable running = Mockito.mock(Cancellable.class);
        final Cancellable ended = Mockito.mock(Cancellable.class);
        cancellation.register(running);
        cancellation.register(ended);
        cancellation.unregister(ended);

        assertThat(cancellation.cancel()).isTrue();

        assertThat(cancellation.isCancelled()).isTrue();
        Mockito.verify(running).cancel();
        Mockito.verify(ended, Mockito.never()).cancel();
    }

    @Test
    void cancellingWithNoRequestAbortsNothing() {
        final ModelCallCancellation cancellation = new ModelCallCancellation();

        assertThat(cancellation.cancel()).isFalse();
        assertThat(cancellation.isCancelled()).isTrue();
    }

    @Test
    void aRequestMadeAfterTheCancelIsAbortedAtOnce() {
        final ModelCallCancellation cancellation = new ModelCallCancellation();
        cancellation.cancel();
        final Cancellable late = Mockito.mock(Cancellable.class);

        cancellation.register(late);

        Mockito.verify(late).cancel();
        // It isn't kept, so a second cancel doesn't abort it again.
        assertThat(cancellation.cancel()).isFalse();
    }
}
