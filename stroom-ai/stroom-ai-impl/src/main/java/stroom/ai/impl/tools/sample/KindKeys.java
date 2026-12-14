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

package stroom.ai.impl.tools.sample;

import stroom.ai.impl.tools.ToolText;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

/// The keys records are grouped by kind of event under (decided by the user, 2026-12-14, for the catalogue's
/// uncatalogued records, and 2026-12-15 for the survey): a structured record's kind key, the values of its kind fields
/// (`Operation=Set-Mailbox`, its pairs sorted, `, ` between them; a kind field inside the structured data a message
/// field holds named by the field and the key, `event.logger_name=x`), else its fields' signature ([Shapes]), digested
/// past [#LONGEST_KEY] characters so a wide record's aren't kept whole.
public final class KindKeys {

    /// The longest key kept whole: a longer field signature is cut and digested.
    public static final int LONGEST_KEY = 200;

    // The kept start of a digested signature.
    private static final int DIGESTED_HEAD = 120;
    // A message field's content after a structured record's own signature (`> message: json:...`).
    private static final String MESSAGE_PART = " > ";
    // The pairs of a kind key, each starting `name=`.
    private static final Pattern PAIRS = Pattern.compile(", (?=[^,=\\s]+=)");
    private static final Pattern PAIR = Pattern.compile("[^,=\\s]+=.*");

    private KindKeys() {
        // Static only.
    }

    /// The kind key of a record's signature ([Shapes]): its kind pairs, and those of the structured data a message
    /// field holds (each named by the field and the key: `event.logger_name=x`), sorted, `, ` between them.
    ///
    /// @param signature A structured record's signature.
    /// @return Its kind key, or null where it has no kind pair (or isn't structured).
    public static String kindKey(final String signature) {
        final List<String> pairs = new ArrayList<>();
        pairsOf(signature, "", pairs);
        if (pairs.isEmpty()) {
            return null;
        }
        final List<String> sorted = new ArrayList<>(new LinkedHashSet<>(pairs));
        sorted.sort(ToolText::compare);
        return String.join(", ", sorted);
    }

    /// Whether a key the catch-all kept covers a key found now: the same key, or kind keys where the kept key's pairs
    /// hold all of the key now's (decided by the user 2026-12-15). So a kept key covers a coarser key now (a kind
    /// field taken away from the build's), never a finer one: a kept `Workload=Exchange` doesn't cover
    /// `Operation=New-InboxRule, Workload=Exchange`, whose Operation value the user wasn't asked about. A kind field
    /// added to the build's gives the keys now an extra pair, so their kinds are asked again, once. Signatures of
    /// fields cover only themselves.
    ///
    /// @param kept A key the catch-all kept.
    /// @param now  A key found now.
    /// @return True if the kept key covers the key now.
    public static boolean covers(final String kept, final String now) {
        if (kept.equals(now)) {
            return true;
        }
        final List<String> keptPairs = pairs(kept);
        final List<String> nowPairs = pairs(now);
        return !keptPairs.isEmpty() && !nowPairs.isEmpty() && keptPairs.containsAll(nowPairs);
    }

    /// A kind key's pairs.
    ///
    /// @param key A key ([#kindKey], or a signature).
    /// @return Its pairs (`Operation=Send`), in order; none where it isn't a kind key.
    public static List<String> pairs(final String key) {
        if (key.startsWith("fields:") || key.startsWith("json:") || key.startsWith("row:")
            || key.startsWith("text:") || key.startsWith("cef:") || key.startsWith("kv:")) {
            return List.of();
        }
        final List<String> out = List.of(PAIRS.split(key));
        return out.stream().allMatch(pair -> PAIR.matcher(pair).matches())
                ? out
                : List.of();
    }

    // The kind pairs of a signature and of what its message field holds, named under the prefix.
    private static void pairsOf(final String signature, final String prefix, final List<String> into) {
        if (!(signature.startsWith("fields:") || signature.startsWith("json:") || signature.startsWith("kv:"))) {
            return;
        }
        final String naming = KindValues.namingPart(signature);
        if (naming != null) {
            for (final String pair : naming.split(", ")) {
                final int eq = pair.indexOf('=');
                if (eq > 0) {
                    into.add(prefix + pair);
                }
            }
        }
        if (signature.startsWith("kv:")) {
            return;
        }
        final int message = signature.indexOf(MESSAGE_PART);
        if (message < 0) {
            return;
        }
        final String held = signature.substring(message + MESSAGE_PART.length());
        final int colon = held.indexOf(": ");
        if (colon > 0) {
            pairsOf(held.substring(colon + 2), prefix + held.substring(0, colon) + ".", into);
        }
    }

    /// The key of a record with no kind value: its signature, its fields digested when long (what its message field
    /// holds kept as it is).
    ///
    /// @param signature A record's signature.
    /// @return Its key.
    public static String fieldsKey(final String signature) {
        final int message = signature.indexOf(MESSAGE_PART);
        final String fields = message < 0
                ? signature
                : signature.substring(0, message);
        if (ToolText.len(fields) <= LONGEST_KEY) {
            return signature;
        }
        try {
            final byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(fields.getBytes(StandardCharsets.UTF_8));
            return fields.substring(0, DIGESTED_HEAD) + "...#" + HexFormat.of().formatHex(digest, 0, 8) + (message < 0
                    ? ""
                    : signature.substring(message));
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
