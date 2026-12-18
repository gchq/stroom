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

package stroom.lmdb.buffer;

import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;

import java.util.Iterator;

/// lmdbjava's [CursorIterable] with each entry as a [BufferKeyVal]. Close it to close its cursor.
/// As with [CursorIterable], [#iterator()] may be called once.
public final class BufferCursorIterable implements Iterable<BufferKeyVal>, AutoCloseable {

    private final CursorIterable cursorIterable;

    /// @param cursorIterable The iterable to read, which this closes.
    public BufferCursorIterable(final CursorIterable cursorIterable) {
        this.cursorIterable = cursorIterable;
    }

    /// @return The lmdbjava iterable underneath, for code that reads [java.lang.foreign.MemorySegment]s.
    public CursorIterable cursorIterable() {
        return cursorIterable;
    }

    @Override
    public Iterator<BufferKeyVal> iterator() {
        final Iterator<KeyVal> iterator = cursorIterable.iterator();
        return new Iterator<>() {
            @Override
            public boolean hasNext() {
                return iterator.hasNext();
            }

            @Override
            public BufferKeyVal next() {
                final KeyVal keyVal = iterator.next();
                return new BufferKeyVal(keyVal.key(), keyVal.val());
            }

            @Override
            public void remove() {
                iterator.remove();
            }
        };
    }

    @Override
    public void close() {
        cursorIterable.close();
    }
}
