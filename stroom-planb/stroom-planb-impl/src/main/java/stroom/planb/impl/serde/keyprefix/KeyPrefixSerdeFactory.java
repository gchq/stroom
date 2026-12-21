/*
 * Copyright 2025 Crown Copyright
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

package stroom.planb.impl.serde.keyprefix;

import stroom.planb.impl.dao.HashClashCommitRunnable;
import stroom.planb.impl.dao.HashLookupDb;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.dao.UidLookupDb;
import stroom.planb.impl.serde.hash.HashFactory;
import stroom.planb.impl.serde.hash.HashFactoryFactory;
import stroom.planb.shared.HashLength;
import stroom.planb.shared.KeyType;

public class KeyPrefixSerdeFactory {
    private static final String KEY_LOOKUP_DB_NAME = "key";

    public static KeyPrefixSerde createKeySerde(final KeyType keyType,
                                                final HashLength hashLength,
                                                final PlanBEnv env,
                                                final HashClashCommitRunnable hashClashCommitRunnable) {
        return switch (keyType) {
            case BOOLEAN -> new BooleanKeySerde();
            case BYTE -> new ByteKeySerde();
            case SHORT -> new ShortKeySerde();
            case INT -> new IntegerKeySerde();
            case LONG -> new LongKeySerde();
            case FLOAT -> new FloatKeySerde();
            case DOUBLE -> new DoubleKeySerde();
            case STRING -> new LimitedStringKeySerde();
            // Only temporal state stores read by seeking per key, so only they need a prefix-free
            // encoding. Implementing it here would offer a key type with no reader that benefits.
            case TERMINATED_STRING -> throw new IllegalArgumentException(
                    "TERMINATED_STRING keys are only supported by temporal state stores");
            case UID_LOOKUP -> {
                final UidLookupDb uidLookupDb = new UidLookupDb(
                        env,
                        KEY_LOOKUP_DB_NAME);
                yield new UidLookupKeySerde(uidLookupDb);
            }
            case HASH_LOOKUP -> {
                final HashFactory valueHashFactory = HashFactoryFactory.create(hashLength);
                final HashLookupDb hashLookupDb = new HashLookupDb(
                        env,
                        valueHashFactory,
                        hashClashCommitRunnable,
                        KEY_LOOKUP_DB_NAME);
                yield new HashLookupKeySerde(hashLookupDb);
            }
            case VARIABLE -> {
                final HashFactory valueHashFactory = HashFactoryFactory.create(hashLength);
                final UidLookupDb uidLookupDb = new UidLookupDb(
                        env,
                        KEY_LOOKUP_DB_NAME);
                final HashLookupDb hashLookupDb = new HashLookupDb(
                        env,
                        valueHashFactory,
                        hashClashCommitRunnable,
                        KEY_LOOKUP_DB_NAME);
                yield new VariableKeySerde(uidLookupDb, hashLookupDb);
            }
            case TAGS -> {
                final UidLookupDb uidLookupDb = new UidLookupDb(
                        env,
                        KEY_LOOKUP_DB_NAME);
                yield new TagsKeySerde(uidLookupDb);
            }
        };
    }
}
