/*
 * Copyright 2024 Crown Copyright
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

package stroom.lmdb2;

import stroom.lmdb.segment.Scratch;

import org.lmdbjava.Env;
import org.lmdbjava.Txn;

public abstract class AbstractTxn implements AutoCloseable {

    final Env env;
    final LmdbErrorHandler lmdbErrorHandler;
    private final Thread thread;
    private Scratch scratch;

    AbstractTxn(final Env env, final LmdbErrorHandler lmdbErrorHandler) {
        this.env = env;
        this.lmdbErrorHandler = lmdbErrorHandler;
        this.thread = Thread.currentThread();
    }

    void check() {
        if (thread != Thread.currentThread()) {
            throw new RuntimeException("Unexpected thread used. This will break LMDB.");
        }
        if (env.isClosed()) {
            throw new RuntimeException("Environment is closed. This will break LMDB.");
        }
    }

    abstract Txn get();

    /// The native memory for keys and values this transaction writes or looks up, opened on first
    /// use and closed when the transaction ends. Allocate from it in frames (see [Scratch]).
    ///
    /// @return This transaction's scratch.
    public Scratch scratch() {
        check();
        if (scratch == null) {
            scratch = new Scratch();
        }
        return scratch;
    }

    /// Frees the scratch, if one was opened. Called when the transaction ends.
    void closeScratch() {
        if (scratch != null) {
            try {
                scratch.close();
            } finally {
                scratch = null;
            }
        }
    }
}
