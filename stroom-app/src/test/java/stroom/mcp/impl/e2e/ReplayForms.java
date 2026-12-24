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

package stroom.mcp.impl.e2e;

import stroom.ai.impl.EvalChat;
import stroom.mcp.impl.e2e.ChatReplayScript.RecordedForm;
import stroom.util.json.JsonUtil;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

/// The forms of a replayed run answered in Stroom's chat as its user answered them over `/mcp`: each form the chat
/// asks matched to the first of the run's forms not yet used whose message starts the same (links, UUIDs and the
/// `/mcp` form's "Details are in the chat above." left out), and answered with that form's answer, its fields
/// named as the chat's form names them (a field named for a document takes the chat's document). A form the run
/// never asked is accepted as it proposes, and noted.
///
/// The run's approval forms (`/mcp`'s "<client> wants to use Stroom's <tool> tool") have no form in the chat: the
/// chat asks approval of the call itself, which [EvalChat] gives.
final class ReplayForms implements Function<EvalChat.Form, Map<String, String>> {

    // How much of a form's message, normalised, tells it apart.
    private static final int MATCHED_CHARS = 48;
    private static final Pattern LINK = Pattern.compile("\\[([^\\]]*)]\\([^)]*\\)");
    private static final Pattern URL = Pattern.compile("https?://\\S+|\\?action=open-doc\\S*");
    // /mcp's approval of a call, as its form asks it.
    static final Pattern APPROVAL = Pattern.compile("wants to use Stroom's \\S+ tool");
    private static final String DETAILS = "Details are in the chat above.";

    private final List<RecordedForm> recorded;
    private final boolean[] used;
    private final List<Map<String, Object>> answered = new ArrayList<>();
    private final List<String> unmatched = new ArrayList<>();
    private final List<String> notes = new ArrayList<>();

    /// @param recorded The run's forms, in order.
    ReplayForms(final List<RecordedForm> recorded) {
        this.recorded = List.copyOf(recorded);
        this.used = new boolean[recorded.size()];
        for (int i = 0; i < recorded.size(); i++) {
            used[i] = APPROVAL.matcher(recorded.get(i).message()).find();
        }
    }

    @Override
    public synchronized Map<String, String> apply(final EvalChat.Form form) {
        final String asked = normalised(form.message());
        final String title = form.schema() != null && form.schema().get("title") != null
                ? String.valueOf(form.schema().get("title"))
                : "";
        for (int i = 0; i < recorded.size(); i++) {
            if (!used[i] && matches(asked, normalised(recorded.get(i).message()))) {
                used[i] = true;
                final RecordedForm answer = recorded.get(i);
                if ("decline".equals(answer.action())) {
                    answered.add(Map.of("message", String.valueOf(form.message()), "title", title, "declined", true));
                    return null;
                }
                final Map<String, String> content = content(form, answer.content());
                answered.add(Map.of("message", String.valueOf(form.message()), "title", title, "content", content));
                return content;
            }
        }
        unmatched.add(title + ": " + form.message());
        final Map<String, String> proposed = content(form, Map.of());
        answered.add(Map.of("message", String.valueOf(form.message()), "title", title, "content", proposed));
        return proposed;
    }

    /// @return Each form answered, as the evaluation scores them: its message, title, and content or declined.
    synchronized List<Map<String, Object>> answered() {
        return List.copyOf(answered);
    }

    /// @return The forms the chat asked that the run never did, each its title and message.
    synchronized List<String> unmatched() {
        return List.copyOf(unmatched);
    }

    /// @return How answers were fitted to the chat's forms where the run's didn't fit them as they were.
    synchronized List<String> notes() {
        return List.copyOf(notes);
    }

    /// @return The run's forms the chat never asked, each its message.
    synchronized List<String> unasked() {
        final List<String> unasked = new ArrayList<>();
        for (int i = 0; i < recorded.size(); i++) {
            if (!used[i]) {
                unasked.add(recorded.get(i).message());
            }
        }
        return unasked;
    }

    private static boolean matches(final String asked, final String recorded) {
        final int length = Math.min(MATCHED_CHARS, Math.min(asked.length(), recorded.length()));
        return length > 0 && asked.substring(0, length).equals(recorded.substring(0, length));
    }

    /// @param message A form's message.
    /// @return It as forms are matched by: links as their text, no URLs, UUIDs or /mcp's note of the chat's
    ///         details, spaces collapsed, in lower case.
    static String normalised(final String message) {
        String text = message == null
                ? ""
                : message.replace(DETAILS, "");
        text = LINK.matcher(text).replaceAll("$1");
        text = URL.matcher(text).replaceAll("");
        text = ChatReplayConverter.UUID.matcher(text).replaceAll("");
        return text.replaceAll("\\s+", " ").strip().toLowerCase(Locale.ROOT);
    }

    // The run's answer as the chat's form names its fields; a field the run's answer has none of, as proposed.
    private Map<String, String> content(final EvalChat.Form form, final Map<String, Object> given) {
        final Map<String, Object> fields = form.schema() != null
                                           && form.schema().get("properties") instanceof final Map<?, ?> properties
                ? toStrings(properties)
                : Map.of();
        final Map<String, String> content = new LinkedHashMap<>();
        given.forEach((key, value) -> {
            final String field = fields.containsKey(key)
                    ? key
                    : sameBesideUuids(key, fields);
            if (field != null && value instanceof final List<?> ticks) {
                content.put(field, ticked(field, ticks, fields.get(field), notes));
            } else if (field != null && value != null) {
                content.put(field, chosen(field, text(value), fields.get(field), notes));
            }
        });
        final List<String> required = form.schema() != null
                                      && form.schema().get("required") instanceof final List<?> list
                ? list.stream().map(String::valueOf).toList()
                : List.of();
        fields.forEach((name, definition) -> {
            if (!content.containsKey(name) && definition instanceof final Map<?, ?> map) {
                if (map.get("default") != null) {
                    content.put(name, text(map.get("default")));
                } else if (required.contains(name)) {
                    final List<String> choices = choices(map);
                    final String value = choices.isEmpty()
                            ? ""
                            : choices.getFirst();
                    notes.add("'" + name + "', which the run's answer hasn't, answered '" + value + "'");
                    content.put(name, value);
                }
            }
        });
        return content;
    }

    // A value the field takes: the run's, or where the chat's form offers other choices (a count that differs, say)
    // the choice most like it.
    private static String chosen(final String field,
                                 final String value,
                                 final Object definition,
                                 final List<String> notes) {
        final List<String> choices = definition instanceof final Map<?, ?> map
                ? choices(map)
                : List.of();
        if (choices.isEmpty() || choices.contains(value)) {
            return value;
        }
        String best = choices.getFirst();
        int bestShared = -1;
        for (final String choice : choices) {
            final int shared = sharedStart(withoutNumbers(choice), withoutNumbers(value));
            if (shared > bestShared) {
                best = choice;
                bestShared = shared;
            }
        }
        notes.add("'" + field + "': the run's '" + value + "' isn't a choice here; answered '" + best + "'");
        return best;
    }

    // A tick list's answer: the run's ticks the chat's form offers (all of them where it offers no choices), as a JSON
    // list.
    private static String ticked(final String field,
                                 final List<?> ticks,
                                 final Object definition,
                                 final List<String> notes) {
        final List<String> choices = definition instanceof final Map<?, ?> map
                ? choices(map)
                : List.of();
        final List<String> kept = new ArrayList<>();
        final List<String> dropped = new ArrayList<>();
        for (final Object tick : ticks) {
            final String value = String.valueOf(tick);
            if (choices.isEmpty() || choices.contains(value)) {
                kept.add(value);
            } else {
                dropped.add(value);
            }
        }
        if (!dropped.isEmpty()) {
            notes.add("'" + field + "': the run's ticks " + dropped + " aren't choices here; left out");
        }
        return JsonUtil.writeValueAsString(kept, false);
    }

    // A field's choices: its enum, or its oneOf's consts.
    private static List<String> choices(final Map<?, ?> definition) {
        if (definition.get("enum") instanceof final List<?> values) {
            return values.stream().map(String::valueOf).toList();
        }
        if (definition.get("oneOf") instanceof final List<?> options) {
            return options.stream()
                    .filter(Map.class::isInstance)
                    .map(option -> ((Map<?, ?>) option).get("const"))
                    .filter(java.util.Objects::nonNull)
                    .map(String::valueOf)
                    .toList();
        }
        if (definition.get("items") instanceof final Map<?, ?> items) {
            return choices(items);
        }
        return List.of();
    }

    private static String withoutNumbers(final String text) {
        return text.replaceAll("\\d+", "#");
    }

    private static int sharedStart(final String a, final String b) {
        int i = 0;
        while (i < a.length() && i < b.length() && a.charAt(i) == b.charAt(i)) {
            i++;
        }
        return i;
    }

    // The field of the chat's form named as a field of the run's but for the UUIDs in it, or null.
    private static String sameBesideUuids(final String key, final Map<String, Object> fields) {
        final String bare = ChatReplayConverter.UUID.matcher(key).replaceAll("");
        if (bare.equals(key)) {
            return null;
        }
        return fields.keySet().stream()
                .filter(name -> ChatReplayConverter.UUID.matcher(name).replaceAll("").equals(bare))
                .findFirst()
                .orElse(null);
    }

    private static String text(final Object value) {
        return value instanceof List<?> || value instanceof Map<?, ?>
                ? JsonUtil.writeValueAsString(value, false)
                : String.valueOf(value);
    }

    private static Map<String, Object> toStrings(final Map<?, ?> map) {
        final Map<String, Object> copy = new LinkedHashMap<>();
        map.forEach((key, value) -> copy.put(String.valueOf(key), value));
        return copy;
    }
}
