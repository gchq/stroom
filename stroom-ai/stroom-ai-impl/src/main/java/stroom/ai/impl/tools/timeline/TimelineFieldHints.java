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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.query.FieldMatches;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// The fields a flat index likely holds a timeline's things in, where nothing names them (no call's field, AGENTS doc's
/// `## Fields`, index plan, index documentation or convention): found by the thing's own words, as describe_data_source
/// splits a field's name ([FieldMatches#words]), never by a list of vendors' names, and never used unasked (decided by
/// the user 2026-11-27; seen in eval cases 113 to 115 on Haiku and Sonnet: `UserName`, `Host`, `Object` and `EventCode`
/// unread, the first call refused, and the event codes unclassified). The first call's result names them for the
/// calling model to give; a later call in the same chat that still leaves the user's or the event type's field unmapped
/// puts the likely fields to the user in a form, and their answer is used for the chat's later calls and offered as `##
/// Fields` lines.
final class TimelineFieldHints {

    /// The things hinted at, in the order they are said.
    static final List<String> THINGS = List.of(InstructionRules.USER_FIELD, InstructionRules.EVENT_TYPE_FIELD,
            InstructionRules.HOST_FIELD, InstructionRules.OBJECT_FIELD, InstructionRules.APPLICATION_FIELD,
            InstructionRules.TITLE_FIELD, InstructionRules.TEXT_FIELD, InstructionRules.SESSION_FIELD);
    /// The things whose fields give an event something to group by when characterising (thematic spans and themes):
    /// what it touched, or its window's title.
    static final List<String> CONTENT = List.of(InstructionRules.OBJECT_FIELD, InstructionRules.TITLE_FIELD);
    /// The things a later call in a chat asks the user about, still unmapped.
    static final Set<String> ASKED = Set.of(InstructionRules.USER_FIELD, InstructionRules.EVENT_TYPE_FIELD);
    /// The file the chat's hints and answers are kept in.
    static final String FILE = "/outputs/timelines/field-hints.json";
    /// The most likely fields named for a thing.
    static final int MOST = 3;

    private static final String HINTED = "hinted";
    private static final String ANSWERED = "answered";

    private TimelineFieldHints() {
        // Static only.
    }

    /// @param mapped The things found for an index, by thing ([InstructionRules#USER_FIELD] and so on).
    /// @param names  The index's field names.
    /// @param skip   Fields never named: the time field, StreamId, EventId.
    /// @return For each thing not mapped, the fields whose names have its words (at most [#MOST]), in [#THINGS]
    /// order; a thing no field's name matches is left out.
    static Map<String, List<String>> unmapped(final Map<String, ?> mapped,
                                              final Collection<String> names,
                                              final Set<String> skip) {
        final Set<String> taken = new LinkedHashSet<>(skip);
        mapped.values().forEach(found -> {
            if (found instanceof final TimelineFields.Found field) {
                taken.add(field.field());
            }
        });
        final List<String> free = names.stream().filter(name -> !taken.contains(name)).toList();
        final Map<String, List<String>> out = new LinkedHashMap<>();
        for (final String thing : THINGS) {
            if (mapped.containsKey(thing)) {
                continue;
            }
            final List<String> likely = free.stream()
                    .filter(name -> phrases(thing).stream().anyMatch(phrase -> named(phrase, name)))
                    .limit(MOST)
                    .toList();
            if (!likely.isEmpty()) {
                out.put(thing, likely);
            }
        }
        return out;
    }

    /// @param hints The likely fields of the things not mapped, by thing.
    /// @param used  The fields the timeline reads after all (a probed element or code field, the command line).
    /// @return The hints without those fields; a thing left with none is left out.
    static Map<String, List<String>> without(final Map<String, List<String>> hints, final Collection<String> used) {
        final Map<String, List<String>> out = new LinkedHashMap<>();
        hints.forEach((thing, fields) -> {
            final List<String> left = fields.stream().filter(field -> !used.contains(field)).toList();
            if (!left.isEmpty()) {
                out.put(thing, left);
            }
        });
        return out;
    }

    /// @param hints The likely fields of the things not mapped, by thing.
    /// @return The source's note, e.g. "not mapped: event type (maybe EventCode), host (maybe Host); give them in
    /// the call's sources ({index, event_type_field, host}) or an AGENTS doc's ## Fields lines"; null for none.
    static String said(final Map<String, List<String>> hints) {
        if (hints.isEmpty()) {
            return null;
        }
        final List<String> things = new ArrayList<>();
        final List<String> keys = new ArrayList<>();
        hints.forEach((thing, fields) -> {
            things.add(thing + " (maybe " + String.join(" or ", fields) + ")");
            NullSafe.consume(callKey(thing), keys::add);
        });
        return "not mapped: " + String.join(", ", things) + "; give them in the call's sources ({index, "
               + String.join(", ", keys) + "}) or an AGENTS doc's ## Fields lines";
    }

    /// The likely fields of a source's object or title, where it has neither (seen in eval case 114 on Haiku,
    /// 2026-11-28: the user's field alone given, so no thematic span or theme formed and nothing said why): those
    /// whose names have the words, then the index's other text fields, by what the index says of them, never by a
    /// list of names.
    ///
    /// @param hints      The likely fields of the things not mapped, by thing ([#unmapped]).
    /// @param textFields The index's text and keyword fields, in its order.
    /// @param taken      The fields the timeline reads for a thing already.
    /// @return At most [#MOST] fields: the object's and title's hints first, then text fields neither taken nor
    /// likely for another thing; empty for none.
    static List<String> contentFields(final Map<String, List<String>> hints,
                                      final Collection<String> textFields,
                                      final Collection<String> taken) {
        final Set<String> out = new LinkedHashSet<>();
        CONTENT.forEach(thing -> out.addAll(NullSafe.list(hints.get(thing))));
        final Set<String> otherwise = new LinkedHashSet<>(taken);
        hints.forEach((thing, fields) -> {
            if (!CONTENT.contains(thing)) {
                otherwise.addAll(fields);
            }
        });
        textFields.stream().filter(field -> !otherwise.contains(field)).forEach(out::add);
        return out.stream().limit(MOST).toList();
    }

    /// Said of what the call mapped, not of the index (seen in eval case 114 on Haiku, 2026-12-06: the agent told the
    /// user the index had no object field, though it has `Object`).
    ///
    /// @param fields The likely fields of the object or title ([#contentFields]).
    /// @return The source's note where it gives neither, e.g. "this call mapped no object or title field, so its
    /// events have nothing to group into tasks or themes (maybe Object or Category; give one in the call's sources
    /// ({index, object} or {index, title}))".
    static String noContent(final List<String> fields) {
        return "this call mapped no object or title field, so its events have nothing to group into tasks or "
               + "themes ("
               + (fields.isEmpty()
                ? ""
                : "maybe " + String.join(" or ", fields) + "; ")
               + "give one in the call's sources ({index, " + callKey(InstructionRules.OBJECT_FIELD) + "} or {index, "
               + callKey(InstructionRules.TITLE_FIELD) + "}))";
    }

    /// The note of a source with no field holding the user: its likely user fields, and the other things it doesn't
    /// map with theirs, so that one more call can give them all (seen in eval case 114 on Haiku: the user given on a
    /// retry, then the object on another).
    ///
    /// @param hints The likely fields of the things not mapped, by thing ([#unmapped]).
    /// @return e.g. "no field holding the user was found (maybe UserName); also not mapped: host (maybe Host),
    /// object (maybe Object)"; where no field's name suggests the user, "no field holding the user was found, and
    /// no field's name suggests one".
    static String noUser(final Map<String, List<String>> hints) {
        final List<String> user = NullSafe.list(hints.get(InstructionRules.USER_FIELD));
        final StringBuilder sb = new StringBuilder("no field holding the user was found");
        sb.append(user.isEmpty()
                ? ", and no field's name suggests one"
                : " (maybe " + String.join(" or ", user) + ")");
        final List<String> things = new ArrayList<>();
        hints.forEach((thing, fields) -> {
            if (!InstructionRules.USER_FIELD.equals(thing)) {
                things.add(thing + " (maybe " + String.join(" or ", fields) + ")");
            }
        });
        if (!things.isEmpty()) {
            sb.append("; also not mapped: ").append(String.join(", ", things));
        }
        return sb.toString();
    }

    /// The note of a source with no field holding the user, where other sources were read: [#noUser], and the
    /// source to add to the call once its roles are right.
    ///
    /// @param index The source's index's name.
    /// @param hints The likely fields of the things not mapped, by thing ([#unmapped]).
    /// @return e.g. "no field holding the user was found (maybe UserName); once the roles are right, add
    /// {index:'Badges', user:'UserName'} to the call's sources, or ## Fields lines to the AGENTS doc where it is".
    static String noUserNote(final String index, final Map<String, List<String>> hints) {
        return noUser(hints) + "; once the roles are right, add " + sourceCall(index, hints)
               + (hints.containsKey(InstructionRules.USER_FIELD)
                ? ""
                : " with its user field")
               + " to the call's sources, or ## Fields lines to the AGENTS doc where it is";
    }

    /// The call to make next, where no source has a field holding the user (seen in eval case 113 on Sonnet,
    /// 2026-12-06: the keys to give named, not their fields, and the timeline given up for esql_query; decided by the
    /// user 2026-12-06). Built from the likely fields, the first of each thing's; never used by the tool itself.
    ///
    /// @param sources The sources with no field holding the user: their index's name, and the likely fields of the
    ///                things they don't map ([#unmapped]).
    /// @return e.g. "Call again with sources=[{index:'Site access', user:'UserName', host:'Host'}] once the roles
    /// are right (guessed from the field names; the user can correct them), or give ## Fields lines in the AGENTS
    /// doc where the index is."; with a sentence for each source no field's name suggests the user of.
    static String nextCall(final Map<String, Map<String, List<String>>> sources) {
        final List<String> calls = new ArrayList<>();
        final List<String> noUser = new ArrayList<>();
        sources.forEach((index, hints) -> {
            calls.add(sourceCall(index, hints));
            if (!hints.containsKey(InstructionRules.USER_FIELD)) {
                noUser.add(quoted(index));
            }
        });
        final StringBuilder sb = new StringBuilder("Call again with sources=[").append(String.join(", ", calls))
                .append("] once the roles are right (guessed from the field names; the user can correct them), or "
                        + "give ## Fields lines in the AGENTS doc where the index is.");
        if (!noUser.isEmpty()) {
            sb.append(" No field's name suggests the user of ").append(String.join(" or ", noUser))
                    .append(noUser.size() == 1
                            ? ": give its user field."
                            : ": give each one's user field.");
        }
        return sb.toString();
    }

    /// @param index The source's index's name.
    /// @param hints The likely fields of the things not mapped, by thing ([#unmapped]).
    /// @return The source as the call gives it, each thing with a likely field given its first, e.g.
    /// "{index:'Site access', user:'UserName', event_type_field:'EventCode', span_by:['SessionId']}"; a session's field
    /// is given as span_by, a thing with no likely field left out.
    static String sourceCall(final String index, final Map<String, List<String>> hints) {
        final List<String> keys = new ArrayList<>(List.of("index:" + quoted(index)));
        THINGS.forEach(thing -> {
            final List<String> fields = NullSafe.list(hints.get(thing));
            if (!fields.isEmpty()) {
                final String key = callKey(thing);
                if (key != null) {
                    keys.add(key + ":" + quoted(fields.getFirst()));
                } else if (InstructionRules.SESSION_FIELD.equals(thing)) {
                    keys.add("span_by:[" + quoted(fields.getFirst()) + "]");
                }
            }
        });
        return "{" + String.join(", ", keys) + "}";
    }

    /// @param thing A thing ([InstructionRules#USER_FIELD] and so on).
    /// @return The call's source key giving its field, e.g. `event_type_field`; null where the call has none.
    static String callKey(final String thing) {
        return switch (thing) {
            case InstructionRules.USER_FIELD -> "user";
            case InstructionRules.EVENT_TYPE_FIELD -> "event_type_field";
            case InstructionRules.HOST_FIELD -> "host";
            case InstructionRules.OBJECT_FIELD -> "object";
            case InstructionRules.APPLICATION_FIELD -> "process";
            case InstructionRules.TITLE_FIELD -> "title";
            case InstructionRules.TEXT_FIELD -> "text";
            default -> null;
        };
    }

    /// @param workspace The chat's workspace, or null.
    /// @param index     The index's uuid.
    /// @return The things hinted at for the index earlier in the chat.
    static Set<String> hinted(final SessionWorkspace workspace, final String index) {
        return new LinkedHashSet<>(strings(entry(read(workspace), index).get(HINTED)));
    }

    /// @param workspace The chat's workspace, or null.
    /// @param index     The index's uuid.
    /// @return The fields the user gave for the index in the chat, by thing.
    static Map<String, String> answered(final SessionWorkspace workspace, final String index) {
        final Map<String, String> out = new LinkedHashMap<>();
        if (entry(read(workspace), index).get(ANSWERED) instanceof final Map<?, ?> map) {
            map.forEach((thing, field) -> {
                if (thing != null && field != null) {
                    out.put(String.valueOf(thing), String.valueOf(field));
                }
            });
        }
        return out;
    }

    /// Keeps, for the chat, the things hinted at for an index and the fields the user gave.
    ///
    /// @param workspace The chat's workspace, or null (nothing kept).
    /// @param index     The index's uuid.
    /// @param hinted    The things hinted at now.
    /// @param answered  The fields the user gave now, by thing.
    static void keep(final SessionWorkspace workspace,
                     final String index,
                     final Collection<String> hinted,
                     final Map<String, String> answered) {
        if (workspace == null || (hinted.isEmpty() && answered.isEmpty())) {
            return;
        }
        final Map<String, Object> all = read(workspace);
        final Map<String, Object> entry = new LinkedHashMap<>(entry(all, index));
        final Set<String> things = new LinkedHashSet<>(strings(entry.get(HINTED)));
        things.addAll(hinted);
        entry.put(HINTED, List.copyOf(things));
        final Map<String, String> fields = new LinkedHashMap<>(answered(workspace, index));
        fields.putAll(answered);
        entry.put(ANSWERED, fields);
        all.put(index, entry);
        try {
            workspace.write(WorkspacePath.parse(FILE), JsonUtil.writeValueAsString(all, true), null);
        } catch (final RuntimeException e) {
            // Not kept: a later call hints again rather than asking.
        }
    }

    // A name or field in single quotes, as the call's sources are written, its own quotes escaped.
    private static String quoted(final String value) {
        return "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    // A thing's own words, as the tools name it: the event type is the codes it is told by.
    private static List<String> phrases(final String thing) {
        return switch (thing) {
            case InstructionRules.APPLICATION_FIELD -> List.of("process", "application");
            case InstructionRules.EVENT_TYPE_FIELD -> List.of("event type", "event code");
            default -> List.of(thing);
        };
    }

    // True if a field's name has every word of the phrase and at most one more (UserName for user, EventCode for
    // event code; not process.command_line for process).
    private static boolean named(final String phrase, final String name) {
        final List<String> wanted = FieldMatches.words(phrase);
        final List<String> has = FieldMatches.words(name);
        return has.containsAll(wanted) && has.size() <= wanted.size() + 1;
    }

    private static Map<String, Object> read(final SessionWorkspace workspace) {
        final WorkspacePath path = WorkspacePath.parse(FILE);
        if (workspace == null || workspace.find(path).isEmpty()) {
            return new LinkedHashMap<>();
        }
        try {
            final Object json = JsonUtil.readValue(String.join("\n", workspace.readLines(path, 0,
                    Integer.MAX_VALUE)), Map.class);
            final Map<String, Object> out = new LinkedHashMap<>();
            if (json instanceof final Map<?, ?> map) {
                map.forEach((key, value) -> out.put(String.valueOf(key), value));
            }
            return out;
        } catch (final RuntimeException e) {
            return new LinkedHashMap<>();
        }
    }

    private static Map<String, Object> entry(final Map<String, Object> all, final String index) {
        final Map<String, Object> out = new LinkedHashMap<>();
        if (all.get(index) instanceof final Map<?, ?> map) {
            map.forEach((key, value) -> out.put(String.valueOf(key), value));
        }
        return out;
    }

    private static List<String> strings(final Object value) {
        final List<String> out = new ArrayList<>();
        if (value instanceof final List<?> list) {
            list.forEach(item -> NullSafe.consume(item, one -> out.add(String.valueOf(one))));
        }
        return out;
    }
}
