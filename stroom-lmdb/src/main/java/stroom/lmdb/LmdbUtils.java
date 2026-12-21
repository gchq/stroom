/*
 * Copyright 2018 Crown Copyright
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

import stroom.lmdb.segment.Segments;
import stroom.util.logging.LogUtil;

import jakarta.xml.bind.DatatypeConverter;
import org.lmdbjava.Dbi;

import java.lang.foreign.MemorySegment;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Class of static utility methods for working with lmdbjava
 */
public class LmdbUtils {

    private LmdbUtils() {
        // only static util methods
    }

    public static long getEntryCount(final LmdbEnv env, final LmdbTxn txn, final Dbi dbi) {

        return dbi.stat(txn.txn()).entries();
    }

    public static long getEntryCount(final LmdbEnv env, final Dbi dbi) {

        return env.getWithReadTxn(txn ->
                getEntryCount(env, txn, dbi));
    }

    /**
     * Converts a byte array into a hex representation with a space between each
     * byte e.g 00 00 01 00 05 59 B3
     *
     * @param arr The byte array to convert
     * @return The byte array as a string of hex values separated by a spaces
     */
    public static String byteArrayToHex(final byte[] arr) {
        final StringBuilder sb = new StringBuilder();
        if (arr != null) {
            for (final byte b : arr) {
                sb.append(byteToHex(b));
                sb.append(" ");
            }
        }
        return sb.toString().replaceAll(" $", "");
    }

    public static String byteToHex(final byte b) {
        final byte[] oneByteArr = new byte[1];
        oneByteArr[0] = b;
        return DatatypeConverter.printHexBinary(oneByteArr);

    }

    /// Dumps all entries in the database to a single logger entry with one line per database entry.
    /// Only intended for small databases, in tests.
    ///
    /// @param env               The environment.
    /// @param dbi               The database.
    /// @param txn               The transaction to read in.
    /// @param keyToStringFunc   Converts a key to text.
    /// @param valueToStringFunc Converts a value to text.
    /// @param logEntryConsumer  Receives the text.
    public static void logDatabaseContents(final LmdbEnv env,
                                           final Dbi dbi,
                                           final LmdbTxn txn,
                                           final Function<MemorySegment, String> keyToStringFunc,
                                           final Function<MemorySegment, String> valueToStringFunc,
                                           final Consumer<String> logEntryConsumer) {

        final StringBuilder stringBuilder = new StringBuilder();
        stringBuilder.append(LogUtil.message("Dumping {} entries for database [{}]",
                getEntryCount(env, txn, dbi), dbi.nameAsString()));

        // loop over all DB entries
        dbi.forEach(txn.txn(), keyVal ->
                stringBuilder.append(LogUtil.message("\n  key: [{}] - value [{}]",
                        keyToStringFunc.apply(keyVal.key()),
                        valueToStringFunc.apply(keyVal.val()))));
        logEntryConsumer.accept(stringBuilder.toString());
    }

    /// Dumps all entries in the database, in a new read transaction, to a single logger entry with
    /// one line per database entry. Only intended for small databases, in tests.
    ///
    /// @param env               The environment.
    /// @param dbi               The database.
    /// @param keyToStringFunc   Converts a key to text.
    /// @param valueToStringFunc Converts a value to text.
    /// @param logEntryConsumer  Receives the text.
    public static void logDatabaseContents(final LmdbEnv env,
                                           final Dbi dbi,
                                           final Function<MemorySegment, String> keyToStringFunc,
                                           final Function<MemorySegment, String> valueToStringFunc,
                                           final Consumer<String> logEntryConsumer) {

        env.doWithReadTxn(txn ->
                logDatabaseContents(env, dbi, txn, keyToStringFunc, valueToStringFunc, logEntryConsumer));
    }

    /// Dumps all entries in the database, in a new read transaction, as hex. Only intended for small
    /// databases, in tests.
    ///
    /// @param env              The environment.
    /// @param dbi              The database.
    /// @param logEntryConsumer Receives the text.
    public static void logRawDatabaseContents(final LmdbEnv env,
                                              final Dbi dbi,
                                              final Consumer<String> logEntryConsumer) {
        logDatabaseContents(env, dbi, Segments::info, Segments::info, logEntryConsumer);
    }

    /// Dumps all entries in the database as hex. Only intended for small databases, in tests.
    ///
    /// @param env              The environment.
    /// @param dbi              The database.
    /// @param txn              The transaction to read in.
    /// @param logEntryConsumer Receives the text.
    public static void logRawDatabaseContents(final LmdbEnv env,
                                              final Dbi dbi,
                                              final LmdbTxn txn,
                                              final Consumer<String> logEntryConsumer) {
        logDatabaseContents(env, dbi, txn, Segments::info, Segments::info, logEntryConsumer);
    }
}
