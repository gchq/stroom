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

package stroom.lmdb;

import stroom.lmdb.segment.Scratch;

import org.lmdbjava.Txn;

import java.util.Objects;

/// An LMDB transaction together with the [Scratch] memory for the keys and values it writes or
/// looks up. [LmdbEnv] opens one with each transaction and frees its scratch when the transaction
/// ends, so neither is closed by the code using it.
public final class LmdbTxn {

    /// Keys and most values are small, so start the region small: one is opened for each
    /// transaction that serialises anything.
    private static final long REGION_BYTES = 4 * 1024;

    private Txn txn;
    private Scratch scratch;

    LmdbTxn(final Txn txn) {
        this.txn = Objects.requireNonNull(txn);
    }

    /// @return The LMDB transaction. Do not commit, abort or close it: [LmdbEnv] and its wrappers do.
    public Txn txn() {
        if (txn == null) {
            throw new IllegalStateException("Transaction has ended");
        }
        return txn;
    }

    /// @return Whether this is a read transaction.
    public boolean isReadOnly() {
        return txn().isReadOnly();
    }

    /// @return The scratch memory for this transaction, opened on first use.
    public Scratch scratch() {
        txn();
        if (scratch == null) {
            scratch = new Scratch(REGION_BYTES);
        }
        return scratch;
    }

    /// Opens a frame of this transaction's scratch, to close in a try-with-resources block around a put
    /// or lookup.
    ///
    /// @return The frame.
    public Scratch.Frame frame() {
        return scratch().frame();
    }

    /// Frees the scratch and stops this wrapper being used, once its transaction has ended.
    void end() {
        txn = null;
        if (scratch != null) {
            try {
                scratch.close();
            } finally {
                scratch = null;
            }
        }
    }

    @Override
    public String toString() {
        return "LmdbTxn{" + txn + '}';
    }
}
