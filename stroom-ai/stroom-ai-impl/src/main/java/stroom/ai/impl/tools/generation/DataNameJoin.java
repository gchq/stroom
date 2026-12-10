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

import stroom.ai.impl.tools.sample.JsonFieldNames;

import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/// How the keys of a JSON path are joined into one Data Name (decided by the user 2026-12-07): in the style the
/// source's own keys are written in, so a Name reads as the source's other keys do. Kept in the mapping as
/// `data_name_join` ([#KEY]); a mapping without it joins with underscores, as every mapping kept before did.
public enum DataNameJoin {

    /// `Item_Attachments`: the default, and the join of snake_case keys (`logger_name`).
    UNDERSCORE("underscore"),
    /// `ItemAttachments`: the join of TitleCase (`MailboxOwnerUPN`) or camelCase (`elapsedMs`) keys, each key as it
    /// is spelt, a following key's first letter made upper case.
    CONCATENATE("concatenate"),
    /// `Item.Attachments`: the join of keys that hold dots themselves (`log.level`).
    DOT("dot");

    /// The mapping key it is kept under.
    public static final String KEY = "data_name_join";
    /// Its values, as the mapping writes them.
    public static final List<String> VALUES = List.of(UNDERSCORE.value, CONCATENATE.value, DOT.value);

    // The share of the styled keys one style must have for its join to be taken.
    private static final double MAJORITY = 0.5;
    private static final Pattern TITLE = Pattern.compile("[A-Z][A-Za-z0-9]*[a-z0-9][A-Za-z0-9]*");
    private static final Pattern CAMEL = Pattern.compile("[a-z][a-z0-9]*[A-Z][A-Za-z0-9]*");
    private static final Pattern SNAKE = Pattern.compile("[a-z][a-z0-9]*(?:_[a-z0-9]+)+");
    private static final Pattern DOTTED = Pattern.compile("[^.]+(?:\\.[^.]+)+");
    private static final Pattern LEADING = Pattern.compile("^[_@]+");

    private final String value;

    DataNameJoin(final String value) {
        this.value = value;
    }

    /// @return Its value, as the mapping writes it.
    public String value() {
        return value;
    }

    /// @param value A mapping's `data_name_join`, or null.
    /// @return Its join; [#UNDERSCORE] for null or a value of none.
    public static DataNameJoin of(final Object value) {
        for (final DataNameJoin join : values()) {
            if (join.value.equals(value)) {
                return join;
            }
        }
        return UNDERSCORE;
    }

    /// The join of the style most of the records' JSON keys are written in: each distinct key (a segment of a
    /// field's path, its leading `_` and `@` left out) counted by its style, TitleCase (an upper-case first letter
    /// and a lower-case one after it, `Workload`, `MailboxOwnerUPN`), camelCase (`elapsedMs`), snake_case
    /// (`logger_name`) or dotted (`log.level`); a key that could be either of two (a lower-case word such as `id`,
    /// an upper-case one such as `UPN`) or none (`Item-Id`, `Item_Id`, digits) is not counted. The join of the style
    /// of more than half the counted keys: TitleCase and camelCase [#CONCATENATE], snake_case [#UNDERSCORE], dotted
    /// [#DOT]; with no such style, [#UNDERSCORE].
    ///
    /// @param fields The records' fields that are keys of JSON, as the mapping reads them.
    /// @return The join.
    public static DataNameJoin ofKeys(final Collection<String> fields) {
        final Set<String> keys = new LinkedHashSet<>();
        for (final String field : fields) {
            JsonFieldNames.keys(field).forEach(key -> keys.add(LEADING.matcher(key).replaceFirst("")));
        }
        final Map<DataNameJoin, Integer> counts = new EnumMap<>(DataNameJoin.class);
        int styled = 0;
        for (final String key : keys) {
            final DataNameJoin join = styleOf(key);
            if (join != null) {
                counts.merge(join, 1, Integer::sum);
                styled++;
            }
        }
        for (final Map.Entry<DataNameJoin, Integer> entry : counts.entrySet()) {
            if (entry.getValue() > styled * MAJORITY) {
                return entry.getKey();
            }
        }
        return UNDERSCORE;
    }

    /// @param keys A JSON path's keys, each made fit for a Name (no selector characters), none empty.
    /// @return Them joined.
    String join(final List<String> keys) {
        final StringBuilder out = new StringBuilder();
        for (final String key : keys) {
            if (out.isEmpty()) {
                out.append(key);
                continue;
            }
            switch (this) {
                case UNDERSCORE -> out.append('_').append(key);
                case DOT -> out.append('.').append(withoutLeading(key));
                case CONCATENATE -> {
                    final String rest = withoutLeading(key);
                    out.append(rest.isEmpty()
                            ? rest
                            : rest.substring(0, 1).toUpperCase(Locale.ROOT) + rest.substring(1));
                }
            }
        }
        return out.toString();
    }

    // A following key without the leading underscores a concatenated or dotted Name would keep inside it.
    private static String withoutLeading(final String key) {
        return LEADING.matcher(key).replaceFirst("");
    }

    // The join of a key's style, or null for a key of no one style.
    private static DataNameJoin styleOf(final String key) {
        if (DOTTED.matcher(key).matches()) {
            return DOT;
        }
        if (TITLE.matcher(key).matches() || CAMEL.matcher(key).matches()) {
            return CONCATENATE;
        }
        if (SNAKE.matcher(key).matches()) {
            return UNDERSCORE;
        }
        return null;
    }
}
