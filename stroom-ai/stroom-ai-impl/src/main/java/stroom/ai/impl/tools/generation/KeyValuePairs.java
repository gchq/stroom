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

package stroom.ai.impl.tools.generation;

import stroom.ai.impl.tools.ToolText;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/// Key/value pairs in one text, each key a field of its own: read in one pass, left to right, into a map of each key
/// to its values ([PairMap]), each field the value its key is given one time (decided by the user 2026-12-08, where
/// a regex a key, a key's later times read by a chained regex, hung a catalogue call for hours). A
/// [TranslationMapping] holds each as one [Extraction] ([Extraction#pairs()]), so what reads extracted fields reads
/// these too.
///
/// @param field     The input field holding the text (or a name from an earlier extraction).
/// @param xpath     Or an XPath expression giving the text.
/// @param scope     With for_each: `record` when the text is the record's, not the item's.
/// @param style     How the text writes its pairs: one of [PairMap#STYLES]; [PairMap#MIXED] (the default) reads the
///                  styles texts most often write as alternatives. One style a pass: a text writing two needs two
///                  entries.
/// @param keys      The keys, as the text writes them (at least one), `key#n` for the value the key is given the
///                  nth time (`uid#2`); no key holds a `#` ([Pairs#pairKey(String)]). Each value is a field named
///                  after its key ([Pairs#occurrenceName(String, int)]: `Source IP` -> `Source_IP`, `uid#2` ->
///                  `uid_2`).
/// @param names     Field names for keys named otherwise: key (as listed) -> name.
/// @param transform `url_decode` to read each value URL-decoded (pairs joined by `&`, as the draft gives them by
///                  default, decided 2026-12-03), `none` for none; null for none.
public record KeyValuePairs(String field,
                            String xpath,
                            String scope,
                            String style,
                            List<String> keys,
                            Map<String, String> names,
                            String transform) {

    /// The transforms a pairs entry takes: each value URL-decoded, or none (where the draft would give one).
    public static final List<String> TRANSFORMS = List.of(Pairs.URL_DECODE, FieldMapping.NO_TRANSFORM);

    /// Fills in empty collections for null ones, and the mixed style for none.
    public KeyValuePairs {
        style = Objects.requireNonNullElse(style, PairMap.MIXED);
        keys = List.copyOf(Objects.requireNonNullElse(keys, List.of()));
        names = Objects.requireNonNullElse(names, Map.of());
    }

    /// @param field The input field holding the text.
    /// @param style One of [PairMap#STYLES], or null for [PairMap#MIXED].
    /// @param keys  The keys, as the entry lists them.
    /// @return An entry reading the keys from the field.
    public static KeyValuePairs of(final String field, final String style, final List<String> keys) {
        return new KeyValuePairs(field, null, null, style, keys, Map.of(), null);
    }

    /// @param json A pairs entry as JSON-like values.
    /// @return It validated, with the model's own checks.
    /// @throws MappingValidationException if it doesn't validate.
    public static KeyValuePairs fromJson(final Map<String, Object> json) {
        final ModelReader reader = new ModelReader();
        return reader.orThrow("KeyValuePairs", read(reader, json, List.of()));
    }

    /// Reads one from JSON-like values: lax types, defaults and the model's own checks, every error collected.
    ///
    /// @param reader The reader, collecting the errors.
    /// @param input  The value given.
    /// @param loc    Where it is.
    /// @return It, or null (with the errors noted) if it doesn't validate.
    static KeyValuePairs read(final ModelReader reader, final Object input, final List<Object> loc) {
        final ModelReader.Fields fields = reader.fields(input, loc, "KeyValuePairs");
        if (fields == null) {
            return null;
        }
        final KeyValuePairs pairs = new KeyValuePairs(fields.optionalString("field"), fields.optionalString("xpath"),
                fields.optionalLiteral("scope", Condition.SCOPES), fields.literal("style", PairMap.MIXED,
                PairMap.STYLES), fields.requiredStrings("keys", 1), fields.stringMap("names"),
                fields.optionalLiteral("transform", TRANSFORMS));
        if (!fields.ok()) {
            return null;
        }
        final String problem = pairs.problem();
        if (problem != null) {
            fields.valueError(problem);
            return null;
        }
        return pairs;
    }

    // What makes it no entry: neither or both of field and xpath, a key that isn't one, a key twice, a name for no
    // key. Null when it is fine.
    private String problem() {
        if ((field == null) == (xpath == null)) {
            return "A pairs entry needs exactly one of field or xpath: the text its pairs are in";
        }
        final Set<String> seen = new LinkedHashSet<>();
        for (final String key : keys) {
            final Pairs.PairKey read = Pairs.pairKey(key);
            if (read == null) {
                return "pairs keys: " + ToolText.repr(key) + " isn't a key: a key is as the text writes it, and "
                       + "holds no '#' ('key#n' reads the value the key is given the nth time, e.g. 'uid#2')";
            }
            if (!seen.add(read.written())) {
                return "pairs keys: " + ToolText.repr(read.written()) + " is listed twice";
            }
        }
        final Set<String> unknown = new TreeSet<>(names.keySet());
        keys.stream().map(Pairs::pairKey).forEach(read -> {
            unknown.remove(read.written());
            unknown.remove(read.key() + Pairs.OCCURRENCE + read.occurrence());
        });
        keys.forEach(unknown::remove);
        if (!unknown.isEmpty()) {
            return "pairs names " + ToolText.list(unknown) + ", which aren't among its keys";
        }
        return null;
    }

    /// @return Each key read, in order: the key and the time.
    public List<Pairs.PairKey> pairKeys() {
        return keys.stream().map(Pairs::pairKey).toList();
    }

    /// @return The field each key's value is, in the keys' order: its name, else the key's default name.
    public List<String> fieldNames() {
        final List<String> out = new ArrayList<>();
        for (final String key : keys) {
            final Pairs.PairKey read = Pairs.pairKey(key);
            final String named = names.containsKey(key)
                    ? names.get(key)
                    : names.getOrDefault(read.written(), names.get(read.key() + Pairs.OCCURRENCE
                                                                   + read.occurrence()));
            out.add(named == null || named.isEmpty()
                    ? Pairs.occurrenceName(read.key(), read.occurrence())
                    : named);
        }
        return out;
    }

    /// @return Whether each value is read URL-decoded.
    public boolean urlDecoded() {
        return Pairs.URL_DECODE.equals(transform);
    }

    /// @param mode How to write it.
    /// @return It as JSON, as the mode says, keys in the model's field order.
    public Map<String, Object> toJson(final DumpMode mode) {
        return mode.builder()
                .put("field", field, null)
                .put("xpath", xpath, null)
                .put("scope", scope, null)
                .put("style", style, PairMap.MIXED)
                .put("keys", keys, null)
                .put("names", new LinkedHashMap<>(names), Map.of())
                .put("transform", transform, null)
                .build();
    }
}
