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

import java.util.ArrayList;
import java.util.List;

/// Input that the server is still checking, as a condition of an expression that it is reading, which can't be
/// kept until it has been checked. What would keep it, as a dialog's OK, a save or a search, waits for it with
/// [#defer(Runnable)], and then goes on, keeping it or refusing it as it is then. A field whose typing is checked
/// once it is written, as a condition being edited, is written first ([#addWriter(Runnable)]).
public final class PendingInputs {

    private static final List<Runnable> WAITING = new ArrayList<>();
    private static final List<Runnable> WRITERS = new ArrayList<>();
    private static int pending;
    // Whether actions that waited are being run, which don't write what is typed again, as a writer may check it
    // again (as one that asks the server again if it couldn't be reached), so they would wait for ever
    private static boolean resuming;

    private PendingInputs() {
        // Static utility
    }

    /// Notes that input is being checked.
    ///
    /// @return Run once it has been checked, or its check is dropped (as when its owner is disposed); running it
    /// again does nothing.
    public static Runnable start() {
        pending++;
        final boolean[] ended = new boolean[1];
        return () -> {
            if (!ended[0]) {
                ended[0] = true;
                end();
            }
        };
    }

    /// @return Whether input is being checked.
    public static boolean isPending() {
        return pending > 0;
    }

    /// Adds a writer of what is typed in a field that is being edited, whose input is checked once written, run
    /// before an action is waited for, so that the action waits for what is typed to be checked.
    ///
    /// @param writer Writes what is typed.
    /// @return Removes the writer, as when editing ends.
    public static Runnable addWriter(final Runnable writer) {
        WRITERS.add(writer);
        return () -> WRITERS.remove(writer);
    }

    /// Has an action wait while input is being checked, writing what is typed in a field being edited first,
    /// unless the action is one that waited, being run again.
    ///
    /// @param action The action, run once no input is being checked, if it had to wait.
    /// @return Whether it waits: false if no input is being checked, when the caller goes on at once.
    public static boolean defer(final Runnable action) {
        if (!resuming) {
            for (final Runnable writer : new ArrayList<>(WRITERS)) {
                writer.run();
            }
        }
        if (pending == 0) {
            return false;
        }
        WAITING.add(action);
        return true;
    }

    private static void end() {
        pending--;
        if (pending == 0) {
            final List<Runnable> actions = new ArrayList<>(WAITING);
            WAITING.clear();
            final boolean wasResuming = resuming;
            resuming = true;
            try {
                for (final Runnable action : actions) {
                    action.run();
                }
            } finally {
                resuming = wasResuming;
            }
        }
    }
}
