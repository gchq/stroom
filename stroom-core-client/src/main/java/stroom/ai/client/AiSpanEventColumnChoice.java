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

package stroom.ai.client;

import stroom.ai.shared.AiSpanEventColumn;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// The user's choice of the columns of the grid of a bar's events ([AiSpanEventsPresenter]), remembered in the
/// browser's local storage for every chat (decided by the user 2026-11-30): the columns shown, in their order, and
/// the widths they were given. Applied to the columns a timeline has, a saved column it doesn't have is skipped
/// but kept for others, and a column never seen before is hidden unless it is a default one ([AiSpanEventColumn]).
/// Local storage may be missing or blocked (e.g. in a private window), or hold what can't be read: then the
/// defaults apply and nothing is said.
final class AiSpanEventColumnChoice {

    /// The local storage key of the choice.
    static final String KEY = "stroom.askStroomAi.eventColumns";

    // The stored form's first line, then a line a column: `S` (shown, in order) or `W` (a width only), its width
    // (blank for none), its id, separated by tabs.
    private static final String VERSION = "v1";
    private static final String SHOWN = "S";
    private static final String WIDTH = "W";
    private static final String TAB = "\t";
    private static final String NEW_LINE = "\n";

    private final Store store;

    /// @param store Where the choice is kept: the browser's local storage, or another in tests.
    AiSpanEventColumnChoice(final Store store) {
        this.store = store;
    }

    /// @return The ids of the default columns, in their default order.
    static List<String> defaults() {
        final List<String> ids = new ArrayList<>();
        for (final AiSpanEventColumn column : AiSpanEventColumn.values()) {
            ids.add(column.getId());
        }
        return ids;
    }

    /// @param available The ids of the columns a timeline's events have.
    /// @return Those shown, in order: the saved choice's that the timeline has; the defaults it has where nothing
    /// is saved, or none of the saved columns is one of its.
    List<String> shown(final List<String> available) {
        final Saved saved = read();
        final List<String> shown = new ArrayList<>();
        if (saved != null) {
            for (final String id : saved.shown()) {
                if (available.contains(id) && !shown.contains(id)) {
                    shown.add(id);
                }
            }
        }
        if (shown.isEmpty()) {
            for (final String id : defaults()) {
                if (available.contains(id)) {
                    shown.add(id);
                }
            }
        }
        if (shown.isEmpty() && !available.isEmpty()) {
            shown.add(available.get(0));
        }
        return shown;
    }

    /// @return The widths saved, by column id; none where nothing is saved.
    Map<String, Integer> widths() {
        final Saved saved = read();
        return saved == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(saved.widths());
    }

    /// Saves the columns shown and their widths, keeping what was saved of columns this timeline doesn't have: a
    /// saved shown column it doesn't have stays shown, after the column it followed.
    ///
    /// @param shown     The ids of the columns shown, in order.
    /// @param available The ids of the columns the timeline has.
    /// @param widths    The widths the user gave columns, by id.
    void save(final List<String> shown, final List<String> available, final Map<String, Integer> widths) {
        final Saved before = read();
        final List<String> merged = new ArrayList<>(shown);
        final Map<String, Integer> allWidths = new LinkedHashMap<>();
        if (before != null) {
            String previous = null;
            for (final String id : before.shown()) {
                if (!available.contains(id) && !merged.contains(id)) {
                    final int at = previous == null
                            ? 0
                            : merged.indexOf(previous) + 1;
                    merged.add(at, id);
                }
                if (merged.contains(id)) {
                    previous = id;
                }
            }
            allWidths.putAll(before.widths());
        }
        allWidths.putAll(widths);
        write(encode(merged, allWidths));
    }

    /// Forgets the choice, so the defaults apply in every chat.
    void reset() {
        write(null);
    }

    // The saved choice, or null for none (or none that reads, or no storage).
    private Saved read() {
        final String value;
        try {
            value = store.get(KEY);
        } catch (final RuntimeException e) {
            return null;
        }
        return decode(value);
    }

    private void write(final String value) {
        try {
            store.set(KEY, value);
        } catch (final RuntimeException e) {
            // Nothing is remembered.
        }
    }

    /// @param shown  The ids of the columns shown, in order.
    /// @param widths The widths given columns, by id.
    /// @return The choice as it is stored; an id holding a tab or a line break is left out.
    static String encode(final List<String> shown, final Map<String, Integer> widths) {
        final StringBuilder sb = new StringBuilder(VERSION);
        for (final String id : shown) {
            if (storable(id)) {
                sb.append(NEW_LINE).append(SHOWN).append(TAB).append(width(widths.get(id))).append(TAB).append(id);
            }
        }
        for (final Map.Entry<String, Integer> entry : widths.entrySet()) {
            if (!shown.contains(entry.getKey()) && storable(entry.getKey()) && entry.getValue() != null) {
                sb.append(NEW_LINE).append(WIDTH).append(TAB).append(entry.getValue()).append(TAB)
                        .append(entry.getKey());
            }
        }
        return sb.toString();
    }

    /// @param value The choice as it is stored, or null.
    /// @return The choice, or null where there is none or it doesn't read (another version, or no column shown).
    static Saved decode(final String value) {
        if (value == null) {
            return null;
        }
        final String[] lines = value.split(NEW_LINE);
        if (lines.length == 0 || !VERSION.equals(lines[0])) {
            return null;
        }
        final List<String> shown = new ArrayList<>();
        final Map<String, Integer> widths = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            final String[] parts = lines[i].split(TAB, 3);
            if (parts.length != 3 || parts[2].isEmpty()) {
                return null;
            }
            final Integer width = parseWidth(parts[1]);
            if (!parts[1].isEmpty() && width == null) {
                return null;
            } else if (SHOWN.equals(parts[0])) {
                shown.add(parts[2]);
            } else if (!WIDTH.equals(parts[0]) || width == null) {
                return null;
            }
            if (width != null) {
                widths.put(parts[2], width);
            }
        }
        return shown.isEmpty()
                ? null
                : new Saved(shown, widths);
    }

    private static boolean storable(final String id) {
        return id != null && !id.isEmpty() && !id.contains(TAB) && !id.contains(NEW_LINE);
    }

    private static String width(final Integer width) {
        return width == null
                ? ""
                : String.valueOf(width);
    }

    private static Integer parseWidth(final String text) {
        if (text.isEmpty() || text.length() > 6) {
            return null;
        }
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) < '0' || text.charAt(i) > '9') {
                return null;
            }
        }
        final int width = Integer.parseInt(text);
        return width > 0
                ? width
                : null;
    }


    // --------------------------------------------------------------------------------


    /// Where a choice is kept, by key: the browser's local storage ([BrowserStore]), or another in tests. Either
    /// may throw; the choice is then the defaults.
    interface Store {

        /// @param key A key.
        /// @return Its value, or null for none.
        String get(String key);

        /// @param key   A key.
        /// @param value Its value, or null to remove it.
        void set(String key, String value);
    }


    // --------------------------------------------------------------------------------


    /// A saved choice: the columns shown, in order, and the widths given columns.
    ///
    /// @param shown  The ids of the columns shown, in order.
    /// @param widths The widths given columns, by id.
    record Saved(List<String> shown, Map<String, Integer> widths) {

        Saved {
            shown = Collections.unmodifiableList(new ArrayList<>(shown));
            widths = Collections.unmodifiableMap(new LinkedHashMap<>(widths));
        }
    }


    // --------------------------------------------------------------------------------


    /// The browser's local storage, each read and write in a try/catch (missing or blocked storage, as in a
    /// private window, reads as none and remembers nothing).
    static final class BrowserStore implements Store {

        @Override
        public native String get(String key) /*-{
            try {
                var value = $wnd.localStorage.getItem(key);
                return value === undefined ? null : value;
            } catch (e) {
                return null;
            }
        }-*/;

        @Override
        public native void set(String key, String value) /*-{
            try {
                if (value == null) {
                    $wnd.localStorage.removeItem(key);
                } else {
                    $wnd.localStorage.setItem(key, value);
                }
            } catch (e) {
                // Nothing is remembered.
            }
        }-*/;
    }
}
