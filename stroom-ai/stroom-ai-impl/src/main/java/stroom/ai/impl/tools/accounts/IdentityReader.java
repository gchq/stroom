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

package stroom.ai.impl.tools.accounts;

import stroom.ai.api.ElasticDocumentPages;
import stroom.ai.api.ElasticDocumentPages.Hit;
import stroom.ai.api.ElasticDocumentPages.Match;
import stroom.ai.api.ElasticDocumentPages.Page;
import stroom.ai.api.ElasticDocumentPages.PageRequest;
import stroom.ai.api.ElasticDocumentPages.Range;
import stroom.ai.api.ElasticDocumentPages.Sort;
import stroom.ai.api.ElasticEsql;
import stroom.ai.impl.tools.accounts.Identity.Row;
import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.tools.instructions.IdentityIndexes.Candidate;
import stroom.ai.impl.tools.instructions.IdentityLine;
import stroom.docref.DocRef;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.util.shared.NullSafe;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/// Reads an identity source ([IdentityLine]) as the user (decided by the user 2026-11-27):
///
/// - an Elastic Index whose accounts are in a nested field, or whose people are in an array (a periodic dump), by
///   its documents ([ElasticDocumentPages]: a nested query, which ES|QL can't make);
/// - a flat Elastic Index (one document an account, with its person id) by ES|QL;
/// - a Lucene index (flat) by Stroom's own search.
///
/// For a person, it reads the rows holding their accounts and then every row of the people found (a document a
/// person holds them all already); for a population, every row, at most [#MAX_ROWS]. A periodic dump is read as of
/// the latest at or before the period's end, with the [#MAX_DUMPS] latest before it for when people and accounts
/// first and last appeared.
public final class IdentityReader {

    /// The most rows read.
    public static final int MAX_ROWS = 100_000;
    /// The most dumps read (the latest at or before the period's end, and those before it).
    public static final int MAX_DUMPS = 31;
    /// The most people looked up by their accounts.
    static final int MAX_PEOPLE = 200;
    /// The documents read a page.
    static final int PAGE = 500;
    private static final Pattern DIGITS = Pattern.compile("^-?\\d+$");

    private final ElasticDocumentPages documents;
    private final ElasticEsql esql;
    private final LuceneSearch lucene;

    /// @param documents Reads an Elastic Index's documents.
    /// @param esql      Runs ES|QL on an Elastic Index.
    /// @param lucene    Searches a Lucene index through Stroom.
    public IdentityReader(final ElasticDocumentPages documents, final ElasticEsql esql, final LuceneSearch lucene) {
        this.documents = documents;
        this.esql = esql;
        this.lucene = lucene;
    }

    /// Reads the identity source for some accounts, or for everyone.
    ///
    /// @param line      The line.
    /// @param index     Its index, resolved.
    /// @param accounts  The accounts whose people to read (their logon ids), or null for everyone.
    /// @param before    The period's end: a dump at or after it isn't read; null for none.
    /// @param timeLimit How long each query may take.
    /// @param stopped   True once the call is stopped.
    /// @return What it says.
    /// @throws RuntimeException If it can't be read (the caller says so, and goes on without it).
    public Identity read(final IdentityLine line,
                         final Candidate index,
                         final Collection<String> accounts,
                         final Instant before,
                         final Duration timeLimit,
                         final BooleanSupplier stopped) {
        final List<String> notes = new ArrayList<>();
        final List<Row> rows;
        final DocRef doc = index.docRef();
        if (IdentityLine.LUCENE.equals(index.type())) {
            rows = flat(line, accounts, before, notes, (expression, max) -> luceneRows(line, doc, expression, max));
        } else if (nestedRead(line, documents.nestedFields(doc))) {
            rows = documentRows(line, doc, accounts, before, timeLimit, stopped, notes);
        } else {
            rows = flatEsql(line, doc, accounts, before, timeLimit, stopped, notes);
        }
        return Identity.of(line, IdentityLine.reference(index.type(), index.name(), index.uuid()), rows, notes);
    }

    /// @param line   The line.
    /// @param nested The index's nested fields.
    /// @return True if it is read by its documents: its people in an array, or its accounts in a nested field.
    static boolean nestedRead(final IdentityLine line, final Set<String> nested) {
        if (line.peopleArray() != null) {
            return true;
        }
        final String accounts = line.path(line.accountsField());
        return NullSafe.set(nested).stream().anyMatch(path -> accounts.startsWith(path + "."));
    }

    /// @param accounts Accounts.
    /// @return The forms an index may hold each in: as given, lower case, and without its domain; each once.
    static List<String> forms(final Collection<String> accounts) {
        final Set<String> out = new LinkedHashSet<>();
        for (final String account : NullSafe.collection(accounts)) {
            if (NullSafe.isBlankString(account)) {
                continue;
            }
            for (final String form : List.of(account.strip(), account.strip().toLowerCase(Locale.ROOT),
                    AccountRules.bareOf(account), AccountRules.bareOf(account).toLowerCase(Locale.ROOT))) {
                if (!form.isEmpty()) {
                    out.add(form);
                }
            }
        }
        return List.copyOf(out);
    }

    // ------------------------------------------------------------------------------------------------
    // An Elastic Index's documents

    private List<Row> documentRows(final IdentityLine line,
                                   final DocRef doc,
                                   final Collection<String> accounts,
                                   final Instant before,
                                   final Duration timeLimit,
                                   final BooleanSupplier stopped,
                                   final List<String> notes) {
        final List<String> fields = new ArrayList<>(line.paths());
        final List<Row> rows = new ArrayList<>();
        if (line.dumps()) {
            // Every dump holds everyone: the latest at or before the end, and those before it, newest first.
            final Page page = documents.page(PageRequest.builder()
                    .index(doc)
                    .range(new Range(line.timeField(), null, before))
                    .fields(fields)
                    .sort(List.of(new Sort(line.timeField(), true)))
                    .size(MAX_DUMPS + 1)
                    .timeLimit(timeLimit)
                    .stopped(stopped)
                    .build());
            final List<Hit> hits = page.hits();
            if (hits.size() > MAX_DUMPS) {
                notes.add("Only the " + MAX_DUMPS + " latest dumps were read: when a person or an account first "
                          + "appeared is within them.");
            }
            for (final Hit hit : hits.subList(0, Math.min(MAX_DUMPS, hits.size()))) {
                rows.addAll(rows(line, hit.source()));
            }
            return accounts == null
                    ? capped(rows, notes)
                    : holding(rows, accounts);
        }
        final List<Match> matches = accounts == null
                ? List.of()
                : List.of(new Match(line.path(line.accountsField()), forms(accounts).stream()
                        .limit(ElasticDocumentPages.MAX_VALUES).toList()));
        if (accounts != null && matches.getFirst().values().isEmpty()) {
            return rows;
        }
        List<Object> after = null;
        do {
            final Page page = documents.page(PageRequest.builder()
                    .index(doc)
                    .matches(matches)
                    .fields(fields)
                    .sort(List.of(new Sort(line.path(line.personField()), false)))
                    .after(after)
                    .size(PAGE)
                    .timeLimit(timeLimit)
                    .stopped(stopped)
                    .build());
            page.hits().forEach(hit -> rows.addAll(rows(line, hit.source())));
            after = page.after();
        } while (after != null && rows.size() < MAX_ROWS);
        return capped(rows, notes);
    }

    /// The rows of one document: a person's (their accounts in a field, a nested field or an array of objects), or a
    /// dump's (each person in its people array).
    ///
    /// @param line   The line.
    /// @param source The document's source.
    /// @return Its rows.
    static List<Row> rows(final IdentityLine line, final Map<String, Object> source) {
        final Instant time = line.timeField() == null
                ? null
                : time(first(values(source, line.timeField())));
        final List<Row> out = new ArrayList<>();
        if (line.peopleArray() == null) {
            out.addAll(personRows(source, line.personField(), line.accountsField(), line.privilegedField(),
                    time));
        } else {
            for (final Map<String, Object> person : objects(source, line.peopleArray())) {
                out.addAll(personRows(person, line.relative(line.personField()), line.relative(line.accountsField()),
                        line.relative(line.privilegedField()), time));
            }
        }
        return out;
    }

    // A person's rows: an account each, its privileged value from its own object where the accounts are objects.
    private static List<Row> personRows(final Map<String, Object> root,
                                        final String personPath,
                                        final String accountsPath,
                                        final String privilegedPath,
                                        final Instant time) {
        final String person = first(values(root, personPath));
        if (person == null) {
            return List.of();
        }
        final Object personPrivileged = privilegedPath == null
                ? null
                : first(values(root, privilegedPath));
        final List<Row> out = new ArrayList<>();
        final int dot = accountsPath.lastIndexOf('.');
        final String parent = dot < 0
                ? null
                : accountsPath.substring(0, dot);
        if (parent == null) {
            for (final String account : Identity.texts(values(root, accountsPath))) {
                out.add(new Row(person, account, personPrivileged, time));
            }
            return out;
        }
        final String leaf = accountsPath.substring(dot + 1);
        final String own = privilegedPath != null && privilegedPath.startsWith(parent + ".")
                ? privilegedPath.substring(parent.length() + 1)
                : null;
        for (final Map<String, Object> object : objects(root, parent)) {
            final Object privileged = own == null
                    ? personPrivileged
                    : first(values(object, own));
            for (final String account : Identity.texts(values(object, leaf))) {
                out.add(new Row(person, account, privileged, time));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------
    // A flat index: ES|QL or Stroom's search

    private List<Row> flatEsql(final IdentityLine line,
                               final DocRef doc,
                               final Collection<String> accounts,
                               final Instant before,
                               final Duration timeLimit,
                               final BooleanSupplier stopped,
                               final List<String> notes) {
        return flat(line, accounts, before, notes, (where, max) -> {
            final List<String> keep = line.paths();
            final StringBuilder pipeline = new StringBuilder();
            NullSafe.consume(where.esql(), clause -> pipeline.append("| WHERE ").append(clause).append(' '));
            if (line.timeField() != null && before != null) {
                pipeline.append("| WHERE ").append(esqlField(line.timeField())).append(" < TO_DATETIME(\"")
                        .append(before).append("\") ");
            }
            pipeline.append("| KEEP ").append(String.join(", ", keep.stream().map(IdentityReader::esqlField).toList()))
                    .append(" | LIMIT ").append(max);
            final ElasticEsql.Result result = esql.query(ElasticEsql.Request.builder()
                    .index(doc)
                    .pipeline(pipeline.toString())
                    .limit(max)
                    .timeLimit(timeLimit)
                    .stopped(stopped)
                    .build());
            final List<Map<String, Object>> out = new ArrayList<>();
            for (final List<Object> values : result.rows()) {
                final Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 0; i < Math.min(values.size(), result.columns().size()); i++) {
                    row.put(result.columns().get(i).name(), values.get(i));
                }
                out.add(row);
            }
            return new Flat(out, result.truncated());
        });
    }

    private Flat luceneRows(final IdentityLine line,
                            final DocRef doc,
                            final Where where,
                            final int max) {
        final List<Map<String, Object>> out = new ArrayList<>();
        final List<Map<String, String>> found = lucene.search(doc, where.expression(), line.paths(), max);
        found.forEach(row -> out.add(new LinkedHashMap<>(row)));
        return new Flat(out, found.size() >= max);
    }

    // A flat index's rows: for a person, those holding their accounts then every row of the people found; for
    // everyone, every row.
    private static List<Row> flat(final IdentityLine line,
                                  final Collection<String> accounts,
                                  final Instant before,
                                  final List<String> notes,
                                  final FlatQuery query) {
        final String person = line.personField();
        if (accounts == null) {
            final Flat all = query.rows(Where.ALL, ElasticEsql.MAX_ROWS);
            if (all.cutShort()) {
                notes.add("The identity source's rows were cut short at " + ElasticEsql.MAX_ROWS + ".");
            }
            return before(flatRows(line, all.rows()), before);
        }
        final List<String> forms = forms(accounts);
        if (forms.isEmpty()) {
            return List.of();
        }
        final Flat holders = query.rows(Where.of(line.accountsField(), forms), ElasticEsql.MAX_ROWS);
        final Set<String> people = new LinkedHashSet<>();
        for (final Row row : flatRows(line, holders.rows())) {
            if (people.size() < MAX_PEOPLE) {
                people.add(row.person());
            }
        }
        if (people.isEmpty()) {
            return List.of();
        }
        final Flat theirs = query.rows(Where.of(person, List.copyOf(people)), ElasticEsql.MAX_ROWS);
        if (theirs.cutShort()) {
            notes.add("The identity source's rows of " + String.join(", ", people) + " were cut short at "
                      + ElasticEsql.MAX_ROWS + ".");
        }
        return before(flatRows(line, theirs.rows()), before);
    }

    private static List<Row> flatRows(final IdentityLine line, final List<Map<String, Object>> rows) {
        final List<Row> out = new ArrayList<>();
        for (final Map<String, Object> row : rows) {
            final String person = first(row.get(line.personField()));
            if (person == null) {
                continue;
            }
            final Object privileged = line.privilegedField() == null
                    ? null
                    : first(row.get(line.privilegedField()));
            final Instant time = line.timeField() == null
                    ? null
                    : time(first(row.get(line.timeField())));
            for (final String account : Identity.texts(row.get(line.accountsField()))) {
                out.add(new Row(person, account, privileged, time));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------
    // Rows

    // Only the rows before the end, where the line reads dumps and an end is given.
    private static List<Row> before(final List<Row> rows, final Instant before) {
        if (before == null) {
            return rows;
        }
        return rows.stream().filter(row -> row.time() == null || row.time().isBefore(before)).toList();
    }

    // The rows of the people holding any of the accounts (in any dump).
    private static List<Row> holding(final List<Row> rows, final Collection<String> accounts) {
        final Set<String> people = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (final Row row : rows) {
            if (NullSafe.collection(accounts).stream().anyMatch(account -> AccountRules.sameAccount(account,
                    row.account()))) {
                people.add(row.person());
            }
        }
        return rows.stream().filter(row -> people.contains(row.person())).toList();
    }

    private static List<Row> capped(final List<Row> rows, final List<String> notes) {
        if (rows.size() <= MAX_ROWS) {
            return rows;
        }
        notes.add("The identity source's rows were cut short at " + MAX_ROWS + ".");
        return rows.subList(0, MAX_ROWS);
    }

    /// @param node A document, or part of one.
    /// @param path A dotted path, e.g. `Persona.Accounts.Name`.
    /// @return The values at the path (through objects and arrays), each scalar once in order; empty for none.
    static List<Object> values(final Object node, final String path) {
        final List<Object> out = new ArrayList<>();
        if (path == null) {
            return out;
        }
        collect(node, path, out, false);
        return out;
    }

    // The objects at a path (through arrays).
    private static List<Map<String, Object>> objects(final Object node, final String path) {
        final List<Object> found = new ArrayList<>();
        collect(node, path, found, true);
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final Object one : found) {
            if (one instanceof final Map<?, ?> map) {
                final Map<String, Object> object = new LinkedHashMap<>();
                map.forEach((key, value) -> object.put(String.valueOf(key), value));
                out.add(object);
            }
        }
        return out;
    }

    // Collects what is at the path: a key holding the whole rest of the path (a dotted key) or its first part.
    private static void collect(final Object node, final String path, final List<Object> out, final boolean objects) {
        if (node instanceof final Collection<?> list) {
            list.forEach(item -> collect(item, path, out, objects));
            return;
        }
        if (path.isEmpty()) {
            if (objects) {
                out.add(node);
            } else if (node != null && !(node instanceof Map<?, ?>)) {
                out.add(node);
            }
            return;
        }
        if (!(node instanceof final Map<?, ?> map)) {
            return;
        }
        if (map.containsKey(path)) {
            collect(map.get(path), "", out, objects);
            return;
        }
        final int dot = path.indexOf('.');
        if (dot > 0 && map.containsKey(path.substring(0, dot))) {
            collect(map.get(path.substring(0, dot)), path.substring(dot + 1), out, objects);
        }
    }

    private static String first(final Object values) {
        final List<String> texts = Identity.texts(values);
        return texts.isEmpty()
                ? null
                : texts.getFirst();
    }

    /// @param value A time as held: milliseconds since the epoch, or an ISO 8601 date and time.
    /// @return It, or null if it isn't one.
    static Instant time(final Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof final Number number) {
            return Instant.ofEpochMilli(number.longValue());
        }
        final String text = String.valueOf(value).strip();
        if (DIGITS.matcher(text).matches()) {
            return Instant.ofEpochMilli(Long.parseLong(text));
        }
        try {
            return Instant.parse(text);
        } catch (final DateTimeParseException e) {
            try {
                return OffsetDateTime.parse(text).toInstant();
            } catch (final DateTimeParseException e2) {
                return null;
            }
        }
    }

    // A field as ES|QL names it, in backticks.
    private static String esqlField(final String name) {
        return "`" + name.replace("`", "``") + "`";
    }

    private static String quoted(final String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }


    // --------------------------------------------------------------------------------


    /// Searches a Lucene index through Stroom, as the user.
    @FunctionalInterface
    public interface LuceneSearch {

        /// @param index      The index.
        /// @param expression What the documents must match, or null for every one.
        /// @param fields     The fields to give.
        /// @param max        The most rows.
        /// @return The rows, each by field.
        List<Map<String, String>> search(DocRef index, ExpressionOperator expression, List<String> fields, int max);
    }


    // --------------------------------------------------------------------------------


    // Reads a flat index's rows for a condition.
    @FunctionalInterface
    private interface FlatQuery {

        Flat rows(Where where, int max);
    }


    // --------------------------------------------------------------------------------


    // A flat index's rows as read, and whether they were cut short.
    private record Flat(List<Map<String, Object>> rows, boolean cutShort) {

    }


    // --------------------------------------------------------------------------------


    // A field holding any of some values (whatever the case), or every row.
    private record Where(String field, List<String> values) {

        static final Where ALL = new Where(null, List.of());

        static Where of(final String field, final List<String> values) {
            return new Where(field, values);
        }

        // As an ES|QL condition, or null for every row.
        String esql() {
            if (field == null) {
                return null;
            }
            return "TO_LOWER(TO_STRING(" + esqlField(field) + ")) IN (" + String.join(", ", values.stream()
                    .map(value -> quoted(value.toLowerCase(Locale.ROOT)))
                    .distinct()
                    .toList()) + ")";
        }

        // As a Stroom expression, or null for every row.
        ExpressionOperator expression() {
            if (field == null) {
                return null;
            }
            final List<ExpressionItem> terms = new ArrayList<>();
            for (final String value : values) {
                terms.add(ExpressionTerm.builder().field(field).condition(Condition.EQUALS).value(value).build());
            }
            return ExpressionOperator.builder().op(Op.OR).children(terms).build();
        }
    }
}
