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

package stroom.ai.impl.tools.compare;

import stroom.ai.impl.tools.compare.AggregateQuery.Bucket;
import stroom.ai.impl.tools.compare.AggregateRunner.Context;
import stroom.ai.impl.tools.compare.AggregateRunner.Page;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.ModelStringUtil;
import stroom.util.shared.NullSafe;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import tools.jackson.core.type.TypeReference;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Predicate;

/// Reads a population screen's aggregates grouped by person a page at a time, in person order ([AggregateRunner#page]),
/// and keeps each page read in the chat's workspace, so a re-screen fetches only the days the pages don't hold and a
/// screen stopped part way resumes from the pages it had read (decided with the user 2026-11-27).
///
/// Each aggregate's pages are kept in segments, each a range of days read in one pass: its pages in chunk files of
/// [#CHUNK_PAGES] pages a line each, and an index of every segment (its range, the pages kept, the key after the last
/// of them, whether it was read to its end). An aggregate by time is read from its complete segments for the days they
/// hold (the last of their days asked again, as it may have been part of a day) and the rest fetched as a new segment;
/// an incomplete segment of the same range is resumed after its last page kept. An aggregate not by time (each value's
/// first and last times over the whole period) is read whole each time, resumed only within the same range. Segments
/// wholly before the period are removed. A page that can't be kept (the workspace full) is said, and the screen goes
/// on without keeping more.
///
/// The pages kept are capped a chat ([#maxKeptBytes], `stroom.ai.workspace.maxKeptPagesBytes`; decided by the user
/// 2026-11-27): past it, whenever a chunk is written, the segments kept longest ago (in any screen's folder of the
/// chat, the one being written last) are dropped first and said, so a re-screen fetches those days again. Each file
/// is written as a kept page ([SessionWorkspace#writeKeptPage]), held apart from the chat's and the user's workspace
/// caps, which it doesn't count towards (decided by the user 2026-11-27), so this cap is the one that binds.
///
/// A [Cursor] gives one aggregate's rows a person at a time, its segments merged by person; a [Merged] gives a
/// source's cursors a person at a time, so a person is scored as soon as their rows have all been read and only a page
/// of each aggregate is held at once.
final class ScreenPages {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ScreenPages.class);
    private static final String CAP_PROPERTY = "stroom.ai.workspace.maxKeptPagesBytes";

    /// The most rows a page read.
    static final int PAGE_SIZE = 5_000;
    /// The pages a chunk file holds, a line each.
    static final int CHUNK_PAGES = 100;
    /// The index of the segments kept.
    static final String INDEX_FILE = "index.json";
    /// The name of a folder of pages kept, in any screen's folder.
    static final String PAGES_DIR = "pages";

    private static final TypeReference<Map<String, List<Segment>>> INDEX_TYPE = new TypeReference<>() {
    };

    private final AggregateRunner runner;
    private final SessionWorkspace workspace;
    private final String folder;
    private final Context context;
    private final int pageSize;
    private final WorkspacePath root;
    private final long maxKeptBytes;
    private final Map<String, List<Segment>> index;
    private final List<String> notes = new ArrayList<>();
    // The segments this screen reads or writes, never dropped for the cap while it runs.
    private final Set<String> inUse = new HashSet<>();
    private int pagesRead;
    private int pagesHeld;
    private int queries;
    private boolean keeping = true;
    private String text;

    /// @param runner    Reads the pages.
    /// @param workspace The chat's workspace, where the pages are kept.
    /// @param folder    The folder they are kept in, ending in `/`.
    /// @param context      The call's zone, limits and stop.
    /// @param pageSize     The most rows a page.
    /// @param root         The folder every screen's folder of the chat is in, ending in `/`: the pages kept in any
    ///                     `pages/` folder below it count towards the cap.
    /// @param maxKeptBytes The most the pages kept in the chat may hold, in bytes.
    ScreenPages(final AggregateRunner runner,
                final SessionWorkspace workspace,
                final String folder,
                final Context context,
                final int pageSize,
                final String root,
                final long maxKeptBytes) {
        this.runner = runner;
        this.workspace = workspace;
        this.folder = folder;
        this.context = context;
        this.pageSize = pageSize;
        this.root = WorkspacePath.parse(root);
        this.maxKeptBytes = maxKeptBytes;
        this.index = readIndex();
    }

    /// @return The folder the pages are kept in.
    String folder() {
        return folder;
    }

    /// @return The pages fetched so far.
    int pagesRead() {
        return pagesRead;
    }

    /// @return The pages read back from those kept so far.
    int pagesHeld() {
        return pagesHeld;
    }

    /// @return The queries run so far.
    int queries() {
        return queries;
    }

    /// @return What the result should say of the pages (e.g. that some weren't kept).
    List<String> notes() {
        return List.copyOf(notes);
    }

    /// @return The first page's query as run, for the audit log, or null before one is run.
    String text() {
        return text;
    }

    /// Where a query's pages would be read from: the start of the days that would be fetched, from the pages kept.
    ///
    /// @param query The aggregate.
    /// @return The day from which it would be fetched where the pages kept hold the days before it; empty where it
    /// would be fetched whole.
    Optional<Instant> heldUntil(final AggregateQuery query) {
        final Plan plan = plan(query);
        if (plan.held().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(plan.fresh() == null
                ? query.to()
                : Instant.ofEpochMilli(plan.fresh().fromMs()));
    }

    /// Opens a cursor on an aggregate grouped first by the person field: its rows a person at a time, from the pages
    /// kept for the days they hold and fetched (and kept) for the rest.
    ///
    /// @param name  The aggregate's name, for what is said of it.
    /// @param query The aggregate.
    /// @return The cursor, before its first person.
    Cursor open(final String name, final AggregateQuery query) {
        final Plan plan = plan(query);
        final List<RowSource> sources = new ArrayList<>();
        for (final Held held : plan.held()) {
            inUse.add(held.segment().id());
            sources.add(new KeptSource(held.segment(), rangeFilter(query, held.fromMs(), held.toMs())));
        }
        if (plan.fresh() != null) {
            inUse.add(plan.fresh().id());
            sources.add(new FreshSource(query, plan.key(), plan.fresh(), rangeFilter(query, plan.fresh().fromMs(),
                    query.to().toEpochMilli())));
        }
        return new Cursor(name, sources);
    }

    /// Reads the rows of every person in turn from cursors at once, a person given once with each cursor's rows.
    ///
    /// @param cursors The cursors, by name.
    /// @return The merged cursors.
    static Merged merged(final Map<String, Cursor> cursors) {
        return new Merged(cursors);
    }

    // --------------------------------------------------------------------------------
    // Planning

    // How a query is read: the held segments (each for its days) and the segment to fetch, if any.
    private Plan plan(final AggregateQuery query) {
        final String key = CachedAggregates.key(query);
        final List<Segment> segments = new ArrayList<>(index.getOrDefault(key, List.of()));
        segments.sort(Comparator.comparingLong(Segment::fromMs));
        final long from = query.from().toEpochMilli();
        final long to = query.to().toEpochMilli();
        if (query.bucket() == Bucket.NONE) {
            // Read whole each time; resumed only where a pass over the same range was stopped part way.
            final Segment resumed = segments.stream()
                    .filter(segment -> !segment.complete() && segment.fromMs() == from && segment.toMs() == to)
                    .findFirst()
                    .orElse(null);
            return new Plan(key, List.of(), resumed != null
                    ? resumed
                    : Segment.fresh(from, to));
        }
        // The complete segments in a chain from the query's start: each used up to the next one's start, the last
        // up to the start of its last day (asked again, as it may have been part of a day).
        final List<Segment> complete = segments.stream().filter(Segment::complete).toList();
        final List<Held> held = new ArrayList<>();
        long covered = -1;
        for (int i = 0; i < complete.size(); i++) {
            final Segment segment = complete.get(i);
            if (held.isEmpty() && segment.fromMs() > from) {
                break;
            }
            if (!held.isEmpty() && segment.fromMs() > covered) {
                break;
            }
            final boolean followed = i + 1 < complete.size() && complete.get(i + 1).fromMs() <= segment.toMs();
            final long usableTo = followed
                    ? complete.get(i + 1).fromMs()
                    : dayStart(segment.toMs() - 1, context.zone());
            final long heldFrom = Math.max(from, segment.fromMs());
            final long heldTo = Math.min(to, usableTo);
            if (heldTo > heldFrom) {
                held.add(new Held(segment, heldFrom, heldTo));
            }
            covered = Math.max(covered, usableTo);
            if (!followed) {
                break;
            }
        }
        if (held.isEmpty()) {
            return new Plan(key, List.of(), segments.stream()
                    .filter(segment -> !segment.complete() && segment.fromMs() == from && segment.toMs() == to)
                    .findFirst()
                    .orElse(Segment.fresh(from, to)));
        }
        final long rerunFrom = Math.max(from, covered);
        if (rerunFrom >= to) {
            return new Plan(key, held, null);
        }
        final Segment resumed = segments.stream()
                .filter(segment -> !segment.complete() && segment.fromMs() == rerunFrom && segment.toMs() == to)
                .findFirst()
                .orElse(Segment.fresh(rerunFrom, to));
        return new Plan(key, held, resumed);
    }

    private static long dayStart(final long epochMs, final ZoneId zone) {
        return ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMs), zone).toLocalDate().atStartOfDay(zone)
                .toInstant().toEpochMilli();
    }

    // Rows whose bucket starts within the range (every row of an aggregate not by time).
    private Predicate<Map<String, String>> rangeFilter(final AggregateQuery query, final long fromMs, final long toMs) {
        if (query.bucket() == Bucket.NONE) {
            return row -> true;
        }
        return row -> {
            final Long start = bucketStart(row.get(AggregateQuery.BUCKET_COLUMN), query.bucket(), context.zone());
            return start != null && start >= fromMs && start < toMs;
        };
    }

    private static Long bucketStart(final String bucket, final Bucket kind, final ZoneId zone) {
        if (NullSafe.isBlankString(bucket)) {
            return null;
        }
        try {
            return kind == Bucket.DAY
                    ? LocalDate.parse(bucket.strip()).atStartOfDay(zone).toInstant().toEpochMilli()
                    : Instant.parse(bucket.strip()).toEpochMilli();
        } catch (final RuntimeException e) {
            return null;
        }
    }

    // --------------------------------------------------------------------------------
    // The index and the chunk files

    private WorkspacePath indexPath() {
        return WorkspacePath.parse(folder + INDEX_FILE);
    }

    private WorkspacePath chunkPath(final Segment segment, final int chunk) {
        return chunkPath(folder, segment, chunk);
    }

    private static WorkspacePath chunkPath(final String folder, final Segment segment, final int chunk) {
        return WorkspacePath.parse(folder + segment.id() + "/" + chunk + ".jsonl");
    }

    private Map<String, List<Segment>> readIndex() {
        return readIndex(indexPath());
    }

    private Map<String, List<Segment>> readIndex(final WorkspacePath path) {
        if (workspace.find(path).isEmpty()) {
            return new TreeMap<>();
        }
        try {
            final String text = Files.readString(workspace.localFile(path), StandardCharsets.UTF_8);
            final Map<String, List<Segment>> read = JsonUtil.getMapper().readValue(text, INDEX_TYPE);
            final Map<String, List<Segment>> copied = new TreeMap<>();
            NullSafe.map(read).forEach((key, segments) -> copied.put(key, new ArrayList<>(NullSafe.list(segments))));
            return copied;
        } catch (final IOException | RuntimeException e) {
            LOGGER.debug(() -> "Unable to read " + path, e);
            return new TreeMap<>();
        }
    }

    // Writes the index, a segment's entry replaced (or added) and the key's segments it supersedes removed.
    private void keep(final String key, final Segment segment, final AggregateQuery query) {
        final List<Segment> segments = index.computeIfAbsent(key, k -> new ArrayList<>());
        segments.removeIf(other -> other.id().equals(segment.id()));
        segments.add(segment);
        if (segment.complete()) {
            final long from = query.from().toEpochMilli();
            final List<Segment> superseded = segments.stream()
                    .filter(other -> other != segment && (query.bucket() == Bucket.NONE
                                                          || !other.complete()
                                                          || other.toMs() <= from))
                    .toList();
            superseded.forEach(other -> remove(segments, other));
        }
        writeIndex();
    }

    private void remove(final List<Segment> segments, final Segment segment) {
        remove(folder, segments, segment);
    }

    private void remove(final String in, final List<Segment> segments, final Segment segment) {
        segments.remove(segment);
        for (int chunk = 0; chunk * CHUNK_PAGES < Math.max(1, segment.pages()); chunk++) {
            final WorkspacePath path = chunkPath(in, segment, chunk);
            try {
                if (workspace.find(path).isPresent()) {
                    workspace.delete(path);
                }
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> "Unable to delete " + path, e);
            }
        }
    }

    private void writeIndex() {
        if (!keeping) {
            return;
        }
        try {
            workspace.writeKeptPage(indexPath(), JsonUtil.writeValueAsString(index, false));
        } catch (final WorkspaceException e) {
            stopKeeping(e);
        }
    }

    private void stopKeeping(final RuntimeException e) {
        LOGGER.debug(() -> "Pages not kept: " + e.getMessage(), e);
        if (keeping) {
            notes.add("The pages read couldn't all be kept in the workspace (" + NullSafe.string(e.getMessage())
                      + "): a re-run reads again what wasn't kept.");
        }
        keeping = false;
    }

    // ------------------------------------------------------------------------------------------------
    // The cap on the pages kept in the chat

    // Past the cap, drops the segments kept longest ago (in any screen's folder of the chat) until the pages kept fit,
    // the segment being written (by its id) last: if it alone passes the cap, no more of its pages are kept.
    private void keepUnderCap(final String writing) {
        if (!keeping) {
            return;
        }
        final Map<String, Long> sizes = new LinkedHashMap<>();
        long total = 0;
        try {
            for (final ChatWorkspace.Entry entry : workspace.list(root)) {
                final String dir = pagesFolder(entry.path().path());
                if (dir != null) {
                    sizes.merge(dir, entry.sizeBytes(), Long::sum);
                    total += entry.sizeBytes();
                }
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to list the pages kept in " + root, e);
            return;
        }
        if (total <= maxKeptBytes) {
            return;
        }
        // Every segment kept, the longest ago first.
        final List<Kept> kept = new ArrayList<>();
        for (final String dir : pagesFolders(sizes.keySet())) {
            final Map<String, List<Segment>> its = dir.equals(folder)
                    ? index
                    : readIndex(WorkspacePath.parse(dir + INDEX_FILE));
            its.forEach((key, segments) -> segments.forEach(segment -> kept.add(new Kept(dir, its, key,
                    segment))));
        }
        kept.sort(Comparator.comparingInt((Kept one) -> ownNow(one.segment(), writing)
                ? 1
                : 0).thenComparingLong(one -> one.segment().keptMs()));
        final List<String> dropped = new ArrayList<>();
        for (final Kept one : kept) {
            if (total <= maxKeptBytes) {
                break;
            }
            if (ownNow(one.segment(), writing)) {
                notes.add("The pages this screen read pass the chat's cap on pages kept for a re-screen ("
                          + bytes(maxKeptBytes) + ", " + CAP_PROPERTY + ") on their own: the rest weren't kept, so "
                          + "a re-screen reads them again.");
                keeping = false;
                break;
            }
            final long size = segmentSize(one.dir(), one.segment());
            remove(one.dir(), one.index().get(one.key()), one.segment());
            if (one.index().get(one.key()).isEmpty()) {
                one.index().remove(one.key());
            }
            if (one.index() != index) {
                writeIndex(one.dir(), one.index());
            }
            total -= size;
            dropped.add(days(one.segment()) + (one.dir().equals(folder)
                    ? ""
                    : " (" + one.dir() + ")"));
        }
        if (!dropped.isEmpty()) {
            writeIndex();
            notes.add("The pages kept for a re-screen passed the chat's cap (" + bytes(maxKeptBytes) + ", "
                      + CAP_PROPERTY + "), so the oldest kept were dropped: " + String.join("; ", dropped)
                      + ". A re-screen fetches those days again.");
        }
    }

    // A segment this screen is reading or writing: dropped never, while it runs.
    private boolean ownNow(final Segment segment, final String writing) {
        return segment.id().equals(writing) || inUse.contains(segment.id());
    }

    // The pages folder a path is in (a `pages/` folder's own index or segments), or null.
    private String pagesFolder(final String path) {
        final int at = path.indexOf("/" + PAGES_DIR + "/");
        return at < 0 || !path.startsWith(root.path())
                ? null
                : path.substring(0, at + PAGES_DIR.length() + 2);
    }

    // The folders, this screen's first where it has any.
    private List<String> pagesFolders(final Collection<String> found) {
        final List<String> out = new ArrayList<>(found);
        out.remove(folder);
        out.addFirst(folder);
        return out;
    }

    private long segmentSize(final String dir, final Segment segment) {
        final String prefix = dir + segment.id() + "/";
        try {
            return workspace.list(WorkspacePath.parse(prefix)).stream()
                    .filter(entry -> entry.path().path().startsWith(prefix))
                    .mapToLong(ChatWorkspace.Entry::sizeBytes)
                    .sum();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to list " + prefix, e);
            return 0;
        }
    }

    private void writeIndex(final String dir, final Map<String, List<Segment>> its) {
        try {
            workspace.writeKeptPage(WorkspacePath.parse(dir + INDEX_FILE), JsonUtil.writeValueAsString(its, false));
        } catch (final WorkspaceException e) {
            LOGGER.debug(() -> "Unable to write the index in " + dir, e);
        }
    }

    // A segment's days, in the call's zone.
    private String days(final Segment segment) {
        final LocalDate first = Instant.ofEpochMilli(segment.fromMs()).atZone(context.zone()).toLocalDate();
        final LocalDate last = Instant.ofEpochMilli(segment.toMs() - 1).atZone(context.zone()).toLocalDate();
        return first.equals(last)
                ? first.toString()
                : first + " to " + last;
    }

    private static String bytes(final long count) {
        return ModelStringUtil.formatIECByteSizeString(count);
    }

    // A page as a line of a chunk file: its columns once, then each row's values in order.
    static String line(final Page page, final Map<String, Object> after) {
        final List<String> columns = new ArrayList<>();
        page.rows().forEach(row -> row.keySet().forEach(column -> {
            if (!columns.contains(column)) {
                columns.add(column);
            }
        }));
        final List<List<String>> rows = new ArrayList<>();
        for (final Map<String, String> row : page.rows()) {
            final List<String> values = new ArrayList<>();
            columns.forEach(column -> values.add(row.get(column)));
            rows.add(values);
        }
        return JsonUtil.writeValueAsString(new PageLine(columns, rows, after), false);
    }

    // A chunk file's line read back as a page's rows.
    static List<Map<String, String>> rows(final String line) {
        final PageLine page = JsonUtil.readValue(line, PageLine.class);
        final List<Map<String, String>> rows = new ArrayList<>();
        for (final List<String> values : page.rows()) {
            final Map<String, String> row = new LinkedHashMap<>();
            for (int i = 0; i < page.columns().size() && i < values.size(); i++) {
                if (values.get(i) != null) {
                    row.put(page.columns().get(i), values.get(i));
                }
            }
            rows.add(row);
        }
        return rows;
    }


    // --------------------------------------------------------------------------------


    /// One aggregate's rows a person at a time, from its sources (segments) merged by person.
    final class Cursor {

        private final String name;
        private final List<RowSource> sources;

        private Cursor(final String name, final List<RowSource> sources) {
            this.name = name;
            this.sources = sources;
        }

        /// @return The aggregate's name.
        String name() {
            return name;
        }

        /// @return The next person to be read, or null when every row has been read.
        String peek() {
            String next = null;
            for (final RowSource source : sources) {
                final String person = source.peekPerson();
                if (person != null && (next == null || AggregateRunner.KEY_ORDER.compare(person, next) < 0)) {
                    next = person;
                }
            }
            return next;
        }

        /// Takes a person's rows, as one person's aggregate gives them: the person's column taken out and the other
        /// group columns moved down (`g1` becomes `g0`), as [PopulationScreen#byPerson] does.
        ///
        /// @param person The person: the next ([#peek]), or one before it (no rows).
        /// @return Their rows, from every source.
        List<Map<String, String>> take(final String person) {
            final List<Map<String, String>> rows = new ArrayList<>();
            for (final RowSource source : sources) {
                rows.addAll(source.take(person));
            }
            return rows;
        }

        /// @return True if any source was cut short (a runner that isn't paged reached its row limit).
        boolean cutShort() {
            return sources.stream().anyMatch(RowSource::cutShort);
        }

        /// Ends the cursor's fetching: the pages read so far kept (a stop, or an error).
        void close() {
            sources.forEach(RowSource::close);
        }
    }


    // --------------------------------------------------------------------------------


    /// A source's cursors a person at a time: the next person of any of them, with each cursor's rows.
    static final class Merged implements PopulationScreen.People {

        private final Map<String, Cursor> cursors;

        private Merged(final Map<String, Cursor> cursors) {
            this.cursors = new LinkedHashMap<>(cursors);
        }

        /// @return The next person, with each cursor's rows by name (empty for a cursor without them), or empty when
        /// every cursor is read.
        @Override
        public Optional<Person> next() {
            ToolDeadline.checkStop();
            String next = null;
            for (final Cursor cursor : cursors.values()) {
                final String person = cursor.peek();
                if (person != null && (next == null || AggregateRunner.KEY_ORDER.compare(person, next) < 0)) {
                    next = person;
                }
            }
            if (next == null) {
                return Optional.empty();
            }
            final Map<String, List<Map<String, String>>> rows = new LinkedHashMap<>();
            for (final Map.Entry<String, Cursor> cursor : cursors.entrySet()) {
                rows.put(cursor.getKey(), cursor.getValue().take(next));
            }
            return Optional.of(new Person(next, rows));
        }

        /// @param name A cursor's name.
        /// @return True if it was cut short.
        @Override
        public boolean cutShort(final String name) {
            final Cursor cursor = cursors.get(name);
            return cursor != null && cursor.cutShort();
        }

        /// Ends every cursor's fetching, the pages read so far kept.
        @Override
        public void close() {
            cursors.values().forEach(Cursor::close);
        }
    }


    // --------------------------------------------------------------------------------


    /// A person's rows in each of a source's aggregates.
    ///
    /// @param person The person.
    /// @param rows   Each aggregate's rows by name, as one person's aggregate gives them.
    record Person(String person, Map<String, List<Map<String, String>>> rows) {

    }


    // --------------------------------------------------------------------------------


    // Rows in person order, a page held at a time.
    private abstract static class RowSource {

        private final Predicate<Map<String, String>> filter;
        private Iterator<Map<String, String>> page = List.<Map<String, String>>of().iterator();
        private Map<String, String> head;
        private boolean ended;

        RowSource(final Predicate<Map<String, String>> filter) {
            this.filter = filter;
        }

        // The next page's rows, or null at the end.
        abstract List<Map<String, String>> nextPage();

        boolean cutShort() {
            return false;
        }

        void close() {
            // Nothing held open by default.
        }

        private Map<String, String> head() {
            while (head == null && !ended) {
                if (page.hasNext()) {
                    final Map<String, String> row = page.next();
                    if (!NullSafe.isBlankString(row.get(AggregateQuery.groupColumn(0))) && filter.test(row)) {
                        head = row;
                    }
                } else {
                    final List<Map<String, String>> rows = nextPage();
                    if (rows == null) {
                        ended = true;
                    } else {
                        page = rows.iterator();
                    }
                }
            }
            return head;
        }

        String peekPerson() {
            final Map<String, String> row = head();
            return row == null
                    ? null
                    : NullSafe.trim(row.get(AggregateQuery.groupColumn(0)));
        }

        List<Map<String, String>> take(final String person) {
            final List<Map<String, String>> rows = new ArrayList<>();
            while (person.equals(peekPerson())) {
                rows.add(PopulationScreen.withoutPerson(head));
                head = null;
            }
            return rows;
        }
    }


    // --------------------------------------------------------------------------------


    // A complete segment's pages, read back from its chunk files.
    private final class KeptSource extends RowSource {

        private final Segment segment;
        private int nextPage;
        private int chunk = -1;
        private BufferedReader reader;

        private KeptSource(final Segment segment, final Predicate<Map<String, String>> filter) {
            super(filter);
            this.segment = segment;
        }

        @Override
        List<Map<String, String>> nextPage() {
            while (nextPage < segment.pages()) {
                ToolDeadline.checkStop();
                final int wanted = nextPage / CHUNK_PAGES;
                try {
                    if (wanted != chunk) {
                        close();
                        chunk = wanted;
                        reader = Files.newBufferedReader(workspace.localFile(chunkPath(segment, chunk)),
                                StandardCharsets.UTF_8);
                    }
                    final String line = reader.readLine();
                    nextPage++;
                    if (line == null) {
                        // A chunk shorter than its index says: what it holds is used.
                        nextPage = (chunk + 1) * CHUNK_PAGES;
                        continue;
                    }
                    pagesHeld++;
                    return rows(line);
                } catch (final IOException | RuntimeException e) {
                    throw new WorkspaceException("The pages kept in " + folder + " couldn't be read (" + e.getMessage()
                                                 + "): delete the folder to screen afresh.");
                }
            }
            close();
            return null;
        }

        @Override
        void close() {
            if (reader != null) {
                try {
                    reader.close();
                } catch (final IOException e) {
                    LOGGER.debug(() -> "Unable to close a chunk", e);
                }
                reader = null;
            }
        }
    }


    // --------------------------------------------------------------------------------


    // A segment being read: the pages it already kept (a pass stopped part way) read back, then fetched from the key
    // after the last of them, each kept as it comes; its chunk written each CHUNK_PAGES pages and when it is closed.
    private final class FreshSource extends RowSource {

        private final AggregateQuery query;
        private final AggregateQuery whole;
        private final String key;
        private Segment segment;
        private final KeptSource kept;
        private Map<String, Object> after;
        private boolean fetchedAll;
        private boolean cutShort;
        private Path pending;
        private BufferedWriter writer;
        private int pendingPages;

        private FreshSource(final AggregateQuery query,
                            final String key,
                            final Segment segment,
                            final Predicate<Map<String, String>> filter) {
            super(filter);
            this.whole = query;
            this.query = query.between(Instant.ofEpochMilli(segment.fromMs()), Instant.ofEpochMilli(segment.toMs()));
            this.key = key;
            this.segment = segment;
            this.kept = segment.pages() > 0
                    ? new KeptSource(segment, row -> true)
                    : null;
            this.after = segment.after();
        }

        @Override
        List<Map<String, String>> nextPage() {
            if (kept != null) {
                final List<Map<String, String>> rows = kept.nextPage();
                if (rows != null) {
                    return rows;
                }
            }
            if (fetchedAll) {
                return null;
            }
            if (segment.pages() > 0 && after == null) {
                // Resumed at its end but not marked complete: the last page kept had no key after it.
                fetchedAll = true;
                finish();
                return null;
            }
            ToolDeadline.checkStop();
            final Page page = runner.page(query, after, pageSize, context);
            queries += page.queries();
            pagesRead++;
            if (text == null) {
                text = page.text();
            }
            notes.addAll(page.notes().stream().filter(note -> !notes.contains(note)).toList());
            cutShort |= page.cutShort();
            after = page.after();
            keepPage(page);
            if (after == null || page.rows().isEmpty()) {
                fetchedAll = true;
                finish();
            }
            return page.rows();
        }

        @Override
        boolean cutShort() {
            return cutShort;
        }

        // Adds a page to the chunk being written; a full chunk is written to the workspace with the index.
        private void keepPage(final Page page) {
            if (!keeping || cutShort) {
                return;
            }
            try {
                if (writer == null) {
                    pending = workspace.tempFile();
                    writer = Files.newBufferedWriter(pending, StandardCharsets.UTF_8);
                    // A chunk part written before a stop: its pages first, so the chunk is whole again.
                    final int chunkStart = (segment.pages() / CHUNK_PAGES) * CHUNK_PAGES;
                    if (chunkStart < segment.pages()) {
                        try (final BufferedReader reader = Files.newBufferedReader(workspace.localFile(
                                chunkPath(segment, segment.pages() / CHUNK_PAGES)), StandardCharsets.UTF_8)) {
                            String line;
                            while ((line = reader.readLine()) != null) {
                                writer.write(line);
                                writer.newLine();
                            }
                        }
                    }
                }
                writer.write(line(page, page.after()));
                writer.newLine();
                pendingPages++;
                segment = segment.withPage(page.after());
                if (segment.pages() % CHUNK_PAGES == 0) {
                    flush(false);
                }
            } catch (final IOException e) {
                stopKeeping(new UncheckedIOException(e));
            } catch (final WorkspaceException e) {
                stopKeeping(e);
            }
        }

        // Writes the chunk being written, and the index with the segment's pages and key.
        private void flush(final boolean complete) {
            if (!keeping) {
                return;
            }
            try {
                if (writer != null) {
                    writer.close();
                    writer = null;
                    if (pendingPages > 0) {
                        workspace.writeKeptPage(chunkPath(segment, (segment.pages() - 1) / CHUNK_PAGES), pending);
                    }
                    Files.deleteIfExists(pending);
                    pending = null;
                    pendingPages = 0;
                }
                if (complete) {
                    segment = segment.completed();
                }
                keep(key, segment, whole);
                keepUnderCap(segment.id());
            } catch (final IOException e) {
                stopKeeping(new UncheckedIOException(e));
            } catch (final WorkspaceException e) {
                stopKeeping(e);
            }
        }

        private void finish() {
            if (!cutShort) {
                flush(true);
            }
        }

        @Override
        void close() {
            if (kept != null) {
                kept.close();
            }
            if (!fetchedAll && segment.pages() > 0) {
                flush(false);
            }
        }
    }


    // --------------------------------------------------------------------------------


    /// A range of an aggregate's days read in one pass, kept.
    ///
    /// @param id       Its folder's name.
    /// @param fromMs   Its range's start, in milliseconds since the epoch.
    /// @param toMs     Its range's end, likewise.
    /// @param pages    The pages kept.
    /// @param after    The key after the last page kept, or null (none kept, or the last page had none after it).
    /// @param complete True once it was read to its end.
    /// @param keptMs   When a page of it was last kept, in milliseconds since the epoch (0 for an index kept before
    ///                 the cap): the segments kept longest ago are dropped first past the cap.
    record Segment(@JsonProperty("id") String id,
                   @JsonProperty("fromMs") long fromMs,
                   @JsonProperty("toMs") long toMs,
                   @JsonProperty("pages") int pages,
                   @JsonProperty("after") Map<String, Object> after,
                   @JsonProperty("complete") boolean complete,
                   @JsonProperty("keptMs") long keptMs) {

        /// Copies the key.
        @JsonCreator
        Segment {
            after = after == null
                    ? null
                    : new LinkedHashMap<>(after);
        }

        static Segment fresh(final long fromMs, final long toMs) {
            return new Segment(UUID.randomUUID().toString(), fromMs, toMs, 0, null, false, System.currentTimeMillis());
        }

        Segment withPage(final Map<String, Object> next) {
            return new Segment(id, fromMs, toMs, pages + 1, next, complete, System.currentTimeMillis());
        }

        Segment completed() {
            return new Segment(id, fromMs, toMs, pages, null, true, System.currentTimeMillis());
        }
    }


    // --------------------------------------------------------------------------------


    // A chunk file's line: a page's columns, its rows' values and the key after it.
    private record PageLine(@JsonProperty("columns") List<String> columns,
                            @JsonProperty("rows") List<List<String>> rows,
                            @JsonProperty("after") Map<String, Object> after) {

        @JsonCreator
        PageLine {
            columns = NullSafe.list(columns);
            rows = NullSafe.list(rows);
        }
    }


    // --------------------------------------------------------------------------------


    // A held segment and the part of its range used.
    private record Held(Segment segment, long fromMs, long toMs) {

    }


    // --------------------------------------------------------------------------------


    // How a query is read: its key, the held segments and the segment to fetch (null for none).
    private record Plan(String key, List<Held> held, Segment fresh) {

    }


    // --------------------------------------------------------------------------------


    // A segment kept in a screen's pages folder, with the index it is in and its key there.
    private record Kept(String dir, Map<String, List<Segment>> index, String key, Segment segment) {

    }
}
