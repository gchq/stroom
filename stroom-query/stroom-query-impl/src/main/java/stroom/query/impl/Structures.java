/*
 * Copyright 2023 Crown Copyright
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

package stroom.query.impl;

import stroom.query.api.token.TokenType;
import stroom.query.shared.CompletionItem;
import stroom.query.shared.CompletionSnippet;
import stroom.query.shared.CompletionsRequest;
import stroom.query.shared.InsertType;
import stroom.query.shared.QueryHelpDetail;
import stroom.query.shared.QueryHelpRow;
import stroom.query.shared.QueryHelpType;
import stroom.ui.config.shared.UiConfig;
import stroom.util.collections.TrimmedSortedList;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.resultpage.ResultPageBuilder;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PageRequest;
import stroom.util.string.AceStringMatcher;
import stroom.util.string.AceStringMatcher.AceMatchResult;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

@Singleton
class Structures {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(Structures.class);

    private static final String SECTION_ID = "structure";
    public static final int INITIAL_SCORE = 400;

    private final Provider<UiConfig> uiConfigProvider;
    private final QueryHelpRow root;
    private final List<QueryHelpRow> list = new ArrayList<>();
    private final Map<String, StructureElement> map = new HashMap<>();

    @SuppressWarnings({"checkstyle:LineLength", "checkstyle:RegexpSingleline"})
    @Inject
    Structures(final Provider<UiConfig> uiConfigProvider) {
        this.uiConfigProvider = uiConfigProvider;

        root = QueryHelpRow
                .builder()
                .type(QueryHelpType.TITLE)
                .id(SECTION_ID)
                .hasChildren(true)
                .title("Structure")
                .build();

        // Note 'stroomql' is not a thing in our markdown, but using it in the hope that we create a
        // language definition for prismjs so that it later works. Prism will just treat it as text.
        // Ideally have these in the order they appear in a stroomQL statement
        add(list, name(TokenType.FROM),
                """
                        Select the data source to query, e.g.
                        ```stroomql
                        from my_source
                        ```
                                            
                        If the name of the data source contains whitespace then it must be quoted, e.g.
                        ```stroomql
                        from "my source"
                        ```
                        """,
                "from \"${1:view}\"$0");
        add(list, name(TokenType.SQL),
                """
                        Give the SQL to run against a Data Connection, straight after `from`, e.g.
                        ```stroomql
                        from "Reporting DB"
                        sql \"""
                        select feed, count(*) as total
                        from events
                        where event_time >= :from and event_time < :to
                        group by feed
                        \"""
                        select feed, total
                        ```

                        In triple quotes the SQL is taken as written, so it can hold quotes and backslashes.
                        The columns of the SQL become the fields of the query.

                        `:from` and `:to` take the query's time range, and any other `:name` takes the
                        query parameter of that name. Values are always bound, never pasted into the SQL.
                        """,
                "sql \"\"\"\n${1:select * from my_table}\n\"\"\"\n$0");
        add(list, name(TokenType.JOIN),
                """
                        Join another data source to the rows of the query, straight after `from`, e.g.
                        ```stroomql
                        from "Windows events"
                        left join "HR Users" as hr on UserId = hr.Username
                        select UserId, hr.Department
                        ```

                        The kinds of join are:
                        * `join` or `inner join` - one row per match; rows with no match are dropped.
                        * `left join` or `left outer join` - one row per match; rows with no match are
                          kept, with blank joined fields.
                        * `semi join` or `left semi join` - each row with at least one match, once, with
                          no joined fields.
                        * `anti join` or `left anti join` - each row with no match, with no joined fields.
                        * `right join` or `right outer join` - one row per match; rows of the joined source
                          with no match are given once, with blank fields of the first source.
                        * `full join` or `full outer join` - one row per match; rows of either source
                          with no match are given once, with blank fields of the other.

                        A right or full join gives the joined rows with no match once the first source
                        has been searched, so they come last. It must be the last join line and can't
                        have a time window. As in SQL, `where` is tested on the joined rows, including
                        those with blank first-source fields, so it doesn't narrow the first source's
                        search; use a bracketed query in `from` for that. A warning names any field
                        `where` tests this way that had no value in any row, such as one the data source
                        can search but not give.

                        The joined fields are named `<alias>.<field>`. The alias is the name after `as`,
                        or the data source's name if there is none.

                        The joined source can be a bracketed query, which needs an alias, e.g.
                        ```stroomql
                        left join (
                          from "File events"
                          group by UserId
                          select UserId, count() as Exports
                        ) as ex on UserId = ex.UserId
                        ```

                        Several joins can follow `from`, and a later join's keys can use an earlier
                        join's fields. Keys match as rows are grouped: text with case, and numbers by
                        value, so `5` matches `5.0`, and durations by length, so
                        `1d` matches `24h`. Values of different kinds never match. For text `'5'` and number
                        `5`, cast one side, as in `toLong(x)`. A date never matches a datetime, nor a period a
                        duration. Keys of different kinds are refused where both types are known, and
                        a warning says so where they aren't. Blank text is a value, so matches blank text,
                        but a null never matches.

                        `where` can name joined fields too. Conditions on the first source's fields
                        narrow its search; conditions on the joined fields are applied once rows are
                        joined.

                        The joined source is searched first and held while the first source is searched,
                        up to 1 million rows or 256 MB (set by administrators). Group or filter it to
                        join more. A `join` or `semi join` with at most 1,000 keys, on a field the first
                        source can search, also narrows the first source's search to those keys.

                        Joins can't be used in streaming or table builder analytic rules.
                        """,
                "join \"${1:source}\" as ${2:alias} on ${3:field} = ${2:alias}.${4:field}\n$0");
        add(list, name(TokenType.ON),
                """
                        Give the keys of a join, whose values must be equal for rows to join, e.g.
                        ```stroomql
                        on lowerCase(UserId) = hr.Username and Host = hr.Host
                        ```

                        An event-to-event join can also give a time window, e.g.
                        ```stroomql
                        from "Windows events" as logon
                        join "File events" as export
                          on logon.UserId = export.UserId
                          within 10m after logon.EventTime
                        select logon.UserId, logon.EventTime, export.FileName
                        ```

                        A joined event matches when its time, taken from its data source's time field,
                        is within the window: from the first source's time to 10 minutes after it, or,
                        with `before`, from 10 minutes before it to that time.

                        The first source is searched first and held, up to the join limit, so make it
                        selective. The joined source is then searched only within the first source's
                        times and the window. The rows appear once both are searched. A query with a
                        time window can have only one join line, joining a data source to a data source.
                        """,
                "on ${1:field} = ${2:alias}.${3:field}$0");
        add(list, name(TokenType.TIMEZONE),
                """
                        Set the time zone of the query, after `from` and the join lines and before `where`, e.g.
                        ```stroomql
                        from Events
                        timezone 'Europe/London'
                        where EventTime >= datetime('2024-07-01T09:00')
                        select EventTime, UserId
                        ```
                        The query then means the same to everyone who runs it, whatever their own time zone.
                        Its zone is used for dates and datetimes written with no offset, for adding and
                        rounding by periods, for the parts of a datetime, and for showing datetimes. It holds
                        for the whole query, its joins and its bracketed queries included, so it is written
                        once, and only in the outermost query.

                        The zone is constant text, written exactly in one of three ways: `'UTC'`, an offset
                        such as `'+01:00'`, or a place such as `'Europe/London'`. Any other spelling, as
                        `'GMT'` or `'utc'`, is refused, with what to write. A field or a function can't give
                        it.

                        A parameter can give it, e.g.
                        ```stroomql
                        timezone param('tz')
                        ```
                        A parameter with no value leaves the clause out, and the search says so. The query
                        is then in your time zone, or in that of its rule or report.
                        """,
                "timezone '${1:Europe/London}'\n$0");
        add(list, name(TokenType.WHERE),
                """
                        Use where to construct query criteria, e.g.
                        ```stroomql
                        where feed = "my feed"
                        ```
                                            
                        Add boolean logic with `and`, `or` and `not` to build complex criteria, e.g.
                        ```stroomql
                        where feed = "my feed"
                        or feed = "other feed"
                        ```
                                            
                        Use brackets to group logical sub expressions, e.g.
                        ```stroomql
                        where user = "bob"
                        and (feed = "my feed" or feed = "other feed")
                        ```

                        Keep only the rows that have a match in another data source with `exists`, or
                        those with none with `not exists`, as in SQL, e.g.
                        ```stroomql
                        from People as p
                        where exists (from Teams as t where t.team = p.team and t.on_call = true)
                        ```

                        or compare a field with one field of another data source with `in` or `not in`, e.g.
                        ```stroomql
                        from People
                        where team not in (from Teams select team)
                        ```

                        These are another way of writing `semi join` and `anti join`, and run as them. The
                        bracketed query names the first source's fields by its alias, or by its data
                        source's name if it has none, and can only compare them with `=`. Its other
                        conditions narrow its own search. It can only have `from`, `sql`, `where` and
                        `select`. These forms can only be used at the top level of `where`, joined to the
                        rest by `and`.

                        A null key never matches, so `not in` keeps a row whose field is null, and a null
                        in the other data source doesn't stop any row from being kept. This differs from
                        SQL, where `not in` gives no rows once the other query holds a null.

                        A condition finds exactly the rows for which it is true, in every data source. Text is
                        compared whole, with case and accents, and a `*` is itself, not a wildcard, so
                        `Description = 'fox'` finds only a description that is `fox`, even in a field whose
                        words are indexed. Use `has` to find words, anywhere and in any case, `contains` to find
                        part of the text, and `=~` or `in~` to ignore case, e.g.
                        ```stroomql
                        where Description has 'quick fox'
                        and UserId =~ 'bob'
                        ```

                        A word is a run of letters and digits, so `'login' has 'log'` is false. Words in double
                        quotes are a phrase, as in `Description has '"quick brown fox"'`, and `has_cs` matches case.
                        On a field whose words an index or Elasticsearch splits with an analyser, `has` is the
                        source's own search, so its words are the analyser's, with the analyser's case, and a word
                        that the analyser leaves out, such as `the`, is left out. Options of Elasticsearch's
                        search follow the text in `has()`, as names and values, e.g.
                        ```stroomql
                        where has(Description, 'quick fox', 'fuzziness', 'AUTO')
                        ```

                        These options are `fuzziness`, `fuzzyPrefixLength`, `fuzzyMaxExpansions` and
                        `phraseSlop`. As Stroom can't split words as Elasticsearch or Solr does, `has` of such a
                        field can't be in an `or` or a `not` with a part that the source can't search itself. A field of vectors is searched with `similar()`, which finds the rows nearest
                        in meaning to the text, as in `where similar(Embedding, 'failed login')`.

                        A field with no value is neither equal nor not equal to a value, so it matches neither
                        `UserId = 'bob'` nor `UserId != 'bob'`. Ask for one with `is null` or `is not null`.
                        A value is only compared with one of its own kind: cast text to compare it with a
                        number, as in `toLong(Port) = 80`. A duration is compared with a duration, a day
                        of one being 24 hours, as in `Age > 1d`, and never with a period. A condition that isn't a field compared with a
                        value, such as `lowerCase(UserId) = 'bob'`, is worked out by Stroom for each row that
                        the rest of the conditions find.

                        Compare dates with a date, or with a time relative to now, e.g.
                        ```stroomql
                        where EventTime >= '2024-07-03T09:00:00Z'
                        and EventTime < now() - 1h
                        ```
                        ```stroomql
                        where EventTime >= startOfDay() - P1W
                        and EventTime < startOfDay()
                        ```

                        A date or a time is written as text against a field of dates and times. A date with
                        no time, such as `'2024-07-03'`, is its midnight. A date or time with no offset, such
                        as `'2024-07-03T09:00:00'`, and times such as `startOfDay()` are in the time zone of
                        the query. Times can be moved by a duration, which is whole numbers with the units `w`,
                        `d`, `h`, `m` (minutes), `s`, `ms`, `us` and `ns`, e.g. `now() - 1d2h`, where a day is
                        24 hours, or by a period, which is a step of the calendar, written `P1D`, `P1W`, `P1M`
                        or `P1Y`. Units are case-sensitive. A period follows the calendar, so
                        `startOfDay(today() - P1D)` is midnight yesterday even when the clocks have changed.
                        """,
                "where ${1:field} ${2:=} ${3:value}\n$0");
        add(list, name(TokenType.EVAL),
                """
                        Use eval to apply a function and get a result, e.g.
                        ```stroomql
                        eval my_count = count()
                        ```
                                            
                        Here the result of the `count()` function is being stored in a variable called `my_count`.
                        Functions can be nested and applied to variables, e.g.
                        ```stroomql
                        eval new_name = concat(
                          substring(name, 3, 5),
                          substring(name, 8, 9))
                        ```
                                            
                        Note that all fields in the data source selected using `from` will be available as variables by default.
                                            
                        Multiple `eval` statements can also be used to breakup complex function expressions and make it easier to comment out individual evaluations, e.g.
                        ```stroomql
                        eval name_prefix = substring(name, 3, 5)
                        eval name_suffix = substring(name, 8, 9)
                        eval new_name = concat(
                          name_prefix,
                          name_suffix)
                        ```
                                            
                        Variables can be reused, e.g.
                        ```stroomql
                        eval name_prefix = substring(name, 3, 5)
                        eval new_name = substring(name, 8, 9)
                        eval new_name = concat(
                          name_prefix,
                          new_name)
                        ```
                                            
                        Add boolean logic with `and`, `or` and `not` to build complex criteria, e.g.
                        ```stroomql
                        where feed = "my feed"
                        or feed = "other feed"
                        ```
                                                
                        Use brackets to group logical sub expressions, e.g.
                                                
                        ```stroomql
                        where user = "bob"
                        and (feed = "my feed" or feed = "other feed")
                        ```

                        Dates can be moved, compared and rounded, e.g.
                        ```stroomql
                        eval Expires = EventTime + P1M
                        eval Elapsed = LogoffTime - LogonTime
                        eval Quarter = floor(EventTime, P3M)
                        eval Late = timeOfDay(EventTime) > 18h
                        ```

                        Whole numbers with units are an exact duration, as `90m`, `1h30m` or `1d`: the units
                        are `w`, `d`, `h`, `m` for minutes, `s`, `ms`, `us` and `ns`, in lower case, the largest
                        first, and a day is 24 hours. A period is a step of the calendar, written as `P1D`,
                        `P1W`, `P3M` or `P1Y2M3D`. `EventTime + P1D` is the same local time on the next day,
                        and `EventTime + 24h` or `EventTime + 1d` is exactly 24 hours later. A period
                        has no fixed length, so is never compared with a duration and has no order: write
                        `Elapsed > 1d`, and not `Elapsed > P1D`. A period and a duration don't add, so write
                        `EventTime + P1D + 2h`.

                        A date and time is made from text, as `datetime('2024-07-03T09:00:00Z')`, and a day
                        as `date('2024-07-03')` or `date(2024, 7, 3)`. With no offset they are in the time zone
                        of the query. A day is a date, and becomes its midnight where a date and time is
                        needed, as `toDateTime(date('2024-07-03'))` makes it. A duration and a period can
                        also be made from numbers, as `duration(1, 30)` and `period(0, 1, -3)`.
                        """,
                "eval ${1:variable_name} = ${2:value}\n$0");
        add(list, name(TokenType.EXPAND),
                """
                        Make a row for each value of a list, e.g.
                        ```stroomql
                        from "Logon events"
                        expand Groups
                        group by Groups
                        select Groups, count() as Logons
                        ```

                        This counts the logons of each group: an event of a user in three groups gives three
                        rows. After `expand`, `Groups` is the one value of each row, and the clauses before it
                        still see the whole list. A list can be written as an expression, as `eval` does, e.g.
                        ```stroomql
                        expand Team = parseJson(Doc)['groups']
                        ```

                        Add `with index` to name the position of each value, from 0, e.g.
                        ```stroomql
                        expand Groups with index i
                        ```

                        An empty or null list gives one row with null, so no event is left out of the counts,
                        and a value that isn't a list gives one row of itself, as a list of one would. An event
                        gives at most 1,000 rows by default, counting each copy that a window clause makes, and
                        the search warns where one had more.
                        """,
                "expand ${1:list}\n$0");
        add(list, name(TokenType.WINDOW),
                """
                        Put rows into windows of time, and group them by the window they are in, e.g.
                        ```stroomql
                        from Events
                        window EventTime by P1D
                        group by UserId
                        select windowStart() as Day, UserId, count() as Events
                        ```
                        This gives a row for each user for each day. `windowStart()` and `windowEnd()` give
                        the times of a row's window. A window includes its start and not its end.

                        Add `advance` to make windows that overlap, e.g.
                        ```stroomql
                        window EventTime by 1h advance 10m
                        ```
                        A window of an hour then starts every 10 minutes, and each row is counted in every
                        window that covers it. The size must be a whole number of advances, and a row can
                        be in at most 100 windows.

                        Add `offset` to move where windows start, e.g.
                        ```stroomql
                        window EventTime by P1D offset 6h
                        ```
                        Each day then runs from 06:00 to 06:00. Use a minus sign, as in `offset -2h`, to move
                        the start earlier.

                        A size is a period of one part, `P1D`, `P1W`, `P1M` or `P1Y`, or a duration of hours
                        or less with one unit, such as `1h`, `30m` or `500ms`. Days, weeks, months and years
                        follow the calendar in your time zone, so `P1D` is 23 or 25 hours long when the clocks
                        change, weeks start on Monday and months on the 1st. `24h` is always 24 hours. `P7D`
                        is every seven days counted from 1 January 1970, which is not the same as `P1W`. A
                        year can advance by months and a week by days, but months and years can't advance by
                        weeks, days or less. A duration of days or weeks, `1d` or `1w`, is not taken as a
                        size.

                        Use `lag` and `lead` to compare a window with another one, e.g.
                        ```stroomql
                        from Events
                        window EventTime by P1D
                        eval Change = count() - lag(count(), 1)
                        group by UserId
                        select windowStart() as Day, UserId, count() as Events, Change
                        ```
                        `lag(count(), 1)` is the count of the window one size before for the same user, and
                        `lead(count(), 1)` the one after. A third value, as in `lag(max(Bytes), 1, 0)`, is
                        given when the other window has no value. A user with no events in a window still
                        gets a row for it if a window either side reads it.

                        Rows with no time in the window's field are left out.

                        A rule judges a window only when it has all of its events. A rule that is run on
                        a schedule judges each window once, in the run whose time range holds the end of
                        the window, or the end of the last window it reads with `lead`. It searches back
                        before the start of its time range as far as it needs to for the start of the
                        window and for the windows it reads with `lag`. Give each run a time range that
                        follows on from the last one, such as `startOfDay() - P1D` to `startOfDay()` for a rule
                        run once a day. This needs a time range with a start, on the field of the window.
                        Without one, each run judges every window that has ended.
                        """,
                "window ${1:time_field} by ${2:size}\n$0");
        add(list, name(TokenType.FILTER),
                """
                        Use filter to filter values that have not been indexed during search retrieval.
                        This is used the same way as the `where` clause but applies to data after being retrieved from the index, e.g.
                        ```stroomql
                        filter obscure_field = "some value"
                        ```
                                            
                        Add boolean logic with `and`, `or` and `not` to build complex criteria as supported by the `where` clause.
                        Use brackets to group logical sub expressions as supported by the `where` clause.
                        Values are compared as the `where` clause compares them: exactly, with case, and a field
                        with no value matches neither `=` nor `!=`, so use `is null` to find one. A row whose
                        condition is an error is left out, and the search reports how many were.
                        """,
                "filter ${1:field} ${2:=} ${3:value}\n$0");
        add(list, name(TokenType.SORT, TokenType.BY),
                """
                        Use to sort by columns, e.g.
                        ```stroomql
                        sort by feed
                        ```
                                            
                        You can sort across multiple columns, e.g.
                        ```stroomql
                        sort by feed, name
                        ```
                                            
                        You can change the sort direction, e.g.
                        ```stroomql
                        sort by feed asc
                        ```
                        or
                        ```stroomql
                        sort by feed desc
                        ```

                        Text is sorted by its characters as they are, so `Z` is before `a`, unless you ask to ignore
                        case, e.g.
                        ```stroomql
                        sort by name ignoring case
                        ```

                        Nulls are first when ascending and last when descending, unless you say where they go, e.g.
                        ```stroomql
                        sort by size desc nulls first
                        ```
                        """,
                "sort by ${1:field(s)}$0");
        add(list, name(TokenType.GROUP, TokenType.BY),
                """
                        Use to group by columns, e.g.
                        ```stroomql
                        group by feed
                        ```
                                            
                        You can group across multiple columns, e.g.
                        ```stroomql
                        group by feed, name
                        ```
                                            
                        You can create nested groups, e.g.
                        ```stroomql
                        group by feed
                        group by name
                        ```
                        """,
                "group by ${1:field(s)}$0");
        add(list, name(TokenType.HAVING),
                """
                        Apply a post aggregate filter to data, e.g.
                        ```stroomql
                        having count > 3
                        ```
                        A condition can test a column by name, or an expression, e.g.
                        ```stroomql
                        having count() > 3 and max(Bytes) < 1000
                        ```
                        Two expressions can be compared with `=`, `!=`, `>`, `>=`, `<` or `<=`, e.g.
                        ```stroomql
                        having count() > lag(count(), 1) * 2
                        ```
                        A word on the right is a name: the column of that name, or else the field. Text is
                        written in quotes.
                        A row is kept only if the comparison is true, so a row with nothing to compare
                        with is left out. To keep the first window, give `lag` a value to use, as in
                        `lag(count(), 1, 0)`.

                        A duration is written as it is in `eval`, e.g.
                        ```stroomql
                        having max(Elapsed) > 1h
                        ```
                        """,
                "having ${1:field} ${2:=} ${3:value}\n$0");
        add(list, name(TokenType.LIMIT),
                """
                        Limit the number of results, e.g.
                        ```stroomql
                        limit 10
                        ```
                        """,
                "limit ${1:count}\n$0");
        add(list, name(TokenType.SELECT),
                """
                        Select the columns to display in the table output, e.g.
                        ```stroomql
                        select feed, name
                        ```
                                            
                        You can choose the column names, e.g.
                        ```stroomql
                        select feed as 'my feed column',
                          name as 'my name column'
                        ```
                        """,
                "select ${1:field(s)}$0");
        add(list, name(TokenType.SHOW),
                """
                        Visualise the selected data using a Stroom visualisation, e.g.
                        ```stroomql
                        show LineChart(x = EventTime, y = count)
                        show Doughnut(names = Feed, values = count)
                        ```
                        """,
                "show ${1:visualisation}$0");
    }

    static String name(final TokenType... tokenTypes) {
        Objects.requireNonNull(tokenTypes);
        return Arrays.stream(tokenTypes)
                .map(TokenType::name)
                .map(String::toLowerCase)
                .collect(Collectors.joining(" "));
    }

    private void add(final List<QueryHelpRow> list,
                     final String title,
                     final String detail,
                     final String... snippets) {
        list.add(QueryHelpRow
                .builder()
                .type(QueryHelpType.STRUCTURE)
                .id(SECTION_ID + "." + title)
                .title(title)
                .build());
        map.put(title, new StructureElement(title, detail, snippets));
    }

    public void addRows(final PageRequest pageRequest,
                        final String parentPath,
                        final Predicate<String> predicate,
                        final ResultPageBuilder<QueryHelpRow> resultPageBuilder) {
        if (parentPath.isBlank()) {
            final boolean hasChildren = hasChildren(predicate);
            if (hasChildren ||
                predicate.test(root.getTitle())) {
                resultPageBuilder.add(root.copy().hasChildren(hasChildren).build());
            }
        } else if (parentPath.startsWith(SECTION_ID + ".")) {
            final TrimmedSortedList<QueryHelpRow> trimmedSortedList =
                    new TrimmedSortedList<>(pageRequest, Comparator.comparing(QueryHelpRow::getTitle));
            for (final QueryHelpRow row : list) {
                if (predicate.test(row.getTitle())) {
                    trimmedSortedList.add(row);
                }
            }

            final List<QueryHelpRow> list = trimmedSortedList.getList();
            for (final QueryHelpRow row : list) {
                resultPageBuilder.add(row);
            }
        }
    }

    private boolean hasChildren(final Predicate<String> predicate) {
        for (final QueryHelpRow row : list) {
            if (predicate.test(row.getTitle())) {
                return true;
            }
        }
        return false;
    }

    public void addCompletions(final CompletionsRequest request,
                               final int maxCompletions,
                               final List<CompletionItem> resultList,
                               final Set<String> applicableStructureItems) {
        try {
            // Depending on where your cursor is will govern what structure items are allowed,
            // so first filter out the invalid ones before comparing to the stringMatcher
            final List<QueryHelpRow> fullList = list.stream()
                    .filter(queryHelpRow -> {
                        if (QueryHelpType.STRUCTURE == queryHelpRow.getType()) {
                            return applicableStructureItems.contains(queryHelpRow.getTitle());
                        } else {
                            return true;
                        }
                    })
                    .toList();

            if (fullList.size() > maxCompletions) {
                // We have more than we can show, so we have to pre-filter the completions
                // which is not ideal as Ace does not re-ask for completions if the user relaxes
                // their completion prefix
                final List<AceMatchResult<QueryHelpRow>> matchResults = AceStringMatcher.filterCompletions(
                        fullList,
                        request.getPattern(),
                        INITIAL_SCORE,
                        QueryHelpRow::getTitle);
                matchResults.sort(AceStringMatcher.SCORE_DESC_THEN_NAME_COMPARATOR);

                LOGGER.debug(() -> LogUtil.message("Found {} match results, from {} items, maxCompletions {}",
                        matchResults.size(), fullList.size(), maxCompletions));

                matchResults.stream()
                        .limit(maxCompletions)
                        .map(matchResult -> createCompletionValue(matchResult.item(), matchResult.score()))
                        .forEach(resultList::add);
            } else {
                LOGGER.debug(() -> LogUtil.message("Found {} match results using offset {}, maxCompletions {}",
                        fullList.size(), maxCompletions));
                fullList.stream()
                        .map(row -> createCompletionValue(row, INITIAL_SCORE))
                        .forEach(resultList::add);
            }
        } catch (final Exception e) {
            LOGGER.error("Error adding structure completions: {}", e.getMessage(), e);
        }
    }

    private CompletionSnippet createCompletionValue(final QueryHelpRow row, final int score) {
        final StructureElement structureElement = map.get(row.getTitle());
        final String detail = getDetail(structureElement);
        return new CompletionSnippet(
                row.getTitle(),
                structureElement.snippets[0],
                score,
                "Structure",
                detail);
    }

    private String getDetail(final StructureElement structureElement) {
        final DetailBuilder detail = new DetailBuilder();
        detail.title(structureElement.title);
        detail.description(description -> description.append(structureElement.detail));

        final UiConfig uiConfig = uiConfigProvider.get();
        if (uiConfig.getHelpUrl() != null && uiConfig.getHelpSubPathStroomQueryLanguage() != null) {
            detail.append("For more information see the ");
            detail.appendLink(
                    uiConfig.getHelpUrl() +
                    uiConfig.getHelpSubPathStroomQueryLanguage() +
                    "#" + structureElement.title.toLowerCase().replace(' ', '-'),
                    structureElement.title + " keyword documentation");
            detail.append(".");
        }

        return detail.build();
    }

    public Optional<QueryHelpDetail> fetchDetail(final QueryHelpRow row) {
        if (SECTION_ID.equals(row.getId())) {
            final InsertType insertType = InsertType.NOT_INSERTABLE;
            final String documentation = "A list of the keywords available in the Stroom Query Language.";
            return Optional.of(new QueryHelpDetail(insertType, null, documentation));

        } else if (row.getId().startsWith(SECTION_ID + ".")) {
            final StructureElement structureElement = map.get(row.getTitle());
            if (structureElement == null) {
                return Optional.empty();
            }

            final List<String> snippets = NullSafe.asList(structureElement.snippets);
            final String insertText = snippets.stream().findFirst().orElse(null);
            final InsertType insertType = InsertType.snippet(insertText);
            final String documentation = getDetail(structureElement);
            return Optional.of(new QueryHelpDetail(insertType, insertText, documentation));
        }

        return Optional.empty();
    }


    // --------------------------------------------------------------------------------


    private record StructureElement(String title, String detail, String... snippets) {

    }
}
