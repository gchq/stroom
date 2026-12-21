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
import stroom.task.api.TaskTerminatedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/// One tool call's side calls: how long their answers are waited for; the answers had in the call, so the call sees
/// one answer to a question however often it asks it; the side calls that couldn't be had in the call, never asked
/// again in it; and what couldn't be had, said in the tool's result so that a missing answer is never taken for an
/// empty one.
final class SideCallRun {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SideCallRun.class);

    private final Duration wait;
    private final Map<String, Object> answered = new ConcurrentHashMap<>();
    // By what couldn't be had (e.g. "The focused look"), then by what it was for (an event type), why.
    private final Map<String, Map<String, String>> failed = new LinkedHashMap<>();
    // Each said once, however often the call reads the answer that gave it.
    private final Set<String> notes = Collections.synchronizedSet(new LinkedHashSet<>());

    /// A call's side calls, the answers asked together waited for up to [FocusedLooks#WAIT_SECONDS].
    SideCallRun() {
        this(Duration.ofSeconds(FocusedLooks.WAIT_SECONDS));
    }

    /// @param wait How long the answers asked together are waited for, all told.
    SideCallRun(final Duration wait) {
        this.wait = wait;
    }

    /// The answer to a question: the one had earlier in this call, else the one kept, else asked now.
    ///
    /// @param cache The answers kept across calls.
    /// @param key   The question, with whatever scopes it.
    /// @param ask   Asks it.
    /// @param <V>   The answer.
    /// @return The answer; null where there is none.
    @SuppressWarnings("unchecked")
    <V> V answer(final SideCallCache<V> cache, final String key, final Function<String, V> ask) {
        final Object had = answered.get(key);
        if (had != null) {
            return (V) had;
        }
        final V answer = cache.get(key, ask);
        if (answer != null) {
            answered.put(key, answer);
        }
        return answer;
    }

    /// Asks the side calls together, each on a thread of its own, and waits for their answers up to this call's wait
    /// all told: one not answered by then is cancelled and given up on, never waited for past the wait.
    ///
    /// @param asks Each side call, by what it is for.
    /// @param <K>  What each is for.
    /// @param <V>  The answer.
    /// @return Each side call's answer, or why it couldn't be had, in the order asked.
    /// @throws TaskTerminatedException if the run was stopped: the thread was interrupted, or a side call was stopped.
    /// @throws CancellationException   if a side call was cancelled.
    <K, V> Map<K, Answered<V>> await(final Map<K, Callable<V>> asks) {
        final Map<K, Future<V>> futures = new LinkedHashMap<>();
        final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            asks.forEach((key, ask) -> futures.put(key, pool.submit(ask)));
            final long deadline = System.nanoTime() + wait.toNanos();
            final Map<K, Answered<V>> out = new LinkedHashMap<>();
            for (final Map.Entry<K, Future<V>> entry : futures.entrySet()) {
                out.put(entry.getKey(), answered(entry.getValue(), deadline));
            }
            return out;
        } finally {
            // Never waits for a side call: those still running are interrupted and left to end.
            futures.values().forEach(future -> future.cancel(true));
            pool.shutdownNow();
        }
    }

    private <V> Answered<V> answered(final Future<V> future, final long deadline) {
        try {
            return new Answered<>(future.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS),
                    null);
        } catch (final TimeoutException e) {
            future.cancel(true);
            return new Answered<>(null, "no answer within " + (wait.toMillis() < 1_000
                    ? wait.toMillis() + " ms"
                    : wait.toSeconds() + " s"));
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TaskTerminatedException();
        } catch (final ExecutionException e) {
            final Throwable cause = Objects.requireNonNullElse(e.getCause(), e);
            stopping(cause);
            LOGGER.debug("Side call failed: {}", cause.getMessage());
            return new Answered<>(null, why(cause));
        }
    }

    /// Rethrows a stop: a stopped run must stop, never read as a side call that couldn't be had.
    ///
    /// @param e What a side call threw.
    /// @throws TaskTerminatedException if it is one.
    /// @throws CancellationException   if it is one.
    static void stopping(final Throwable e) {
        if (e instanceof final TaskTerminatedException terminated) {
            throw terminated;
        }
        if (e instanceof final CancellationException cancelled) {
            throw cancelled;
        }
    }

    /// @param e What a side call threw.
    /// @return Why it couldn't be had, in a few words.
    static String why(final Throwable e) {
        if (e instanceof ModelSideCalls.SideCallException && !NullSafe.isBlankString(e.getMessage())) {
            return e.getMessage();
        }
        return NullSafe.isBlankString(e.getMessage())
                ? e.getClass().getSimpleName()
                : e.getClass().getSimpleName() + ": " + e.getMessage();
    }

    /// Records a side call that couldn't be had in this call: it is not asked again in it, and is said.
    ///
    /// @param what What couldn't be had, e.g. "The focused look".
    /// @param id   What it was for, e.g. an event type.
    /// @param why  Why.
    void fail(final String what, final String id, final String why) {
        synchronized (failed) {
            failed.computeIfAbsent(what, key -> new LinkedHashMap<>()).putIfAbsent(id, why);
        }
    }

    /// @param what What couldn't be had, e.g. "The focused look".
    /// @param id   What it was for.
    /// @return Why it couldn't be had earlier in this call; empty where it wasn't asked, or was answered.
    Optional<String> failed(final String what, final String id) {
        synchronized (failed) {
            return Optional.ofNullable(failed.getOrDefault(what, Map.of()).get(id));
        }
    }

    /// Records a line to say in the tool's result (an answer that left out some of what was asked, say).
    ///
    /// @param line The line.
    void note(final String line) {
        notes.add(line);
    }

    /// @return What couldn't be had in this call, a line each: the side calls that couldn't be had, by what they
    ///         were, then the notes; empty where every answer was had.
    List<String> said() {
        final List<String> out = new ArrayList<>();
        synchronized (failed) {
            failed.forEach((what, byId) -> {
                final List<String> each = new ArrayList<>();
                byId.forEach((id, why) -> each.add(id + " (" + why + ")"));
                out.add(what + " couldn't be had for " + byId.size() + " event type(s): " + String.join("; ", each)
                        + ". Nothing of it is applied or said for them this time; the next check asks again.");
            });
        }
        synchronized (notes) {
            out.addAll(notes);
        }
        return out;
    }


    // --------------------------------------------------------------------------------


    /// A side call's answer, or why it couldn't be had.
    ///
    /// @param value   The answer; null where it couldn't be had.
    /// @param failure Why it couldn't be had; null where it was.
    /// @param <V>     The answer.
    record Answered<V>(V value, String failure) {

    }
}
