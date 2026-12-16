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

package stroom.mcp.impl.tools;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/// The EventSource forms a test world was shown: one a group (System, Generator, Device), then the optional values'
/// (decided by the user 2026-12-14). Told by their titles (`EventSource System`), which their messages don't repeat
/// (decided by the user 2026-12-17), each labelled `<title>: <message>` ([TranslationWorld#labelled]).
final class EventSourceForms {

    /// How each EventSource form's title starts.
    static final String FORM = "EventSource ";
    /// Any EventSource form, by its label.
    static final Predicate<String> ANY = label -> label.startsWith(FORM);

    private EventSourceForms() {
        // Static only.
    }

    /// @param world The world.
    /// @return Every EventSource form shown, its label and fields, one after another.
    static String shown(final TranslationWorld world) {
        final List<String> out = new ArrayList<>();
        for (int i = 0; i < world.labelled.size(); i++) {
            if (ANY.test(world.labelled.get(i))) {
                out.add(world.labelled.get(i) + " " + world.formsShown.get(i));
            }
        }
        return String.join("\n", out);
    }

    /// @param world The world.
    /// @return The labels of the EventSource forms shown, in order.
    static List<String> intros(final TranslationWorld world) {
        return world.labelled.stream().filter(ANY).toList();
    }

    /// @param world The world.
    /// @return The labels of the forms each first of a call's EventSource forms (each asking of the EventSource
    /// values; a call made again with a form's answer, in Stroom AI's chat, the same call), with that form asked again
    /// in the call (an answer refused).
    static List<String> firsts(final TranslationWorld world) {
        final Map<String, String> firstTitles = new HashMap<>();
        final List<String> out = new ArrayList<>();
        for (int i = 0; i < world.labelled.size(); i++) {
            final String label = world.labelled.get(i);
            if (ANY.test(label)) {
                final String title = title(label);
                if (title.equals(firstTitles.computeIfAbsent(call(world.askedFor.get(i)), ignored -> title))) {
                    out.add(label);
                }
            }
        }
        return out;
    }

    // The tool call a form was shown for: its call id up to the form's own key (`<call>#form:<key>`).
    private static String call(final String formCallId) {
        final int key = formCallId.indexOf("#form:");
        return key < 0
                ? formCallId
                : formCallId.substring(0, key);
    }

    // A label's title: up to its first ": ".
    private static String title(final String label) {
        final int colon = label.indexOf(": ");
        return colon < 0
                ? label
                : label.substring(0, colon);
    }
}
