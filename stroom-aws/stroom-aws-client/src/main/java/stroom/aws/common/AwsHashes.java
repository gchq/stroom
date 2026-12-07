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

package stroom.aws.common;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/// SHA-256 hashes for telling values apart without holding them, such as a secret key in a pool
/// key.
final class AwsHashes {

    private static final byte NULL_VALUE = 0;
    private static final byte PRESENT_VALUE = 1;

    private AwsHashes() {
        // Static methods only.
    }

    /// Hashes some values. Each value is marked as present or `null`, and a present one is
    /// preceded by its length, so different lists of values never hash the same: `("ab", "c")`
    /// and `("a", "bc")` differ, as do `null` and `""`, whatever characters the values hold.
    ///
    /// @param values The values.
    /// @return The SHA-256 hash in lower case hex.
    static String sha256Hex(final String... values) {
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException e) {
            // Every Java platform must have SHA-256.
            throw new IllegalStateException(e);
        }
        for (final String value : values) {
            if (value == null) {
                digest.update(NULL_VALUE);
            } else {
                final byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                digest.update(PRESENT_VALUE);
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                digest.update(bytes);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
