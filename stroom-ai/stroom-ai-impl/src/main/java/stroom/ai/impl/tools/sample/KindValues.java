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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// The values of the fields that name the kind of event, each with how many records hold it, counted over shapes
/// ([Shapes]) from the naming pairs of their signatures: `row:a=x, b=y`, `kv:a=x`, and the `keys | a=x, b=y` of
/// structured records (`fields:` and `json:`). Text and CEF shapes have none.
public final class KindValues {

    // What follows a structured signature's naming pairs: the shape of its message field's content.
    private static final String MESSAGE_PART = " > ";

    private KindValues() {
        // Static methods only.
    }

    /// Counts every kind field's every value.
    ///
    /// @param counts Records by shape signature.
    /// @return Each kind field (in the order first met, the commonest shapes first when `counts` is so ordered)
    /// to its values, commonest first, each with its records.
    public static Map<String, Map<String, Long>> count(final Map<String, Long> counts) {
        final Map<String, Map<String, Long>> counted = new LinkedHashMap<>();
        counts.forEach((signature, records) -> {
            final String naming = namingPart(signature);
            if (naming == null) {
                return;
            }
            for (final String pair : naming.split(", ")) {
                final int eq = pair.indexOf('=');
                if (eq > 0) {
                    counted.computeIfAbsent(pair.substring(0, eq), k -> new LinkedHashMap<>())
                            .merge(pair.substring(eq + 1), records, Long::sum);
                }
            }
        });
        final Map<String, Map<String, Long>> sorted = new LinkedHashMap<>();
        counted.forEach((field, values) -> {
            final Map<String, Long> commonestFirst = new LinkedHashMap<>();
            values.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .forEach(value -> commonestFirst.put(value.getKey(), value.getValue()));
            sorted.put(field, commonestFirst);
        });
        return sorted;
    }

    /// The naming pairs of a signature.
    ///
    /// @param signature A shape's signature.
    /// @return Its naming pairs (`a=x, b=y`), without the shape of a message field's content that may follow them
    /// in a structured record's; a kind key ([KindKeys]) itself; null for a signature without them (text, CEF).
    public static String namingPart(final String signature) {
        if (!KindKeys.pairs(signature).isEmpty()) {
            // A kind's key, as the survey keys its kinds (2026-12-15): its pairs are its naming part.
            return signature;
        }
        final int bar = signature.indexOf(" | ");
        if (signature.startsWith("kv:") && bar >= 0) {
            // A text of pairs signed by its keys, then its naming pairs (`kv:action,user | action=login`).
            return signature.substring(bar + 3);
        }
        if (signature.startsWith("row:") || signature.startsWith("kv:")) {
            return signature.substring(signature.indexOf(':') + 1);
        }
        // A bar after a message field's content is that content's own (`> msg: kv:action,user | action=login`).
        final int message = signature.indexOf(MESSAGE_PART);
        if (signature.startsWith("text:") || signature.startsWith("cef:") || bar < 0 || message >= 0 && bar > message) {
            return null;
        }
        // Seen in testing (2026-12-03): a JSON record's message signed after its naming pairs, read as part of the
        // last pair's value.
        final String naming = signature.substring(bar + 3);
        final int after = naming.indexOf(MESSAGE_PART);
        return after < 0
                ? naming
                : naming.substring(0, after);
    }

    /// The kind values as the survey doc lists them: a line a field, every value with its records.
    ///
    /// @param kinds The kind values ([#count(Map)]).
    /// @return The lines, none when there are no kind fields.
    public static List<String> said(final Map<String, Map<String, Long>> kinds) {
        final List<String> lines = new ArrayList<>();
        kinds.forEach((field, values) -> {
            final List<String> each = new ArrayList<>();
            values.forEach((value, records) -> each.add("`" + value + "` (" + records + ")"));
            lines.add("- `" + field + "`, " + values.size() + " value" + (values.size() == 1
                    ? ""
                    : "s") + ": " + String.join(", ", each));
        });
        return lines;
    }
}
