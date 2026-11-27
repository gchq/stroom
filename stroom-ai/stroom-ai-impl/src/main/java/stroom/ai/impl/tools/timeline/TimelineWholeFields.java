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

import stroom.ai.api.ElasticDocumentPages;
import stroom.ai.api.ElasticDocumentPages.Hit;
import stroom.ai.api.ElasticDocumentPages.Page;
import stroom.ai.api.ElasticDocumentPages.PageRequest;
import stroom.ai.api.ElasticDocumentPages.Sort;
import stroom.ai.impl.tools.timeline.TimelineReader.Source;
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.task.api.TaskTerminatedException;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PermissionException;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/// The objects and arrays of objects a timeline keeps whole (decided by the user 2026-11-27): a kept field naming an
/// object or array (rather than a leaf) is written as the source holds it, from each event's `_source`, to
/// `events.jsonl` beside `events.csv`, a line an event keyed by its StreamId and EventId. The timeline reads its
/// events' fields through the key streams, whose values of an ordinary object array are flattened and unordered, so
/// the objects are read again by the events' document ids ([ElasticDocumentPages], an `ids` filter) for only the
/// events kept, at most [ActivityTimelineTool]'s Events XML cap of them, at most [#MAX_EVENT_BYTES] an event (the
/// rest of an array left out and counted on its line) and [#MAX_FILE_BYTES] in all. Nothing is read or written unless
/// an object is named.
final class TimelineWholeFields {

    /// The file, in the timeline's folder.
    static final String FILE = "events.jsonl";
    /// The most of one event's line.
    static final int MAX_EVENT_BYTES = 64 * 1024;
    /// The most of the file.
    static final long MAX_FILE_BYTES = 64L * 1024 * 1024;
    /// The suffix of a line's count of an array's objects left out, e.g. `Recipients_left_out`.
    static final String LEFT_OUT_SUFFIX = "_left_out";
    private static final String STREAM_ID = "StreamId";
    private static final String EVENT_ID = "EventId";

    private TimelineWholeFields() {
        // Static only.
    }

    /// Reads each event's objects kept whole, into a file to be written.
    ///
    /// @param documents The document reader.
    /// @param sources   The sources, by place.
    /// @param kept      The fields kept, the objects kept whole among them.
    /// @param events    The timeline's events.
    /// @param maxEvents The most events read.
    /// @param deadline  When the call's time is up, or null for never.
    /// @param stopped   True once the call is stopped.
    /// @param temp      The file the lines are written to.
    /// @return What was read and written.
    static Written read(final ElasticDocumentPages documents,
                        final List<Source> sources,
                        final TimelineKeptFields.Kept kept,
                        final List<Event> events,
                        final int maxEvents,
                        final Instant deadline,
                        final BooleanSupplier stopped,
                        final Path temp) {
        final List<String> notes = new ArrayList<>();
        // Each event once by its StreamId and EventId, in time order, of a source keeping an object.
        final List<Event> wanted = new ArrayList<>();
        final Set<String> keys = new LinkedHashSet<>();
        int unkeyed = 0;
        int past = 0;
        for (final Event event : events.stream().sorted(Comparator.comparingLong(Event::time)).toList()) {
            if (kept.wholeOf(event.source()).isEmpty()) {
                continue;
            }
            if (event.streamId() == null || event.eventId() == null) {
                unkeyed++;
            } else if (keys.add(event.streamId() + ":" + event.eventId())) {
                if (wanted.size() < Math.max(0, maxEvents)) {
                    wanted.add(event);
                } else {
                    past++;
                }
            }
        }
        final Map<String, Map<String, Object>> held = new HashMap<>();
        final Set<Integer> unread = new LinkedHashSet<>();
        for (int s = 0; s < sources.size(); s++) {
            final int place = s;
            final List<String> fields = kept.wholeOf(s);
            final List<Event> ofSource = wanted.stream().filter(event -> event.source() == place).toList();
            if (fields.isEmpty() || ofSource.isEmpty()) {
                continue;
            }
            try {
                held.putAll(sourcesOf(documents, sources.get(s), fields, ofSource, deadline, stopped));
            } catch (final ElasticDocumentPages.Refusal refusal) {
                if (refusal.reason() == ElasticDocumentPages.Reason.STOPPED) {
                    throw new TaskTerminatedException();
                }
                unread.add(s);
                notes.add(sources.get(s).name() + ": its objects kept whole couldn't be read ("
                          + refusal.getMessage() + "), so its events aren't in " + FILE + ".");
            } catch (final PermissionException e) {
                unread.add(s);
                notes.add(sources.get(s).name() + ": you can't use its Elastic Index, so its events aren't in "
                          + FILE + ".");
            }
        }
        int lines = 0;
        int cutEvents = 0;
        int missing = 0;
        boolean full = false;
        long bytes = 0;
        try (final BufferedWriter writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
            for (final Event event : wanted) {
                ToolDeadline.checkStop();
                if (unread.contains(event.source())) {
                    continue;
                }
                final Map<String, Object> source = held.get(docKey(event.id()));
                if (source == null) {
                    missing++;
                    continue;
                }
                final Line line = line(event, kept.wholeOf(event.source()), source);
                if (line.cut()) {
                    cutEvents++;
                }
                final long size = line.text().getBytes(StandardCharsets.UTF_8).length + 1L;
                if (bytes + size > MAX_FILE_BYTES) {
                    full = true;
                    break;
                }
                writer.write(line.text());
                writer.write('\n');
                bytes += size;
                lines++;
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        if (cutEvents > 0) {
            notes.add(cutEvents + " event(s) held more than " + (MAX_EVENT_BYTES / 1024) + " KiB of their objects: "
                      + "the rest of each array is left out, counted in its <field>" + LEFT_OUT_SUFFIX + ".");
        }
        if (past > 0) {
            notes.add(past + " event(s) past the first " + maxEvents + " aren't in " + FILE + ".");
        }
        if (full) {
            notes.add(FILE + " reached " + (MAX_FILE_BYTES / 1024 / 1024) + " MiB: the later events aren't in it.");
        }
        if (unkeyed > 0) {
            notes.add(unkeyed + " event(s) have no StreamId or EventId to key a line by, so aren't in " + FILE
                      + ".");
        }
        if (missing > 0) {
            notes.add(missing + " event(s) weren't found again by their document ids (e.g. deleted since), so "
                      + "aren't in " + FILE + ".");
        }
        return new Written(temp, lines, kept.wholeFields(), notes);
    }

    // The sources of a source's events' documents, by `index/id`, read by their ids a page at a time.
    private static Map<String, Map<String, Object>> sourcesOf(final ElasticDocumentPages documents,
                                                              final Source source,
                                                              final List<String> fields,
                                                              final List<Event> events,
                                                              final Instant deadline,
                                                              final BooleanSupplier stopped) {
        final Map<String, String> indexOf = new LinkedHashMap<>();
        events.forEach(event -> {
            final String key = docKey(event.id());
            indexOf.putIfAbsent(key.substring(key.indexOf('/') + 1), key.substring(0, Math.max(0,
                    key.indexOf('/'))));
        });
        final List<String> ids = List.copyOf(indexOf.keySet());
        final Map<String, Map<String, Object>> out = new HashMap<>();
        for (int start = 0; start < ids.size(); start += ElasticDocumentPages.MAX_PAGE) {
            ToolDeadline.checkStop();
            final List<String> chunk = ids.subList(start, Math.min(ids.size(), start + ElasticDocumentPages.MAX_PAGE));
            final Page page = documents.page(PageRequest.builder()
                    .index(source.doc())
                    .fields(fields)
                    .sort(List.of(new Sort(ElasticDocumentPages.DOC_ORDER, false)))
                    .size(chunk.size())
                    .timeLimit(timeLeft(deadline))
                    .stopped(stopped)
                    .ids(chunk)
                    .build());
            for (final Hit hit : page == null
                    ? List.<Hit>of()
                    : page.hits()) {
                final String index = NullSafe.nonBlankStringElse(hit.index(), indexOf.get(hit.id()));
                out.putIfAbsent(index + "/" + hit.id(), hit.source());
            }
        }
        return out;
    }

    private static Duration timeLeft(final Instant deadline) {
        if (deadline == null) {
            return null;
        }
        final Duration left = Duration.between(Instant.now(), deadline);
        return left.compareTo(Duration.ofSeconds(1)) < 0
                ? Duration.ofSeconds(1)
                : left;
    }

    /// An event's document, `index/id`: its id without its role's tag.
    ///
    /// @param eventId An event's id, `index/id/tag`.
    /// @return Its document's.
    static String docKey(final String eventId) {
        final int last = eventId.lastIndexOf('/');
        return last > 0
                ? eventId.substring(0, last)
                : eventId;
    }

    /// One event's line: its StreamId and EventId, then each object as its source holds it; an array cut to
    /// [#MAX_EVENT_BYTES] from its end, with how many of its objects were left out.
    ///
    /// @param event  The event.
    /// @param fields The objects kept whole.
    /// @param source Its document's source, as read.
    /// @return The line.
    static Line line(final Event event, final List<String> fields, final Map<String, Object> source) {
        final Map<String, Object> line = new LinkedHashMap<>();
        line.put(STREAM_ID, event.streamId());
        line.put(EVENT_ID, event.eventId());
        for (final String field : fields) {
            line.put(field, at(source, field));
        }
        String text = JsonUtil.writeValueAsString(line, false);
        if (text.getBytes(StandardCharsets.UTF_8).length <= MAX_EVENT_BYTES) {
            return new Line(text, false);
        }
        // Each array's objects from its end, the largest array first, until the line fits.
        final Map<String, Integer> leftOut = new LinkedHashMap<>();
        for (final String field : fields) {
            if (line.get(field) instanceof final List<?> list) {
                line.put(field, new ArrayList<>(list));
            }
        }
        long size = text.getBytes(StandardCharsets.UTF_8).length;
        while (size > MAX_EVENT_BYTES) {
            final String largest = fields.stream()
                    .filter(field -> line.get(field) instanceof final List<?> list && !list.isEmpty())
                    .max(Comparator.comparingInt(field -> ((List<?>) line.get(field)).size()))
                    .orElse(null);
            if (largest == null) {
                break;
            }
            final List<?> list = (List<?>) line.get(largest);
            final Object removed = list.remove(list.size() - 1);
            leftOut.merge(largest, 1, Integer::sum);
            size -= JsonUtil.writeValueAsString(removed, false).getBytes(StandardCharsets.UTF_8).length + 1;
        }
        leftOut.forEach((field, count) -> line.put(field + LEFT_OUT_SUFFIX, count));
        text = JsonUtil.writeValueAsString(line, false);
        if (text.getBytes(StandardCharsets.UTF_8).length > MAX_EVENT_BYTES) {
            // One object too large on its own, or a field that isn't an array: none of it kept.
            for (final String field : fields) {
                line.remove(field);
                line.remove(field + LEFT_OUT_SUFFIX);
            }
            line.put("left_out", "the objects are larger than " + (MAX_EVENT_BYTES / 1024) + " KiB");
            text = JsonUtil.writeValueAsString(line, false);
        }
        return new Line(text, true);
    }

    /// A field's value in a document's source, as held: the object or array at its path, walking through dotted
    /// keys (`{"a.b": ...}`) as well as objects, and gathering the values from each object of an array on the way.
    ///
    /// @param source A document's source.
    /// @param path   A field's path, e.g. `Email.Recipients`.
    /// @return Its value, or null where the document has none.
    static Object at(final Object source, final String path) {
        if (path.isEmpty()) {
            return source;
        }
        if (source instanceof final Map<?, ?> map) {
            if (map.containsKey(path)) {
                return map.get(path);
            }
            int dot = path.indexOf('.');
            while (dot > 0) {
                final String head = path.substring(0, dot);
                if (map.containsKey(head)) {
                    final Object found = at(map.get(head), path.substring(dot + 1));
                    if (found != null) {
                        return found;
                    }
                }
                dot = path.indexOf('.', dot + 1);
            }
            return null;
        }
        if (source instanceof final List<?> list) {
            final List<Object> out = new ArrayList<>();
            for (final Object item : list) {
                final Object found = at(item, path);
                if (found instanceof final List<?> several) {
                    out.addAll(several);
                } else if (found != null) {
                    out.add(found);
                }
            }
            return out.isEmpty()
                    ? null
                    : out;
        }
        return null;
    }


    // --------------------------------------------------------------------------------


    /// One event's line.
    ///
    /// @param text The JSON.
    /// @param cut  True if some of its objects were left out.
    record Line(String text, boolean cut) {

    }


    // --------------------------------------------------------------------------------


    /// What was read, in a file to be written.
    ///
    /// @param temp   The file holding the lines.
    /// @param lines  The lines: an event each.
    /// @param fields The objects kept whole.
    /// @param notes  What was left out, and why.
    record Written(Path temp, int lines, List<String> fields, List<String> notes) {

        /// Copies the lists.
        Written {
            fields = List.copyOf(NullSafe.list(fields));
            notes = List.copyOf(NullSafe.list(notes));
        }

        /// Writes the file into the timeline's folder.
        ///
        /// @param workspace The chat's workspace.
        /// @param folder    The timeline's folder, ending in `/`.
        /// @param sourceDoc The document the events came from, or null.
        /// @return Where it was written.
        WorkspacePath write(final SessionWorkspace workspace, final String folder, final String sourceDoc) {
            final WorkspacePath path = WorkspacePath.parse(folder + FILE);
            workspace.write(path, temp, sourceDoc);
            return path;
        }
    }
}
