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

import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import org.apache.hc.core5.concurrent.Cancellable;

import java.util.ArrayList;
import java.util.List;

/// Lets a call of a model, made on one thread, be aborted from another.
///
/// The call is run with [#runWithin(Runnable)], and each HTTP request [ApacheHttpClient] makes for it while it
/// runs is registered here. [#cancel()] aborts them, discarding their connections, so a request still waiting
/// for the model's first byte, or one part way through a streamed answer, ends at once. Closing a streamed
/// answer's body instead reads the rest of it first, so would wait for the model to finish.
final class ModelCallCancellation {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ModelCallCancellation.class);

    private static final ScopedValue<ModelCallCancellation> CURRENT = ScopedValue.newInstance();

    private final List<Cancellable> requests = new ArrayList<>();
    private boolean cancelled;

    /// Runs a call of a model, so that the HTTP requests it makes on this thread can be aborted by [#cancel()].
    ///
    /// @param call The call.
    void runWithin(final Runnable call) {
        ScopedValue.where(CURRENT, this).run(call);
    }

    /// @return The cancellation of the call running on this thread, or null if there isn't one.
    static ModelCallCancellation current() {
        return CURRENT.isBound()
                ? CURRENT.get()
                : null;
    }

    /// Registers an HTTP request the call is making, so that it is aborted if the call is cancelled. A request
    /// registered once the call has been cancelled is aborted at once.
    ///
    /// @param request The request.
    void register(final Cancellable request) {
        final boolean abortNow;
        synchronized (this) {
            abortNow = cancelled;
            if (!abortNow) {
                requests.add(request);
            }
        }
        if (abortNow) {
            request.cancel();
        }
    }

    /// Forgets a request once it has ended.
    ///
    /// @param request The request.
    synchronized void unregister(final Cancellable request) {
        requests.remove(request);
    }

    /// @return True if the call has been cancelled.
    synchronized boolean isCancelled() {
        return cancelled;
    }

    /// Cancels the call, aborting any request it is making.
    ///
    /// @return True if a request was aborted.
    boolean cancel() {
        final List<Cancellable> toAbort;
        synchronized (this) {
            cancelled = true;
            toAbort = List.copyOf(requests);
            requests.clear();
        }
        for (final Cancellable request : toAbort) {
            try {
                request.cancel();
            } catch (final RuntimeException e) {
                LOGGER.debug("Unable to abort a model request", e);
            }
        }
        LOGGER.debug("cancel() - aborted {} request(s)", toAbort.size());
        return !toAbort.isEmpty();
    }
}
