# Types and comparisons

**Status:** agreed 2026-11-25, and revised by later decisions, the last of them on 2026-12-30, when dates, datetimes,
durations and periods were designed again from first principles. That design is stated here as decided. None of it is
built, nor is the upgrade of saved content to it: see [Still to build](#still-to-build). The other rules are built, as
of 2026-12-21, other than the rest of Still to build, which was decided on 2026-12-21 and 2026-12-22, and
[sort tables](#sort-tables), which are an issue of their own. [The plan](types-and-comparisons-plan.md) says how the
rules were built, and what was decided while they were.

This record says what types of value there are, how each is written, read, cast, shown and stored, and when two values
are equal, in order or missing. It is for every place in Stroom that has values: StroomQL and its expressions, the
expression trees of dashboards, rules, processor filters, retention rules and receipt rules, every data source, quick
filters and column filters, sorting, grouping and joining, and the checker that brings saved queries to these rules.

The rules follow what is established in other tools, and not what Stroom did before. Where tools differ they lean
towards Kusto and Splunk, which most of Stroom's users come from, and follow SQL (PostgreSQL above all) where that is
safer, as for nulls. [Why](#why) says which rule follows which, and what each differs from.

Every saved document carries the version of the language that it is written in. One with no version, or one that is
imported from an old Stroom, is old. The upgrade is run once for each old document, and never on one that carries the
new version, so what is typed afresh is never rewritten. It rewrites each saved use so that its result stays as it
was. What it can't rewrite exactly is listed for a person, as an error where the query no longer passes its check, and
as a warning where it runs and its result may differ. The few differences that are accepted with no warning are named.
Nothing is left without an outcome, and what no longer reads is refused when it is used: see
[Checker and upgrade](#checker-and-upgrade).

Three words are used in one way throughout:

- **Refused** is for what fails when a query, an expression or a term is compiled or saved, with the reason. Nothing
  is run.
- **An error** is for what fails when it runs. It is a value, for the row, the cell or the group, and the rest of the
  search goes on.
- **Null** is only for a null, which is no value.

The sections:

- **Values:** [Types and literals](#types-and-literals), [Dates and time zones](#dates-and-time-zones),
  [Lists and JSON](#lists-and-json), [Display and formatting](#display-and-formatting)
- **Using values:** [Comparisons and nulls](#comparisons-and-nulls),
  [Functions and operators](#functions-and-operators), [Grammars](#grammars)
- **Places:** [Data sources](#data-sources), [Quick and column filters](#quick-and-column-filters),
  [Sorts, grouping and joins](#sorts-grouping-and-joins)
- **Saved content:** [Checker and upgrade](#checker-and-upgrade)
- **About this record:** [Why](#why), [How Stroom differs today](#how-stroom-differs-today),
  [How this is kept true](#how-this-is-kept-true), [Sources](#sources), [The plan](#the-plan)

Joins, windows, bracketed queries, `show` and `sql` keep the forms that their own designs give them,
`stroom-query/JOINS_DESIGN.md` and `stroom-query/WINDOW_DESIGN.md`, and are here only where they meet a rule of types,
nulls or keys. The layout of the Saved Query Problems screen is in `stroom-query/SAVED_QUERY_PROBLEMS_DESIGN.md`.
Where another document and this record differ, this record holds.

### Not covered

Each is said again in the section that it belongs to. A section's own list, as
[Not covered by data sources](#not-covered-by-data-sources) and
[Not covered by the checker](#not-covered-by-the-checker), also has what is of that section alone, as work that a
source doesn't yet do and that changes no result.

- A type for a time of day, and a type for a datetime that keeps its time zone, which is issue 4999.
- A declared type for a parameter. A parameter is text, and is cast, or read by a `parse…()`.
- `normalise()`, `parseXml()` and `fieldIfExists()`, which don't exist.
- An expression in `sort by` or `group by`, which take names.
- Kusto's verbs, as `extend`, `project`, `summarize` and `take`, pipes, and the names that other tools give functions,
  as `avg`, `iff` and `strcat`. None is StroomQL, and each is refused with a message that names what StroomQL has. The
  spellings that other tools give the functions of time, as `ago()`, `bin()` of a time, `endOfDay()`, `datetime_add()`
  and `DATEADD()`, are refused in the same way, each with a hint: see [Grammars](#messages).
- Sort tables, which are an issue of their own. Their design is not part of this record.
- Sorting again a result that can't be, as one that is held in memory, and sorting more rows than the limit of
  sorted rows. Each says so, and the fixes are for an issue of their own.
- Plan B's time resolutions. A datetime goes into Plan B, and comes back, as milliseconds.
- The new field types in Solr's field editor.
- `is null` on a field of vectors.
- The counts of rows left out, for a store of Stroom's own that tests rows itself. It logs them.
- A term of a dashboard whose literal is lost when a selection is put into it, so that it is read as untyped. It
  is a fault, for an issue of its own.
- A column of a Data Connection whose rows are of more than one type. It is a fault, for an issue of its own.
- The search of a key of an Elasticsearch `flattened` field by the index. A JSON field in a `where` is checked on
  every row that the rest of the `where` leaves.
- The other functions of lists that other tools have: a part of a list, its sort, its values with no repeats, a
  total of one row's values, and the names of an object.
- The part of a millisecond that a flat result, a visualisation and a cell of Excel drop.
- The zone of the preview of a rule's or a report's schedule, which is the zone last saved.
- A shift of a window that is both a day and a time of day, as weeks from Sunday at 06:00. It is written with
  `floor()` and an origin that is a datetime: see [Windows](#windows).
- A cell of a CSV download that starts with `=`, `+`, `-` or `@`, which is written as it is. It is for an issue of
  its own.
- A limit of rows for the result that the Saved Query Problems check keeps.
- A warning in a document's editor that it has a problem, and a check of saved queries that runs on a schedule.
- Expressions that Stroom's own server code builds, as for reprocessing from the data browser, which are still made
  of untyped terms. They are to be made of typed ones.

### Still to build

**The time types are not built.** The whole design of dates, datetimes, durations and periods that this record states,
and the upgrade of saved content to it, are not in the code. The code holds the model that was built before the
design, and all of it is to be brought into line with this record. Among what it still has are literals of dates and
datetimes, periods written `1M` and `1y`, fractions in a duration, the casts `toDate()`, `toDateTime()`,
`toDuration()` and `toPeriod()`, `toEpoch(x, unit)` and `fromEpoch(n, unit)`, `ago()`, the date points `day()` and
the like, and Java patterns. The two items for times, below, say what is to be built, section by
section.

The rest was decided on 2026-12-21 and 2026-12-22, and is not yet in the code. Each is a rule of its section.

- **Types and literals, for times.** A duration literal is whole numbers and units in lower case, the largest unit
  first and each unit once, as `1h30m` and `1d2h`, with `1H`, `1M`, `1y` and `1.5h` refused with what to write. A
  period literal is ISO 8601 in upper case, as `P1D`, `P2W` and `P1Y2M3D`, and a bare token of that shape is never a
  name. There is no literal of a date or a datetime: `date('…')` and `datetime('…'[, zone])` take constant text that
  is checked as a literal is, and `date(y, m, d)`, `duration(h[, m[, s[, ns]]])` and `period(Y, M, D)` make values
  from numbers. A bare `2024-07-01` or `2024-7-1` is refused. Constant text that is compared with a named field or
  column of a date, a datetime, a duration or a period is read as that type, in every clause, and is refused against
  any other expression of those types. There is one reader of ISO 8601 for datetimes, which takes one space for the
  `T`, a second of 60 and a zone in brackets, and for which date-only text, `24:00` and more than 9 digits of a second
  are bad text. Text of a duration is the short form or the ISO time form, and text of a period is ISO only. Bad text
  is refused where it is a constant, is an error for the row from `parse…()`, and is null, and counted, from stored
  data. `parseDatetime(text[, pattern[, reference][, zone]])` gives a datetime and
  `parseDate(text[, pattern[, reference]])` a date, and `parseDuration(text)` and `parsePeriod(text)` take no pattern.
  No cast reads text as one of the four types, makes one of them, or takes one: each is refused with the function to
  write. The tests of type are `isDate()`, `isDatetime()`, `isDuration()` and `isPeriod()`. A datetime and a duration
  can be the declared type of a field, a date only where a source holds a calendar day, and a period never.
- **Dates and time zones.** A duration is exact time, so `1d` is 24 hours wherever it is used, and a period is a step
  of the calendar, so `P1D` is the local day. The two are never compared, added or converted. The context zone is the
  zone that the query text sets, or else the user's preference, or for a rule or a report its own zone, or else UTC.
  Every function that depends on a zone takes one as its last argument, in three forms that are spelled exactly, and a
  zone is refused where it can't apply. A clock reading is made an instant by one rule. `today()` and
  `startOf…([x][, zone])` replace the date points, and there is no `endOf…()`. A date and a duration are refused
  together, a date less a date is a period of days, a date and a datetime are never mixed in arithmetic, and
  `addPeriod()` defines `+` and `-` of a period. A date becomes a datetime in a comparison only, and otherwise by
  `startOfDay()` or `atTime()`. `floor(x, size[, origin][, zone])`, `ceiling()` and `round()` count a duration on the
  timeline and a period on the local calendar, with no smallest size, and `floorClock()` and `ceilingClock()` count
  readings of the local clock. The size, advance and offset of a `window` are each a duration or a period, counted as
  `floor()` counts, and a join's `within` is a duration or a period. The parts of a date are `year()` to
  `nanosecond()`, with `timeOfDay()`, `atTime()`, `sinceEpoch()`, `fromEpoch()`, `daysBetween()`, `periodBetween()`,
  `least()` and `greatest()`. Patterns have named placeholders in braces, with forms and styles, read and write the
  same text, and take a reference for a year that is missing. There is no date term: a date or a time that is typed as
  a value is constant text that is read by its type, or a constant expression. A rule or a report never takes the zone
  of a user. A rule's or a report's query that is run in its editor is in the time zone that the rule or report would
  use. A preference of Local that has no zone of a browser to use is UTC, and a warning is logged.
- **Types and literals, other than times.** A parameter that is alone on one side of a comparison with a field or a
  column is read by the type of that field or column, in every clause. A parameter that is absent is null, and a
  condition whose value is only absent parameters is left out, as is an absent value of `in` and an absent end of
  `between`. A parameter is refused in a tree that has no search. In an Embedded Query pane, `${p}` of a parameter
  with no value and no default is an absent parameter, and not a field. `parseJson()` refuses JSON, and it and
  `jsonValue()` give an error for text that isn't JSON, and null for blank text. A `param()` in a condition item is
  given its value when the search starts, and is not written into its text. Each search reports how many casts of text
  that isn't blank gave null. A source that only gives text declares its fields of no declared type as text. A
  constant of a type that has no literal of its own is read as that type where it is compared alone with a value of
  it: text in quotes against an IP address, in every clause, and a number against a decimal. A NaN or an infinity of a
  source is an error for the cell. An analytic rule or a report with a parameter that has no default is refused when
  it is saved, a client of the API can ask for absent parameters to be refused, and every search reports the
  conditions that it left out. The refusal of a doubled quote and of an unknown escape says what to write.
- **Comparisons and nulls.** A condition is a boolean and never a number, and a value of unknown type that turns out
  not to be a boolean is an error for the row. Ignoring case is one folding everywhere. `between` has one rule for its
  ends. A term with nothing written for its value is refused when it is saved, and blank text in quotes is a value. An
  untyped term of a decimal field is checked exactly. An `and` or an `or` that is decided wins over an error, and so
  does a value of `in` that matches. `is true`, `is not true`, `is false` and `is not false`, `isEmpty()` and
  `isNotEmpty()`, and the term editor's condition *not equal (or no value)*. `<>` for `!=`. A list among the values of
  `in (…)` gives its values. A typed term whose value is of another kind than its field is refused when the search
  starts. A constant network after `=` is its range in every clause. A hint where a datetime field is compared with a
  date, and a source narrows `date(field) = constant` to a range. The tree editor marks untyped terms.
- **Grammars.** Text in `in (…)` can have a comma or a space. `sort by` can be before or after `having`, and `limit`
  before or after `select`. `sort by` is written once. Hidden names of columns are stepped over for a `select` as they
  are for an `eval`. An expression of a `filter` sees the names that `select` gives. A `+` with nothing before it is
  checked as a `-` is. `sort by` can be after `select`, and `order by` is `sort by`. An `eval` takes several names,
  with commas between them. A query with no `select` shows every column where it has no grouping, and is refused where
  it has. Messages of their own for `|`, `;`, `extend`, `project`, `summarize`, `take` and `--`. `starts`, `ends`,
  `with`, `matches`, `regex`, `distinct`, `by` and `on` are names wherever they mean nothing else. The refusal of a
  name of an `eval` in a `where` advises `filter`, and a warning where a `filter` could have been a `where`. A name in
  backticks, which is never a parameter, and a warning in an Embedded Query pane where `${x}` is both a parameter and
  a field. `limit 10 offset 100`, and a warning for a `limit` of two numbers where the query has fewer than two levels
  of grouping. Stroom writes a duration into StroomQL as it is shown, `1h30m` and `1d`.
- **Functions and operators.** What totals take, in every form and for every kind of value, with a value that one
  doesn't take refused or reported and never left out silently. `min()` and `max()` of a column use the order of a
  sort, and are refused for a type that has no order. `inSubnet()` is added. `round()` and `floor()` of NaN are
  errors, and `round(x, 0)` is the whole number. `count(x)` counts the rows where `x` isn't null. The lengths and
  positions of the text functions count code points. `stDev()` and `variance()` are of a sample, `stDevP()` and
  `varianceP()` are of a population, and each is null where it has no values. `case()` in Kusto's form, of conditions.
  `bin()` of a number, and a warning where decimal places are given for a long. Arithmetic of constants that fails is
  refused when the query is compiled. `round()` rounds a half away from zero. Messages for `avg`, `iff`, `strcat` and
  `||`. The search says where `countDistinct()` gave an estimate.
- **Data sources.** Bounds that are exact where a value is finer than its store and rows can't be checked, for an
  untyped term too. In a processor filter and a retention rule, a typed condition on text that is exact in SQL, or
  refused. An error in a row whose fields have many values is reported. A JSON field in a `where`, as a condition
  item that Stroom checks. The check of an exact condition on a field that is not set as having many values, so
  that no row is shown whose value doesn't match. A field keeps the form that it is declared with, where dynamic
  indexing made it one of many values, and a value that doesn't fit is warned of. Solr's `multiValued` is read. The
  query's info says which parts of a `where` were searched exactly, narrowed, or checked on every row. The exact
  parts of a `where` are given to a Data Connection in its SQL, which is the first of these to build. The editor of
  receipt rules warns of a rule that drops data and has a condition that older proxies can't run, and the rule is
  sent to them as one that rejects. The refusal of `has` beside a checked part names `.keyword`. A pattern of `has`
  of which a source's analyser keeps no word is refused alike by Lucene, Elasticsearch and Solr, and is warned of
  where the source can't be asked. A warning for a constant that is finer than its store
  holds. The warning of rows that weren't checked says where a pipeline never gives the field. The message for a
  value that can't be indexed names a type as `typeOf()` does.
- **Quick and column filters.** A bare `=`, `==` and `!=`. The filter of the Saved Query Problems screen is a quick
  filter. A term of a box, or a line of an include or exclude, whose value is only absent parameters is left out,
  and a parameter with a space is put in quotes only in the box. A conditional formatting rule whose conditions are
  all left out matches nothing, and is reported. The editor of a conditional formatting rule takes
  what the column's format reads. `*` and `?` are wildcards in a plain term. A datetime that is typed with equals
  covers the span that was typed, in a box and in a conditional formatting rule, whose `in` and `between` take
  spans too. A note under the box says how the filter was read. The last good result stays
  while a filter isn't finished. `<>` for `!=`. The editor of conditional formatting rules shows which rules apply,
  a rule's `is null` agrees with the box, and a rule that hides rows points to `having`.
- **Lists and JSON.** A list compared with one value means any of its values, in every clause and for every condition,
  with its nulls left out. A condition item of a `where` has a field of many values as its list, and Stroom's check of a
  `where` works each comparison out over the whole list. A parameter for a field of many values is read as the type of
  its values. `sum(a, b)` refuses text and lists. A JSON scalar is cast as the value that it holds, and is compared with
  a value of a known scalar type, and with one whose type is known only when the query runs. JSON against a list is
  refused. A text operator reads
  JSON that is text as its text, and a list of JSON is compared with one value by any of its values. `jsonValue()` gives
  text, and `jsonQuery()` the JSON. `split()`, `joinList()`, which
  joins a list to text, and `makeList()` and `makeSet()`, totals that give a list, of every value and of each value
  once, each with a limit of values and a warning where it is reached. `split()` of an absent parameter leaves
  its condition out, and `split()` trims only where it is asked to. A cast of a list of several values that gives null
  is reported. The nulls of a list are left out by `in` and `not in` too. `isJson()` tests text. A hint where a query
  groups by a list, and the text of the refusals of `doc.user.name` and `length('abc')`.
- **Sorts, grouping and joins.** The second order of periods, by estimated length, is removed. The order of errors
  among themselves follows the direction of the sort. The messages where a result can't be sorted again, and where
  only the first rows were sorted. A warning where a key that is a double is joined with one that is a decimal. The
  sort menu of a column begins with Ignore Case. The columns of a bracketed query have the types of its `select`. A
  key of a join that is JSON or XML is refused. Errors are grouped by their message without its value. Ties keep one
  order across the pages of a result. The refusal of a date joined with a datetime names `date(x)` and
  `startOfDay(x)`, and `kind=` has a message.
- **Display and formatting.** A format never reads a number as a time, nor a time or a boolean as a number, and the
  Number format shows what it can't read as it is. Text with no offset in a Date Time column is read in the format's
  zone. The search warns where a time zone of a format can't be used. A column with no format has the format of its
  type, in a table, in Excel and in a chart. The Number format shows a number's own digits where no decimal places are
  set, rounds a half away from zero, and has separators that don't follow the server. A download is as shown or of
  values, and the cells of Excel are numbers, dates and durations. A flat result has the type of each column. A
  duration of zero is `0s`. A date, a datetime, a duration or a period that is joined to text is refused everywhere,
  with the `format…()` of its type as the hint.
- **Checker and upgrade.** The fixes of a saved column that showed a number as a time, or a time as a number. A saved
  term with no value is listed. An old `between` with equal ends is typed. Saved StroomQL whose meaning has changed is
  found, and is fixed where a rewrite is exact, as `'test*'` to `like 'test%'`, and is otherwise a warning, with rules
  first. The fixes of `contains(`, a Number format with no decimal places, and a text-only field that is compared with
  a number. Every rewrite of a saved date, time, duration, pattern, zone and window, which is the whole of the upgrade
  to the time types: see [Checker and upgrade](#checker-and-upgrade). What each fix replaced is kept, and the fixes of
  start-up are audited. `stroomql --check` reads the database of the old version, of 7.13 or later. Requests of the
  API that are refused, or are in an old form, are logged. The result of the start-up check is kept. On the screen,
  stopped rules and processor filters are first, and a row has its owner, the list can be downloaded and a warning can
  be dismissed. A document has a mark of the rules that it was last saved under. An import is offered its fixes. The
  findings of a rule's or a report's parameter with no default, of a saved filter box that doesn't read, of a table
  builder rule to rebuild, of a typed term of the wrong kind, and of a datetime field compared with a date. A warning
  of the compiler is a finding, with a severity.
- **How this is kept true.** A test that runs every example of the user's guide, and the tables of cases that
  [are missing](#how-this-is-kept-true).


## Ground rules

Each rule is followed by its exceptions, all of them. A section that seems to differ in any other way is wrong.

1. **How a value is written decides its type.** A value in quotes is always text, and a bare word is always a name or
   a keyword. A type is never guessed from what a value looks like, and a value is never put into the text of a query.
   A date and a datetime have no literal: each is made by a function of constant text, as `date('2024-07-01')` and
   `datetime('2024-07-01T09:30Z')`, which is checked when the query is compiled as a literal is. The exceptions:
   - A name after `from`, `join`, `as` and `dictionary`, which is a data source, an alias or a column's name, or a
     dictionary, may be in quotes, as no value can be there. It needs them if it has a space or a symbol.
   - A parameter has no type of its own. `param('x')` is text, and is cast, or read by a `parse…()`. Where it is alone
     on one side of a comparison with a field or a column whose type is known, in any clause, in a term or in a
     condition item, it is read as the type of that field or column, and the search is refused when it starts if it
     can't be. A function of the current user is the same. A dashboard's `${x}` that holds several values with commas
     between them, among the values of `in` in a term, gives each of them, which is the one place where a value is
     split. `param('x')` in StroomQL is always one value, and `split()` makes a list of it.
   - `${x}` in the expression of a column of a dashboard's table is replaced by its value, written as the literal that
     it has the shape of: a number, a boolean, a duration or a period, and otherwise text in quotes. A date and a
     datetime have no literal, so a value with the shape of one is text in quotes, and is written inside its
     constructor: `date(${p})`. This is the one place in StroomQL where a value is put into the text and its type
     follows what it looks like. Where a term's field has no known type, the term editor reads its value by its shape
     too.
   - In the StroomQL of an Embedded Query pane of a dashboard, `${p}` is the dashboard's parameter `p`, though
     `${…}` is how a name is written. Where `p` has no value and no default it is an absent parameter, and is not
     read as the field `p`. A name in backticks is never a parameter, so `` `p` `` is the field there, and the pane
     warns where `${p}` is both a parameter of the dashboard and a field of the source.
   - A constant that is alone on one side of a comparison is read by the type of what it is compared with, in three
     cases, in every clause and in a term, `in` and `between` included. Constant text against a named field or column
     of a date, a datetime, a duration or a period is read as that type, as its `parse…()` reads text with no pattern:
     `Time > '2024-07-01T09:30Z'`, `Day = '2024-07-01'` and `Elapsed > '1h30m'`. The name is a field of the source, or
     a named column whose type is known. Text in quotes against an IP address is its address or its network:
     `Ip = '10.0.0.1'`. A number against a decimal is the decimal that is written, so `Price = 0.1` is exact. The type
     comes from the value that the constant is compared with, as a parameter's does, and never from what the constant
     looks like. Text is read as a type nowhere else. Against any other expression of one of the four time types,
     constant text is refused, with the literal or the constructor as its hint: `End - Start > '1h'` gets `1h`, and
     `date(Time) = '2024-07-01'` gets `date('2024-07-01')`. Text in quotes against a number is still refused, and
     against a field of text, `TextField > '2024-07-01'` compares text with text. In `where`, `filter` and `having`
     the constant is written after the field, as rule 7 refuses text in quotes alone on the left there.
   - A box, and the value of a term, has no quotes: see rule 10.
2. **Types don't mix.** In arithmetic, and where values must be of one type, a long widens to a decimal and either
   widens to a double. A date widens to a datetime, at the start of its day in the context zone, in a comparison only,
   `in` and `between` included. It never does in arithmetic, nor where values must be of one type: a date and a
   datetime as the branches of `if()`, `case()` or `coalesce()`, or as the items of one list, and a date given as the
   time of `getState()`, are refused, with the hint `startOfDay(Day)`. Numbers are compared by their exact value,
   whatever their types. Anything else is cast by a function, or refused. A plain number is never a datetime or a
   duration, and text is never a date, a datetime, a duration or a period, other than as rule 1 has it. A column's
   format doesn't make a number a time: a format never changes the type of a value, and never shows, sorts or filters
   a number as a time, or a time or a boolean as a number. A condition is a boolean and nothing else, everywhere:
   `if(1, …)`, `not(2)` and `where Count` are refused.

   A duration and a period are two types, and never mix. A duration is an exact amount of time, which knows no
   calendar and no time zone, and days and weeks are units of it: `1d` is always 24 hours and `1w` is always 168
   hours, in every place. So `1d = 24h` is true, as they are one value, `Time + 1d` is 24 hours later, `1d2h30m` is 26
   hours and 30 minutes, and `greatest(90m, 1d)` is `1d`. Its literal is whole numbers and units in lower case, so
   `1.5h` is refused, and is written `1h30m`. A period is an amount of calendar years, months, weeks and days, which
   have no fixed length. It is only ever written in ISO 8601, in upper case and starting with `P`, so it can't be
   taken for a duration: `P1D`, `P2W`, `P3M` and `P1Y2M3D`. So one rule says which is which: a literal that starts
   with `P` is a step of the calendar, and a short literal is exact time. A period is added to, or taken from, a date
   or a datetime, and is the size of calendar rounding, so `now() - P1M` is a month of the calendar ago in the context
   zone. It is never made a duration, by any function, and is refused wherever it meets one: compared with one, as
   `P1M = 30d` and `P1D = 1d`, added to one, as `P1M + 2h`, and where one type is needed for the two, as in
   `greatest(a, b)` and the branches of `if()`. Two periods are equal where their months and their days are, so
   `P1Y = P12M` and `P2W = P14D`, and `P1M` is not `P30D`. No period has an order, so `<`, `min()`, `max()`, `least()`
   and `greatest()` refuse one, and the refusal names `daysBetween()`, as a count of days is what is usually wanted.

   A step of the calendar on a datetime is a period. `Time + P1D` is the same time of day on the next day in the
   context zone, which is 23 or 25 hours later where the clocks change by an hour, and `Time + 1d` is exactly 24 hours
   later. Rounding and windows keep the same split, and go by the type of the size and not by its value:
   `floor(Time, 1d)` and `window … by 1d` are 24 hours long and start at midnight in UTC, and `floor(Time, P1D)`,
   `window … by P1D` and `startOfDay()` are the local day, which starts at midnight in the context zone. Weeks start
   on a Monday in both. A date is a day of the calendar and has no time of day, so it takes a period: `Date + P1D` is
   the next date, and `DateB - DateA` is a period of days, as `P7D`. A date with a duration is refused, as `Date + 1d`
   and `Date + 6h` are, as it could mean three things, and the refusal offers each: `Date + P1D`, `atTime(Date, 6h)`
   and `startOfDay(Date) + 6h`. A date and a datetime are never mixed in arithmetic, so `Time - Date` is refused, with
   `Time - startOfDay(Date)` and `date(Time) - Date` offered.

   The exceptions:
   - A value whose type isn't known when the query is compiled, an `any`, isn't checked then. If it turns out to be of
     the wrong kind, it is an error for the row, which advises the cast. That is so for a date, a datetime, a duration
     and a period too: a value of no declared type that turns out to be one of them where it can't be used, or not to
     be one where one is needed, is an error for the row, with the hint that the refusal would have had. `any` is for
     a store that holds values of more than one type, as Plan B and a state lookup. A source that only gives text, as
     an extraction, a CSV and events that are searched with no index, declares its fields of no declared type as text,
     so a use of one that needs another type is refused when it is written, with the cast in the message. JSON and XML
     are still refused, and are cast, other than as the next exception has it.
   - A JSON scalar, which is JSON that is text, a number or a boolean, is compared with a value of a known scalar
     type as the value that it holds, and is cast as that value to every type: `doc['user'] = 'bob'` and
     `doc['n'] > 5`. A text operator reads it as its text, so `doc['msg'] contains 'x'` needs no cast. Against a
     value whose type isn't known until the query runs, it is compared for each row by the type that the value
     turns out to have. A list of JSON is compared with one value as any list is, by any of its values. JSON is
     still refused against JSON.
   - Inside a list, a value of another kind is not an error. A value of a list of `any` that is of another kind than
     the value it is compared with is not equal to it, and JSON or XML in a list is equal where its text is the
     same, though neither has an `=` of its own.
3. **A comparison with null is null**, as in SQL, and only what is true is kept. So `x != 5` leaves out a row with no
   `x`, and `is null` and `is distinct from` are the operators for nulls. `is true`, `is not true`, `is false` and
   `is not false` test a condition that may be null, so `(x = 5) is not true` keeps that row, and `isEmpty()` and
   `isNotEmpty()` test for a null or blank text. The exceptions:
   - `x in (from …)` and `exists (from …)` are joins, and a join never matches a null. So `x not in (from …)` keeps a
     row whose `x` is null, where `x not in (1, 2)` and SQL leave it out.
   - A parameter that is absent, which is one that is missing or empty, is null. But a condition that chooses rows,
     and whose value is only parameters, all of them absent, is left out, and so is an `and`, `or` or `not` that is
     left with nothing in it. A comparison that is used as a value, as in an `eval`, is null, and is not left out.
     A value of `in` that is only absent parameters is dropped from its values, as is a list that `split()` makes
     of one, and an end of `between` that is leaves that side open. That is so for a term of a dashboard, a condition in
     StroomQL and a condition item.
     Every search reports the conditions that it left out, and a client of the API can ask for a search with an
     absent parameter to be refused instead.
   - A tree that has no search, as of a processor filter, a retention rule or a receipt rule, has no parameters, so
     one that is written in it is refused when the tree is saved, and nothing is left out there. One that is already
     saved matches nothing, and is logged. A parameter with a default, as `${p:-5}`, is never absent, so it is
     allowed there and is its default. The query of an analytic rule or of a report is given no parameters
     either, as it runs with nobody to give a value: a parameter with no default is refused when the rule or
     report is saved, and one that is already saved is found by the check of saved content, which lists it
     first, and fails at its next execution, and at each one until it is put right, with the reason in its
     execution history. It is never run with the condition left out. A dashboard is not.
   - A parameter that names the data source of `from` or `join` must have a value, and is refused without one. In
     the StroomQL of an Embedded Query pane, `${p}` of an absent parameter is its default, where it has one.
   - A null among the values of a list that is compared with one value is left out, by `=`, `!=`, `in` and `not in`
     alike: `['a', null] = 'c'` and `'c' in ['a', null]` are false, and `['a', null] != 'c'` and
     `'c' not in ['a', null]` are true.
   - Two lists are equal with nulls in the same places, so that lists compare as they group:
     `['a', null] = ['a', null]` is true.
   - On annotations, a typed `!=` on a status, label, collection, comment or history also finds an annotation that
     has none. It is not meant: see [Not covered by data sources](#not-covered-by-data-sources).
   - In a box, `!=` finds what has no value: see rule 10.
4. **Equality is exact.** Case matters, and there are no wildcards and no tolerance. There are other operators for
   those, and as in Kusto, `contains`, `starts with`, `ends with` and `has` ignore case unless `_cs` is added. Every
   operator and sort that ignores case does it in one way, by folding each code point on its own, to its upper case
   and then to the lower case of that. `has` alone composes its text first. The exceptions:
   - A list compared with one value is compared with each of its values: `=` is true if any is equal, `!=` if none
     is, and every other condition if it is true of any, in every clause and for every source. Two lists are equal
     only value by value. `in (…)` is `=` with each value in its brackets, but a list among those values gives each
     of its values, as in Kusto: `x in (Groups)` is `x in Groups`. Where what is before `in` is a list too, it is
     true if any of its values is equal to any of them.
   - A constant network that an IP address is compared with by `=`, `!=` or `in`, as `Ip = '10.0.0.0/8'`, is every
     address in it, in a term and in every clause. Order and `between` refuse a network. It is so for a constant
     only: `Ip = OtherIp` is equality of two addresses, and a group and a join are by the address.
5. **A cast that can't be done is null.** A value that doesn't fit is never wrapped or clamped. What is lost is only
   what this record says: the fraction of a number that is cast to a long, what a double can't hold, the digits that
   arithmetic of decimals gives beyond its 38, the time of day of a datetime whose day `date()` takes, digits of a
   time that are finer than its store, which are cut off and never rounded, what a pattern or a style doesn't show,
   which is cut and never rounded, and the part of a millisecond that a flat result, a visualisation and a cell of
   Excel drop. Nothing finer than a nanosecond is held: a duration that is multiplied or divided by a number, and an
   average, a standard deviation or a percentile of times, is rounded to the nanosecond, a tie going up. Text with
   more than 9 digits of a second is not cut: it is bad text. A cast that gives null says nothing for its row, but
   each search reports how many casts of text that isn't blank gave null, and how many casts of a list of several
   values did. The exceptions:
   - A cast that is written of a constant, other than `null`, that would be null is refused: `toLong('abc')`.
   - A cast between types that has no meaning is refused, whatever the value. Every cast to or from a date, a
     datetime, a duration or a period is one, as nothing is converted: `toLong(Time)`, `toString(Elapsed)` and
     `toLong(P1M)` are refused, each with the function to write.
   - No cast reads text as a date, a datetime, a duration or a period. Text of a field is read by `parseDatetime()`,
     `parseDate()`, `parseDuration()` or `parsePeriod()`, which gives an error for the row, with the reason, for text
     that it can't read, as its author has named the form that is expected. Constant text that can't be read is
     refused. Blank text is null from each, `parseJson()` too.
   - A value of a source that can't be read as its field's type is null if it is text, and is counted and warned of,
     as nobody named a form for it. One that is out of range, a NaN or an infinity, or JSON that can't be parsed, is
     an error for the cell, and when data is indexed, an error of the pipeline.
6. **A mistake is reported.** It is refused when the query is compiled if it can be seen then, and is otherwise an
   error value for that row, which the search counts and reports with an example. What can be seen then is a type that
   doesn't fit, an unknown name, a constant that a cast, a `parse…()`, a constructor, a pattern or a time zone can't
   take, arithmetic of constants that fails, as `1 / 0`, a result out of range or `P1M * 2.5`, the value of a term,
   and the ends of a `between` that are constants and backwards. There is a third outcome, a hint. What has a meaning,
   and is probably a mistake, is said when the query is compiled, and the query still runs:
   `Time = date('2024-07-01')`, which is true for one instant only, `floor(Time, 1d)` where the context zone isn't
   UTC, and constant text of a time that the clocks skip or repeat. The exceptions:
   - An error that an `and` or an `or` doesn't need is not reported, as a decided `and` or `or` wins over an error
     as it does over a null: `true or <error>` is true and `false and <error>` is false. `in` is `=` with each
     value, joined by `or`, so a value that matches wins over an error among the others. An error that decides
     the result is the result, and is reported.
   - Ends of a `between` that are worked out for each row and come out backwards are false, and not an error.
   - A matcher that isn't a search, as of retention rules, receipt rules, processor filters, the task list and a
     streaming rule's `filter`, has nowhere to report an error, so treats it as no match and logs it.
   - The context zone is always set, so nothing waits for it and nothing fails for want of it. A rule or a report runs
     in its own zone, or else in UTC, and never in a user's. A user's preference of Local where the browser gives no
     zone that can be used is UTC, and a warning is logged. A time zone of a column's format that can't be used is UTC
     too, and the search warns of it.
   - A time zone that is given to a function is no exception where it is a constant: one that is blank or unknown is
     refused, and the upgrade writes a saved blank one as `'UTC'`, which it meant. A bad zone from a field is an error
     for the row. But a zone from a field, or from any value that isn't a constant, that is null or blank gives null.
   - Two other things that can't be used are passed over, and nothing is reported: a parameter that can't be read in
     the expression that scopes the values offered for a term, or in a query pane's selection query, where the scope
     is left out; and a pattern of a Duration format that can't be used, where the short form is shown.
   - A term with nothing written for its value, and no parameter, is refused when it is saved. One that is already
     saved matches nothing, and is reported, or logged where there is no search. Blank text that is written in
     quotes, `''`, is a value.
   - A typed term of a tree that was not written in the editor or in StroomQL, as one that a client of the API
     sends or an import brings, is not compiled. One whose literal reads but is of another kind than its field is
     refused when the search starts, as a parameter that can't be read is. It is an error for each row only where
     the type of its field isn't known.
   - A box says its mistake where it is typed: see rule 10.
7. **The same expression means the same thing** in `eval`, `select`, `where`, `filter` and `having`, and for every
   data source. A source narrows as far as it can, and Stroom checks what it couldn't work out exactly, so only the
   work differs. A store that holds fewer digits of a time is no exception: a bound is worked out exactly, and is
   never refused and never cut. The exceptions:
   - A search for words is an operator of its own, `has`. On an analysed field in a `where` it is the source's own
     search, with the field's analyser, so can find other rows than the same `has` in a `filter`. With text of which
     the analyser keeps no word it is refused, by a Lucene index, a streaming rule, Elasticsearch and Solr alike.
     Where Stroom can't ask a source which words its analyser keeps, the search runs with a warning that no word
     was searched for, and the source gives what it makes of such text: see [Data sources](#data-sources).
   - A source's other searches are functions that only it has, in a `where` only: `has()` with options, and
     `similar()`.
   - Text in quotes, alone on the left of a comparison, is refused in `where`, `filter` and `having`, with advice to
     write a name as `${…}`: `'UserId' = 'bob'`. An address in quotes is refused there too, so `'10.0.0.1' = Ip` is
     written with its field first, as is text that is read as a time: `Day = '2024-07-01'`. Text in quotes alone as an
     item of `select` is refused too, as a guard for queries saved when it was a name: `eval Label = 'x'`, or
     `concat('x')`, makes a column of fixed text.
   - A row that Stroom can't check is kept as the source found it, and is counted in a warning: one with no value
     to check. Where a pipeline never gives the field, the warning says so. These are the only rows that a search
     shows though its `where` doesn't hold for them. A field that is not set as having many values is no exception:
     a row that the source found by another of its values than the one shown is checked, so `where Port = 443`
     never shows a row whose `Port` is 80.
   - An older proxy is given receipt rules in the old form, which has no condition items, so a rule with one can
     match other data there than it does in Stroom. A rule that drops data, and has a condition that an older proxy
     can't run, is sent to it as a rule that rejects, so that nothing is lost, and the editor warns of such a rule.
   - A processor filter and a retention rule have no rows for Stroom to check, so a condition that their source
     can't work out exactly is refused when it is saved. A retention rule of a Solr index is the exception: it is
     checked when it runs, and one with a part that Solr can't search exactly deletes nothing and logs an error.
   - A source refuses some conditions that it can't search and that Stroom can't check for it, each named in
     [Data sources](#data-sources): a term of a name that the mapping of Elasticsearch doesn't have, `has` in an
     `or` or a `not` with a part that Stroom checks, on Elasticsearch and Solr, a field of vectors compared by
     anything but `similar()`, on Elasticsearch a nearest-match search inside a part that Stroom checks and
     `is null` on a virtual field, a condition that has to be checked on a field whose value can't be fetched, and
     a condition of one of Stroom's SQL stores or of SQL Statistics that neither the store nor Stroom can work out.
   - A row whose value only matches since its pipeline was changed isn't found by a `where` until its index is
     rebuilt, though a `filter` finds it.
8. **There is one reader of text for each type**, used by casts, by `parse…()` with no pattern, by the constructors
   `date('…')` and `datetime('…')`, by constant text that is read by the type of a field, by data sources and by quick
   filters alike. They differ only in what they do with text that can't be read, which is in rule 5. The exceptions:
   - Literals have a grammar of their own, and share only the reader's checks of range. There is no literal of a date
     or a datetime. A literal of a duration is the short form only, so a bare `PT1H` is refused, with the hint `1h`,
     though the reader reads the text `PT1H`. A literal of a period has no sign inside it, though the reader reads the
     text `P1M-3D`.
   - The value of a typed term is a literal of its field's type, so `0x1F` is read there. For a field of a date, a
     datetime, a duration or a period it is constant text in the default form of the type, which this reader reads.
   - Where a datetime is typed, as the value of a term, a parameter that is read for a datetime field, an end of a
     time range, a dashboard's Date Time input or the box of a Date Time column, it can be a constant expression of
     StroomQL and not text for the reader: `startOfDay() - 1w`.
   - Text in a form that is named is read by that form: a pattern given to `parseDatetime()` or `parseDate()`, and the
     pattern of a column's format, which its column filter tries first.
   - Reading is wider than writing. Data can't be corrected, so the reader takes an offset in each of its forms and a
     zone in brackets in each spelling that data has, where a time zone that is given to a function has three forms
     only, and what Stroom writes has one.
   - The date functions of XSLT that are given a pattern are as they were, and still take a day that doesn't exist.
9. **Grouping, joining and sorting agree with `=` and `<`**, and so do `min()`, `max()` and the counts of distinct
   values. The exceptions:
   - Nulls are one group, as are errors with the same message, which is compared without the value that it names,
     and each has a place in a sort. A join never matches either.
   - Values that have no `<` still have a place in a sort, as booleans, periods, lists, JSON and XML do,
     and JSON and XML are grouped by their text. Neither is a key of a join: one is refused where its type is known.
   - A sort can ignore case, and one that is made in the sort menu of a column does unless it is told not to, where
     `sort by` in StroomQL matches case. A table has one sort, and a column's format says how its values are read
     for it, however the sort was set, by `sort by` or in the column's menu, as for its filter and its display. It
     is for nothing else: `min()`, `max()`, a group, a count of distinct values and a join read the value.
   - `countDistinct()` of more values than its limit is an estimate, which the search says.
   - A date is never grouped or joined with a datetime, as which instant a date is depends on the context zone, though
     a sort puts it at the start of its day there. A period is never grouped or joined with a duration either.
   - A list is one key, compared value by value, and not by any of its values as rule 4 has for `=`. A join on a
     field of many values needs `expand` first.
10. **Boxes that people type into are not the language.** A quick filter, a column filter and its ticks, and a
    conditional formatting rule need no quotes, take the type of the field or of the column's format, ignore case,
    read `*` and `?` in a plain term as wildcards, find what has no value with `!=`, and say a mistake at the box
    and show nothing. In a box, a datetime that is typed with equals is the whole span that was typed, so
    `2024-07-01` is that day and a time to the minute is that minute, where `=` in StroomQL is exact. A filter that
    is wrong only because it isn't finished keeps the last good result while it is typed, and a note under the box
    says how a filter was read. They have [rules of their own](#quick-and-column-filters), and those are all of
    their differences. Two things that look like boxes are not:
    - The value of a term of an expression tree is a StroomQL literal of its field's type, which needs no quotes for
      text. For a field of a date, a datetime, a duration or a period it is constant text that is read as that type,
      or a constant expression. The term is otherwise StroomQL: `=` is exact, and `!=` never matches a null.
    - A dashboard's parameter in the box of a column filter, in an include or exclude, or in the value of a term of
      a conditional formatting rule, is put in as the text that it is, and not as a value. In the box, one with a
      space is put in quotes, so that it is one value. A term of the box, or a line of an include or exclude, whose
      value is only absent parameters is left out. A conditional formatting rule whose conditions are all left out
      matches nothing, and is reported.

**Untyped terms** are the one exception to all of these. A term of an expression tree is typed if its value is a
StroomQL literal, and untyped if it is plain text, as everything saved before these rules is, and as clients of the
API and imports can still send. These rules are those of typed terms. An untyped term is supported, and keeps the
meaning that it had: its `=` on text ignores case and has wildcards, its `!=` finds rows with no value in some
sources, and its value is read by the reader of its field's type when it runs. Three things have no old meaning worth
keeping, so are as for a typed term: an untyped term of a decimal field is checked exactly, an untyped `between` takes
equal ends and refuses backwards ones, and a term with no value is refused.

An untyped term on a field of datetimes or durations doesn't keep its meaning by being read as it was, as the readers,
the zones and the units of times have all changed. The upgrade gives each such saved constant an outcome instead. One
that old Stroom read is rewritten to its old value: a number on a field that becomes a duration at the upgrade is
written as a literal, as `Duration > 1000` becomes `Duration > 1s`; text with no offset, on a source that read it in
UTC, is given its `Z`; and a date point and its steps are written in UTC, as `day() - 1w` becomes
`startOfDay('UTC') - 1w`. One that old Stroom didn't read is left as it is and listed as a warning where the new
reader reads it, as date-only text on a datetime field is, and is otherwise listed as an error, as a bare number on a
datetime field is. Nothing is left without an outcome.

The tree editor marks the untyped terms of a tree, before any is edited.
[Comparisons and nulls](#comparisons-and-nulls) has the meaning of an untyped term in full, and
[Checker and upgrade](#checker-and-upgrade) says which become typed, when, and how each saved constant of a time is
rewritten.

## Types and literals

### Types

| Kind | Types | Holds | Range and precision |
| --- | --- | --- | --- |
| Text | `string` | Characters | |
| Boolean | `boolean` | True or false | |
| Number | `long` | A whole number | 64 bits |
| | `double` | A binary fraction | 64 bits: about 15 digits. There is no NaN or infinity. |
| | `decimal` | An exact decimal | 38 digits in all, of which up to 38 can be after the point |
| Date | `date` | A day of the calendar, with no time of day and no time zone | Years 0001 to 9999 |
| | `datetime` | An instant, held in UTC, with no time zone of its own | 1 nanosecond, years 0001 to 9999 of the instant in UTC |
| Duration | `duration` | An exact amount of time, which can be negative | 1 nanosecond, to about 292 billion years either way |
| Period | `period` | Calendar years, months, weeks and days, held as months and days, each of which can be negative | A day. Months and days each run to about 2.1 billion either way. |
| IP address | `ip` | An IPv4 or IPv6 address | |
| List | `list` | Values of one type, in order, such as a list of `string` | |
| JSON | `json` | Parsed JSON | |
| XML | `xml` | XML | |
| Any | `any` | A value whose type isn't known until the query runs | |
| Null | `null` | No value. Blank text is a value, and is not null. | |
| Error | `error` | A message | |

- **Every column has one type**, which is known when the query is compiled, and may be `any`.
- **Precision is not part of a type.** There is one `datetime` and one `duration`, whatever a value came from. See
  Dates and time zones.
- **Narrower numbers are only a way to store them.** A `byte`, `short`, `integer` or `float` of a source or of Plan B
  is read as a long or a double. A float is read as the double that is nearest to its shortest text, so one of 0.1
  is `0.1`, before it is used: the float 0.1 and the double 0.2 add to `0.30000000000000004`. How a source that
  holds floats narrows is in Data sources.
- **A decimal** has one form, with no zeros at its end, so `1.50` and `1.5` are the same value. `1e38` and `1e-39`
  don't fit.
- **A period** holds one number of months and one of days. A year is 12 months and a week is 7 days, and are held as
  those, so `P1Y = P12M`, `P2W` is `P14D` and `P1Y - P13M` is a month back. Months and days never become each other:
  `P1M` is not `P30D`, and `P40D` stays 40 days.
- **A duration and a period are different types**, and neither is ever read as the other or made into it. `1d` and
  `1w` are durations, of exactly 24 and 168 hours, wherever they are written. `P1D` and `P1W` are periods, of a day
  and of 7 days of the calendar. See Dates and time zones.
- **Which of the four a field can be.** A datetime and a duration can be the declared type of a field. A date can be
  one only where a source truly holds a day of the calendar, as a `DATE` column of a Data Connection does. A period
  never is: text of a period is declared as text, and is read with `parsePeriod()`. A column that is worked out, and a
  stored result, hold all four.
- **An IPv4 address in an IPv6 form**, `::ffff:10.0.0.1`, is the IPv4 address `10.0.0.1`.
- There is no type for a time of day, nor for a datetime that keeps its time zone or has none: see Dates and time
  zones.
- There is none for UUIDs, bytes or subnets, which are text. `inSubnet(Source, '10.0.0.0/8')` tests an address
  against a network: see Functions and operators. So does `Source = '10.0.0.0/8'`, in every clause: see
  [Writing values](#writing-values).
- A list, JSON and XML are in Lists and JSON, and what each source's field types are called is in Data sources.

**Out of range.** A value that doesn't fit its type is never wrapped or clamped. It is refused as a literal and as
constant text, null from a cast, and an error from `parse…()`, from arithmetic and from a function that makes a value.
Arithmetic of constants that fails, as `1 / 0` or a sum that doesn't fit a long, is known when the query is compiled,
so is refused then, as a literal is: see Functions and operators. The dates `9999-12-31` and `0001-01-01`, which data
often uses for never or no date, are in range. The years of a datetime are those of its instant in UTC, so a time with
no offset whose instant is outside them in the context zone, such as `9999-12-31T23:30:00` in New York, is out of
range. A year is always four digits, so every value that is written reads back with no sign.


### What establishes a type

| Where a value comes from | What establishes its type |
| --- | --- |
| Written in StroomQL or an expression | How it is written. A constant that is alone on one side of a comparison is read by the type of the other side, in three cases: see below. |
| A field | What the data source declares. Its value is read once, by the one reader of its type, and is null, and counted, if it can't be read. A source that only gives text declares its fields as text. A field with [no declared type](#fields-with-no-declared-type-and-any) isn't checked. |
| A header of received data | Stroom, for those it knows, such as `EffectiveTime` (datetime), `Size` (long) and `RemoteAddress` (IP address). Others are text. |
| A function or operator | Its definition. One whose result follows its arguments is `any` where they aren't known. |
| A [parameter](#parameters) | Text. Alone on one side of a comparison with a field or a column of known type, it is read as that type. |
| Typed as the value of a term of an expression tree or rule | The field's type. What is typed is a StroomQL literal of that type, with no quotes needed for text. For a date, a datetime, a duration or a period it is constant text that is read as that type, or a constant expression: see Comparisons and nulls. |
| Typed in a quick filter or a column filter | The field's type or the column's format, by the reader, as there are no quotes: see Quick and column filters |

The types that a source declares are kept for a minute, so a change to a field's type is seen by a query within
that.

A type is never guessed from what a value looks like, and a column's format never changes the type of its values.
There are two exceptions, which are named where they are: a [parameter](#parameters) in the expression of a
dashboard table's column, and a value typed in the editor of terms for a field of no known type, which is each the
literal that it would be if it were written.

**A constant that is read by the type of the other side.** A constant that is alone on one side of a comparison is
read by the type of what it is compared with, in three cases.

- **Constant text against a named field or column of a date, a datetime, a duration or a period** is read as that
  type: `where Time > '2024-07-01T09:30Z'`, `Day = '2024-07-01'` and `Elapsed > '1h30m'`. The name is a field of the
  source, or a named column whose type is known. The text is read as the `parse…()` of the type reads text with no
  pattern, so a duration can be in the short form or the ISO form, with a sign before it, and a period can be all that
  `parsePeriod()` reads. Date-only text against a datetime field is the start of that day in the context zone, with
  the hints that [a date compared with a datetime](#a-date-compared-with-a-datetime) has. Datetime text against a date
  field is refused, with the hint `date(datetime('…'))`.
- **Text in quotes against an IP address** is an address or a network: `Ip = '10.0.0.1'`.
- **A number against a decimal** is the decimal that is written: `Price = 1.1`.

The type is not guessed from what the constant looks like. It comes from the value on the other side, as the type of a
[parameter](#parameters) does. It is so in every clause, `where`, `filter`, `having` and `eval`, and in the value of a
typed term, and for each value of `in` and each end of `between`. A constant that can't be read as that type is
refused when the query is compiled. A parameter, and an input of a dashboard, arrives as text before then, so is
covered.

Text is read as a type nowhere else:

- Against an expression of one of the four time types that isn't a name, constant text is refused, with the literal or
  the constructor as its hint: `End - Start > '1h'` gets `1h`, and `date(Time) = '2024-07-01'` gets
  `date('2024-07-01')`. A parameter in such an expression is given to the reader of its type, as
  `parseDuration(param('max'))`.
- Text in quotes against a number is refused, with the literal to write.
- Against a field of text, `TextField > '2024-07-01'` compares text with text, as nothing about the field says that it
  holds a date. To compare it as one, read it first: `parseDatetime(TextField) > datetime('2024-07-01T00:00Z')`.

See [Writing values](#writing-values).

Only what an author writes is an expression. A value of data that looks like one, as `now()` in a field of
datetimes, can't be read, so is null.


### Fields with no declared type and `any`

- **A source that only gives text declares text.** Where every value that a source can give for a field is text,
  the field is declared as text, though nothing sets a type on it: a field that is only extracted, a field of
  events searched with no index, and a column of a CSV. So it is checked when the query is compiled, as any field
  of text is, and a use that needs another type is refused where it is written, with the cast in the message:
  `${Bytes} > 5` is refused with `toLong(${Bytes}) > 5` suggested. A name that such a source doesn't know is a
  field of text too, and is null where a row doesn't have it. A saved query that compared such a field with a
  number is given the cast when Stroom is upgraded: see Checker and upgrade.
- **A field is of no declared type** where its source declares none for it and its values need not be text: a
  field of Elasticsearch with no mapping, and every field of a source whose fields can't be found when the query
  is compiled, as one whose fields depend on its query. A name that such a source doesn't know, where it doesn't
  declare all its fields, is such a field, and is null where a row doesn't have it. What a source that declares all
  its fields does with an unknown name is in Grammars.
- **`any`** is the type of a value whose type differs from row to row, or isn't known until the query runs: a field
  of no declared type, a field that its source declares as `Any`, as Plan B does for a variable schema, a lookup
  table or tags, and `getState()` and the like, as a store holds values of any type. It is for a store that holds
  values of several types, and never for a source whose values are all text.
- **Neither is checked when the query is compiled.** `${Untyped} * 2` and `getState('map', 'key') > 5` compile.
  Each value is used as the type that it turns out to be. It is never read as another type because of where it is
  used: text of `5` from such a field is text, and is not the number 5.
- **A use that the value's type refuses is an error for the row**, with the message and the cast of the refusal that a
  known type would have had when compiled. So `'5' = 5` is refused where the type of the `'5'` is known, as of a
  constant or a field declared as text, and is an error for the row where it comes from a field of no declared type.
- **The four types of time follow the same rule.** Where the types are known, a use that mixes them wrongly is refused
  when the query is compiled. Where a value is `any` and turns out to be a date, a datetime, a duration or a period
  that can't be used so, the same use is an error for the row, with the same hint: `${Untyped} + 1d` is an error for a
  row whose value is a date, and names `${Untyped} + P1D`.
- **A cast says what is meant**, and is checked: `toLong(${Untyped}) * 2`. A cast from `any` is as from the type
  that it turns out to be.
- **A field that is declared as text is text**, and is checked: `${Bytes} * 2` is refused, with
  `toLong(${Bytes}) * 2` suggested. That is so whether the type was set on the field or the source only gives text.
- What is known is still checked beside what isn't: text added to a number is refused even where another value's
  type isn't known.
- `any` can always be shown, tested with `is null` or for its type, sorted and grouped. It can be joined by `concat()`
  too, other than where it turns out to be a date, a datetime, a duration or a period, which `concat()` refuses. How
  it is keyed in a group or a join is in Sorts, grouping and joins, and the conditions that a term of a field of `any`
  has are in Comparisons and nulls.
- JSON and XML are not `any`. Their types are known. JSON that is one text, number or boolean is compared with a
  value of a known scalar type as that type, so `doc['user'] = 'bob'` needs no cast. Against a date, a datetime, a
  duration or a period its text is read as the `parse…()` of that type reads it, and text that can't be read is an
  error for the row. JSON with JSON, and XML, are refused: cast them. See Lists and JSON.


### Writing values

| Written | Type |
| --- | --- |
| `'text'`, `"text"`, `"""text"""` | Text, whatever it holds |
| `5`, `0x1F`, `1_000` | Long |
| `5.5`, `.5`, `1e3`, `1.5E-3` | Double |
| `true`, `false` | Boolean |
| `null` | Null, which can be used as a value of every type |
| `90m`, `1h30m`, `250us`, `1ns`, `1d`, `1w2d`, `1d2h30m` | Duration |
| `P3M`, `P1Y`, `P1Y2M3D`, `P2W`, `P1D` | Period |
| `date('2024-07-01')`, `date(2024, 7, 1)` | Date, from constant text or from numbers |
| `datetime('2024-07-01T09:30Z')`, `datetime('2024-07-01T09:30', 'Europe/Paris')` | Datetime, from constant text |
| `duration(1, 30)`, `period(0, 1, -3)` | Duration and period, from numbers |
| `['a', 'b']` | List: see Lists and JSON |
| `Name`, `${My field}`, `` `My field` `` | The field or column with that name: see Grammars |
| `param('p')` | The [parameter](#parameters) `p`, which is text |
| `name(…)` | A function |

A literal that a letter, a digit, `_` or `.` comes straight after is refused: `1.5.`, `1_`, `1h30x`. `true`, `false`
and `null` are the values in any case, as `TRUE` and `Null`.

**Text.** Single and double quotes mean the same, and each can hold the other. The escapes are `\\`, `\'`, `\"`,
`\n`, `\r`, `\t` and `\u0041`, and any other is refused, so `'C:\Users'` is caught. A doubled quote is not an
escape: `'it''s'` is two texts, and is refused. Triple quotes hold text exactly as written, new lines and
backslashes included, so suit paths, regular expressions and the backslashes of `like`: `"""\%"""`. Each
refusal says what to write. That of a doubled quote suggests `\'` or the other quote, as `'it\'s'` or `"it's"`.
That of an unknown escape suggests triple quotes, as `"""\d+"""` for `'\d+'`.

**Numbers.** A whole number is a long, and a point or an exponent makes a double. `0x` or `0X`, with digits in either
case, is a long of up to `0x7FFFFFFFFFFFFFFF`. `_` is only between two digits, on either side of a point:
`1_000.000_1`, `0xff_ff`. A number that doesn't fit its type is refused, so a whole number over
9,223,372,036,854,775,807 needs a point or an exponent, and one that is not zero but is too small for a double, as
`1e-400`, is refused and is not 0. `5.`, `1,000`, `5L` and `5f` are refused, as is a number that starts with a zero
and another digit, such as `07`. A sign is an operator, other than that `-9223372036854775808` can be written. There
is no literal for a decimal: use `toDecimal('0.10')`. But a number that is alone on one side of a comparison with a
decimal is read as a decimal, exactly as it is written and not as the nearest double, as
[a constant of a type that has no literal](#what-establishes-a-type) is, so `Price = 1.1` is true of the decimal
1.1, and `Price in (1.1, 2.5)` and `Price between 0.1 and 0.3` are exact too. One that doesn't fit a decimal is
refused. In arithmetic, and anywhere else, a number with a point is a double.

**Dates and datetimes** have no literals. Each is made by a function with constant text. The text is read when the
query is compiled, as a literal would be, and text that is malformed is refused then, and is never null.

- **`date('2024-07-01')`** is a date. Its text is `YYYY-MM-DD` only. It takes no zone, as the text of a date has none
  to apply: `date('2024-07-01', 'UTC')` is refused, with the hint `date('2024-07-01')`. Text of a datetime is refused,
  with the hint `date(datetime('…'))`.
- **`date(2024, 7, 1)`** is a date from three whole numbers, a year, a month and a day, and takes no zone. A date that
  the calendar doesn't have, as `date(2024, 2, 30)`, is refused for constants, and is an error for the row otherwise.
  A null gives null.
- **`datetime('2024-07-01T09:30:00Z')`** is a datetime. Its text is the one form of ISO 8601 that the
  [reader](#reading-text) reads: a date, a `T` or one space, hours and minutes, and after them, if it has them,
  seconds, a fraction of 1 to 9 digits, an offset and a zone in brackets. Text with an offset is that instant. Text
  with none is the reading of a clock, and is read in the context zone, or in a zone that is given after it:
  `datetime('2024-07-01T09:30', 'Europe/Paris')`. A zone is refused where the text has an offset or a zone of its own,
  as it could never apply.
- **Date-only text is never a datetime.** `datetime('2024-07-01')` is refused, with the hint
  `startOfDay(date('2024-07-01'))`. Text with a time and no seconds, as `2024-07-01T09:30`, is a datetime.
- **Text of a time that the clocks skip, or that happens twice,** is not refused, as the context zone differs from
  user to user. It gets a hint: see [reading a clock in a zone](#reading-a-clock-in-a-zone).
- **There is no `datetime()` from numbers.** Write `atTime(date(y, m, d), duration(h, m, s))`.
- **A constructor never reads the text of a field**, as that can fail for a row. `date(TextField)` and
  `datetime(TextField)` are refused, with `parseDate()` and `parseDatetime()` suggested. Given a value of its own
  type, `date(Date)` and `datetime(Time)` give it back unchanged. `date(Time[, zone])` is the day of a datetime: see
  [Calendar functions](#calendar-functions). `datetime(Date)` is refused, with `startOfDay()` suggested, as the
  instant that is chosen from a day must be seen. `datetime(Time, zone)` is refused too, as a datetime has no zone,
  with the hint `formatDatetime(Time, 'iso', zone)`.
- **A bare date is refused**, padded or not: four digits, `-`, one or two digits, `-` and one or two digits, written
  with no spaces. `2024-07-01` and `2024-7-1` each get the padded hint `date('2024-07-01')`. With spaces,
  `2024 - 7 - 1` is arithmetic. Were a bare date a literal, one that is slightly wrong couldn't be told from a
  subtraction, as `2024-3-1` would be 2020. A bare datetime, as `2024-07-01T09:30:00Z`, is refused too, with
  `datetime('2024-07-01T09:30:00Z')` as its hint.
- A time that is relative needs no text: `now() - P1D`, `startOfDay()`.

**Durations.** A whole number and a unit, or several, with no spaces: `90m`, `1h3m24ms`. A duration is exact time, so
a day is always 24 hours and a week 168, alone or beside another unit, and wherever the literal is used: `1d` is the
same duration as `24h`, and `1w` as `7d`.

| Unit | Is |
| --- | --- |
| `w` | 168 hours |
| `d` | 24 hours |
| `h`, `m`, `s` | An hour, a minute, a second |
| `ms`, `us`, `ns` | A millisecond, a microsecond, a nanosecond |

- **Units combine, the largest first and each once.** `1h3m24ms` is 1 hour, 3 minutes and 24 milliseconds, and `1w12h`
  is 180 hours. `3m1h` and `1h1h` are refused.
- **A number is whole**, so that each amount has one spelling. `1.5h` is refused, with `1h30m` as its hint.
- **Units are in lower case only.** A unit in upper case is refused, with the lower case as its hint: `1H` gets `1h`.
  `1M` gets the hint `P1M` instead, as `M` is the month of a period. There is no unit for a year, so `1y` and `1Y` get
  the hint `P1Y`.
- **ISO 8601 is not a literal of a duration.** In the text of a query a bare `P…` is always a period and a short
  literal is always a duration, so a bare `PT1H` is refused, with the hint `1h`. It is a form of data: the
  [reader](#reading-text) reads it as text, as in `parseDuration('PT1H30M')` and `Elapsed > 'PT1H30M'`.
- A sign is an operator: `-1h30m`.
- `_` can separate digits, as in a number: `1_000ms`. A number can't start with a zero and another digit: `007s` is
  refused. A literal that is out of range is refused.
- **`duration(h[, m[, s[, ns]]])`** makes a duration from numbers. Its fourth argument is nanoseconds, the finest
  unit, so every duration can be made by it: `duration(1, 30, 15, 250000000)` is `1h30m15s250ms`. Its arguments can
  have fractions, can be negative, and have no limits of range: `duration(1.5)` is `1h30m`, and `duration(1, 90)` is
  `2h30m`. A fraction is kept, and the result is rounded to the nanosecond, a tie going up. A null gives null.
- **A number is never a duration.** There is no constructor for one unit: a number of one unit is a multiplication,
  `n * 1h`, `n * 1s` or `n * 1ms`, and a duration is a number again by dividing, as `Elapsed / 1ms`.

**Periods.** The date form of ISO 8601, in upper case, starting with `P`: `P1D`, `P3M1D`, `P1Y3M1D`. A period is only
ever written so, and it can't be taken for a duration.

| Part | Is |
| --- | --- |
| `Y` | 12 calendar months |
| `M` | A calendar month |
| `W` | 7 calendar days |
| `D` | A calendar day |

- The numbers are whole, and the parts are in that order. Weeks can be beside days, `P1W2D`, though strict ISO 8601
  forbids it. `P0D` is a period of nothing. `P` alone, and lower case, as `p1d`, are refused. In the text of a
  query a bare `P` has no number, so it hasn't the shape of a period and is a name, as of a field; it is as text
  that is read, as in `parsePeriod('P')`, that `P` alone is refused.
- A number can't start with a zero and another digit, as in a duration: `P01D` is refused, with `P1D` as its hint.
  Text that the reader reads can have such zeros, as data has them: see [Reading text](#reading-text).
- **A period has no time part.** `P1DT2H` is refused, with the advice to add each to the date or the datetime:
  `Time + P1D + 2h`.
- **A literal has no sign inside it.** A sign before one is an operator, `-P1M`, and the value of a period can have
  parts of different signs, as `P1M - P3D` makes. `P1M-3D` reads as a subtraction and isn't ISO 8601, and `-P1M-3D`
  could mean two things, so both are refused: write `P1M - P3D` or `period(0, 1, -3)`.
- **A bare token with the shape of a period, or of an ISO duration, is never a name.** Bare, `P1D` is a period and
  `PT1H` is refused. A field with such a name is written as any awkward name is, `${P1D}`, and Stroom writes it so.
- **`period(Y, M, D)`** makes a period from whole numbers, which can be negative. It needs all three, as `period(1)`
  wouldn't say its unit. A fraction is refused, or is an error for the row where it comes from a field. A null gives
  null.
- **There is no constructor for one unit.** A number of one unit is a multiplication: `n * P1Y`, `n * P1M`, `n * P1W`
  or `n * P1D`. There are no `days()`, `weeks()`, `hours()` and the like: see
  [Calendar functions](#calendar-functions).
- A literal that is out of range is refused: one of more months, or more days, than a period holds.
- `1M`, `1y` and `3mon`, which once made periods, are refused, each with its period as the hint.

The help says one rule: a literal that starts with `P` is a step of the calendar, and a short literal, as `1d`, `1w`
or `90m`, is exact time. Multiplying keeps the split: `n * 1d` is `n` days of 24 hours, and `n * P1D` is `n` days of
the calendar. See Dates and time zones.

**Others.** There is no literal for an IP address, JSON or XML. `toIp('10.0.0.1')` and `parseJson()` make the
first two, and XML comes only from a source. Text in quotes that is alone on one side of a comparison with an IP
address is read as an address, `'10.0.0.1'`, as
[a constant of a type that has no literal](#what-establishes-a-type) is, or after `=`, `!=` and `in` as a network,
`'10.0.0.0/8'`, which tests the range: `filter Ip = '10.0.0.1'` and `eval Internal = Ip = '10.0.0.0/8'` mean what
they do in a `where`. In `where`, `filter` and `having` the field is written first, as text in quotes alone on the
left of a comparison is refused there: see Grammars. See Comparisons and nulls.

**Literals that Stroom writes.** Where Stroom writes a value into a query, as a parameter that is read by its type, it
reads back as the same value: text in quotes with its escapes, a long as digits, a double with a point or an exponent
(`5.0`, `1e20`), a decimal as a number in full with a point (`3.0`), a datetime as its instant in UTC,
`datetime('2024-07-01T09:30:00Z')`, a date as `date('2024-07-01')`, a duration as it is shown (`1h30m`, `1d2h30m`,
`7d`) and a period as its literal (`P1Y2M3D`). A period of mixed signs has no literal, so is written
`period(0, 1, -3)`. A list is written as its literal, `['a', null]`, and JSON as `parseJson('…')` of its text. Where
Stroom writes one of the four time types as constant text against a named field, as in the value of a typed term, it
is the text of the type's default form: a datetime always with `Z` or an offset, a date as `2024-07-01`, a duration in
the short form, and a period in ISO 8601, in the mixed form `P1M-3D` where its signs differ. The value of a term,
which is read as its field's type, can have a whole double or decimal as a whole number.


### Reading text

There is one reader of text for each type. Everything that has a value as text and knows its type uses it: a cast, a
`parse…()` with no pattern, the constructors `date('…')` and `datetime('…')`, constant text that is read by the type
of a field, data sources, the headers of received data that a matcher is given as text, quick filters, column filters,
a parameter that is read by a field's type, and the plain text of a term saved before these rules. A value of type
text is kept as it is. For every other type, white space before and after the text is ignored, and blank text is null.
White space inside is part of the text.

| Type | Text that is read |
| --- | --- |
| Long | An optional sign and a decimal number, with an optional fraction and exponent, whose value is whole and fits, however it is written: `+5`, `005`, `5.0`, `1e3`, and `1.5E1`, which is 15. `5.7` and `1e19` are null. |
| Double | The same, whole or not, as the nearest value: `5.7`, `.5`, `1.5E-3`. A number that is not zero but is too small for a double, as `1e-400`, is null. |
| Decimal | As a double, but exactly. Text with more digits than a decimal has, before or after the point, is null and is not rounded. |
| Boolean | `true` or `false` in any case, or `1` or `0` |
| Date | `YYYY-MM-DD` only: `2024-07-01`. Text with a time, a sign, the year 0000, `20240701`, a year and a month alone, and a day that the calendar doesn't have, as `2024-02-30`, are bad text. |
| Datetime | One form of ISO 8601: `YYYY-MM-DD`, then `T` or one space, then `hh:mm[:ss[.f]]`, then an offset and a zone in brackets if it has them, as `2024-07-01T09:30:00.250+01:00[Europe/Paris]`. [The reader of datetimes](#the-reader-of-datetimes), below, has the whole of it. |
| Duration | The short form, as a literal is written, `1h30m`, or the time form of ISO 8601 in upper case, `PT1H30M`, each with one `-` or `+` before it if it has one: `-1d1h`, `-PT1H`. Only the seconds of the ISO form can have a fraction, after a point, of 1 to 9 digits: `PT0.5S`. Bad text is a fraction or a space in the short form, as `1.5h` and `5 m`; a unit in upper case; ISO text with a date part, as `P1D` and `P1DT2H`, whose message suggests `PT24H`, `1d` or a period; a sign inside, as `PT-1H`; lower case, as `pt1h`; a comma, as `PT0,5S`; a clock, as `01:30:00`; and a plain number. |
| Period | The date form of ISO 8601 in upper case, as a literal is written, `P1Y2M3D` and `P2W`, with a sign before it, `-P1M` or `+P1M`, or in the mixed form, with `-` or `+` on any part, `P1M-3D`, but never both: `-P1M-3D` is bad text. The parts are added, so `P1Y-2M` is `P10M`. Bad text is a short unit, as `1M3d`; lower case; a time part, as `P1DT2H` and `PT1H`; and a fraction. |
| IP address | IPv4 as four numbers from 0 to 255 with no zeros before them, or IPv6 in any case, with `::` once. `10.0.0`, `010.0.0.1`, a prefix as in `10.0.0.1/24`, and a zone as in `fe80::1%eth0` are null. A name is never looked up. |

- **Text that can't be read is bad text**, and so is text whose value is out of range. What it gives depends on who
  asked for it to be read, by one principle. Where the author of the query wrote the text, as a constant, it is
  refused when the query is compiled. Where the author named the form to read, by a `parse…()` of a field, it is an
  error for the row. Where nobody named a form, as for stored data that can't be read as its field's declared type,
  the value is null, and is counted and warned of. A cast of text of a field, which is only to a type that isn't a
  time, gives null, and is counted: see [Casts](#casts). Blank text, and a null, are null from each of them, and are
  not counted.
- `NaN` and infinity are not read. A source's own NaN or infinity, such as a database's, is an error for the cell, and
  is not null. It is counted and reported as other errors are. The language still has no NaN or infinity.
- Hexadecimal and `_` are only for literals, as data rarely means them as numbers. Text of a number can end with a
  point, as data has it: `5.` is 5, though it is refused as a literal.
- A plain number is not a datetime or a duration, as it has no unit. A saved term that has one is rewritten, or
  listed, when Stroom is upgraded: see Checker and upgrade.
- Units are in the case of literals: `1H`, `100MS` and `1Y` are bad text, as is ISO 8601 in lower case, `p1y` and
  `pt1h`. Each unit is there once, and the largest is first, as in a literal: `1d1d` and `3m1h` are bad text. Digits
  are ASCII.
- **Zeros before a number are read**, in the text of a duration and of a period, as data often pads its numbers:
  `parseDuration('PT05M')` is `5m`, `parseDuration('05m')` is `5m` and `parsePeriod('P01D')` is `P1D`. Only a literal
  refuses them, `007s` and `P01D`, as a literal has one spelling. `_` is not read.
- **A form belongs to one type.** The text `1d` is a duration and never a period, and the text `P1D` is a period and
  never a duration, whichever reader is asked. So `parsePeriod('1d')` and `parseDuration('P1D')` are refused, each
  with the other function named, and nothing reads a day of the calendar as 24 hours.
- **Every formatted value reads back.** The default form of each of the four types, and its `'iso'` style, are read by
  its reader as the same value.
- **Text with no offset.** What the author of the query wrote is in the context zone: constant text, text that is
  given to a function in an expression, a parameter, a term and a time range. So is the text of a field that a
  `parse…()` reads, as its author chose to read it there. A function that names a zone, as
  `parseDatetime(X, 'iso', 'Europe/London')` does, reads in that zone. Stored data is never read in the context zone,
  so that a stored value never depends on who reads it: text with no offset that is read as a field's declared type is
  read in the zone that its source declares, or in UTC where it declares none. Dates and time zones has the whole
  rule.

#### The reader of datetimes

One reader reads the text of a datetime wherever ISO 8601 is read: in `datetime('…')`, in `parseDatetime()` with no
pattern, in the `'iso'` style, in constant text against a datetime field, and in stored data.

- **The form** is `YYYY-MM-DD`, then `T` or one space, then `hh:mm[:ss[.f]]`, then an optional offset and an optional
  zone in brackets. Each part has its two digits, and the year its four.
- **The fraction** is 1 to 9 digits, after a point only. More than 9 digits are bad text, and are not cut, and so is a
  comma, as `10:00:00,5`.
- **An offset** is `Z`, or a sign with hours, with hours and minutes, or with hours, minutes and seconds: `+02`,
  `+01:00`, `+0100`, `+00:01:15` or `+000115`. Text with an offset is that instant: `2024-03-01T10:00:00+0100` is
  09:00 in UTC. An offset is at most 18 hours either way, and beyond that is bad text. A zero offset with a minus
  sign, in any of these forms, as `-00:00`, is read as `Z`, as RFC 3339 writes it, and is never written.
- **The `T` and the `Z`** are read in either case.
- **One space is read in place of the `T`**, as data often has it: `2024-07-01 09:30:00Z`. More than one is bad text.
  What is written always has its `T`.
- **A zone in brackets** can follow the text: `2024-03-01T10:00+01:00[Europe/Paris]`. With an offset, `Z` included,
  the offset gives the instant, and an offset that the zone doesn't have at that time is bad text. With no offset, as
  `2024-03-01T10:00[Europe/Paris]`, the text is the reading of a clock in that zone. The zone is data, so is read more
  widely than a zone that is given to a function: it can be any id of the tz database, spelled exactly; `Z`; or an
  offset in any form that the reader takes, alone or after `UTC`, `GMT` or `UT`. So `[GMT]`, `[+01:00]` and
  `[UTC+01:00]` are read, though `'GMT'` is refused as the zone of a function. Constant text is still checked when the
  query is compiled: the id must exist, and the offset must agree with it.
- **A second of 60** is read as second 0 of the next minute, with its fraction kept, as leap seconds aren't counted,
  and is never written: `2016-12-31T23:59:60.5Z` is `2017-01-01T00:00:00.500Z`. A second of 61 is bad text.
- **An hour of 24** is bad text, with a hint that names the next day's 00:00: `2024-03-01T24:00` gets
  `2024-03-02T00:00`.
- **Date-only text is not a datetime.** It is bad text, with `startOfDay()` of the date as its hint. The one exception
  is constant text that is compared with a datetime field, which is the start of that day: see
  [What establishes a type](#what-establishes-a-type).
- **A day that the calendar doesn't have**, as `2024-02-30`, is bad text, and is never taken as the last day of the
  month.
- **The other forms of ISO 8601 are bad text**, with a hint to read them with a pattern: the basic form, as
  `20240301T100000Z`, week dates and ordinal dates, and an hour alone, as `T10`. A year and a month alone, as
  `2024-03`, is bad text too, and no pattern reads it, as no part of a date is assumed.
- **Text with no offset and no zone** is the reading of a clock, and is made an instant by
  [one rule](#reading-a-clock-in-a-zone), in the zone that the bullet above gives it.
- **The range** is tested on the instant in UTC, after the offset is applied, so `0001-01-01T00:00+01:00` and
  `9999-12-31T23:59:59-01:00` are bad text.
- **Reading is wider than writing.** The default form writes `T` and `Z` in upper case, and an offset as `+01:00`
  only, with seconds, as `+00:01:15`, only where the offset has them, as some dates of history do.

**`parse…()`.** The text of a field is read at run time by a function that names the form:
`parseDatetime(text[, pattern[, reference][, zone]])`, `parseDate(text[, pattern[, reference]])`,
`parseDuration(text)`, `parsePeriod(text)` and `parseJson(text)`. They are apart from the constructors, as reading a
field can fail for a row.

- They read only text: a value of any other type is refused, as a date is by `parseDatetime()` and JSON by
  `parseJson()`.
- With no pattern each reads exactly what the reader of its type reads. `parseDuration()` and `parsePeriod()` take no
  pattern, and read their short and ISO forms only.
- Text that can't be read is an error for the row, with the text and the form that was expected, as the author has
  named the form. So `parseDuration(X)` of the text `1000` is an error. A constant that can't be read is refused.
- Blank text is null from all of them, and white space before and after the text is ignored, with or without a
  pattern.
- **`parseDate()` gives a date, and never a datetime**, as the type of its result must be known when the query is
  compiled. A constant pattern with a placeholder of a time or a zone, or a zone argument, is refused then, with the
  advice to use `parseDatetime()`. Text with a time is bad text for its row, with a message that names
  `parseDatetime()`, and is never cut to its date, as a datetime has no day until a zone picks one. The date of the
  text of a datetime is `date(parseDatetime(x), zone)`.
- **`parseDatetime()` never reads date-only text**, which is an error for the row, with the hint
  `startOfDay(parseDate(x))`, and a pattern with no time is refused.
- Text with no offset is read in the zone that is given, or else in the context zone. A zone is refused beside
  constant text that has an offset or a zone of its own, and beside a pattern that reads one.

[Functions and operators](#parse-and-format) has each of them, and [Patterns](#patterns) has what a pattern is and how
one is read.


### Casts

`toString()`, `toBoolean()`, `toLong()`, `toDouble()`, `toDecimal()`, `toIp()` and `toList()`. There is no cast to or
from a date, a datetime, a duration or a period, as nothing is converted: see [below](#no-casts-of-times).

| From | To | |
| --- | --- | --- |
| Anything | Its own type | The same value |
| Anything but a date, a datetime, a duration or a period | Text | As it is shown: see Display and formatting |
| Text | Anything else but a date, a datetime, a duration or a period | [Read](#reading-text), and null if it can't be. |
| Boolean | Long, double, decimal | 1 or 0 |
| Long, double, decimal | Boolean | 0 is false, and any other number is true |
| Double, decimal | Long | Fraction dropped towards zero, and null if it doesn't fit |
| Long, double | Decimal | Exact for a long. A double as its shortest text, and null if it doesn't fit. |
| Long, decimal | Double | The nearest |
| JSON | Anything else | As Lists and JSON says: JSON that is one text, number or boolean is cast as the value that it holds is, so `toLong(doc['n'])` and `toIp(doc['src'])` read JSON that is text as they read text. JSON that is an array is a list. An object, or an array to anything but a list, is null. |
| Any | Anything | As from the type that it turns out to be. A list is of `any`, or of another type if it is named, as for JSON. |
| List | The type of its values, other than text | If it has one value, and null if not. Null from a list of several values is reported: see Lists and JSON. `Groups[0]` is for text. |

Anything else is refused.

- Null gives null, and an error gives that error. A cast of `null`, as `toLong(null)`, is a null of that type and is
  not refused. It can be compared: `toLong(null) = 5` is null.
- *Null* is for a value that can't be cast. *Refused* is for a type that can't be, whatever the value. A constant
  other than `null` that would be null, such as `toLong('abc')` or `toLong('5.7')`, is refused too.
- **Null from text that isn't blank is counted.** Each search reports how many casts of text that isn't blank gave
  null, as a warning for each cast with its count and the first example, as it reports errors. So a column of nulls
  from `toLong(${Bytes})`, where the text is in a form that the reader doesn't read, is not silent. Blank text, and
  null, are not counted. Text of a field of a declared type that can't be read as that type is counted in the same
  way, with the field, as it is the same reader and the same loss.
- A refusal says what to write. A value is named by its `typeOf()`, so an integer is "a long".
- A cast of a constant is a constant, so it can be given where a constant must be.
- Casting a number to a long drops its fraction, and casting text doesn't: `toLong(5.7)` is 5 and `toLong(-5.7)` is
  -5, but a field of text that holds `5.7` gives null. `toLong(toDouble(X))` says that it is to be dropped, and
  `round()` rounds.
- A list that is named as of a date, a datetime, a duration or a period, as `toList(x, 'datetime')`, reads each item
  of text as the `parse…()` of that type does, so an item that can't be read is an error, and is not null.

#### No casts of times

A date, a datetime, a duration and a period are never cast, to anything or from anything. Each move between them and
another type is a function or an operator that says what is meant, and each cast is refused with it as the hint.

| Written | Refused, with the hint |
| --- | --- |
| `toString(x)`, a time joined to text with `+`, and one given to `concat()` or to any other function that takes text | `formatDate(x)`, `formatDatetime(x)`, `formatDuration(x)` or `formatPeriod(x)`, as its text depends on a pattern, and for a datetime on a zone |
| `toLong(Time)`, and the other casts to a number | `sinceEpoch(Time) / 1ms` |
| `toLong(Elapsed)` | `Elapsed / 1ms` |
| `toLong(Day)` | `daysBetween(date('1970-01-01'), Day)` for a count of days, and `sinceEpoch(startOfDay(Day)) / 1ms` for milliseconds, as a date has no instant until a zone picks one |
| `toLong(Gap)`, of a period | `daysBetween(Start, End)`, as a period has no one number: `P1M` isn't 30 days |
| A number where a datetime is needed | `fromEpoch(n * 1ms)` |
| A number where a duration is needed | `n * 1ms` |
| `date(TextField)`, `datetime(TextField)` | `parseDate()`, `parseDatetime()` |
| `datetime(Date)` | `startOfDay(Date)`, or `atTime(Date, …)` |
| `toDate()`, `toDateTime()`, `toDuration()`, `toPeriod()` | These are not functions. A datetime's day is `date(x[, zone])`. A date becomes a datetime by `startOfDay()` or `atTime()`. Text is read by `parseDate()`, `parseDatetime()`, `parseDuration()` or `parsePeriod()`. A number becomes a duration by a unit, as `n * 1ms`. |

- `+` joins text with text only.
- A number becomes a datetime or a duration, and back, only with a unit: `fromEpoch(Seconds * 1s)`,
  `sinceEpoch(Time) / 1ms`, `Seconds * 1s` and `Elapsed / 1s`.
- A period is never made a duration, nor a duration a period, by any function.
- Text with a time is not a date: `parseDate(X)` of the text `2024-07-01T09:00:00Z` is an error, and
  `date('2024-07-01T09:00:00Z')` is refused with `date(datetime('…'))` suggested. Only a datetime is cut to its day,
  by `date(x[, zone])`.
- `date(y, m, d)`, `duration(h[, m[, s[, ns]]])` and `period(Y, M, D)` make values from parts and are not casts: see
  [Writing values](#writing-values). The conversions between the four types are in
  [Calendar functions](#calendar-functions).


### Tests of type

`typeOf()` gives the name of a value's type, which for the four types of time is `'date'`, `'datetime'`, `'duration'`
or `'period'`. `isString()`, `isBoolean()`, `isLong()`, `isDouble()`, `isDecimal()`, `isDate()`, `isDatetime()`,
`isDuration()`, `isPeriod()`, `isIp()`, `isList()`, `isJson()` and `isXml()` test for one, and `isNumber()` for a
long, double or decimal. As the names of functions ignore case, `isDateTime()` is the same function; Stroom writes
it `isDatetime()`. They test the type a value has and not what it could be read as, so are mostly for `any`. The
exception is `isJson()`, which is also true of text that reads as JSON, as SQL's `IS JSON` is, so that it can be
asked before `parseJson()`. `isNull()`, `isError()` and
`isValue()`, which is true if it is neither, are for every value. `isEmpty()` and `isNotEmpty()`, which treat blank
text as null, are in Comparisons and nulls.

A narrower number is only a way to store one, so `typeOf()` of a `byte`, `short` or `integer` is `long` and of a
`float` `double`, and `isLong()` and `isDouble()` are true for them. `isInteger()`, `toInteger()` and `toFloat()`,
which keep the narrower type, are deprecated. `toInteger()` of a number that doesn't fit an integer is null.


### Parameters

A parameter is a named value that is given to a query when it runs, by a dashboard or by the caller of the API.
`currentUser()` and the other functions of the current user are given in the same way. They are worked out when the
query runs, so are not constants, as a parameter is: see [Functions and operators](#what-a-function-takes).

- **A parameter is always a value.** It is never put into the text of a query, so it can't give the name of a
  field, a clause or a part of an expression, whatever it holds.
- **It is written** `param('p')` in StroomQL and in expressions, and `${p}` in the value of a term of an
  expression tree. `${p:-5}` gives a default, which is used only if `p` is absent.
- **It is text**, so it is refused wherever another type is needed, and is cast, or read by a `parse…()`:
  `floor(x, parseDuration(param('by')))`. One that is to be a date, a datetime, a duration or a period in an
  expression is read by the `parse…()` of that type. A dashboard or a query can't declare a type for one.
- **Alone on one side of a comparison with a field or a column whose type is known, it is read as that type**, by the
  [reader](#reading-text) of that type, into a typed value, so that `=` is exact, as for any typed term. That is so in
  every clause, `where`, `eval`, `filter`, `having` and `select`, in a condition item, and for `${p}` in a term of an
  expression tree: `where Count = param('n')` and `filter Count = param('n')` mean the same. It is so for each value
  of `in` and each end of `between`, and for a function of the current user. So for a field of durations it can be the
  short form or the ISO form, `1h30m` or `PT1H30M`, for a double `3` is `3.0`, and for a boolean `TRUE` is true. For a
  field of datetimes it can also be a constant expression, as `startOfDay() - P1D`, read in the context zone. For a
  field of IP addresses it is read as an address. For a field of text, or one whose type isn't known, as one that the
  source doesn't declare, it is that text. For a field of many values it is read as the type of the list's values, and
  is compared as one value with the list: `Tags = param('t')`.
- **A parameter that holds several values.** A dashboard's `${p}` among the values of `in` in a term is split at
  its commas, and for a field of datetimes only at those outside brackets and quotes. `param('p')` in StroomQL is
  always one value, whatever commas it holds: write `in (param('a'), param('b'))`, or make a list of it with
  `split()`, as a list among the values of `in` gives its values: `Feed in (split(param('feeds'), ','))`. The
  values of `split()` are text, so for a field of another type the list is cast:
  `Id in (toList(split(param('ids'), ','), 'long'))`. `split()` is exact, so a space after a comma stays in its
  value unless `split()` is asked to trim, and a condition whose list is `split()` of an absent parameter is left
  out. See Lists and JSON.
- **A value that can't be read as the type refuses the search when it starts**, as a parameter has its value only
  then, with the value, the type and the field: `The value 'x' of a parameter can't be read as … for the field
  'F'`. `5.5` for a field of longs is refused.
- **A column is as a field.** In a `having` or a `filter`, a parameter that is compared with a column is read as
  the column's type in the same way. A bare number for a column of datetimes is refused, as a number is not a
  datetime.
- **The expression that scopes the values offered for a term, and a query pane's selection query**, have their
  parameters read in the same way. Where one can't be read there, the scope is left out, and nothing is refused.
- **Where a table's selection renames a parameter**, it is renamed in a term's literal as in its plain value, and
  is not put in quotes.
- **`${p}` in other text of a term's value is joined to it as text**, as in `host-${p}`, for a field of text only.
  For a field of another type it is refused. The pattern of `has` is always text, so a parameter in it is text
  whatever the type of the field.
- **Parameters are given once, when the search starts**, to every source and joined table alike, so a value that
  itself holds `${` is never replaced again.
- **Text that is written in a StroomQL query is never changed by a parameter.** `Message contains '${jndi:'` is
  those characters.
- **In the StroomQL of an Embedded Query pane of a dashboard**, `${p}` is the dashboard's parameter `p`, and is
  read as `param('p')`. With no value it is its default, as text. With neither it is an absent parameter, and is
  not read as the field `p`. A name in backticks is never a parameter, so a field with the name of a parameter of
  the dashboard is written `` `p` `` there. The editor warns where `${x}` is both a parameter of the dashboard and
  a field of the source.
- **In the expression of a dashboard table's column**, `${p}` is replaced by its value written as a literal. This is
  the one place in StroomQL where a parameter's value is put into the text and its type follows what it looks like.
  The value is the literal that it would be if it were written there, with a sign if it has one: a number, a boolean,
  a duration or a period, as `-3`, `0x1F`, `TRUE`, `+1h` and `P3M`. A value that would be refused as a literal is
  text, as `010`, `1.`, `1.5h`, `1M`, `P1DT2H`, `NaN`, a whole number too large for a long and a duration or period
  that is out of range. A date and a datetime have no literal, so a value with the shape of one is text too, and is
  written inside its constructor: `date(${p})` is `date('2024-01-01')`. Anything else is text in quotes, so `${env}`
  of `prod` is `'prod'` and is not the name of a field, and a value that is already one whole text in single quotes is
  kept as it is. Use `param('p')` and a cast or a `parse…()` to say the type.
- A parameter in the box of a column filter, in include and exclude, or in a conditional formatting rule, is in
  Quick and column filters.

**An absent parameter.** A parameter that is missing, or whose value is empty, is absent.

- A condition whose value is only parameters, all of them absent, is left out, an absent value of `in` is dropped,
  and an absent end of `between` leaves that side open: see [Comparisons and nulls](#absent-parameters).
- Every search reports the conditions that it left out, with the parameter that was absent, so that a search which
  chose more rows than its text suggests says so.
- A caller of the API can ask for absent parameters to be refused. The search is then refused when it starts,
  with the name of each parameter that is absent and has no default, and nothing is left out. A dashboard doesn't
  ask for this, and leaves conditions out.
- Anywhere else an absent parameter is null, as in `concat(param('env'), '-EVENTS')`, and as in the expression of
  a dashboard table's column.
- In the StroomQL of an Embedded Query pane, `${p}` of an absent parameter is its default, where it has one.
- A parameter that names the data source of `from` or `join` is refused where it is absent: see Grammars.

**A tree that has no search has no parameters.** A processor filter, a retention rule and a receipt rule have no
search to give a parameter its value, so every one would be absent there, and a condition of only that parameter
would be left out and the tree would choose everything. So `${p}` in the value of a term, and `param('p')` in a
condition item, are refused when such a tree is saved. One that is already saved matches nothing, and is logged.
A parameter with a default, as `${p:-5}`, is never absent, so it is allowed there, and is its default. A function
of the current user, as `currentUser()`, has no value there either, and is treated as a parameter with no
default.

**An analytic rule and a report are given no parameters.** Each runs on a schedule or as data arrives, with nobody
to give a parameter its value, so a condition of only that parameter would be left out and the rule would choose
everything. So a parameter with no default, as `param('p')` or `${p}`, is refused when a rule or a report is
saved, as it is for a processor filter. One with a default, as `${p:-5}`, is allowed, and is its default. One that
is already saved is found by the check of saved content, which lists it first, as an error. It fails at its next
execution, and at each one until it is put right, with the reason, which names the parameter, in its execution
history and in the log. It is never run with the condition left out. A function of the current user, as
`currentUser()`, is not a parameter with no default there: a rule and a report run as a user, so it has a value.
See Checker and upgrade.

## Dates and time zones

There are four types of time: a date, a datetime, a duration and a period. This section says what each holds, how they
are added and rounded, which time zone is used where, what the functions of the calendar give, and how a pattern
writes and reads them. How each is written and read is in [Types and literals](#types-and-literals), how they compare
in [Comparisons and nulls](#comparisons-and-nulls), and how they are shown in
[Display and formatting](#display-and-formatting).

The rules are strict. The type of a value is clear from how it is written or where it comes from, a duration is never
taken for a period, and a mistake is refused when the query is compiled and doesn't give a wrong answer.

### The four types

| Type | Holds | Range and precision | Example |
| --- | --- | --- | --- |
| `date` | A day of the calendar, with no time of day and no time zone | Years 0001 to 9999 | `date('2024-07-01')`, `date(EventTime)`, `today()` |
| `datetime` | An instant, held in UTC, with no time zone of its own | 1 nanosecond, years 0001 to 9999 | `datetime('2024-07-01T09:30:00Z')`, `now()` |
| `duration` | An exact amount of time, which can be negative | 1 nanosecond, to about 292 billion years either way | `90m`, `1h30m`, `250us`, `1d`, `2w`, `1d2h30m` |
| `period` | Calendar years, months, weeks and days, held as months and days, each of which can be negative | A day | `P3M`, `P1Y2M`, `P1D`, `P2W` |

- **A duration and a period are kept apart.** A duration is the same length everywhere, and knows no calendar and no
  time zone. A period follows the calendar, so `P1M` is 28 to 31 days, and `P1D` is 23 or 25 hours long where the
  clocks change by an hour.
- **A day of a duration is 24 hours and a week is 168 hours.** The units `d` and `w` are exact time, as `ns` to `h`
  are, wherever they are written. So `1d = 24h` and `1w = 7d` are true, as each pair is the same duration, and
  `now() - 1d` is exactly 24 hours ago, on any day and in any time zone. Leap seconds aren't counted: every minute has
  60 seconds. Were a day of a duration a day of the calendar, durations would stop at hours: as it is,
  `now() - Time > 7d` works, and a long duration is shown in days.
- **A day of the calendar is the period `P1D`**, as ISO 8601 also makes a day that is written out a day of the
  calendar. One rule says which is which: a literal that starts with `P` is a step of the calendar, and a short
  literal, as `1d`, `1w` or `90m`, is exact time.
- **A period is held as months and days.** A year is 12 months and a week is 7 days, so `P1Y` is `P12M` and `P2W` is
  `P14D`. Months and days never become each other, so `P1M` is not `P30D`. Nothing about a period is finer than a day.
- **A period and a duration never mix.** They are not compared, sorted or grouped together, are not matched as join
  keys, are not added to each other and are never one type: `P1M = 30d` is refused, and so is `P1D = 24h`. No function
  makes one from the other. See [Comparisons and nulls](#comparisons-and-nulls).
- **Periods are equal by their months and their days**, so two periods are equal when they move every date in the same
  way: `P1Y = P12M`, and `P6M + P6M = P1Y`. They have no order, as `P1M` against `P30D` has no answer, so `<`, `<=`,
  `>`, `>=`, `min()`, `max()`, `least()` and `greatest()` are refused. An order for periods of days alone, or of
  months alone, would fail for a row whenever a period of both arrived. The refusal names `daysBetween()`, as a count
  of days is what is usually wanted: `where daysBetween(Start, End) > 30`.
- **A period is only used with a date or a datetime**: it is added to one or taken from one, and rounds one or puts
  one into windows.
- **A date is a place on the calendar and not an instant.** It becomes a datetime by a function that says which
  instant is meant, `startOfDay()` or `atTime()`. Which instant that is depends on a time zone, so a date and a
  datetime are never grouped together or matched as join keys. See
  [Sorts, grouping and joins](#sorts-grouping-and-joins).
- **A datetime compares and sorts by real time**, whoever runs the query.
- There is no type for a time of day. It is the reading of the clock, as a duration, that `timeOfDay()` gives:
  `timeOfDay(Time) > 18h`. A source's column of a time of day, such as SQL's `TIME`, is read as that duration.
- There is no type for a datetime that keeps its time zone, which is issue 4999, nor for one that has none. The
  reading of a clock with no zone is not a datetime: it can't be put in order with events of other zones, and it could
  mean two instants where the clocks go back. A function is given the zone that it is to use, which can be a field, so
  each row can use its own: `hour(EventTime, ${DeviceZone})`.
- **None of the four is a number, and none is text.** `toLong()`, `toString()` and the other casts refuse them, as
  does a number that is added to one. A datetime becomes a number and back with a unit, `sinceEpoch(Time) / 1ms` and
  `fromEpoch(Seconds * 1s)`, and a duration by dividing and multiplying, `Elapsed / 1s` and `Seconds * 1s`. Each
  becomes text by its `format…()`, and text becomes one by its `parse…()`. See [Casts](#casts).
- **The type is called `datetime`**, and every function spells it so: `datetime()`, `parseDatetime()`,
  `formatDatetime()` and `isDatetime()`.

#### A date compared with a datetime

A date can be compared with a datetime. It stands for the start of its day in the context zone:
`Time > date('2024-03-01')`. A comparison only gives true or false, so this is the one place where a date becomes a
datetime with no function.

- **Two comparisons are near-certain mistakes, and each gets a hint** when the query is compiled.
  `Time = date('2024-03-01')` is true for one instant only, and `Time <= date('2024-03-31')` leaves out nearly all of
  the 31st. The hint names `date(Time) = date('2024-03-01')`, which is "on that day". The query still runs.
- **Date-only text against a datetime field gets the same hints**: `Time <= '2024-03-31'`, `Time = '2024-03-01'` and
  `Time between '2024-03-01' and '2024-03-31'`.
- **`in` and `between` are comparisons**, and widen a date in the same way. Each value of `in (…)` is compared on its
  own, so `Time in (date('2024-03-01'), datetime('2024-03-02T09:00Z'))` widens its date. A date, or date-only text,
  among the values of `in` against a datetime gets the hint that `=` gets, as it is true for one instant only:
  `Time in ('2024-03-01', '2024-03-02')` is two instants, and not two days. The hint names
  `date(Time) in (date('2024-03-01'), date('2024-03-02'))`.
- **A date is widened nowhere else.** A date and a datetime as the branches of `if()`, `case()` or `coalesce()`, or as
  the items of one list, as `[Day, Time]`, and a date that is given as the time of `getState()`, are refused, with the
  hint `startOfDay(Day)`.
- **An operator has no place for a zone**, so the comparison is always in the context zone. For another zone, write
  the function: `Time < startOfDay(Day, 'Europe/Paris')`.
- **A date whose day starts before the range of datetimes**, as `0001-01-01` in a zone that is ahead of UTC, compares
  as earlier than every datetime, and is not an error. `startOfDay()` of it is still an error for the row, and a
  constant gets a hint when the query is compiled.
- **Datetime text against a date field is refused**, as `date()` of the text of a datetime is, each with the hint
  `date(datetime('…'))`.

### Time zones

**The context time zone**, the context zone for short, is the zone of the query. It is defined once, and everything in
a query uses it unless it is given another. It is the first of these that there is:

| | The context zone is |
| --- | --- |
| 1 | The zone that the text of the query sets. The text can set one zone, at most once. It is a constant, in one of the three forms of [a time zone's name](#names-of-time-zones), and a parameter can give it. It is for the whole query, its joins and its bracketed queries included. [Grammars](#clauses-and-their-order) has the clause. |
| 2 | For a search that a person runs, as a query or a dashboard, the user's preference. A preference of Local is the browser's zone, and is UTC, with a warning in the log, where the browser gives none that can be used. |
| 3 | For an analytic rule or a report, its own zone, where it has one: see [below](#rules-and-reports). It is never the preference of a user, as nobody is present when it runs. |
| 4 | UTC, where nothing sets it, as for an expression that the server works out with no user. |

- It is fixed for the whole run and is the same for every row.
- It is never the server's own zone, which can differ from node to node.
- A query whose text sets it means the same to everyone who runs it.
- It is always set, so nothing waits for it and nothing fails for want of it.
- A search of Stroom's own stores, as the Meta Store, processor tasks, index shards, annotations and reference data,
  has that of the search, as a search of an index has.

It is used for:

- a date or a datetime that the author wrote with no offset: see
  [what is read in which zone](#what-is-read-in-which-zone);
- adding and subtracting periods, by `+`, `-` and `addPeriod()`;
- `today()` and `startOfDay()` and the like;
- rounding a datetime by a period, `floorClock()` and `ceilingClock()`, a window whose size is a period, and a period
  that is the size of a join's `within`;
- the parts of a datetime, as `hour()`, and `timeOfDay()`, `daysBetween()` and `periodBetween()` of datetimes;
- the start of the day of a date, where it is compared with a datetime and in `startOfDay()`, and the clock of
  `atTime()`;
- the day of a datetime, in `date()`;
- `formatDatetime()`, a datetime that is shown as a result with no function, as in a column of a table, a download or
  a list, and a column with a Date Time format that has no zone of its own.

It is not used where no calendar and no clock is read: a duration that is added to a datetime, rounding by a duration,
`sinceEpoch()` and `fromEpoch()`. Stored data is never read in it.

A datetime that is shown as a result with no format function is in its default form in the context zone, always with
`Z` or its offset. Text that no query makes, as an audit record, stays in UTC with `Z`. See
[Display and formatting](#display-and-formatting).

#### A time zone given to a function

There is one rule for zones. Every operation that depends on a zone takes a zone as its last argument, which can be
left out. When a zone is given it is used, and otherwise the context zone is.

- **An operator has no place for a zone**, so `Time + P1D`, `Time - P1D`, and a date that is widened in a comparison,
  as `Date < Time`, always use the context zone. For another zone, write the function:
  `addPeriod(Time, P1D, 'Europe/Paris')`, or `Time < startOfDay(Day, 'Europe/Paris')`.
- It can be any expression that gives text, so a field gives each row its own.
- **A zone that is a constant is checked when the query is compiled.** One that is unknown, or blank, `''`, is refused
  then. A blank one once meant UTC in `parseDate()` and `formatDate()`, and the upgrade writes a saved one as `'UTC'`:
  see [Checker and upgrade](#checker-and-upgrade).
- **A bad zone from a field is an error for the row**, which names it. It never falls back to the context zone.
- **A zone from a field, or from any value that isn't a constant, that is null or blank gives null.** A zone that is
  itself an error gives that error. A value that is null gives null whatever the zone.
- **A zone is refused where it can't apply.** That is so with a date, as a date has no zone: in `date(Date, zone)`, in
  a part of a date, as `year(Day, zone)`, in `addPeriod(Day, P1M, zone)`, in `startOfMonth(Day, zone)` and in
  `date('2024-07-01', zone)`. The exception is where a date becomes a datetime and the zone picks the instant, in
  `startOfDay()` and in `atTime()`. It is so where the text gives its own instant: beside constant text that has an
  offset or a zone in brackets, and beside a pattern that has `{offset}` or `{zone}`. It is so where no clock is read:
  for a datetime or a duration that is rounded by a duration, in `datetime(Time, zone)` and in `sinceEpoch()`.
- **A zone is told from another optional argument by its type.** A zone is text, and text is never read as another
  type in an argument of a function, so `startOfDay('UTC')` is the start of today in UTC, and
  `floor(Time, P1D, 'UTC')` has a zone and no origin.
- There is no `inZone(zone, expr)`. Every operation that depends on a zone has a form with a zone, so it would be a
  second way to say the same thing, with rules of its own.

#### Names of time zones

A time zone that is written as the argument of a function, or as the zone of a query, a rule, a report, a preference
or a column's format, has three forms only, and is spelled exactly, so that a zone has few spellings.

| Form | As |
| --- | --- |
| `'UTC'` | |
| A fixed offset, `'±hh:mm'` | `'+01:00'`, `'-05:30'`. `'+00:00'` is a zone, and is UTC. An offset is at most 18 hours either way. |
| An id of the tz database of the form Area/Location | `'Europe/London'`. The location can itself hold a slash, as `'America/Argentina/Buenos_Aires'`. The area is Africa, America, Antarctica, Arctic, Asia, Atlantic, Australia, Europe, Indian or Pacific. An id of that form can be a link, as `'Asia/Calcutta'`, since ids are renamed between releases. |

Anything else is refused when the query is compiled, with a hint. Case matters, so `'utc'` and `'europe/london'` are
refused, each with its spelling.

| Written | Hint |
| --- | --- |
| `'GMT'`, `'UCT'`, `'Zulu'`, `'Greenwich'`, `'Etc/UTC'` | `'UTC'` |
| `'Etc/GMT+1'` | Its offset, `'-01:00'`, as the sign of an `Etc` id is reversed |
| `'Z'` | `'UTC'` |
| `'GMT+1'`, `'+0100'`, `'+01'` | `'+01:00'`, as a fixed offset has its one spelling. Only an `Etc/` id has its sign reversed. |
| `'-00:00'` | `'UTC'` |
| `'CET'`, `'EST'`, `'EST5EDT'`, `'BST'`, and any other id | To name a place or an offset, as such a name doesn't say which place's changes of the clock it follows, if any |

- **A zone in data is read more widely**, as data can't be corrected: a zone in brackets after the text of a datetime,
  a zone that `{zone}` reads in a pattern, and a zone that comes from a field. Each can be any id of the tz database,
  spelled exactly; `Z`; or an offset in any form that the [reader of datetimes](#the-reader-of-datetimes) takes, alone
  or after `UTC`, `GMT` or `UT`.
- A zone needn't be a constant, as a field can hold one for each row.
- **A zone is picked in the three forms only**, in a preference, on a rule or a report and in a column's format. One
  that was saved in another spelling is written in its new one when Stroom is upgraded: `GMT` becomes `UTC`, an offset
  becomes `±hh:mm`, and a short name, as `CET`, becomes the place that it links to, with a warning. A preference has
  no row on the Saved Query Problems screen, so it is changed at the upgrade and the change is logged. See
  [Checker and upgrade](#checker-and-upgrade).

#### What is read in which zone

A datetime is an instant, so a zone matters only when text with no offset is read, and when a calendar or a clock is
needed.

| Text with no offset | Is read in |
| --- | --- |
| What the author of the query wrote: constant text, text given to a function in the expression, a column of `eval` that is a constant, a query parameter, the value of a term and the ends of a time range | The context zone |
| The text of a field that `parseDatetime()` reads | The context zone, as the author chose to read it there |
| Either of those, where the function names a zone, as `datetime('2024-07-01T09:30', 'Europe/London')` and `parseDatetime(X, 'iso', 'Europe/London')` | That zone |
| Stored data: text that is read as a field's declared type, when it is indexed or when it is read, and a line of a dictionary | The zone that its source declares, or UTC where it declares none, and never the context zone, so that a stored value never depends on who reads it |
| What is typed in a column's filter or written in its conditional formatting rules | The zone that the column is shown in, which is that of its Date Time format, or else the context zone. See [Quick and column filters](#quick-and-column-filters). |

- Only where the text came from matters.
- **An offset in the text gives the instant.** A zone is refused beside constant text that has an offset or a zone in
  brackets, and beside a pattern that reads one, as it could never apply. Where the text of a field is read with no
  pattern, or with `'iso'`, a zone that is given is used only for the rows whose text has neither.
- Date-only text that is compared with a datetime field is the start of that day in the zone that the text is read in.
- Text that is read in a zone is the reading of a clock there, and is made an instant by one rule: see
  [below](#reading-a-clock-in-a-zone).
- **A day or time that doesn't exist**, such as 30 February, is never read, and never taken as the last day of the
  month: not in constant text, by a `parse…()` with or without a pattern, or by any pipeline, index, lookup or store
  that reads dates. The date functions of XSLT that are given a pattern are the exception, and are as they were.

#### Reading a clock in a zone

One rule turns every reading of a clock into an instant. A reading that happens twice, where the clocks go back, is
the earlier. A reading that the clocks skip, where they go forward, moves forward by the length of the gap.

- The rule covers `atTime()`, text with no offset that is read in a zone that is given or in the context zone, a zone
  in brackets, and `{zone}` in a pattern.
- In `Europe/London`, `2024-10-27T01:30` happens twice, and is 01:30 BST, which is `00:30Z`. `2024-03-31T01:30` is
  skipped, and is 02:30 BST, which is `01:30Z`.
- **Constant text whose reading is skipped, or happens twice, gets a hint** when the query is compiled. It is not
  refused, as the context zone differs from user to user: `datetime('2024-03-31T01:30', 'Europe/London')` is 02:30
  BST, with a hint.
- **Two things keep rules of their own.** `addPeriod()` keeps the datetime's own offset: see
  [calendar steps](#calendar-steps). A multiple of rounding is one instant: see
  [origins and clock changes](#origins-and-clock-changes).
- **The start of a day** is the instant of its midnight on the clock of the zone, and is one instant, as every
  multiple is: the earlier where midnight happens twice, and the moment of the change where the clocks skip it, as on
  26 April 2024 in Cairo.

#### Rules and reports

An analytic rule and a report have a time zone, on their Settings tab. With none set, it is UTC. It is never the
preference of a user, as nobody is present when it runs.

- **The box** offers UTC, a zone by its name and an offset, which are the three forms of a zone. It doesn't offer
  Local, which is a browser's and means nothing on a server. The server setting `stroom.analytics.timezone`, in which
  only the dates of detections were written, is removed.
- It is the context zone of the rule's or the report's query, unless the text of the query sets one: its text with no
  offset, `startOfDay()` and the like, rounding and periods.
- It covers what is written: see [Display and formatting](#time-zones-and-offsets-in-output).
- It covers the cron schedule, so `0 9 *` is nine o'clock there, through a change of the clocks. Frequency and instant
  schedules have no zone, and a cron schedule of anything else, as a job, is in UTC. The times of a schedule are shown
  in the zone of its rule or report.
- **A zone that can't be used**, as one that an import brings in a spelling that isn't read, is UTC, and a warning is
  logged when it happens. A zone that was saved in another spelling is written in its new one when Stroom is upgraded,
  as [any zone that is picked](#names-of-time-zones) is. One that has no spelling to be written in, as an id that the
  tz database doesn't have, is listed on the Saved Query Problems screen as an error, for a person to pick a zone: see
  [Checker and upgrade](#checker-and-upgrade).
- **A rule or a report that was saved before these rules keeps UTC.** Everything in one ran in UTC, in every clause
  and in its time range, so the upgrade leaves its zone as UTC and its results don't change.
- **A scheduled rule or report uses its scheduled time as `now()`**, so running it again for the same time gives the
  same result.
- **For a rule that matches items as they arrive**, a run is one evaluation for one item: every `now()` within it is
  the same instant. Its zone is the rule's own, or else UTC.
- **A rule's or report's query that is run in its editor** is in the time zone that the rule or report would use, and
  not that of whoever runs it, so its `startOfDay()` groups rows as a real run does. It uses what the editor shows,
  saved or not, as it previews the rule or report that Save would make.
- Not covered: the preview of a schedule uses the zone that was last saved, not one chosen since.

### The time now

`now()` is the datetime now. The starts of the current hour, day and so on are named `startOf…()`, which says what
they give, and leaves the names `hour()`, `month()` and `year()` for the parts of a datetime. Each takes a datetime,
which is `now()` when it is left out, and gives the start of its hour, day, week, month, quarter or year on the clock
of the zone that is given, or of the context zone.

| Function | Gives |
| --- | --- |
| `now()` | The datetime now |
| `today([zone])` | The date now, in the zone |
| `startOfHour([x][, zone])` | A datetime: the start of the local hour. It is `floorClock(x, 1h)`. A date is refused. |
| `startOfDay([x][, zone])` | A datetime, always. Of a datetime it is `floor(x, P1D)`. Of a date it is how a date becomes a datetime: the start of that day. |
| `startOfWeek([x][, zone])`, `startOfMonth([x][, zone])`, `startOfQuarter([x][, zone])`, `startOfYear([x][, zone])` | `floor(x, P1W)`, `floor(x, P1M)`, `floor(x, P3M)` and `floor(x, P1Y)`. A datetime gives a datetime. A date gives a date, and a zone with it is refused. |

- `Time > startOfDay() - 1w` is everything since 168 hours before today's midnight.
- **A week starts on a Monday**, as in ISO 8601, and a quarter in January, for these, for rounding, for windows and
  for the parts of a date. It is not a setting. Another start is given by an origin: see [Rounding](#rounding).
- **A zone can be given with or without `x`**, as the two are told apart by type: `startOfDay('UTC')` is the start of
  today in UTC, and `startOfDay(Time, 'UTC')` is the start of that datetime's day in UTC. An argument of text is
  always read as a zone. Where the only argument is a field of text, as `startOfDay(TextField)`, the query gets a hint
  when it is compiled that a value was probably meant, as `startOfDay(parseDatetime(TextField))`, and still runs.
- **`startOfDay(Time)` is `startOfDay(date(Time))`**, with one named exception: a stretch of the clock that repeats
  across midnight. In its second pass, a reading before midnight has the earlier date, though the next day's midnight
  has already passed. No zone has had such a change since 2011.
- **There is no `startOfMinute()` or `startOfSecond()`**: write `floor(x, 1m)` or `floor(x, 1s)`.
- **`startOfHour()` is the local hour**, and real hours are `floor(Time, 1h)`. The two are the same wherever the
  zone's offset is a whole number of hours and the clocks aren't changing. Where the start of the hour is skipped, or
  happens twice, it is one instant, by [the rule for multiples](#origins-and-clock-changes). So where the clocks go
  back by an hour, on the hour, the hour that repeats is one bucket of two hours.
- **A duration taken from one of these is exact.** `startOfDay() - 1d` is 24 hours before today's midnight, which is
  yesterday's midnight unless the clocks changed yesterday. Yesterday's midnight on any day is
  `startOfDay(today() - P1D)`.
- **There is no `endOf…()`.** The end of a unit is written as the start of the next, which leaves no doubt over its
  last instant: `Time < startOfMonth() + P1M` is before the end of this month. The last day of a date's month is
  `startOfMonth(Day) + P1M - P1D`. The end of a day is `startOfDay(today() + P1D)`, and the end of the day of a
  datetime is `startOfDay(date(Time) + P1D)`: the step is taken on the date, so it holds on every day.
  `startOfDay() + P1D` misses on a day whose own midnight the clocks skip. For any unit, take the step on the date:
  the end of the month of `Time` is `startOfDay(startOfMonth(date(Time)) + P1M)`.
- **A date point with no `startOf`**, as `day()`, `week()`, `month()` and `year()` with no argument, is refused, with
  the new spelling as its hint, so the old `day()`, the start of today, is never read as `day(x)`, the day of the
  month.
- **A search works them out once**, from the time that it started, so every use of `now()` in one query is the same
  instant, and every row sees the same time. Where there is no such time they are an error.
- **A matcher that lives longer than a search**, as those of receipt rules, retention and the task list, follows the
  clock: it works `now()` and the like out again each second, in a constant expression of a term and in a condition
  item. One that is given a time to keep, as a search is, keeps it.
- Times that Stroom makes of its own, such as `now()`, are whole milliseconds.

### Arithmetic

| | Types | Result |
| --- | --- | --- |
| `+` `-` | Datetime and duration | Datetime, exactly that much later or earlier, with no zone, so `Time + 1d` is 24 hours later |
| `+` `-` | Datetime and period | Datetime, by the calendar of the context zone: it is [`addPeriod()`](#calendar-steps) |
| `+` `-` | Date and period | Date: `date('2024-01-31') + P1M` is 29 February 2024, and `date('2024-03-30') + P1D` is 31 March 2024 |
| `+` `-` | Date and duration | Refused, with a hint that offers three meanings: see below |
| `-` | Datetimes | Duration, the exact time between two instants |
| `-` | Dates | Period, of days only and never of months: `date('2024-03-10') - date('2024-03-01')` is `P9D` |
| `-` | A datetime and a date, either way round | Refused, with a hint that offers two meanings: see below |
| `+` | Two datetimes, or two dates | Refused |
| `+` `-` | Durations | Duration |
| `+` `-` | Periods | Period |
| `*` | Duration and number | Duration, rounded to the nanosecond |
| `*` | Period and a whole number | Period, with each part multiplied: `3 * P1M3D` is `P3M9D` |
| `/` | Duration and number | Duration, rounded to the nanosecond |
| `/` | Durations | Double, so `Elapsed / 1h` is hours and `(now() - Time) / 1d` is days of 24 hours |
| `%` | Durations | Duration, with the sign of the first, as for numbers: `100m % 1h` is `40m`, and `-100m % 1h` is `-40m` |
| `-` or `+` with nothing before it | Duration or period | The same type |
| `abs()` | Duration | Duration. Of a period it is refused, as a period of mixed signs has no size, with the hint `abs(daysBetween(a, b))`. |

A duration behaves as a number with a unit: anything that keeps the unit is allowed, and anything that doesn't is
refused when the query is compiled.

- **The duration or period can be on either side of `+`, and of `*`**: `1h + Time` is `Time + 1h`, `P1D + Day` is
  `Day + P1D`, and `n * P1M` is `P1M * n`. A duration or a period less a date or a datetime, as `1h - Time` and
  `P1D - Time`, is refused, with a hint that turns it round, as `Time - 1h`.
- **Anything else is refused**, with what to write: a number with a datetime, a duration or a period, as
  `Time + 1000`, `Time / 1000`, `1h + 5` and `Elapsed > 1000`; a number divided by a duration; a duration multiplied
  by a duration; a period with a duration; a period that is divided, or in `%`; and `%` of a duration with a number,
  whose hint is `Elapsed % (n * 1ms)`.
- **Days, weeks and smaller units add up as durations**: `1d + 2h` is `1d2h`, and `Time + 1d + 2h`, `Time + (1d + 2h)`
  and `Time + 26h` are the same on every day.
- **A period and a duration don't add**, as `P1M + 2h` and `P1D + 2h`, with no datetime. Each is refused, as a period
  has no length. `Time + P1M + 2h` is allowed, as each is added to the datetime in turn, from left to right. So
  `Time + P1D + 2h` can differ from `Time + 2h + P1D` across a change of the clocks.
- **A period is not divided**, by a number or by a period, as `P1M / 2` has no meaning: `P1M / 2`, `P1M % 2`,
  `Elapsed / P1M` and `Elapsed % P1M` are refused.
- **A period is multiplied by a whole number only.** The number can be a double or a decimal whose value is whole:
  `2.0 * P1M` is `P2M`. A number that isn't whole is refused for a constant, as `P1M * 2.5` is, and is an error for
  the row where it comes from a field. A result that doesn't fit is an error for the row.
- **A duration multiplied or divided by a number** is worked out exactly and rounded to the nanosecond: `10ms / 3` is
  3,333,333 nanoseconds. Wherever a result is rounded to the nanosecond, a tie goes up, towards plus infinity, so
  `-0.5ns` is `0ns`.
- **Dividing by zero.** A duration divided by the number zero, and `%` by `0s`, is refused for a constant and is an
  error for the row otherwise. `Elapsed / 0s` is a number, and follows the rule of numbers. This is the rule of the
  operators `/` and `%`, and not of a total.
- **Dividing and `%` of durations** need nothing special for days: `36h / 1d` is 1.5, `Elapsed % 1d` is the duration
  since the last whole 24 hours and `3d % 2d` is `1d`.
- **Arithmetic of constants that fails is refused when the query is compiled**, with the message that the row would
  have had: `1h / 0`, `1h % 0s` and a result that is out of range.
- **A duration added to a datetime needs no time zone.** In London 09:00 on 30 March 2024 `+ 1d` is 10:00 on 31 March,
  as the clocks go forward in between, and it is the same instant as `+ 24h`.
- **A datetime less a datetime is the exact time between two instants**: `EndTime - StartTime` is `2h30m`, and
  `now() - EventTime` is how old an event is.
- **A date and a duration are refused**, whatever the duration, as `Day + 1d` or `Day + 9h` could mean three things.
  The hint offers each: the next day is `Day + P1D`; a time on that day is `atTime(Day, 9h)`; and time that has passed
  since the start of the day is `startOfDay(Day) + 9h`.
- **A date less a date is a period of days**, so that `d1 + (d2 - d1)` is always `d2`, and a date with a period stays
  a date. A number would have no unit, and a duration would bring in hours and a zone. So a difference of dates isn't
  compared with a number: `End - Start > 30` is refused, with the hint that an ordered period gets, which names
  `daysBetween()`. The years, months and days between two dates are `periodBetween()`.
- **A date and a datetime are never mixed in arithmetic.** `Time - Day` and `Day - Time` are refused, and the hint
  offers `Time - startOfDay(Day)`, which is a duration, and `date(Time) - Day`, which is a period of days.
- Arithmetic with a null is null. A result that is out of range is an error for the row, and never wraps: a date or a
  datetime outside the years 0001 to 9999, a duration of more than about 292 billion years, and a period with more
  months or days than it holds.
- **Nothing here is made one type with another.** A date widens to a datetime only in
  [a comparison](#a-date-compared-with-a-datetime). A period and a duration are never one type, so `if(x, P1M, 30d)`
  is refused. Days and hours are one type already, so `greatest(90m, 1d)` is `1d`. See
  [Functions and operators](#one-type), which has totals and `sign()` too.

#### Calendar steps

`Time + 1d` is 24 hours later, so it is not always the same time on the next day. A step of the calendar is a period,
and `addPeriod(x, period[, zone])` makes it: it moves a datetime by a period on the clock of the zone that is given,
or of the context zone. The period has its signs. It is applied to the reading of the clock in a fixed order:

1. Take the datetime's local date and time in the zone.
2. Add the years and months. A day that the month doesn't have becomes its last day, so 31 January 2024 with `P1M` is
   29 February 2024.
3. Add the days.
4. Turn the local result back into an instant, once. A time that the clocks skip moves forward by the length of the
   gap. A time that happens twice keeps the datetime's own offset where that is still valid, and otherwise is the
   earlier, so adding `P0D` never moves a datetime.

- **The operators are this function.** `Time + P1D` is defined as `addPeriod(Time, P1D)`, and `Time - P1D` as
  `addPeriod(Time, -P1D)`, so the operator and the function can't differ. An operator has no place for a zone, so it
  steps in the context zone.
- **Taking a period away** negates each of its parts and adds. There is no `subtractPeriod()`: give a negative period,
  as `addPeriod(now(), -P1M, 'UTC')`.
- **Two things follow, and are meant.** `(d + P1M) + P1M` isn't always `d + P2M`, as the end of a month can clamp, so
  adding a month and then taking it away may not give the same day. And `Time + P1D + 2h` can differ from
  `Time + 2h + P1D` across a change of the clocks.
- **The clock stays the same.** In London, 09:00 on 30 March 2024 `+ P1D` is 09:00 on 31 March, 23 hours later. A week
  of a period is 7 such days.
- **Of a date, `addPeriod()` gives a date**, as `Date + P1M` does, and a zone is refused.
- **A number of steps that comes from a field** is a period multiplied by it: `Time + n * P1D`, `Day + n * P1D`, which
  is a date, and `Time - n * P1M`. A value of `n` that isn't whole is an error for the row.
- A datetime is an instant and holds no zone, so there is no zone of its own to follow: even where it was written with
  an offset, a period steps the calendar of the zone that is given, or of the context zone.
- Kusto's `datetime_add(unit, n, time)` and SQL's `DATEADD` are refused, with the advice to write `addPeriod()`, as
  `Time + n * P1M` or `Time + n * P1D`, or `Time + n * 1d` for exact days.

### Constant values and time ranges

There is no form of its own for a date or a time that is typed. The value of a term of a date or a datetime field in
an expression tree, each end of a time range, a parameter that is read for a datetime field, and what is typed in a
dashboard's Date Time input or in the box of a Date Time column, is one of two things.

- **Constant text**, which is read as the type of the field by the [reader](#reading-text) of that type:
  `2024-07-01T09:30:00Z`. With no offset it is read in the context zone. Date-only text for a datetime field is the
  start of that day, with the hints of [a date compared with a datetime](#a-date-compared-with-a-datetime). A zone in
  brackets is read. Bad text is refused, as an hour of 24 and a day that the month doesn't have are, with what to
  write.
- **A constant expression**, of no fields and no aggregates, that gives a date or a datetime: `now() - P1D`,
  `startOfDay() - 1w`, `floor(now(), 1h)` or `datetime('2024-03-01T00:00Z') + 1d`. It is StroomQL, and means what it
  means everywhere. So its `startOfDay()` is in the context zone, a period in it follows that zone's calendar, and
  days and weeks of a duration in it are 24 and 168 hours: `now() - 1d2h`, `now() - 1d - 2h` and `now() - 26h` are the
  same, and a step by the calendar is `now() - P1D`.

- **A typed term saves its value as constant text in the default form of its type**: a datetime always with `Z` or an
  offset, and a date as `2024-07-01`. A value that is relative stays the text of its expression. See
  [Comparisons and nulls](#comparisons-and-nulls).
- **A number is not a datetime.** Milliseconds, as in `1719820800000`, are refused with
  `fromEpoch(1719820800000 * 1ms)` suggested, and `startOfDay() + 5000` with the advice to give it a unit, as in
  `5000ms`.
- **Also refused**, each with what to write: a duration or a period alone, and a field or an aggregate.
- Text in quotes on a datetime field is one value, and is never split at its commas. The values of `between` and `in`
  are split so that an expression, as `floor(now(), 1d)`, is kept whole.
- "No upper limit" is never written as a value: the term is left out. A limit outside the years 0001 to 9999 excludes
  nothing, so is left out too.
- A value can have a part of a millisecond, and so can an end of a time range. It is never refused for it and never
  cut. A store that holds whole milliseconds is given the bound that finds the right rows: see
  [Data sources](#data-sources).
- **A dashboard's Date Time input** takes what the value of a term takes, a date included, and refuses what one
  refuses.
- **A saved value is rewritten when Stroom is upgraded**, so that it is the instant that it was. A saved time range
  became `where` terms on the time field of its source, so it is rewritten as a `where` term on that source is. Text
  with no offset on a source that read it in UTC is given its `Z`. A date point and the steps after it were in UTC, so
  `day() - 1w` becomes `startOfDay('UTC') - 1w`, and `now() - 1M` becomes `addPeriod(now(), -P1M, 'UTC')`. A step
  after text of a datetime goes by the zone of that text. The time range of a rule or a report needs no zone, as UTC
  stays its context zone. See [Checker and upgrade](#checker-and-upgrade).

**Fields of days.** A date field holds a day of the calendar, and only a source that truly holds one declares it. A
typed comparison of a date field with a datetime is at the start of each day in the context zone, whatever the source,
so a source that narrows by its own midnights is checked by Stroom. The term editor gives a date field only a date,
and datetime text against a date field is refused, so a datetime against a date field is written in StroomQL:
`where Day > now()`. A day that a source gives in a column of datetimes is its midnight in the zone that the source
declares, or else in UTC.

### Rounding

`floor(x, size[, origin][, zone])`, `ceiling(x, size[, origin][, zone])` and `round(x, size[, origin][, zone])` move a
date, a datetime or a duration onto a multiple of a size. With a number as their second argument, or none, they round
numbers: see [Functions and operators](#functions-and-operators).

The value and the size set the type of the result.

| `x` | `size` | Result |
| --- | --- | --- |
| Date | Period | Date: `floor(Day, P1M)` is the 1st of its month |
| Date | Duration | Refused, as a date has no time of day, with the hint `floor(startOfDay(Day), 6h)` |
| Datetime | Period or duration | Datetime |
| Duration | Duration | Duration, on a multiple counted from zero: `floor(Elapsed, 1m)` |
| Duration | Period | Refused |

- **A size** is a duration or a period, and is more than zero. There is no smallest size. A size that is a period has
  exactly one of its months or its days not zero, and positive: `P1D`, `P2W`, `P3M`, `P1Y` and `P18M` are sizes, and
  `P1M1D`, `P0D` and `-P1M` are not.
- **A size needn't be a constant.** One outside these limits, as one that is zero or negative, or a period of both
  months and days, is refused for a constant, and is an error for the row otherwise. A null size gives null. Text is
  refused: read it, as in `floor(x, parseDuration(param('by')))`.
- **`floor()`** is the multiple at or before the value, towards the past for a datetime and towards minus infinity for
  a duration.
- **`ceiling()`** is the multiple at or after it, so a value that is on a multiple stays there.
- **`round()`** is the nearer of the two, and goes up at a tie: by real time for a datetime, by length for a duration,
  and by days for a date. So to a month, 12:00 on 15 February 2024 goes up and 12:00 on 15 January goes down, and on a
  day of 25 hours the middle is 12.5 hours after midnight.
- **The origin and the zone are each optional, and are told apart by type**: a zone is text, and an origin is a date,
  a datetime or a duration. Text is never read as another type in an argument, so neither can be taken for the other,
  and there is no `null()` to hold a place. The zone stays last. `floor(Time, P1D, 'UTC')` has a zone and no origin,
  and `floor(Time, P1W, date('2024-01-07'), 'Europe/Paris')` gives weeks from Sunday on the calendar of Paris.
- **A zone is taken only where one is used**, by a datetime that is rounded by a period. Elsewhere it is refused: for
  a datetime or a duration that is rounded by a duration, and for a date that is rounded by a period.
- **A bucket is half-open**: it holds its start and not its end. So there is no function for the end of a month: see
  [The time now](#the-time-now).

#### Counting multiples

A duration knows no calendar and no zone, so a datetime that is rounded by a duration is counted on the timeline. A
period follows the calendar, so a datetime that is rounded by a period is counted on the local calendar of the zone
that is given, or of the context zone. The count goes by the type of the size, and never by its value: `1d` and `P1D`
are counted differently, though both are a day.

| Size | Counted | Counted from, with no origin |
| --- | --- | --- |
| A duration | On the timeline, with no zone | Monday 1970-01-05T00:00Z. So `1h` falls on the hour in UTC, `1d` at midnight in UTC and `1w` on a Monday in UTC. A size that doesn't divide a day, as `7h` or `50m`, runs on across days. |
| `PnD` | On the local calendar | Days from Monday 5 January 1970 |
| `PnW` | On the local calendar | Weeks from Monday 5 January 1970, so weeks start on a Monday |
| `PnM` | On the local calendar | Months from January 1970, so `P3M` gives quarters from January, and `P5M` runs on across years |
| `PnY` | On the local calendar | Years from 1970 |

- **`floor(Time, 1d)` is always 24 hours long**, and starts at midnight in UTC. `floor(Time, P1D)` is the local day,
  which is 23 or 25 hours long where the clocks change by an hour. Buckets of local days are written with `P1D`.
- **A hint for `d` and `w`.** `floor()`, `ceiling()` or `round()` of a datetime by a whole number of `d` or `w` gets a
  hint when the query is compiled, if the context zone isn't UTC: it gives days or weeks of UTC, and `P1D` or `P1W`
  gives local ones. The query still runs.
- In a zone whose offset isn't a whole number of hours, as India's +05:30, `floor(Time, 1h)` falls at half past the
  local hour. `startOfHour()` gives the local hour.
- A date is rounded by a period on its own days, with no zone: `floor(date('2024-03-15'), P1M)` is 1 March 2024.

#### Origins and clock changes

- **An origin** is the value that multiples are counted from instead: `floor(Time, P1W, date('2024-01-07'))` starts
  weeks on a Sunday, and `floor(Day, P1Y, date('2024-04-01'))` gives financial years from 1 April. An origin is
  a constant, so a third argument that is worked out for each row is read as a time zone.
- **The type of an origin follows what is rounded.** A duration that is rounded by a duration takes a duration. A
  datetime that is rounded by a period takes a date or a datetime. A date that is rounded by a period takes a date: a
  datetime is refused, with the hint `date(Origin[, zone])`, so a date that is rounded by a period never uses a zone.
  A datetime that is rounded by a duration takes a datetime: a date is refused, with the hint
  `startOfDay(Origin[, zone])`.
- **Each multiple is the origin with a whole number of the size added, clamped on its own**, so multiples never drift:
  from an origin on 31 January, multiples of a month fall on 29 February 2024, 31 March and 30 April.
- **On the local clock each multiple is one instant.** A multiple of a period is a reading of the local clock, and
  where the clocks change a reading can be skipped or can happen twice. A multiple that the clocks skip is the moment
  of the change. A multiple that happens twice is the earlier of the two. `floor()` is the last multiple at or before
  the value, and `ceiling()` is the first at or after it, so `floor()` is never after the value and `ceiling()` is
  never before it. `round()` picks the nearer of the two by real time.
- Take London on 31 March 2024, when 01:00 GMT becomes 02:00 BST, and days that are counted from an origin at 01:30.
  That day's multiple falls in the hour that is skipped, and is 02:00 BST.
- **Durations have no such cases**, as the timeline has no gaps.
- `addPeriod()` and `atTime()` are asked for a reading of the clock and not for a multiple, and follow other rules:
  see [reading a clock in a zone](#reading-a-clock-in-a-zone) and [calendar steps](#calendar-steps).
- **A day on which the clocks go back is one bucket**, 25 hours long where they go back by an hour, wherever in the
  day the change falls. Where midnight itself happens twice, as in Havana, the day starts at the earlier.
- **`floor(Time, P1D) + P1D` is the next midnight**, with one named exception: a day whose own midnight the clocks
  skip. Its multiple is the moment of the change, as 01:00, and a day later is 01:00 too. Under today's rules midnight
  is skipped on at most one day a year in five zones: Cairo, Santiago, Beirut, Havana and the Azores. Past data has
  more. The end of a day is always `startOfDay(date(Time) + P1D)`.
- A day that a zone skips whole, as 30 December 2011 in Samoa, has its multiple at the moment of the change, which is
  the start of the next day, so nothing is in it.

#### Buckets on the local clock

`floorClock(x, size[, start][, zone])` and `ceilingClock(x, size[, start][, zone])` move a datetime onto a boundary
that is counted by readings of the local clock, in the zone that is given or in the context zone. `floor(x, 8h)`
counts real hours, and `floorClock(x, 8h)` counts readings of the local clock.

- **The size** is a positive duration that divides 24 hours, as `15m`, `90m` or `8h`.
- **The start** is a duration from `0s` up to, and not including, `24h`, and is `0s` when it is left out. The
  boundaries are the start and every reading that is a whole number of the size from it, the same on every day:
  `eval Shift = floorClock(Time, 8h, 6h)`, and then `group by Shift`, gives shifts that start at 06:00, 14:00 and
  22:00.
- The start and the zone are each optional, and are told apart by type, as an origin and a zone are: the start is a
  duration, and the zone is text.
- A size or a start outside these limits is refused for a constant, and is an error for the row otherwise. A null size
  or start gives null.
- **Each boundary is one instant**, by the rule for multiples. `floorClock()` is the last boundary at or before the
  value, and `ceilingClock()` is the first at or after it. So a bucket is longer or shorter where the clocks change:
  in London the shift that starts at 22:00 is 9 hours long on the night that the clocks go back, and 7 on the night
  that they go forward.
- Only a datetime is taken. A date is refused, as it has no time of day. There is no `roundClock()`.
- `startOfHour(x)` is `floorClock(x, 1h)`, and is kept as a named shorthand, as `startOfDay()` is.

**Names that are not functions.** `floorDay()`, `ceilingHour()`, `roundMonth()` and their like, `floorTime()`,
`ceilingTime()` and `roundTime()`, and `bin()` of a date, a datetime or a duration, are refused, each with what to
write, as `floor(x, P1D)` and `floor(x, size)`. The upgrade rewrites the saved uses of those that old Stroom had: see
[Checker and upgrade](#checker-and-upgrade).

### Windows

A `window` has a size, and can have an advance and an offset: `window EventTime by 1h advance 15m`,
`window EventTime by P1D offset 6h`. Each is a constant, and is a duration or a period. The size and the advance are
sizes as [`floor()`](#rounding) takes them: more than zero, and for a period with only one of months or days, so
`P1M1D` is refused. There is no smallest size. A mistake is refused when the query is compiled, with the reason.
[Grammars](#clauses-and-their-order) has how the clause is written.

**A `window` counts as `floor()` does**, in the context zone. `window Time by S offset O` counts exactly as
`floor(Time, S, origin + O)` does, where the origin is the one that `floor()` counts from when none is given. So a
query that moves from grouping by `floor(Time, P1D)` to a window keeps its buckets. There is no `origin` keyword. The
count goes by the type of the size, as it does in rounding.

| Size | Windows | Counted from |
| --- | --- | --- |
| A duration, as `5m`, `1h`, `1d` and `1w` | On the timeline, with no zone, so `1h` breaks on the hour in UTC, `1d` is 24 hours from midnight in UTC, and `1w` is 168 hours from a Monday in UTC | Monday 1970-01-05T00:00Z |
| `PnD`, `PnW` | Days and weeks of the local calendar, from local midnight to midnight, so a window of `P1D` is 23 or 25 hours long where the clocks change by an hour, and weeks start on a Monday | Monday 5 January 1970 |
| `PnM`, `PnY` | Months and years of the local calendar, from the 1st of a month | January 1970 |

- **`by P1D` is the local day, and `by 1d` is 24 hours** from midnight in UTC.
- A window includes its start and not its end. `windowStart()` and `windowEnd()` give them. With no advance,
  `windowEnd()` is the start of the next window, which is the next multiple of the size, so windows never overlap and
  leave no gap. With an advance, the next window starts before this one ends, and `windowEnd()` is the start of the
  window that is the size divided by the advance later, so it is a multiple of the advance too. That is the start
  with the size added, other than where a multiple is clamped or the clocks move it. So every row is in the same
  number of windows, and no moment is in none.
- Where the clocks change, windows of a period start where the multiples of [rounding](#origins-and-clock-changes)
  are: each start is one instant, the moment of the change where the clocks skip it, and the earlier where it happens
  twice. Windows of a duration have no such cases.

**An offset** moves every start later.

- **Beside a size that is a duration, the offset is a duration**: `by 1h offset 15m`.
- **Beside a size that is a period, it is a period**, so an offset of days works beside a size of months:
  `by P1M offset P14D` starts each window on the 15th, and `by P1Y offset P3M` on 1 April. It can have both months and
  days, as `by P1Y offset P3M14D`, which starts each window on 15 April, as the origin with the offset added is one
  date.
- **Beside a size that is a period, it can also be a duration that is the reading of a clock**, from `0s` up to, and
  not including, `24h`, which sets the time of day of the origin: `by P1D offset 6h` starts each window at 06:00 on
  the local clock, every day.
- **A negative offset is refused**, with the positive spelling as its hint, as `18h` for `-6h` beside a size of a day.
- **An offset that isn't less than its size is refused**, wherever the two can be compared: a duration with a
  duration, days with days and months with months. The limit is against the size, with or without an advance.
- **An offset has one of these forms only**, so a week from Sunday at 06:00 can't be written as a window. This is a
  named limit of `window`: use `floor()` with an origin that is a datetime.

**An advance** makes windows that overlap. Windows start on the multiples of the advance, counted in the same way, and
each runs to the start of the window that is the size divided by the advance later.

- **The advance is of the same kind as the size.** A period beside a period is allowed where the two are in the same
  part, as `by P1W advance P1D` and `by P1Y advance P1M`. A duration beside a size that is a period is refused, with a
  hint to write the size as a duration, as `by 24h advance 1h`.
- The size is a whole number of advances, and an advance is not more than the size.
- **The number of windows that one row falls in is capped.** It is the size divided by the advance, and where the
  query has `lag()` or `lead()`, times one more than the number of their different distances. A query that needs more
  than the cap, which is 100 unless it is set, is refused when it is compiled. With no smallest size, this is what
  guards against a small advance.

A saved `window` is rewritten when Stroom is upgraded, so that its windows stay where they were: a size in `d`, `w`,
`M` or `y` becomes a period, and where the count now starts from another day an offset is written, as `by 7d` becomes
`by P7D offset P3D`. See [Checker and upgrade](#checker-and-upgrade).

**A join's `within`** is written `within <size> after | before <time field>`.

- **The size** is a duration or a period, and is a positive constant. A period with several parts of one sign, as
  `P1M1D`, is a size here, and one of mixed signs is refused.
- **The anchor** is the time field that the clause names, a field of the first source, which is the left side of the
  join.
- **With `after`**, the window runs from the anchor to the anchor with the size added. **With `before`**, it runs from
  the anchor less the size to the anchor.
- **Only the far bound is worked out**, as `+` and `-` work it out. A duration is exact, so `within 1d` is within 24
  hours. For a period it is `addPeriod(anchor, p)` with `after`, and `addPeriod(anchor, -p)` with `before`, in the
  context zone: `within P1M`.
- **A duration beside an anchor that is a date is refused**, with the hint `within P1D`.

The rest of `window` is in `stroom-query/WINDOW_DESIGN.md`, and the rest of a join, with both ends of `within` being
included, in [Grammars](#clauses-and-their-order) and `stroom-query/JOINS_DESIGN.md`, and the keys of a join in
[Sorts, grouping and joins](#sorts-grouping-and-joins).

### Calendar functions

These functions are named for what they do, and four rules hold for all of them.

- **A function with the name of a type is a constructor or a conversion**, as `date(x)` is. It never reads the text of
  a field.
- **`parse…()` reads text at run time**, and can fail for a row.
- **A part is named by a noun**, with `…Of…` wherever the bare word could mean two things. `day()` is the day of the
  month, which is its meaning almost everywhere.
- **A zone follows [the one rule](#a-time-zone-given-to-a-function)**: it is the last argument, can be left out, and
  is refused where it can't apply.

None takes text or a number where a time is needed: read text with `parseDatetime()`, and give a number its unit with
`fromEpoch()`. A null gives null, and an error that error.

**Conversions.**

| Function | Takes | Gives |
| --- | --- | --- |
| `date(x[, zone])` | A datetime, or a date | Its day in the zone: "on that day" is `date(Time) = date('2024-03-01')`. A date is given back unchanged, and a zone with it is refused. |
| `date(y, m, d)` | Three whole numbers | The date of that year, month and day: see [Writing values](#writing-values) |
| `startOfDay(x[, zone])` | A date | The datetime at the start of its day in the zone: see [The time now](#the-time-now) |
| `atTime(date, timeOfDay[, zone])` | A date, and a duration | The datetime when the clock of the zone reads that time on that date: `atTime(Day, 9h)` |
| `timeOfDay(x[, zone])` | A datetime | The reading of the clock of the zone, as a duration: `timeOfDay(Time) >= 9h and timeOfDay(Time) < 17h30m` |
| `sinceEpoch(x)` | A datetime | The exact time since 1970-01-01T00:00Z, as a duration, which is negative before it. Divide it by a unit for a number: `sinceEpoch(Time) / 1ms` is epoch milliseconds, and `floor(sinceEpoch(Time) / 1s)` is whole epoch seconds. |
| `fromEpoch(d)` | A duration | The datetime that long after 1970-01-01T00:00Z, for data that has epoch times in any unit: `fromEpoch(UnixSeconds * 1s)`. A result outside the range of datetimes is an error for the row. |
| `addPeriod(x, period[, zone])` | A date or a datetime, and a period | The same type, moved by the period: see [calendar steps](#calendar-steps) |
| `typeOf(x)` | Any value | The name of its type, which for these four is `'date'`, `'datetime'`, `'duration'` or `'period'` |

- **`atTime()`** takes its time of day as a duration that is the reading of a clock, from `0s` up to, and not
  including, `24h`. Outside that it is refused for a constant, and is an error for the row otherwise. A reading that
  the clocks skip, or that happens twice, follows [the one rule for readings of a clock](#reading-a-clock-in-a-zone).
  `atTime(Day, 9h)` is 09:00 on the local clock on every day of the year, where `startOfDay(Day) + 9h` is 10:00 on the
  day that the clocks go forward and 08:00 on the day that they go back.
- **`atTime(Day, 0s)` is `startOfDay(Day)`**, with one named exception: a gap that starts before midnight and runs
  past it. There `atTime()` is later, by the part of the gap that is before midnight. The only case in the tz database
  from 1800 to 2037 is Toronto, and the ids that link to it, on 30 March 1919, when the clocks went from 23:30 to
  00:30: `atTime()` gives 01:00 and `startOfDay()` gives 00:30. `startOfDay()` is the start of the day.
- **`timeOfDay()`** is `hour(x) * 1h + minute(x) * 1m + second(x) * 1s + nanosecond(x) * 1ns`, from `0s` up to, and
  not including, `24h`. It is not time that has passed. On a day that the clocks go forward, 10:00 gives `10h`, where
  `Time - startOfDay(Time)` gives `9h`. Where the clocks go back, both 01:30s give `1h30m`. On a day with no change of
  the clocks it is `Time - startOfDay(Time)`. It is the inverse of `atTime()`: `atTime(date(T), timeOfDay(T))` is `T`,
  other than for the later of a reading that happens twice. A date is refused, as it has no time of day.
- **There is no `datetime()` from numbers.** Write `atTime(date(y, m, d), duration(h, m, s))`.
- **The epoch functions take and give a duration**, and no unit as text: `fromEpoch(x * 1ms)` and
  `sinceEpoch(x) / 1ms`.

**Parts.** Each takes the value and a zone, which can be left out, and gives a whole number. A zone with a date is
refused.

| Function | Takes | Gives |
| --- | --- | --- |
| `year(x[, zone])` | Date or datetime | The year, 1 to 9999 |
| `quarter(x[, zone])` | Date or datetime | 1 to 4 |
| `month(x[, zone])` | Date or datetime | 1 to 12 |
| `day(x[, zone])` | Date or datetime | The day of the month, 1 to 31 |
| `dayOfWeek(x[, zone])` | Date or datetime | 1, which is Monday, to 7, which is Sunday, as weeks start on a Monday |
| `dayOfYear(x[, zone])` | Date or datetime | 1 to 366 |
| `weekOfYear(x[, zone])` | Date or datetime | The week of ISO 8601, 1 to 53 |
| `weekYear(x[, zone])` | Date or datetime | The year that the ISO week belongs to, which differs from `year()` near New Year: 30 December 2024 is week 1 of 2025 |
| `hour(x[, zone])`, `minute(x[, zone])`, `second(x[, zone])` | Datetime | 0 to 23, 0 to 59, 0 to 59 |
| `millisecond(x[, zone])` | Datetime | 0 to 999: the fraction of the second, cut |
| `microsecond(x[, zone])` | Datetime | 0 to 999,999: the fraction of the second, cut |
| `nanosecond(x[, zone])` | Datetime | 0 to 999,999,999: the whole fraction of the second |

- **A part always takes a value.** A part with no argument, as `hour()`, is refused, as there is no value to take the
  part of. It was once the start of the current hour, and the refusal names `startOfHour()`.
- There is no `week()`, as the week of a datetime could be its number in the year or its start: these are
  `weekOfYear()` and `startOfWeek()`.
- There is no `datePart('unit', x)`, as the unit would be text that can't be checked.
- A weekend is `dayOfWeek(Time) >= 6`.
- The names of days and months come from a pattern: `formatDatetime(t, '{dayOfWeek:name}')` and
  `formatDatetime(t, '{month:name}')`.

**Measuring between.** Arithmetic gives the exact time between two datetimes, `End - Start`, and the days between two
dates, as a period. Two functions measure more.

| Function | Takes | Gives |
| --- | --- | --- |
| `daysBetween(a, b[, zone])` | Two dates, or two datetimes | A whole number of days, for comparing: `daysBetween(Start, End) > 30`. It is negative when `b` is the earlier. |
| `periodBetween(a, b[, zone])` | Two dates, or two datetimes | The period, of years, months and days, from `a` to `b` |

- **`daysBetween()`** is how a difference of dates is compared with a number, as a period can't be compared with 30
  days. Of datetimes it counts their local dates in the zone, or the context zone, as `daysBetween(date(a), date(b))`
  does. For days of 24 hours write `(b - a) / 1d`. A date with a datetime is refused, with the hint `date(Time)`, and
  a zone with two dates is refused.
- **`periodBetween()`** keeps years, months and days. For `a` at or before `b`, the months are the count of months
  from the month of `a` to that of `b`, less one where the day of the month of `b` is before that of `a`. The days are
  those from `a` with those months added to `b`. So from 31 January 2024 to 10 March 2024 is `P1M10D`, and from 31
  January 2024 to 29 February 2024 is `P29D`.
- **Backwards it is negated.** For `b` before `a`, the result is `-periodBetween(b, a)`. So `a + periodBetween(a, b)`
  is `b` where `a` is at or before `b`, and `b - periodBetween(a, b)` is `a` where `b` is before `a`.
- Its arguments follow `daysBetween()`: datetimes use their dates in the zone, or the context zone.
- **`periodBetween()` gives a period, and never a duration.** Its days are days of the calendar, so it is added back
  to a date or a datetime and is not compared with `30d`. A count of exact units is a division: `(End - Start) / 1h`.

**Least and greatest.** `least(a, b, …)` and `greatest(a, b, …)` give the smallest or the largest of their arguments,
within one row. They take dates, datetimes or durations, and all their arguments are of one type. Periods are refused,
as they have no order. A null argument gives null. They are apart from the totals `min()` and `max()`, which run over
the rows of a group. The time that two ranges overlap is
`greatest(least(End, WinEnd) - greatest(Start, WinStart), 0s)`.

**Reading and writing text.** Each type has its own function to write it, paired with the function that reads it. One
function for all four would gain little, as the placeholders of a pattern depend on the type either way. With no
pattern each gives its default form, which always reads back.

| Function | Takes | Default form |
| --- | --- | --- |
| `formatDatetime(x[, pattern[, zone]])` | A datetime | `2024-03-01T10:00:00Z`, or with the offset of the zone, as `2024-03-01T10:00:00+01:00` |
| `formatDate(x[, pattern])` | A date | `2024-03-01` |
| `formatDuration(d[, pattern])` | A duration | `1d1h`: the short form, from days down, with no weeks |
| `formatPeriod(p[, pattern])` | A period | `P1Y2M3D`: ISO 8601, with no weeks |
| `parseDatetime(text[, pattern[, reference][, zone]])` | Text | A datetime |
| `parseDate(text[, pattern[, reference]])` | Text | A date |
| `parseDuration(text)`, `parsePeriod(text)` | Text | A duration, a period |

- **`formatDate()` takes a date, and refuses a datetime**: a datetime has no day until a zone picks one, and that
  choice must be seen. Write `formatDatetime(Time, pattern)`, or `formatDate(date(Time[, zone]), pattern)`.
  `formatDatetime(Day)` is refused in the same way, with a hint to `formatDate()` or `startOfDay()`.
- **`formatDatetime()`** writes in the zone that is given, or else the context zone. Its default form always has `Z`
  or an offset, so it is never the reading of a clock that could mean two instants, and it reads back as the same
  instant. It shows no fraction for a whole second, and otherwise 3, 6 or 9 digits, the fewest that lose nothing. A
  zero offset is `Z`.
- **`formatDuration()`** with no pattern gives the short form: 25 hours is `1d1h`, and 8 days stays `8d`. Zero is
  `0s`, and a negative is `-1d1h`, with its sign in front only.
- **`formatPeriod()`** with no pattern gives ISO 8601, with whole years taken out of the months: 14 months is `P1Y2M`.
  Zero is `P0D`. It never writes weeks, which are only a short way to write days: `P2W` is written `P14D`. A negative
  period has one sign in front, `-P1M`. One of mixed signs is written in the mixed form, where a negative part has `-`
  before its number: `P1M-3D`. Years and months are one amount and share a sign: 14 months back and 3 days on is
  `P-1Y-2M3D`.
- [Reading text](#reading-text) has what each `parse…()` reads with no pattern, and [Patterns](#patterns) what a
  pattern is.

**Names that are not functions.** Each is refused when the query is compiled, with the spelling to use.

| Written | Hint |
| --- | --- |
| `hours(n)`, `minutes(n)`, `seconds(n)`, `milliseconds(n)`, `microseconds(n)`, `nanoseconds(n)` | `n * 1h`, `n * 1m`, `n * 1s`, `n * 1ms`, `n * 1us`, `n * 1ns`. An amount is a multiplication, so no function differs from a part's by one letter. |
| `years(n)`, `months(n)` | `n * P1Y`, `n * P1M` |
| `days(n)`, `weeks(n)` | Both meanings, as no function picks one of the two silently: `n * P1D`, which is days of the calendar, or `n * 1d`, which is 24 hours, and `n * P1W` or `n * 1w` |
| `getYear()`, `getHour()` and the other `get…()` | The part: `year()`, `hour()` |
| `datePart()`, `isWeekend()` | The part, and `dayOfWeek(x) >= 6` |
| `dateTimeDiff()`, `datetime_diff()`, `unitsBetween()`, `dateDiff()` | `daysBetween()`, `periodBetween()`, or a division, `(b - a) / 1h` |
| `makeDate()`, `makeDateTime()`, `makePeriod()`, `makeDuration()` | `date(y, m, d)`, `atTime(date(y, m, d), duration(h, m, s))`, `period(Y, M, D)`, `duration(h, m, s)` |
| `toEpoch(x, 'ms')`, `fromEpoch(n, 'ms')` | `sinceEpoch(x) / 1ms`, `fromEpoch(n * 1ms)` |
| `ago(x)`, `endOfDay(x)` | `now() - x`, `startOfDay(date(x) + P1D)` |

- [Grammars](#messages) has the messages, with those for the spellings of other tools.
- `getState()` takes its effective time as a datetime. A date is refused, with the hint `startOfDay(Day)`.

### Patterns

A pattern says how a date, a datetime, a duration or a period is written as text, and the same pattern reads that text
back. It is text with placeholders in braces. Everything outside the braces is written as it is, so words are safe:
`'{h} hours, {m} minutes'`.

- **A placeholder** is `{name}`, or `{name:form}` to choose how it is shown. `{{` and `}}` write a brace.
- **A singular name is a field of the calendar or the clock**, of a date or a datetime: `{hour}` is the hour of the
  day, 0 to 23.
- **A plural name is an amount**, of a duration or a period: `{hours}` is a number of hours. A duration also takes the
  units of a literal as short names: `{h}` is `{hours}`.
- **The largest unit that is named has the total, and each smaller one the rest.** For 25h30m,
  `'{h} hours, {m} minutes'` gives `25 hours, 30 minutes`, and `'{d} days, {h} hours'` gives `1 days, 1 hours`. Units
  that aren't named are left out. So `h` in a duration is always an amount, and how much it holds depends on the
  larger units that are named beside it.
- **A pattern with no braces must be the name of a style.** Any other text with no braces is refused, with a hint.
  This catches a placeholder that is written without its braces, as `'h hours'`, and a pattern of Java, as
  `'yyyy-MM-dd'`, whose refusal gives the braced form where there is one, `'{year}-{month}-{day}'`.
- **English only.** The names of months and of days of the week, and the units of `:long`, are English, so a result
  never depends on the server or the user.

#### Placeholders

| Type | Placeholders |
| --- | --- |
| Duration | `{weeks}` or `{w}`, `{days}` or `{d}`, `{hours}` or `{h}`, `{minutes}` or `{m}`, `{seconds}` or `{s}`, `{milliseconds}` or `{ms}`, `{microseconds}` or `{us}`, `{nanoseconds}` or `{ns}`, and `{sign}` |
| Period | `{years}`, `{months}`, `{weeks}`, `{days}` and `{sign}`. There are no short names, as `{m}` would read as minutes. Without `{years}`, `{months}` is all the months, and without `{weeks}`, `{days}` is all the days. |
| Date | The parts by the names of their functions: `{year}`, `{quarter}`, `{month}`, `{day}`, `{dayOfWeek}`, `{dayOfYear}`, `{weekOfYear}` and `{weekYear}` |
| Datetime | Every placeholder of a date, and `{hour}`, `{hour12}`, `{ampm}`, `{minute}`, `{second}`, `{offset}`, which is `Z` or `+01:00`, and `{zone}`, as `Europe/London`. Also `{millisecond}`, `{microsecond}` and `{nanosecond}`, each of which is the fraction of the second, cut. No two of those three are together, nor one with `{second:.M}`. |

| Form | Meaning | Example |
| --- | --- | --- |
| `:N` | At least N whole digits, padded with zeros | `{m:2}` gives `05`, and `{month:1}` gives `7` |
| `:space` | On a number part of a date or a datetime: written at its default width, padded with spaces, and read as optional spaces and then digits. Not with `:N`. | `{month:short} {day:space}` gives `Mar  1` and `Mar 15` |
| `:.M` | M digits after the point, 1 to 9, cut and not rounded. Only on the smallest unit that is named, or on `{second}`, and never on a period. | `{s:.3}` gives `15.250` |
| `:N.M` | Both: N counts the whole digits only | `{second:1.3}` gives `5.250`, and `{second:.3}` keeps its pad, `05.250` |
| `:long` | The amount with its English unit, which is singular where the amount is 1 or −1. It takes no width or fraction. | `{h:long}` gives `0 hours`, `1 hour` or `25 hours` |
| `:name`, `:short` | The English name of a month or of a day of the week, in full or in three letters | `{month:name}` gives `July`, and `{month:short}` gives `Jul` |
| `:basic`, `:numeric`, `:basicNumeric` | Forms of `{offset}`: see below | `{offset:basic}` gives `+0100` |
| `:+` | On `{sign}`: `+` for zero or more | `{sign:+}` |

- **Widths.** Amounts aren't padded. The fields of a date and a datetime have fixed default widths: `{year}` and
  `{weekYear}` 4, always; `{month}`, `{day}`, `{weekOfYear}`, `{hour}`, `{hour12}`, `{minute}` and `{second}` 2;
  `{dayOfYear}` and `{millisecond}` 3, as `061`; `{microsecond}` 6; `{nanosecond}` 9; and `{dayOfWeek}`, where 1 is
  Monday, and `{quarter}` 1. `:N` asks for fewer or more, as `{month:1}` gives `7`.
- **`:space` pads whole digits only.** It is refused with a fraction, `:.M`, as it is with `:N`: seconds with a
  fraction and a pad of spaces are written `{second:space}.{millisecond}`. It is refused on anything that isn't a
  whole number: a name, `{ampm}`, `{offset}`, `{zone}` and `{sign}`. The amounts of a duration or a period are never
  padded, so it is refused there too. `{dayOfWeek:space}` and `{quarter:space}` are refused, as a part that is one
  digit wide has nothing to pad.
- **A year is always four digits**, so `{year:space}`, `{weekYear:space}`, `{year:N}` and `{weekYear:N}` are refused,
  with that message.
- **The parts of a fraction are exact.** `{millisecond}`, `{microsecond}` and `{nanosecond}` read and write exactly 3,
  6 and 9 digits, as a zero before them is part of the value, so `:N` and `:space` are refused on them.
- **A clock of 12 hours.** `{hour12}` runs from 1 to 12, so midnight is `12 AM` and noon is `12 PM`. `{ampm}` is `AM`
  or `PM`, with no forms. Each needs the other, and `{ampm}` with `{hour}` is refused, which stops `14:00 PM`.

#### Offsets and zones

| Form | A zero offset | Otherwise | Reads |
| --- | --- | --- | --- |
| `{offset}` | `Z` | `+01:00` | `Z` or `z`, or `±hh:mm[:ss]` |
| `{offset:basic}` | `Z` | `+0100` | `Z` or `z`, or `±hhmm[ss]` |
| `{offset:numeric}` | `+00:00` | `+01:00` | `±hh:mm[:ss]` only |
| `{offset:basicNumeric}` | `+0000` | `+0100` | `±hhmm[ss]` only |

- **A zero offset is `Z` in `{offset}`**, whatever the zone, so London in winter is `Z`: one spelling for each
  instant, as ISO 8601 writes it.
- **`{zone}` writes an id of the tz database exactly as it was given.** A link is not followed, so `Asia/Calcutta` is
  written as itself. Anything else is a fixed offset, however it was written, and is `UTC` for zero and `±hh:mm`
  otherwise, with seconds only where it has them. So `Z` and `+00:00` are written `UTC`, and `UTC+01:00` and `+0100`
  are written `+01:00`.
- **Seconds.** All four forms write seconds where the offset has them, as `+00:01:15` in `{offset}` and `+000115` in
  `{offset:basic}`, so each reads what it writes. No form writes or reads an offset of hours alone, as `+02`, though
  the reader of ISO 8601 takes one.
- **Reading.** Each form reads what it writes. `{offset}` and `{offset:basic}` read `Z` in either case, or the signed
  form, so `{offset}` reads `+00:00`. `{offset:numeric}` and `{offset:basicNumeric}` read the signed form only, and
  `Z` is bad text for them. Each reads a zero offset with a minus sign in its own shape as zero, and never writes one.

#### What a pattern writes

- **Values are cut, and never rounded**: 1h59m with `'{h} hours'` is `1 hours`, so no part ever reaches its limit, as
  `1 hours, 60 minutes` would. To round, round the value first: `formatDuration(round(Elapsed, 1h), '{h} hours')`.
- **The sign of a duration.** A negative duration writes its parts as positive numbers, with one `-` before the first
  placeholder, unless `{sign}` places it. `{sign}` writes `-` for a negative and nothing otherwise, and `{sign:+}`
  writes `+` for zero or more. No sign is written when every part that is written is zero, so `-30s` with
  `'{h} hours'` is `0 hours`, other than that `{sign:+}` wins: `+0 hours`.
- **The signs of a period.** A period writes each part with its own sign, as its parts can differ: `-P1M3D` with
  `'{months} months, {days} days'` is `-1 months, -3 days`. With `{sign}` its parts are written with no sign, and a
  period of mixed signs is an error for the row.
- **A datetime is written in the zone that is given, or else the context zone**, and the date placeholders of a
  datetime are its date in that zone. The zone follows the pattern, and both are text, so one argument of text is
  always the pattern. For the default form in a named zone, name the style:
  `formatDatetime(Time, 'iso', 'Europe/London')`. A zone alone, as `formatDatetime(Time, 'UTC')`, is text with no
  braces that isn't a style, and is refused with that hint. A date takes no zone, and the placeholders of a time and
  of a zone are refused with a date.
- **A period holds months and days apart.** If a period has a part that isn't zero, and the pattern names no
  placeholder for it, the row is an error, as a wrong amount must never be shown. That is months with neither
  `{years}` nor `{months}`, or days with neither `{weeks}` nor `{days}`: `'{days} days'` on `P9D` is `9 days`, and on
  `P1M3D` is an error. It isn't refused when the query is compiled, as `'{days} days'` on a date less a date is the
  commonest use.
- Within a part of a period values are cut, as those of a duration are: `'{years} years'` on `P1Y2M` is `1 years`.
- `{weeks}` with `{days}`: `{weeks}` holds whole weeks and `{days}` the rest, so `P17D` with `'{weeks}w {days}d'` is
  `2w 3d`. A duration that is written with `{days}`, or in the `'long'` style, writes days of 24 hours, as it holds no
  days of the calendar.

#### Styles

A style is a named pattern, and is given in place of one.

| Style | Types | Example |
| --- | --- | --- |
| `'short'` | Duration, of which it is the default | `1d1h` |
| `'iso'` | All four, and the default of dates, datetimes and periods | `PT25H`, `P1Y2M`, `2024-03-01` |
| `'long'` | Duration, period | `1 day, 1 hour`, `1 year, 2 months`, with the parts that are zero left out |
| `'largest'` | Duration | `1 hour` for 1h59m: the largest unit that isn't zero, alone |
| `'clock'` | Duration | `25:00:00`, with hours as the total |

- **The default form of a datetime** shows no fraction for a whole second, and otherwise 3, 6 or 9 digits, the fewest
  that lose nothing: `2024-03-01T10:00:00Z`, `2024-03-01T10:00:00.250Z`. A fixed 3 digits would lose nanoseconds, and
  wouldn't read back.
- **`'long'`** runs from days down, with no weeks, for a duration, and is years, months and days for a period. Zero is
  `0 seconds` or `0 days`. A negative duration is `-1 day, 1 hour`, and a period has a sign on each part,
  `1 month, -3 days`. A unit is singular where its amount is 1 or −1: `-P1M` is `-1 month`.
- **`'largest'`** shows the largest unit that isn't zero, alone, and cut, not rounded: 1h59m is `1 hour`. Its units
  run from days down, with no weeks, and its words and its sign are those of `'long'`: `8 days`, `-1 day`. Below a
  second it is `250 milliseconds`, and so on down to nanoseconds. Zero is `0 seconds`. It suits an age:
  `formatDuration(now() - Time, 'largest') + ' ago'`.
- **`'clock'`** is `[-]HH:MM:SS[.fff]`, with hours as the total, of at least two digits, and never days: `00:00:05`,
  `100:00:00`, `-01:30:00`. Its fraction follows the rule of a datetime's.
- **`'iso'` of a duration** has hours as the total, and never days, as `P1D` is a period: `PT25H30M15.250S`, zero as
  `PT0S`, and a negative as `-PT1H30M`, with one sign in front. Its fraction is written with 3, 6 or 9 digits, as that
  of `'clock'` is.
- **What reads back.** The default forms and `'iso'` are read by the `parse…()` functions. `'long'`, `'largest'` and
  `'clock'` aren't: `'largest'` has lost the smaller units, and `'clock'` looks like a time of day.

| Call | Value | Result |
| --- | --- | --- |
| `formatDuration(Elapsed, '{h} hours, {m} minutes')` | 25h30m15s | `25 hours, 30 minutes` |
| `formatDuration(Elapsed, '{h:long}, {m:long}')` | 1h1m | `1 hour, 1 minute` |
| `formatDuration(Elapsed, '{d}d {h:2}:{m:2}:{s:2}')` | 25h30m15s | `1d 01:30:15` |
| `formatDuration(Elapsed, '{h}h {m}m')` | -1h30m | `-1h 30m` |
| `formatDuration(Elapsed, 'clock')` | 25h30m15s | `25:30:15` |
| `formatDuration(now() - Time, 'largest') + ' ago'` | 1h59m | `1 hour ago` |
| `formatDatetime(EventTime, '{day} {month:short} {year} {hour}:{minute} {offset}', 'Europe/London')` | 2024-07-01T09:00Z | `01 Jul 2024 10:00 +01:00` |
| `formatDatetime(EventTime, '{hour12:1}:{minute} {ampm}', 'Europe/London')` | 2024-07-01T13:05Z | `2:05 PM` |
| `formatDate(Day, '{dayOfWeek:name} {day:1} {month:name} {year}')` | 2024-07-01 | `Monday 1 July 2024` |
| `formatPeriod(Gap, '{years} years, {months} months, {days} days')` | P1Y2M3D | `1 years, 2 months, 3 days` |
| `formatPeriod(Gap, '{months} months')` | P1Y2M | `14 months` |
| `formatPeriod(Gap, '{weeks}w {days}d')` | P17D | `2w 3d` |
| `formatPeriod(Gap, '{days} days')` | P1M3D | An error: the month would be hidden |
| `formatPeriod(Gap, 'long')` | P1Y2M | `1 year, 2 months` |

#### How a pattern is checked

A pattern that is a constant is read when the query is compiled, and is refused, with the place in the pattern, for:

- a placeholder that isn't known, with the nearest name: `{hour}` in a pattern of a duration gets "did you mean
  `{hours}`?";
- a placeholder of another type: `{hours}` given to `formatDatetime()`, or `{hour}` given to `formatDate()`;
- a form that doesn't fit: `{month:long}`, `{hours:name}`, `:long` with a width or a fraction, or `:.M` on a unit that
  isn't the smallest;
- braces that don't match or are empty, text with no braces that isn't a style, and a zone that isn't known.

A pattern that isn't a constant is read for each row, and a bad one is an error for that row. So is a zone that isn't
a constant and is bad.

#### Reading with a pattern

`parseDatetime()` and `parseDate()` take the same patterns, so text that a pattern wrote is read back by it:
`parseDate(Text, '{day:1}/{month:1}/{year}')`. `parseDuration()` and `parsePeriod()` take no pattern.

- **Digits.** A number part that touches no other number part reads 1 or more digits, up to the larger of the width of
  its field and N. So it does before a separator, at the end of the text, and before a name or `{ampm}`, as in
  `'{day}{month:short}{year}'` and `'{hour12}{ampm}'`. That is so with or without `:N`:
  `parseDate(Text, '{day}/{month}/{year}')` reads `1/3/2024` and `01/03/2024`. This is for reading only, as writing
  always uses the width that its form gives.
- **Four things stay exact.** `{year}` and `{weekYear}` read exactly 4 digits. `{millisecond}`, `{microsecond}` and
  `{nanosecond}` read exactly 3, 6 and 9 digits. `:.M` reads exactly M digits of a fraction. And number parts that
  touch each read exactly their fixed width.
- **Numbers side by side** are allowed only at their fixed default widths, as `'{year}{month}{day}'` reads `20240301`.
  A run of number parts that touch ends at a separator, at other text outside braces, or at a part that isn't a
  number. Every part in the run reads exactly its fixed width, the last included, so `2024031` is bad text for that
  pattern. A placeholder with `:N` that touches another number is refused, as the split would be a guess. A `:space`
  part in a run reads exactly its width, spaces and digits together, and one that touches no other number reads
  optional spaces and then its digits.
- **`'iso'` is a pattern for reading too.** It is the reader of ISO 8601, and the only reader of a fraction of varying
  length, as no placeholder reads one. It lets a zone be given with no pattern: `parseDatetime(x, 'iso', 'UTC')`.
- **Names are read in any case.** `:name` reads only full names, and `:short` only three letters. `{ampm}` is read in
  any case too. Text outside braces must match exactly, case and spaces included, so a `T` or `GMT` that is written in
  a pattern is not read in lower case. White space before and after the whole text is ignored all the same.
- **The parts that make a date** are exactly one of `{year}` `{month}` `{day}`; `{year}` `{dayOfYear}`; or
  `{weekYear}` `{weekOfYear}` `{dayOfWeek}`. `{dayOfWeek}` and `{quarter}` can be added to the first two as checks,
  and one that disagrees with the date is an error for the row. Anything else is refused when the query is compiled,
  as `{year}` with `{weekOfYear}`, whose hint is `{weekYear}`, or a year and a month with no day. A date that the
  calendar doesn't have, as 30 February, is an error for the row, and is never clamped. No part of a date is ever
  assumed, with one exception: the year, from a reference.
- **The parts of a time.** `parseDatetime()` needs a whole date and `{hour}`, or `{hour12}` with `{ampm}`. `{minute}`,
  `{second}` and the fraction are 0 when they aren't named, but only the small end can be left out, so `{second}`
  without `{minute}` is refused. A pattern of a date alone is refused, with the hint
  `startOfDay(parseDate(x, pattern)[, zone])`. `{second}` reads 0 to 60, with or without `:.M`: a second of 60 is
  second 0 of the next minute, with its fraction kept, as the reader of ISO 8601 has it, and is never written. A
  `{minute}` of 60 and an `{hour}` of 24 are errors for the row.
- **`parseDate()` reads a date only.** A constant pattern with a placeholder of a time or a zone, `{hour}`,
  `{minute}`, `{second}`, `{offset}` or `{zone}`, is refused, as is a zone argument, with the advice to use
  `parseDatetime()`.
- **Zones.** Text with no offset and no zone is the reading of a clock, and is read in the zone that is given, or else
  the context zone. A pattern with `{offset}` or `{zone}` and a zone argument is refused, as the argument could never
  apply. A zone that `{zone}` reads from the text sets the zone, and is data, so it is read as widely as a zone in
  brackets is. Each reading of a clock follows [the one rule](#reading-a-clock-in-a-zone), unless `{offset}` is there
  too. The offset then gives the instant, and an offset that the zone doesn't have at that time is an error for the
  row.

**A missing year.** `parseDatetime(text, pattern[, reference][, zone])` and `parseDate(text, pattern[, reference])`
take a reference that gives the year: a datetime for `parseDatetime()` and a date for `parseDate()`. It is told from
the zone by its type.

- A pattern of `{month}` and `{day}` with no `{year}` is refused when the query is compiled unless a reference is
  given, and so is one of `{dayOfYear}` alone. With a reference, the year can be missing from `{month}` `{day}` or
  from `{dayOfYear}`, and never from a week date. There is no default, and no other part can be missing.
- A reference is refused where the text has its own year: with a pattern that has `{year}` or `{weekYear}`, or with
  `'iso'`. It could never apply there, and to pass over it would hide a mistake. With a pattern that isn't a constant,
  it is an error for the row.
- **The result is the latest instant that matches the text and is not more than one day after the reference.** The one
  day is fixed, and is not an argument: it covers clocks that disagree, and a zone that was wrongly assumed. The text
  is read in the zone that is given or the context zone, or by its own offset, and is compared with the reference as
  an instant. `parseDate()` gives the latest date that matches and is not more than one day after its reference.
- 29 February gives the latest year at or before that limit that has one, and is never clamped to the 28th. Day 366
  takes the latest leap year in the same way.
- Syslog is the usual case:
  `parseDatetime(Msg, '{month:short} {day:space} {hour}:{minute}:{second}', ReceivedTime, 'UTC')`. With a reference of
  `2024-12-31T23:50Z`, `Jan  1 10:00:00` is 1 January 2025, which is inside the one day, and `Jan  2 10:00:00` is 2
  January 2024.

**Common patterns of logs.** The timestamps of common logs need no styles of their own, as each has a pattern, for
reading and for writing.

| Source | Text | Pattern |
| --- | --- | --- |
| Syslog (RFC 3164) | `Mar  1 10:00:00` | `'{month:short} {day:space} {hour}:{minute}:{second}'`, with a reference for the year when it is read |
| Syslog (RFC 5424) | `2024-03-01T10:00:00.250Z` | `'iso'` |
| Access logs of Apache and NGINX | `01/Mar/2024:10:00:00 +0000` | `'{day}/{month:short}/{year}:{hour}:{minute}:{second} {offset:basicNumeric}'` |
| log4j and Logback | `2024-03-01 10:00:00,250` | `'{year}-{month}-{day} {hour}:{minute}:{second},{millisecond}'` |
| HTTP dates (RFC 9110) | `Fri, 01 Mar 2024 10:00:00 GMT` | `'{dayOfWeek:short}, {day} {month:short} {year} {hour}:{minute}:{second} GMT'`, with the zone `'UTC'` |

A saved pattern of Java, as `'yyyy-MM-dd HH:mm'`, is rewritten to its braced form when Stroom is upgraded, and is
listed as an error where it has none: see [Checker and upgrade](#checker-and-upgrade). The Duration format of a column
takes the styles and a braced pattern: see [Display and formatting](#display-and-formatting).

### Precision and range

- **Precision is not part of a type.** Every datetime and duration is compared, grouped and worked out to the
  nanosecond, whatever it came from, so a duration in `ns` means something when it is added. One from milliseconds has
  zeros. A typed term compares to the nanosecond too.
- **Nothing finer than a nanosecond is held.** A result of `*` or `/`, of `duration()`, of a total or of a percentile
  is rounded to the nanosecond, a tie going up, towards plus infinity. Text with more than 9 digits of a second is bad
  text, and is not cut. A store that holds fewer digits cuts them off, and never rounds: those of a datetime towards
  the earlier time, so that a value doesn't move into the next second, day or window, and those of a duration towards
  zero. What a pattern writes is cut too, and never rounded.
- **Dates and datetimes run from the year 0001 to 9999**, in the proleptic Gregorian calendar, and a datetime is
  tested on its instant in UTC. A year is never clamped, and there are no years with a sign or more than 4 digits, so
  every value that is written reads back with no sign.
- **A duration runs to about 292 billion years either way**, and each part of a period, its months and its days, to
  about 2.1 billion either way.
- **A value that is out of range** is as [Types and literals](#types) has it: refused as a literal and as constant
  text, and an error for the row from arithmetic and from a function, never a wrap. So is writing, in a zone, a year
  that is outside the range there.
- **A date whose day starts before the range of datetimes**, as `0001-01-01` in a zone that is ahead of UTC, compares
  as earlier than every datetime, and is not an error: see
  [a date compared with a datetime](#a-date-compared-with-a-datetime).
- **A datetime that was stored before** and is outside the years 0001 to 9999, as the largest value once used for
  never, is read as an error for that cell, in results, Plan B, an index, reference data and Stroom's own stores, and
  the rest of the read carries on.
- **A store can declare a lower precision**, and can have a narrower range. What is read from it is what it stored, so
  a value with finer digits is never equal. A value that is outside its range isn't stored, and is reported.

| Where a precision is declared | |
| --- | --- |
| Plan B time keys | Day (2 bytes), hour (3), minute and second (4), millisecond (6) or nanosecond (8) |
| Lucene datetime fields | Milliseconds, in 8 bytes |
| Lucene duration fields | Nanoseconds in 64 bits, so about 292 years either way. A longer duration isn't stored, and is reported. |
| Elasticsearch | Its `date` is milliseconds and its `date_nanos` is nanoseconds |
| SQL | As the column |
| Times that Stroom keeps of its own, such as `now()`, and times picked in the user interface | Milliseconds |

- **A condition is never refused for a part of a millisecond, and its value is never cut.** Where Stroom checks the
  rows, a store of milliseconds narrows to the millisecond and Stroom checks the rest. Where it can't check them, the
  bound is worked out exactly. See [Data sources](#data-sources).
- A constant of `=` or `in` that is finer than the field's store holds can never match, as `= x.0005` on a store of
  milliseconds, so gives a warning that names the precision and suggests a range.
- **Nothing in the language works in whole milliseconds.** A window, and the size that a datetime is rounded to, can
  be as small as a nanosecond, and the `'iso'` style of a duration keeps every digit. What is given outside a table
  has limits of its own: see [Display and formatting](#visualisations-and-flat-results).

How values are stored is in [Sorts, grouping and joins](#sorts-grouping-and-joins).

## Comparisons and nulls

`=`, `!=`, `<>`, `<`, `<=`, `>`, `>=`, `between`, `in`, `inRange()`, the tests of `case()` and `is distinct from`
compare by one set of rules, in `eval`, `select`, `where`, `filter` and `having`, in a typed term of an expression
tree and in a condition item, and for every data source. Sorting, grouping and joining agree with them, other than where
[Sorts, grouping and joins](#sorts-grouping-and-joins) says.

### Equality and order

| Kind | `=` | `<` |
| --- | --- | --- |
| Number | The same exact value, whatever their types, with no widening or tolerance. `5 = 5.0` is true, `0.1 + 0.2 = 0.3` is false, and `-0.0 = 0` is true. A decimal of 0.1 and a double of 0.1 are not equal, as the double isn't exactly 0.1. | By value |
| Text | The same characters | By character, so `'10' < '9'` and `'Z' < 'a'` |
| Date and datetime | The same day, or the same instant whatever its offset. A date with a datetime is the start of its day in the context zone, so `date(Time) = date('2024-07-01')` finds the whole day and `Time = date('2024-07-01')` only its first instant: see [a date compared with a datetime](#a-date-compared-with-a-datetime). | By day, or by instant |
| Duration | The same length, a day being 24 hours and a week 168: `24h = 1d` and `7d = 1w` are true | By length: `25h > 1d` and `1d < 1w` |
| Period | The same months and the same days: `P12M = P1Y` and `P2W = P14D` are true, and `P1M = P30D` is false. With a duration it is refused: `P1M = 30d`, `P1D = 24h`. | Refused, as a period has no fixed length: `P1M < P2M`. The refusal names `daysBetween()`. |
| Boolean | The same | Refused |
| IP address | The same address, however it was written. `::ffff:10.0.0.1` is `10.0.0.1`. An address in quotes is read as one, and a network in quotes is its range: see [below](#comparing-across-kinds). | IPv4 before IPv6, and then by number |
| List | The same values in the same order, with nulls in the same places the same | Refused |
| JSON | With a value of a known type that isn't JSON, XML or a list, the JSON is compared as the value that it holds, cast to that type first: `doc['user'] = 'bob'`. Against a date, a datetime, a duration or a period nothing is cast: JSON that is text is read as the `parse…()` of that type reads text with no pattern, and text that can't be read, or JSON that is a number or a boolean, is an error for the row and not null. JSON that is a number is compared with a number by its value, and isn't cut to the other type: `doc['n'] = 5` is false for `5.7`. JSON of another shape is null. Against a value whose type isn't known until the query runs, it is compared for each row by the type that the value turns out to have. JSON with JSON, and JSON with a list, are refused: cast it. See [Lists and JSON](#json). | The same: `doc['n'] > 5`. JSON with JSON is refused. |
| XML | Refused: cast it | Refused |
| `any` | Checked for each row, as [below](#comparing-across-kinds) | Checked for each row |

- **Numbers.** Widening is for arithmetic, and a comparison is always of exact values, so that equality agrees with
  grouping and joining. A float is the double that is nearest to its shortest text, so one shown as `0.1` equals
  `0.1`. A fraction with a point is a double, but a number that is written alone on one side of a comparison with a
  decimal is read as a decimal, exactly as it is written: see [below](#comparing-across-kinds). So `Price = 0.1` is
  true for a decimal of 0.1, and so is `toDecimal('0.1') = 0.1`. A double that isn't written there, as a field of
  doubles or `0.1 + 0.2`, is compared with a decimal by its exact value.
- **Text** is compared as it is written, by its code points, with no normalising and whatever the language of the
  server. That is the order of the bytes of UTF-8. To order text ignoring case, compare `lowerCase()` of it.
- **A date with a datetime** stands for the start of its day in the context zone, which is always set, so the
  comparison never fails for want of a zone. `Time = date('2024-07-01')` is true for one instant only, and
  `Time <= date('2024-07-31')` leaves out nearly all of the 31st, so each gets a hint when the query is compiled, as
  date-only text against a datetime field does, in `=`, `<=` and `between`. The hint names
  `date(Time) = date('2024-07-01')`, and the query still runs. A date whose day starts before the range of datetimes
  compares as earlier than every datetime. A source narrows `date(Time) = date('2024-07-01')`, and its `in`, to the
  range from the start of that day up to the start of the next, `startOfDay(d)` to `startOfDay(d + P1D)`, in the
  context zone, and Stroom checks it. See [a date compared with a datetime](#a-date-compared-with-a-datetime).
- **Days and weeks are durations.** `1d` is exactly 24 hours and `1w` exactly 168, wherever they are written, so
  `Elapsed > 1d`, `Elapsed > 1d2h` and `1d12h = 36h` compare two durations.
- **A period** is of years, months, weeks and days, held as months and days, and has no fixed length. So it has no
  order, and is never compared with a duration: `P1M < P2M`, `P1M = 30d`, `P1D = 24h` and `Age > P1M` for a duration
  `Age` are refused where they are written, and are an error for the row where a type isn't known until the query
  runs. Two periods are compared only by `=` and `!=`. `P1D` is a period as `P1M` is: it equals no duration, and no
  function makes a period a duration or a duration a period. The refusal of an order names `daysBetween()`, as a count
  of days is what is usually wanted: `daysBetween(Start, End) > 30`. A date less a date is a period of days, so
  `End - Start > 30` gets the same hint. See [Dates and time zones](#dates-and-time-zones).
- **Two lists** are of one kind if their values are, and compare value by value as `=` does. A list compared with
  one value is true if any of its values is: see [Lists and JSON](#lists-and-json).
- **`<>` means `!=`**, as `==` means `=`, for every type. The help and the checker's suggestions use `!=` and `=`.
- **A comparison is a boolean**, and booleans have no order, so `a < b < c` is refused. `(1h < 2h) = true` is not.

### Comparing across kinds

Values are compared only with values of their own kind. The kinds are those of
[Types and literals](#types-and-literals). Within a kind, a long, a double and a decimal compare by value, a date
compares with a datetime, and a duration of days compares with one of hours, both being durations. A period is
never compared with a duration. Nothing else is compared, other than as the table says of JSON and as the
exceptions below say, and there is no loose comparison: `'5' = 5` is never true.

- **Refused when compiled**, where both types are known: `Size > '5'`, `Time > 1719792000000`, `1h = 3600000`,
  `1 = true`, `P1M = 30d`, `Age > P1M` for a duration `Age`, `End - Start > '1h'` and `1 is distinct from 'a'`. Text
  is never read as a number or a boolean by a comparison, and text in quotes that is compared with a number is refused
  in every clause, `where` too, with the literal to write. Text is read as a date, a datetime, a duration or a period
  by a comparison in one case only: constant text that is alone on one side, against a named field or column of that
  type, as below.
- **Checked for each row**, where a type isn't known until the query runs, as of an `any`, which a store that holds
  values of mixed types gives. Nothing is refused when compiled. Values that turn out to be of one kind are compared
  as the table says, and values of two kinds are an error for the row. JSON against a value whose type isn't
  known until the query runs is not two kinds: it is compared as the value that it holds, by the type that the
  other value turns out to have, as it is with a value of a known type: see [Lists and JSON](#json). A source that
  gives only text, as an extraction, a CSV or events that are searched with no index, declares the fields that it
  doesn't declare otherwise as text, so `${Bytes} > 5` is refused when it is written, with `toLong(${Bytes}) > 5`
  in the message.
- **One message.** A mistake of kinds says the same thing whether it is refused or is an error for a row, and names
  what would make the two one: `Can't compare a string and a long. Cast the text, as in toLong(x)`. A number with a
  datetime is advised `fromEpoch(x * 1ms)`, and a number with a duration `x * 1ms`. Text with an expression of a date,
  a datetime, a duration or a period that isn't a name is advised the literal or the constructor, as `1h` and
  `date('2024-07-01')`. A period with a duration says `A period has no fixed length`, and advises nothing that would
  make one of the other, as nothing does. A period that is put in order says `A period has no order`, and names
  `daysBetween()`, as in `daysBetween(Start, End) > 30`. A difference of dates that is compared with a number, as
  `End - Start > 30`, gets the same message and the same hint. The other is `A value of type boolean has no order`.
- **A typed term that is sent or already saved is checked when the search starts.** One whose literal reads but is
  of another kind than its field, as `Count = 5` on a text field, refuses the search, with the same message, as a
  parameter that can't be read as the type of its field does. A tree that has no search refuses it when it is
  saved, and one that is already saved there matches nothing, and is logged. An analytic rule or a report that
  is already saved with one fails at its next execution, with the reason in its execution history. The editor
  and StroomQL refuse it before that. Only a term of a field of `any` is left to be checked for
  each row.
- **A constant that is alone on one side of a comparison is read by the type of the other side**, in three cases.
  This is so in every clause, in a term and in a condition item, for `=`, `!=`, `<` and the like, each value of `in`,
  each end of `between` and each test of `case()`:
  - **Constant text with a named field or column of a date, a datetime, a duration or a period** is read as that
    type, as the `parse…()` of the type reads text with no pattern: `where Time > '2024-07-01T09:30Z'`,
    `filter Elapsed > '1h30m'` and `Day in ('2024-07-01', '2024-07-02')`. So text for a duration can be in the short
    form or the ISO form, with a sign before it, and text for a period can be all that `parsePeriod()` reads. Text
    that can't be read as the type is refused when compiled. Date-only text against a datetime field is the start of
    that day in the context zone, with the hints that
    [a date compared with a datetime](#a-date-compared-with-a-datetime) has. Datetime text against a date field is
    refused, with the hint `date(datetime('…'))`. [Types and literals](#what-establishes-a-type) has the whole rule.
  - **Text in quotes with an IP address** is read as an address: `where Ip = '10.0.0.1'`, `filter Ip = '10.0.0.1'`
    and `eval Local = Ip = '10.0.0.1'` mean the same. Text that is neither an address nor a network is refused
    when compiled.
  - **A written number with a decimal** is read as a decimal, exactly: `Price = 0.1`, `Price in (0.1, 0.25)`.

  The value of that type can be each value of a list, so text in quotes with a list of addresses is read as an
  address: `Addresses = '10.0.0.1'`. A parameter that is alone against a field of one of these types is read in the
  same way. A number with an exponent, as `1e3`, is read as a decimal from its written text, and a hexadecimal number
  stays a long.

  Nothing else is read so. Text in quotes with a number is still refused. So is constant text with an expression of
  a date, a datetime, a duration or a period that isn't a name, which gets the literal or the constructor as its
  hint: `End - Start > '1h'` gets `1h`, and `date(Time) = '2024-07-01'` gets `date('2024-07-01')`. Text against a
  field of text is compared as text, whatever it looks like: `TextField > '2024-07-01'`. A constant that is part of a
  larger expression keeps its own type: `Ip = '10.0.0.' + '1'`, `Price = 0.1 + 0.2` and `Time > '2024-07-01' + 1d`
  are not read so.
- **A constant network is its range.** Text in quotes that is a network in CIDR notation, as `'10.0.0.0/8'`, alone
  on one side of `=`, `!=` or `in` with an IP address, tests whether the address is in the network, in every
  clause, as the value of a term does: `filter Ip = '10.0.0.0/8'`, `Ip in ('10.0.0.0/8', '192.168.1.0/24')`. A test
  of `case()` is `=`, so a network there is its range too: `case(Ip, '10.0.0.0/8', …)`. It is
  refused for `<` and the like and for `between`. This is a named exception: it is the one `=` that isn't
  equality, and it is only of a constant. Two values that are addresses, as `Ip = OtherIp`, are always compared as
  addresses, and so are grouping and joining. `inSubnet()` does the same test, and takes a network that isn't a
  constant.

### Text operators

| Operator | Does | Case | The other way |
| --- | --- | --- | --- |
| `=`, `!=` | Exactly the same, or not | Matters | `=~`, `!~` |
| `in` | One of several values | Matters | `in~` |
| `like` | The whole text matches the pattern, where `%` is any characters and `_` is one. A backslash makes either an ordinary character. | Matters | `like~` |
| `matches regex` | A match of a regular expression anywhere in the text, unless it has `^` or `$` | Matters | `matches regex~` |
| `contains`, `starts with`, `ends with` | As named | Ignored | `contains_cs`, `starts with_cs`, `ends with_cs` |
| `has` | All of the words: see [Functions and operators](#functions-and-operators) | Ignored | `has_cs` |

- **There are no wildcards in `=`**, and no tolerance. A `*` is a `*`.
- **`not`** before any of them but `=` is its opposite: `Name not like 'a%'`, `Feed not in ('A', 'B')`. `not between`
  is the same.
- **Ignoring case** is by one folding, whatever the language of the server, in every operator and every sort that
  ignores case: each code point is folded on its own, to its upper case and then to the lower case of that. So a
  letter that has an upper case with a lower case of its own is folded to it, as `İ` is to `i`. Accents still
  matter. `has` alone first composes the text (NFC), so that a word matches however its accents were typed.
- **They take text.** `=~`, `in~`, `like`, `matches regex`, `contains`, `starts with`, `ends with` and `has` on a
  value that isn't text are refused, with `toString(x)` advised, in StroomQL and in a typed term alike, for every
  source. A date, a datetime, a duration and a period are refused with `formatDate(x)`, `formatDatetime(x)`,
  `formatDuration(x)` or `formatPeriod(x)` advised instead, as `toString()` refuses them too: the text of one depends
  on a pattern, and for a datetime on a zone. The exception is JSON, which a text operator reads as the text that it
  holds: `doc['msg'] contains 'x'`. See [Lists and JSON](#json).
- **Either side being null gives null.**
- **Spellings.** `_cs` is written with no space before it. Kusto's spellings mean the same: `==`, `startswith`,
  `endswith`, their `_cs` forms, and `!` before `contains`, `startswith`, `endswith`, `has` and `in`, as in
  `!contains_cs` and `!in~`. SQL's `<>` means `!=`. The help and the checker's suggestions use StroomQL's own.
  Kusto's spellings keep StroomQL's nulls: `!contains`, `!has`, `!in` and `!=` leave out a row with no value, which
  Kusto keeps, so the same text can give fewer rows than it does there. The guide warns of it where the spellings
  are listed, and shows `is not true`.

### `between` and `in`

- **`x between a and b` includes both ends.** `inRange(x, a, b)` is the same comparison, and is refused wherever
  `between` is. Text is compared as text, so `inRange('10', '1', '9')` is true.
- **The ends.** Equal ends are allowed everywhere: `x between 5 and 5` is `x = 5`. Ends that are constants and are
  backwards, as `x between 5 and 1`, are refused when the query is compiled, in every clause, and in a term when it
  is saved or run. Ends that are worked out for each row and come out backwards are false.
- **`in (…)` and the tests of `case()` are `=` with each value**, so the values aren't made one type first
  and each compares exactly: `Dur in (P1M)` is refused as `Dur = P1M` is, and `1h in (1d, 60m)` is true. The values
  are expressions, and are kept apart, so text among them can be empty and can hold commas and spaces:
  `Feed in ('a, b', 'c')` is two values. So can text in an end of `between`.
- **A date against a datetime is widened by `between`, by `in` and by a test of `case()`**, as by any comparison: it
  is the start of its day in the context zone. Each value of `in (…)` is compared on its own, so
  `Time in (date('2024-03-01'), datetime('2024-03-02T09:00Z'))` widens its date, where the list `[Day, Time]` is
  refused, as a list is of one type. `Time between '2024-03-01' and '2024-03-31'` leaves out nearly all of the 31st,
  so it gets the hint that [a date compared with a datetime](#a-date-compared-with-a-datetime) has.
- **`in` with no brackets looks in a list:** `'admin' in Groups`. `x in []` is false, `x in Groups` is null if
  `Groups` is null, and is an error for the row if `Groups` turns out not to be a list. `1 in 2` is refused. `not in`,
  `!in` and `in~` take a list as they take brackets. Nulls among the values of the list are left out. See
  [Lists and JSON](#lists-and-json).
- **A list among the values in brackets gives its values**, as in Kusto: `x in (Groups)` is `x in Groups`, and
  `x in ('root', Groups)` is true if `x` is `'root'` or is one of `Groups`. The help shows the form with no
  brackets. See [Lists and JSON](#in-and-lists) for the nulls of such a list, and for where `x` is itself a list.
- **`in dictionary`** is `=` with each line of the dictionary, read as the type of what is before it. Blank lines are
  not values, and a line that can't be read is left out and reported. `in~ dictionary` compares each line ignoring
  case.
- **`in (from …)` and `exists (from …)`** are joins: see [Sorts, grouping and joins](#sorts-grouping-and-joins), and
  [Nulls](#nulls) for how they differ.

### Nulls

A comparison with null is null, as in SQL, and only what is true is kept. That is so for negation too: `!=`,
`not in`, `not like` and `not (…)` never find a row with no value. `is distinct from`, `is not true`, `isEmpty()` and
the editor's *not equal (or no value)* are the ways to say otherwise.

| | Result |
| --- | --- |
| Any comparison or arithmetic with null, including `x = y` when both are null, `x != 5` and `'a' + null` | Null |
| A comparison with a written null: `x = null`, `x < null`, `x between null and 10`, `inRange(x, null, 10)`, `case(x, null, …)` or `case(null, 1, 'a', 'b')` | Refused, as it is always null: `Use isNull(x) or x is null` |
| A written null among the values in the brackets of `in`: `x in (1, null)` | Refused, as a null among written values can only turn false into null: leave it out |
| `x is null`, `x is not null` | True or false |
| `a is distinct from b`, `a is not distinct from b` | True or false: as `!=` and `=`, with two nulls the same |
| `c is true`, `c is not true`, `c is false`, `c is not false`, for a condition `c` | True or false. A null `c` is neither true nor false, so `is not true` and `is not false` are true for it. |
| `isEmpty(x)`, `isNotEmpty(x)` | True or false. `isEmpty(x)` is true if `x` is null or is blank text. |
| `x in (…)` where `x` is null, and `x in (…)` with no match and a value among those in the brackets that is null | Null, and so is `not in` |
| A list that holds a null, compared with one value or looked in: `['a', null] = 'c'`, `['a', null] != 'c'`, `'c' in ['a', null]`, `'c' not in ['a', null]` | False, true, false and true. The nulls among its values are left out. |
| `x in (from …)`, `x not in (from …)`, `exists (from …)` | True or false. A null matches nothing, so `not in` keeps a row whose `x` is null. |
| `null and false`, `null or true` | `false`, `true`, whichever side the null is on |
| Any other `and` or `or` with null, and `not null` | Null |
| `false and` an error, `true or` an error | `false`, `true`, whichever side the error is on: see [Errors](#errors) |
| `if(null, a, b)` | `b` |
| `case(null, …)`, where the value tested is null in a row | The value for otherwise, as null matches no test. In the form that takes conditions, `case(c1, a, c2, b, otherwise)`, a condition that is null is not true, as in `if()`. |
| `concat('a', null)` | `a` |

- **Only true is kept.** `where`, `filter` and `having`, a typed term and a condition item keep a row only if the
  condition is true, so `x != 5` leaves out rows with no `x`. Use `x is distinct from 5` to keep them.
- **`is true`, `is not true`, `is false` and `is not false`** are SQL's, take a condition and are never null.
  `is not true` keeps the rows that a condition is false or null for, so it is the negation that finds a row with
  no value, for any operator: `(Feed in ('A', 'B')) is not true`, `(Name contains 'svc') is not true`. What is
  before `is` must be a boolean, as any [condition](#conditions) must. An error is passed on.
- **`isEmpty(x)` is true if `x` is null or is blank text**, and `isNotEmpty(x)` is its opposite, as in Kusto, whose
  spellings `isempty()` and `isnotempty()` mean the same. Neither is ever null. A value that isn't text is empty
  only if it is null.
- **The term editor has the condition *not equal (or no value)***, beside *not equal*, and offers it wherever it
  offers `!=`. It is a condition of a term of its own, and not a condition item. It is `is distinct from`,
  so it also finds a row with no value of the field. On a field of many values it is true where no value equals
  it, or there are none, as `(Tags = 'a') is not true` is. That is `!=` or `is null`, as
  `is distinct from` never means any value of a list: see [Lists and JSON](#comparing-lists).
- **A field that a row or event doesn't have is null**, and so is stored data that can't be read as the declared
  type of its field, which is counted and warned of: a boolean field that holds `yes` is null, so `Flag is null` is
  true for it. A typed `!=`, and a `not` of a typed term, never find a row with no value of the field, in a streaming
  rule too, even where no event has had the field yet.
- **Blank text is a value.** It is found by `x = ''`, in StroomQL and in a term of a tree alike, and not by
  `is null`. `isEmpty(x)` finds both.
- **A null among the values of a list is left out**, as a source can't hold a null among the values of a field. It
  is one rule for a list, however it is asked: `=` and `!=` with one value, `in` and `not in` of a list with no
  brackets, a list among the values in brackets, and `hasValue()`. So `Tags != 'c'` and `'c' not in Tags` find the
  same rows. Values that are written in brackets one by one keep SQL's rule: `x in (1, y)` is null where nothing
  matches and `y` is null. See [Lists and JSON](#comparing-lists).
- **Only a written null is refused.** The refusal is of `null` and `null()`. A null in a written list after `in`,
  as `x in ['a', null]`, is not refused, as a list can hold a null, and is left out. A function whose value isn't known
  until the query runs, as `currentUser()` or `random()`, is not a constant, so `filter UserId = currentUser()` is
  never refused for being null.
- **`in (from …)` and `exists (from …)` follow the rule of join keys**, that a null never matches, and not that of
  `in (…)`. So `x not in (from …)` keeps a row whose `x` is null, where `x not in (1, 2)` leaves it out, and nulls
  among the values that the query gives change nothing. This differs from SQL.
- **A function that is given a null gives null.** The exceptions are:

  | Functions | With a null |
  | --- | --- |
  | `concat()` and the links | Leave it out. `concat(null, null)` is blank. |
  | `max(a, b)`, `min(a, b)`, `sum(a, b)`, `average(a, b)`, `stDev(a, b)`, `variance(a, b)`, `stDevP(a, b)`, `varianceP(a, b)` | Leave it out, as they do of a group. `max(null, null)` is null. |
  | `coalesce()`, `if()`, `case()`, `decode()` | Choose, as the table says |
  | `and`, `or`, `in`, `is distinct from`, `is true` and the like | As the table says |
  | `include()`, `exclude()` | Null when a pattern is null and no other matches, as `not in` is |
  | The tests of type, `isNull()`, `isEmpty()`, `isNotEmpty()`, `isError()`, `isValue()`, `typeOf()` | Test it |

  `least()` and `greatest()` are not among them: they give null if any of their values is null, where `max(a, b)`
  and `min(a, b)` leave a null out. A time zone that comes from a field, or from any value that isn't a constant, and
  is null or blank gives null. A blank zone that is a constant is refused: see
  [a time zone given to a function](#a-time-zone-given-to-a-function).

### Errors

- **What can be seen to be wrong is refused when the query is compiled:** types that don't match, an unknown name,
  a constant that can't be read, or arithmetic of constants that fails.
  [Functions and operators](#functions-and-operators) says which mistakes of constants are refused by their value.
  Every expression that is a constant is worked out when the query is compiled, in every clause, so one that fails
  is refused: `eval x = 1 / 0` is, as `where Size > 1e308 * 10` is.
- **A row gives an error value** if a result is out of range, it divides by zero, a comparison or a function finds a
  value of a kind it can't take whose type wasn't known when compiled, a pattern or a time zone that isn't a constant
  can't be used, or its source gives a NaN or an infinity for the cell.
- **Of dates, datetimes, durations and periods, these are errors for the row**, and each is refused when the query is
  compiled where it is a constant:

  | The row | As |
  | --- | --- |
  | Text that a `parse…()` can't read, with the text and the form that was expected | `parseDuration(X)` of `1.5h`, and `parseDate(X)` of the text of a datetime |
  | A date or a datetime outside the years 0001 to 9999, a duration beyond its range, and a period with more months or days than it holds | `Time + n * P1Y`, `fromEpoch(d)` |
  | A duration divided by the number zero, or `%` by `0s` | `Elapsed / n`, `Elapsed % Gap` |
  | A fraction from a field where a whole number is needed | `n * P1M`, `period(y, m, d)` |
  | A date that the calendar doesn't have | `date(y, m, d)` of 30 February |
  | A size, a start or a time of day outside its limits | `floor(Time, Size)` of `0s`, `atTime(Day, T)` of `24h` |
  | A pattern or a time zone from a value that can't be used | `formatDatetime(Time, 'iso', Zone)` of `GMT+1` |
  | A period with a part that its pattern has no placeholder for | `formatPeriod(Gap, '{days} days')` of `P1M3D` |

- **Null or error is decided by one principle.** Where the author of the query named the form to read, by a
  `parse…()`, text that can't be read is an error for the row. Where stored data can't be read as the declared type
  of its field, the author named nothing, so the value is null, and is counted and warned of. Blank text, and a null
  that is given, are null from both, and are not counted. See [Reading text](#reading-text).
- **An error is passed on.** Anything that is worked out from an error is that error, and so is `not`, `if()`,
  `isEmpty()`, `isNotEmpty()`, `is distinct from` or `is true` of one, so that a mistake that changes a result is
  always reported.
  `1 / x is distinct from 1` is the error where `x` is 0. `isError()`, `isNull()`, `isValue()`, `typeOf()` and
  `is null` see an error and don't pass it on: `is null` is false for one.
- **An `and` or an `or` that is decided wins over an error**, as it does over a null. `false and` an error is
  false and `true or` an error is true, whichever side the error is on, and the error that wasn't used is not
  reported and is not counted. So a condition can guard another: `y != 0 and x / y > 2` leaves the row out with no
  warning, and `y = 0 or x / y > 2` keeps it. An error that decides the result is still the result, and is
  reported: `true and` an error, `false or` an error, and an error with a null under either, are the error.
- **A match in `in` wins over an error among its values.** `x in (a, b)` is `x = a or x = b`, so it follows `or`:
  `1 in (1 / x, 1)` is true where `x` is 0, and the error that wasn't used is not reported and is not counted.
  Where no value matches, an error among the values is the result, and is reported. `not in` is the opposite of
  `in`, so it is false where a value matches, and the error where none does.
- **An error comes before a null:** an error with a null is the error. Where both sides of a comparison are errors,
  the result is the first.
- **What isn't needed needn't be worked out.** Once an `and` or an `or` is decided, the rest of it may be left, and
  so no error of the rest is reported. What `if()`, `case()`, `decode()` and `coalesce()` don't need isn't worked
  out either, so can't be an error for the row: `if(isNumber(x), toLong(x) > 5, false())`. A constant in a branch
  that isn't chosen is still worked out when the query is compiled, and is refused if it fails, as the `1 / 0` of
  `if(Count > 0, 1 / 0, 2)` is. Each side of a comparison is worked out, and the
  values of `in` are as the sides of an `or`.
- **A condition that is an error keeps no row**, under `not` too. Rows that a data source left out, because of the
  rest of the condition, aren't looked at so aren't counted.
- **Aggregates leave out a row whose value is an error**, and count it: see Totals in
  [Functions and operators](#functions-and-operators).
- **A search reports what it left out** as warnings, when each node finishes: one for each reason, with the count
  and the first example, as `Rows left out as the where condition was an error: 12, the first: …` and
  `Values left out of sum(${Size}) as errors: 3, the first: …`. A row is counted once, whatever the depth of
  grouping. `having` reports with each result it makes, for the rows of the page read, and says so. A search
  also reports the conditions that were left out as their [parameters were absent](#absent-parameters),
  how many casts of text that wasn't blank gave null, and how many casts of a list of several values gave null.
- **A warning never fails a scheduled rule's run.** What the run left out is kept with the run: its counts and
  first examples are shown in the rule's execution history, beside the run's other results, and are logged.
- **A condition that isn't part of a search**, as of a receipt rule, a retention rule, a processor filter, the task
  list or a streaming rule's `filter`, has nowhere to report. The row doesn't match, and the error is logged as a
  warning: the first of each condition at once, and then a count every ten minutes.

### Conditions

- **A condition is a boolean, everywhere:** in `where`, `filter` and `having`, in `and`, `or` and `not`, and in the
  condition of `if()` and of any other function that takes one. A number is not a condition, so `if(Count, …)`,
  `if(1, …)` and `not(2)` are refused: write `Count != 0`. Text is not one either: `if('true', …)` is refused.
- **`where`, `filter` and `having` take any boolean expression**: see
  [Grammars](#conditions-in-where-filter-and-having).
- **A name alone is a condition** where it is a boolean, and matches a row only where its value is `true`:
  `where Active`. A name that is known not to be a boolean is refused.
- **A value of unknown type that is used as a condition** is checked for each row. One that turns out not to be a
  boolean, as text that says `true` or the number 1, is an error for the row, which advises the cast, and is not
  only no match.
- **`and`, `or` and `not` follow SQL** with nulls, as the [table](#nulls) says. `not` passes on an
  [error](#errors), and so do `and` and `or` unless they are decided without it. `not` can have brackets after
  it, as in Kusto, `not(a = b)`, and the functions `and(a, b)` and `or(a, b)` are kept.
- **`is true`, `is not true`, `is false` and `is not false`** test a condition and are never null: see
  [Nulls](#nulls).
- **A `not` in a tree with more than one item in it is true when none of them is:** `not {a, b}` is
  `not (a or b)`, as the editor shows it, in every tree and for every source: dashboards, rules, receipt and
  retention rules, processor filters, content auto-creation and explorer filters. With nulls it is as
  `not (a or b)` is. `not` of `not` cancels out.

### Expression trees and rules

The conditions of dashboards, views, processor filters, retention rules, receipt rules and analytic rules are trees
that are made in an editor and not written. A StroomQL `where` is turned into the same tree. A tree has three kinds
of item:

| Item | Holds |
| --- | --- |
| An operator | `and`, `or` or `not`, over the items in it |
| A term | A field, a condition and a value |
| A condition item | Any other condition, as StroomQL text: `lowerCase(UserId) = 'a'`, `Name like 'a%'` |

A tree is worked out with nulls and errors, as above, and keeps a row only if it is true. An `and` that has a
false item is false, and an `or` that has a true item is true, whatever the order of the items and whatever the
others give, so the rest of it needn't be worked out, and an error among the rest is not reported. Where no item
decides it, an error among its items is the result, and is reported. The exception is a
[term with no value](#terms-with-no-value), which is found before the tree is worked out and makes the whole tree
an error.

A conditional formatting rule is the exception. It is on a column and not a field, and matches as a column filter
does, typed or not: see [Quick and column filters](#quick-and-column-filters).

#### Typed and untyped terms

**A typed term** has its value saved as a StroomQL literal, as `'text'`, `10`, `true` or `('a', 'b')`, so its type is
part of it. For a field of a date, a datetime, a duration or a period the value is saved as constant text in the
default form of the type, as `'2024-01-01T00:00:00Z'`, `'2024-07-01'`, `'1h30m'` or `'P1M'`, which is read as the
type of the field. Everything in this section holds for it. It is worked out as the condition that StroomQL would
write, as `Name = 'apple'`, `Count between 1 and 5` or `Feed in ('a, b', 'c')`, by the same expressions as `filter`,
in memory and by Stroom's check of what a source narrows alike.

- **StroomQL writes typed terms**, and so does the term editor.
- **What is typed in the editor is a literal of the field's type**, with no quotes needed for text. So `0x1F` is a
  long, and a whole number has no point or exponent. Text that can't be read as the type is refused in its box, and
  refuses the query's Run, the dialog's OK and the document's Save. A term that is sent or already saved with a value
  that can't be read matches nothing, as a [term with no value](#terms-with-no-value) does. A field of `any` is read
  by the shape of the value, which is a named exception: see [Types and literals](#types-and-literals).
- **The box of a date, a datetime, a duration or a period reads what the `parse…()` of its type reads** with no
  pattern, and there is a box for each of the four.

  | Box | Takes | Refuses |
  | --- | --- | --- |
  | Date | `2024-07-01`, or a constant expression that gives a date, as `today() - P1D` | Text with a time, as a field of days takes a date and not a datetime |
  | Datetime | ISO 8601 as the [reader of datetimes](#the-reader-of-datetimes) reads it, `2024-07-01T09:30Z` or `2024-07-01 09:30`, date-only text, which is the start of that day, or a constant expression, as `startOfDay() - 1w` | A number, as `1719820800000` |
  | Duration | The short form or the time form of ISO 8601, with a sign before it if it has one: `1h30m`, `-1d2h`, `PT1H30M` | A fraction, as `1.5d`, a space, a clock, as `01:30:00`, and a number |
  | Period | All that `parsePeriod()` reads: `P1M`, `P1Y2M3D`, `P2W`, `-P1M`, `P1M-3D` | A short unit, as `1M`, and a time part, as `P1DT2H` |

- **A typed term saves a value of one of the four as constant text in the default form of its type.** A datetime is
  saved with `Z` or an offset, always, so what was typed with no offset, and read in the context zone, doesn't change
  with whoever reads it next. A date is saved as `2024-07-01`, a duration in the short form, `1h30m`, and a period in
  ISO 8601, `P1Y2M3D`, or in the mixed form where its signs differ, `P1M-3D`. The text is read back by the rule of
  [constant text against a named field](#what-establishes-a-type), so it reads as the same value. A value that is
  relative, as `startOfDay() - 1w` or `now() - P1D`, stays the text of its expression, and is worked out at each run.
- **Quotes in the value of a text field have one rule.** A value that is wholly in one pair of quotes is a StroomQL
  text literal, and is the text inside them, with its escapes: `'abc'` is `abc`, `''` is blank text and `' a '`
  keeps its spaces. Any other value is the text as it is typed, with any quotes in it as characters: `it's` and
  `'a' or 'b'`. To find text that is itself wholly in quotes, escape them: `'\'abc\''`.
- **The value of a date or a datetime can be a [constant expression](#constant-expressions)**, such as
  `startOfDay() - 1w`, as can the ends of a time range. It has no fields or aggregates, and gives a datetime, or a
  date, which against a datetime field is the start of its day in the context zone. A number is not a datetime, so
  milliseconds, as `1719820800000`, are refused with `fromEpoch(1719820800000 * 1ms)` suggested. See
  [Constant values and time ranges](#constant-values-and-time-ranges).
- **A parameter alone is typed too.** A value that is only a parameter, or a function of the current user, is read
  by the type of the term's field when the search starts: see [Parameters](#parameters).
- **Its conditions are those of StroomQL:** `=` matches case and has no wildcards, *contains* ignores case, `!=`
  never matches null, and the values of `in` are kept apart. *Not equal (or no value)* is `is distinct from`, and
  finds a row with no value too. A condition that a term can't hold, as `=~`, `like` or `is not true`, is a
  condition item. A term with no field is refused: `Field not set`.
- **Its literal is of the kind of its field.** One that isn't, in a tree that is sent or already saved, refuses the
  search when it starts: see [Comparing across kinds](#comparing-across-kinds). Text in quotes on a field of IP
  addresses, a number on a decimal field, and constant text on a field of a date, a datetime, a duration or a
  period, are read as the field's type.
- **A term of a field of `any`** is checked for each row, as an expression is: a row whose
  value is of another kind than the term's literal is an error for the row. An untyped term of such a field matches
  the text of the value. Elasticsearch is the exception: a term of a name that its mapping doesn't have is refused.
  See [Data sources](#data-sources).

**An untyped term** has plain text for its value, as everything saved before these rules has. What is saved doesn't
say the type of the field, so nothing can tell `10` from `'10'`, and the term keeps what it meant:

| An untyped term | Means |
| --- | --- |
| Its value | Read by the type of its field when it runs, by the reader of that type |
| The values of `in` and `between` | Split from the text: those of a date or a datetime at commas outside brackets and quotes, so that an expression is kept whole; those of a duration or a period only at commas; any other `between` at commas, and any other `in` at commas and spaces |
| `=`, `!=` and `in` on text | Ignore case, and have `*` and `?` as wildcards |
| `=` on an analysed field of an index | The value is given to the index's own query parser, so finds its words |
| `!=`, and a term under `not` | Find a row with no value, where the source found it before: in memory, Lucene, Solr and Elasticsearch |
| Its value on a field of a date, a datetime, a duration or a period | Constant text that is read as the type of the field, or for a date or a datetime a constant expression, exactly as the value of a typed term is. It keeps no older meaning: see below. |
| A text operator on a field that isn't text, as *contains* on an IP address | Matches the text of the value in memory, and is refused by an index |
| `is null` | Left to the source, as before |

- **An untyped term on a field of a date, a datetime, a duration or a period keeps no old meaning.** Its value is
  read as that of a typed term is, to the nanosecond. A plain number is not a datetime or a duration, so one is
  refused, with `fromEpoch(n * 1ms)` or the literal, as `1s`, as its hint, and datetime text on a date field is
  refused. The terms that were saved before these rules are rewritten, or listed, when Stroom is upgraded. A term
  that is rewritten silently finds what it found. One that is listed with a warning may find other rows, as its
  warning says, as where its constant was never read as a time and now is. A number on a field that becomes a
  duration at the upgrade, as the Meta Store's `Duration`, which was milliseconds, is written as a literal:
  `Duration > 1000` becomes `Duration > 1s`. Text with no offset on a source that read it in UTC is given its `Z`.
  Of the date points, `day()`, `week()`, `month()` and `year()` become `startOf…('UTC')`, `hour()` becomes
  `startOfHour('UTC')`, and `second()` and `minute()` become `floor(now(), 1s)` and `floor(now(), 1m)`. Inside a
  rule or a report no `'UTC'` is written, as UTC stays its context zone. A saved constant with a part that is finer
  than a millisecond is cut to the millisecond, as the old values were whole milliseconds. A number on a datetime
  field in a `where`, which never ran, is listed as an error. See [Checker and upgrade](#checker-and-upgrade).
- **Three things are the same as for a typed term**, as there is no old meaning worth keeping: an untyped term on a
  decimal field is checked exactly, and not by the nearest double; an untyped `between` takes equal ends, and
  refuses backwards ones; and one with [no value](#terms-with-no-value) is refused.
- **The untyped form is supported for good.** Clients of the API and imports that send plain values keep working,
  and make untyped terms. StroomQL and the term editor make none. The expressions that Stroom's own server code
  builds still do, and are to make none: see [Not covered](#not-covered).
- Not covered: a term of a dashboard whose literal is lost when a selection is put into it, so that it is read as
  untyped. It is a fault, for an issue of its own. A selection that only renames a parameter keeps the literal: see
  [Parameters](#parameters).
- **The editor of a tree marks each untyped term**, before it is edited, so that it can be seen which terms keep
  their old meaning and which will change if they are touched.
- **A term becomes typed** when its field, condition or value is changed in the term editor, which says under the
  value where a `*`, a `?` or the case of the text will now be read otherwise and points to *contains*,
  *starts with*, *ends with* and *matches regex*; or when the checker types it, which it does only where the typed
  term finds the same rows. No saved term that the checker types, or rewrites silently, changes its meaning by
  being upgraded. A term on a field of a time that is listed with a warning may find other rows: see
  [Constants that were not read](#constants-that-were-not-read) and [Outcomes](#outcomes). See
  [Checker and upgrade](#checker-and-upgrade) for what is typed and what is listed.

#### Condition items

- **A condition item is one line of StroomQL**, read by the grammar on the server, and worked out for each row by
  the same expressions as `filter`, so it gives true, false, null or an error. It can use no field at all, as
  `dayOfWeek(now()) >= 6`.
- **It is read when it is written.** A field that its data source hasn't is refused, by name. A source whose fields
  depend on its query, or no source, takes any field, and the search checks it. A receipt rule takes only the
  receipt fields. One with nothing written in it is refused: `A condition has nothing written in it`. One that is
  already saved and can't be read refuses a search, and matches no event of a streaming rule, where it is logged.
- **Its parameters** are given their values when the search starts, as a term's are, and one that is alone on one
  side of a comparison with a field is read by the field's type. In a tree that has no search a parameter is
  refused: see [Parameters](#parameters).
- **A field of many values is its list**, as it is in a `filter`, and is not tried one value at a time:
  `length(Groups) > 1` counts the values of `Groups`, and `Groups = 'admin'` is true if any of them is equal. See
  [Lists and JSON](#fields-of-many-values).
- **A source that can't search by one** finds the rows of the rest of the tree and Stroom checks each. A store that
  selects with no check, as a processor filter's or a retention rule's, refuses it. See
  [Data sources](#data-sources).
- **A StroomQL `where`** writes a term for a field compared with a value that names no field, and a condition item
  for anything else.
  `filter` and `having` are worked out by Stroom and have no condition items: see [Grammars](#grammars) for how
  they are held.

#### Terms with no value

- **A term with nothing written for its value, and no parameter in it, is refused** when it is saved, and can't be
  run. This is so for typed and untyped terms alike, in every tree that chooses data.
- **Blank text that is written is a value.** `''`, with its quotes, is blank text, by the
  [rule of quotes](#typed-and-untyped-terms), and a term of it can be saved: `Name = ''` finds blank text, and
  `Feed in ('', 'a')` has two values. Only a term with nothing typed has no value. There is no *is blank*
  condition: a condition item of `isEmpty(Name)` finds blank text and no value alike.
- **One that is already saved matches nothing**: the whole condition is an error for every row, even under *not*
  or *or*, and is reported, or logged where there is no search. It never matches everything. The checker lists it
  as an error.
- `is null` and `is not null` have no value.

#### Absent parameters

A parameter is absent if it is missing or its value is empty. This is the one rule for every condition: a term of a
dashboard with `${x}`, a StroomQL condition with `param('x')`, in any clause, and a condition item.

1. **A condition whose value is only parameters, all of them absent, is left out**, as if it weren't written. So
   `where Feed = param('feed')` chooses every feed when `feed` isn't given, as a dashboard's term of `${feed}`
   does, and `Size between param('min') and param('max')` is left out when neither is given. Left out is only for
   a condition that chooses rows: a `where`, a `filter` or a `having`, or a part of one under `and`, `or` and `not`,
   a term and a condition item. A comparison that is used as a value, in an `eval`, a `select` or the argument of a
   function, is null where its parameter is absent: `eval Match = Count = param('n')`.
2. **An `and`, `or` or `not` that is left with nothing in it is left out** too.
3. **A value of `in` that is only absent parameters is dropped from its values, and an end of `between` that is
   leaves that side open.** So `Feed in (param('a'), param('b'))` with only `b` absent is `Feed in (param('a'))`,
   and `Size between param('min') and param('max')` with only `max` absent is `Size >= param('min')`. With every
   value, or both ends, absent, the condition is left out, as 1 says. A list that `split()` makes of only absent
   parameters is the same: `UserId in split(param('users'), ',')` is left out when `users` isn't given.
4. **An absent parameter used anywhere else is null**, with the nulls of this section: in the text of a value with
   other text, as `prefix-${x}`, in arithmetic, or as an argument of a function. It is not refused.
5. **A term with nothing written for its value, and no parameter,** is a
   [term with no value](#terms-with-no-value), and is refused.
6. **A tree that has no search**, as of a processor filter, a retention rule or a receipt rule, has no parameters,
   so one that is written in it is refused when the tree is saved, and nothing is left out there, unless it has a
   default, which it then is. One that is already saved matches nothing, and is logged. See
   [Parameters](#parameters).
7. **An analytic rule and a report are treated as a tree that has no search is**, as nobody is there to give a
   value: a parameter with no default, in the query or in a condition of one, is refused when the rule or report is
   saved, and nothing is left out. One that is already saved fails at its next execution, and at each one until it
   is put right, with the reason in its execution history, and the checker lists it first. A dashboard and a
   query are not changed.
8. **A caller of the API can ask for absent parameters to be refused.** The search is then refused when it starts,
   naming each parameter that is absent and has no default, and nothing is left out.
9. **Every search reports the conditions that it left out**, as a message that names each condition and its
   parameter, so that a search that chose more rows than was meant says why.

In `having`, a parameter compared with a column is read by the type of the column, as [Parameters](#parameters)
says, so `having ${Effective Time} > param('ExpiryFloor')` has no floor when the parameter is absent.

A conditional formatting rule is the exception to a condition with nothing left in it choosing every row. A rule
whose conditions are all left out matches nothing, and is reported: see
[Quick and column filters](#conditional-formatting-rules).

## Grammars

What can be written, and how it is read. What a value or a comparison means is in the other sections.

There are two grammars, both in ANTLR 4, in `stroom-query-language`, and only the server runs them.

- **StroomQL** has one entry rule for each place it is written: a query, an expression, as in `eval`, `select` and
  the column of a dashboard's table, and a [constant expression](#constant-expressions), as in the value of a term
  of a date or a datetime field and an end of a time range.
- **The filters.** Quick filters and column filters share one grammar. See Quick and column filters.

A change to what can be written is a change to a grammar. Joins, windows, bracketed queries, `show` and `sql` keep
the forms and messages that their own designs give them, `stroom-query/JOINS_DESIGN.md` and
`stroom-query/WINDOW_DESIGN.md`, other than where this record says otherwise: Kusto's `kind=` after `join` has a
[message](#messages), the `select` of a bracketed query carries the types of its columns, and a `window` counts as
`floor()` does.


### Words

The lexer only finds where each word ends. What a word's text must be is checked by its reader, which gives the
reason. See [Messages](#messages).

- **The longest match wins**, so `trueish` and `andy` are names, and `1h30m`, `1d2h30m` and `P1Y2M3D` are each one
  literal.
- **Keywords and the names of functions ignore case.** Names of fields and columns don't, and nor do the units of a
  duration and the parts of a period: `1m` is a minute and `P1M` is a month, and `1M`, `1H` and `p1m` are refused.
- **Comments** are `// to the end of the line` and `/* … */`, which can run over several lines. They are left out
  before the query is read.
- **`_cs` and `~` touch their word**, with no space: `contains_cs`, `with_cs`, `like~`, `in~`, `regex~`.
  `like ~'a%'` is refused. Kusto's `!` touches its word too: `!contains`, `!in~`. `!` is otherwise only in `!=` and
  `!~`.
- **A character that is no part of StroomQL**, as `#` or the `:` of `annotation:Status`, is refused, with `${…}`
  suggested for a name.
- **The spellings of other languages have their own refusals**, which name what StroomQL writes. A pipe, `|`, is
  told that StroomQL has no pipes and that each clause is written after the last. `;` is told that a query has no
  end mark. `--` before a comment is told that a comment is `//`, and so are three backticks, which are Splunk's
  comment. The message for `--` is given only where the text doesn't read as arithmetic, so `a - -1` and `a--1`
  are two minus signs. `||` is told that text is joined with `+` or `concat()`. None of them is answered with
  advice about `${…}`. See [Messages](#messages) for the words of other languages.
- **Nothing comes straight after a value.** A literal that a letter, a digit, `_` or `.` comes straight after is
  refused, as `07`, `5L` and `1h30x` are. A unit straight after a unit is one literal, a duration: `1h30m`,
  `1d2h30m`.
- **A literal of a duration** is one word of whole numbers and units, with no spaces: `90m`, `1h3m24ms`. The units
  are `w`, `d`, `h`, `m`, `s`, `ms`, `us` and `ns`, in lower case only, the largest first and each once. `_` can be
  between two digits, as in `1_000ms`, and a number doesn't start with a zero and another digit. So `3m1h`, `1h1h`,
  `1.5h`, `1H`, `1M`, `1y` and `007s` are refused, each with what to write: see [Messages](#messages).
- **A literal of a period** is one word in the date form of ISO 8601: `P`, and then whole numbers with the parts `Y`,
  `M`, `W` and `D`, in upper case and in that order: `P1D`, `P3M1D`, `P1Y3M1D`, `P2W`, `P1W2D` and `P0D`. `P` with
  no part, lower case, as `p1d`, and a time part, as `P1DT2H`, are refused. A bare `PT1H` is refused too, with the
  hint `1h`, as in the text of a query a bare `P…` is always a period and a short literal is always a duration.
- **A sign is never part of a literal of a duration or a period.** `-1h30m`, `+1h` and `-P1M` are each a sign, which
  is an operator, and a literal. A sign inside one is refused, as `P1M-3D` and `-P1M-3D` are: write `P1M - P3D` or
  `period(0, 1, -3)`.
- **There is no literal of a date or of a datetime.** A bare date, padded or not, is refused where it is written with
  no spaces: four digits, `-`, one or two digits, `-` and one or two digits, as `2024-07-01` and `2024-7-1`, each
  with the hint `date('2024-07-01')`. With spaces, `2024 - 7 - 1` is arithmetic. A bare datetime, as
  `2024-07-01T09:30:00Z`, is refused with `datetime('2024-07-01T09:30:00Z')` as its hint. The lexer reads each as one
  word, so that the refusal is at its place and is not of a subtraction.

See Types and literals for how each value is written.


### Names

- **A bare name** is letters of any alphabet, digits and `_`, and doesn't start with a digit: `UserId`, `Größe`,
  `_name2`.
- **Dots join names**, in any number: `logon.UserId`, `source.geo.city`. A dot is only ever in a name: of a joined
  source's field, or of a field whose name has dots.
- **Any other name is in `${…}`**: one with a space or a symbol, one that starts with a digit, and one that is a
  keyword. `${Event Time}`, `${annotation:Status}`, `${1st}`, `${true}`. A part of a dotted name can be: `${a b}.c`
  is the name `a b.c`. There is no escape inside `${…}`, so a name with a `}` or a line break can't be written.
- **Backticks make a name too**: `` `Event Time` ``, `` `from` ``, `` `1st` ``. A name in backticks is the same
  name as in `${…}`, in every place that a name can be, and a part of a dotted name can be in them. It is never a
  parameter, in an Embedded Query pane and in the expression of a column of a dashboard's table too: see
  [Parameters as they are written](#parameters-as-they-are-written). It is taken as it is written, so a `*` in it
  is the character and not a wildcard. There is no escape inside backticks, so a name with a backtick or a line
  break can't be written in them. Three backticks are not a name: see [Words](#words).
- **A bare word with the shape of a period, or of an ISO duration, is never a name.** Bare, `P1D` is a period and
  `PT1H` is refused. A field or a column with such a name is written as any awkward name is, `${P1D}` or
  `` `PT1H` ``. This is the only shape that a bare name can't have. The shape is told whatever its case, so `p1d` and
  `pt1h` are refused bare too, with `P1D` and `1h` as their hints, and a field of such a name is written `${p1d}`.
- **An unknown name is refused** where the source declares all its fields and the name is neither a field nor a
  column, with the closest name suggested. Where the source doesn't declare all its fields, the name is a field of
  text where the source only gives text, and of no declared type where a store holds values of mixed types: see
  Types and literals.
- **Case matters.** An unknown name that differs only by case is refused, with the right one suggested.
- **Quotes never make a name of a field or column.** A value in quotes is text. The one exception is a name after
  `from`, `join`, `as` and `dictionary`: a data source, an alias or a column's name, and a dictionary. No value can
  be there, so the name may be in quotes, and needs them, or `${…}`, if it has a space or a symbol:
  `from "Logon events"`, `as 'My name'`, `in dictionary "Bad words"`. A name after `eval` is not in quotes.
- **Code that writes a name** writes it bare if it can be, and otherwise in `${…}`, as it does for a keyword and for
  a name with the shape of a period or of an ISO duration: `${from}`, `${P1D}`. It doesn't write backticks. A test
  checks that its list of keywords is the grammar's.


### Keywords

A keyword can't be a bare name. A field with the name of one is written `${…}`, as `${from}` and `${Limit}`, or in
backticks, or is named after `as` in quotes.

| | Keywords |
| --- | --- |
| Values | `true`, `false`, `null` |
| Expressions | `and`, `or`, `not`, `between`, `is`, `from`, `like`, `in`, `contains`, `startswith`, `endswith`, `has`, with their `_cs` and `~` forms |
| Queries | `from`, `join`, `where`, `eval`, `expand`, `window`, `filter`, `group`, `having`, `sort`, `limit`, `select`, `show`, `as` |

- **The other words of queries are names** that mean something in one place only, where the reader of the query
  checks them: the kinds of join (`inner`, `left`, `right`, `full`, `outer`, `semi`, `anti`), `sql`, `timezone`,
  `within`, `before`, `after`, `exists`, `dictionary`, `index`, `advance`, `offset`, `asc`, `desc`, `nulls`, `first`,
  `last`, `ignoring` and `case`. So fields called `Nulls`, `First`, `Case`, `Exists`, `Timezone` or `Offset` need no
  `${…}`. `sql` is the clause only straight after a data source, `dictionary` only after `in`, and `timezone` only
  where a clause can start and text in quotes or `param(` follows it.
- **So are the words that mean something only beside another word**, in the same way. `starts` and `ends` are
  operators only before `with`. `with` is a word of the language only after them, with its `_cs`, and before
  `index` in an `expand`. `matches` and `regex` are an operator only as the pair, `regex` with its `~`. `distinct`
  is one only after `is` or `is not` and before `from`, or as the function, with a bracket after it. `by` is one
  only after `group`, `sort` and `order`, and after the time field of a `window`. `on` is one only in a join line,
  before its keys. `order` is one only before `by`. Anywhere else each is a name, so fields called `Starts`, `With`,
  `Distinct`, `By`, `On` or `Order` need no `${…}`.
- **No new word is reserved.** The keywords of the table are all there will be. A word that is added to the
  language means something in its own place only, and is a name everywhere else, so a new clause or operator
  never breaks a field of its name in a saved query. `timezone` is such a word. The literals of periods reserve no
  word either, but a bare word with the shape of one is never a name: see [Names](#names).
- **Some of these words are also functions.** `true()`, `false()`, `null()`, `and()`, `or()`, `distinct()`,
  `contains()`, `contains_cs()`, `has()` and `has_cs()` can be called. A word of these is the function where a
  bracket follows it and no value comes before it, as in `has(Message, 'a')`, and the operator anywhere else, so
  `Message has ('a')` is the operator with a value in brackets. `not(a = b)` is `not` with brackets. The other
  text operators, such as `like`, can't be called as one.


### Clauses and their order

A query is a list of clauses. It starts with `from`, which is the only clause that it needs. A query with no
`select` and no `group by` shows every column, as `select *` does. One with a `group by` and no `select` is
refused, with advice to name its columns in a `select`. A clause out of order, or more often than it can be, is
refused at the clause, naming both: `Unexpected token WHERE after SELECT`.

| Order | Clause | How often |
| --- | --- | --- |
| 1 | `from`, with its `sql` if it has one | Once |
| 2 | Join lines, each with its `sql`, and its keys after `on` | Any number |
| 3 | `timezone` | Once, and only in the outermost query |
| 4 | `where` | Once |
| 5 | `eval`, `expand` and `window`, in any order | `eval` and `expand` any number, `window` once |
| 6 | `filter` | Once |
| 7 | `group by` | Any number |
| 8 | `having` | Once |
| 9 | `limit` and `select`, in either order | Once each |
| 10 | `show` | Once, and only with a `select` |

- **`sort by` is written after `filter` and before `limit`**: among the `group by` clauses or after them, before
  or after `having`, and before or after `select`. It is written once: a second `sort by` is refused wherever it
  is, as a query has one order. One after `limit` is refused, with advice to write it before the `limit`, as rows
  are sorted before the first of them are taken.
- **`order by` is `sort by`.** It is read as the same clause, in the same places, with the same directions and
  options, and counts as the query's one `sort by`. Stroom writes `sort by`.
- **`sort by` can come before or after `having` and before or after `select`, and `limit` before or after
  `select`.** Each order means the same. So a query can be written with its last clauses in SQL's order,
  `group by`, `having`, `sort by`, `limit`, with its `select` before the `sort by` or after it:
  `select User, count() as n sort by n desc limit 10`. The user's guide teaches `group by`, `having`, `sort by`,
  `select`, `limit`. A test reads every example of the user's guide.
- **Nothing is ignored.** Words left after a clause, as in `sort by a desc extra`, `sort` without `by`, two
  conditions with no `and` or `or` between them, as in `(a = 1) (b = 2)`, a `sql` clause that isn't straight after
  a data source, and a name after `select *` are refused. A query that would show no columns is refused too, as
  one with a `group by` and no `select` is.
- **The grammar reads clauses in any order**, and the reader of the query checks the order after it, so that what
  is said of a clause out of place names the clause and not a word that was not expected.

| Clause | Takes |
| --- | --- |
| `from` | A data source: a name, which may be in quotes, `param('Source')`, or a query in brackets. Then an alias after `as`, and `sql` with the SQL to run in quotes, if they are given. A parameter with no value is refused here, as a query needs a source. |
| `join` | The kind of join, a data source as `from` takes, an alias, the keys after `on`, and a time window if it has one: `within 10m after logon.EventTime`. See below for how `within` is written. |
| `timezone` | The context zone of the query, as constant text or a parameter: `timezone 'Europe/London'`. See below. |
| `where` | A [condition](#conditions-in-where-filter-and-having) |
| `eval` | A name, `=` and an expression: `eval Elapsed = LogoffTime - LogonTime`. One clause can make several, with commas between them, `eval a = 1, b = a + 1`, which mean what an `eval` for each would, in turn: each sees those before it. The name can be one that a field or an earlier `eval` has. Clauses after it see the new value, and its own expression sees the old one: `eval UserId = upperCase(UserId)`. |
| `expand` | A name of a field or an `eval`, `expand Groups`, or a name, `=` and an expression, as `eval` takes: `expand g = parseJson(Doc)['groups']`. Then `with index i`, if the place of each value, from 0, is to be named, which needs a name of its own. Clauses after it see one value, and those before it the list. An aggregate is refused, and so is a function of the window, as rows are made before they are put into windows. It is refused in a streaming rule, as `window` is. See Lists and JSON for the rows it makes. |
| `window` | A time field, `by` and a size, then `advance` and a size and `offset` and a size, each once, if they are given: `window EventTime by 1h advance 15m`, `window EventTime by 1h offset 15m`. See below. |
| `filter` | A condition |
| `group by` | Names, with commas between them. Each further `group by` groups within the one before it. An expression is refused, and the refusal gives the mend with the expression that was written: an `eval` that names it, and a `group by` of that name. |
| `having` | A condition |
| `sort by` | Names, with commas between them, each with a direction and options: `sort by Name desc nulls first ignoring case`. The direction is `asc` or `desc`. The options are `nulls first` or `nulls last`, and `ignoring case`. They can be in any order, the direction before or after the options, each once. `nulls middle`, `ignoring` alone, and a direction or an option given twice are refused. An expression is refused, as in `group by`, with the `eval` to write. `order by` is the same clause. See Sorts, grouping and joins for what they do. |
| `select` | Columns, with commas between them. Each is `*`, a name, a name with a wildcard, as `${Event*}`, which gives a column for each field that it matches, or an expression. `as` gives a column its name, and without it a column has the name of its field or the text of its expression. `*` and a name with a wildcard can't be named with `as`. |
| `limit` | The most rows, as a whole number: `limit 10`. Then `offset` and a whole number, if rows are to be left out first: `limit 10 offset 100` leaves out the first 100 rows, in the order of the query, and gives the next 10. The number after `offset` is 0 or more, and is written once. Numbers with commas between them are for each level of grouping in turn, and are never rows to leave out: `limit 100, 10` is 100 groups and 10 rows in each. That form runs with a warning that says so and names `offset`, but only where the query has fewer than two levels of grouping: with two levels or more it is the only way to write the limits, so it has no warning. See Checker and upgrade for the warning. |
| `show` | A visualisation and its settings, as names and values: `show LineChart(x = EventTime, y = count)`. A value is a name, text, a number, `true` or `false`. |

A query in brackets, in `from`, in a join line, or after `exists` or `in` in a `where`, is a query that starts with
`from`. It can't have a `show` or a `timezone`. One after `exists` or `in` can have only `from`, `sql`, `where` and
`select`, and can be used only at the top level of a `where`, joined to the rest by `and`. Its `select` gives each of
its columns a type, so what is compared with them is checked when the search starts: see Sorts, grouping and joins.

Names, types and operators are checked when the query is compiled, and what is wrong is refused with the reason. A
saved query that no longer fits, as when a field's type has changed, is refused when it is run.

**`timezone`** sets the [context zone](#time-zones) of the query: `timezone 'Europe/London'`.

- **It is written after `from` and the join lines, and before `where`**, so that it is seen before anything that
  reads a clock or a calendar.
- **Its value is one zone, and is a constant.** It is text in quotes, in one of the
  [three forms](#names-of-time-zones) that a zone given to a function has, spelled exactly: `timezone 'UTC'`,
  `timezone '+01:00'`, `timezone 'Europe/London'`. Any other spelling, as `'GMT'` or `'utc'`, is refused when the
  query is compiled, with the hint that the same text has as the zone of a function. Blank text is refused.
- **A parameter can give it**: `timezone param('tz')`. Its value is read when the search starts, and one that is not
  in one of the three forms refuses the search then, with the value and the hint. A parameter that is absent leaves
  the clause out, as it leaves a condition out, so the context zone is the next that there is, and the search
  reports it with the conditions that it left out. In an analytic rule or a report a parameter with no default is
  refused when it is saved, as it is anywhere in one.
- **Nothing else can give it.** A field, a function, and text that is joined or worked out, are refused, as one zone
  holds for every row.
- **It is written at most once**, and a second is refused. It is for the whole query, its joins and its bracketed
  queries included, so one in a bracketed query is refused, with the advice to write it in the outer query.
- **It comes first** among what sets the context zone, before the preference of a user and the zone of a rule or a
  report, so a query that has it means the same to everyone who runs it.
- `timezone` is a word of the language only there. Stroom writes the clause after the join lines.

**`window`** is written `window <time field> by <size>`, and then, if they are given, `advance <size>` and
`offset <size>`, each once, with the advance before the offset or after it.

- **The size, the advance and the offset are constants**, and each is a duration or a period. Each is a literal, as
  `1h`, `1d` or `P1D`, or a constant expression that gives one, as `parseDuration(param('by'))`. A field is refused.
- **A plain number is refused**, with the advice to give it a unit: `by 60` gets `60s` or `60m`. The old spellings of
  months and years, `by 1M` and `by 1y`, are refused as the literals are, with `P1M` and `P1Y`.
- **A sign before the offset is read, and a negative offset is then refused**, with the positive spelling as its
  hint: `offset -6h` beside a size of a day gets `offset 18h`.
- **There is no `origin`**, and no other word after the size.
- A query has one `window`. It is refused in a streaming rule.

[Windows](#windows) has what each of the three can be beside the others, how windows are counted, and the cap on the
windows that one row falls in.

**`within`** ends a join line, after its keys: `within <size> after | before <time field>`.

- **The size** is a positive constant, a duration or a period, written as a `window` writes its size: `within 10m`,
  `within 7d`, `within P1M`.
- **The time field** is a field of the first source, which is the left side of the join, and is the anchor. One of
  `after` and `before` is written, and neither can be left out.
- **Both ends are included.** With `after`, a row of the joined source matches where its time is at or after the
  anchor and at or before the anchor with the size added. With `before`, it matches where its time is at or after
  the anchor less the size and at or before the anchor. So a row at the very time of the anchor, and one exactly the
  size from it, both match, as they did before these rules. This differs from a window and a bucket of rounding,
  which hold their start and not their end.

[Windows](#windows) has what the size can be and how the far bound is worked out, and `stroom-query/JOINS_DESIGN.md`
the rest of a join.

### Conditions in where, filter and having

`where`, `filter` and `having` take any boolean expression, with an expression on either side of an operator:
`where toLong(Size) > Limit`, `where 5 < Size`. `where` chooses events before they are grouped, `filter` chooses
rows after `eval` and `expand`, and `having` chooses rows after grouping. A condition means the same in all three.
See Comparisons and nulls.

- **A bare word on the right is a name**, never text. `where X = apple` compares two fields, and is refused if
  there is no `apple`, with advice to put text in quotes. Old Stroom read such a word as text, so a saved one that is
  now the name of a field is put in quotes by the upgrade: see [the other rewrites](#the-other-rewrites).
- **In `where` a name is a field** of the data source, or of a joined source by its alias. `where` comes before
  `eval`, so it sees no `eval`. A name in a `where` that an `eval` makes is refused with that reason, and with
  advice to test it in a `filter`: it is not told as an unknown name.
- **In `filter` and `having` a name is the column of that name**, from `select … as` or `eval`, or else the
  source's field, whether or not it is selected. It is refused if it is neither. That is so inside an expression
  too, in both clauses: `filter lowerCase(Label) = 'x'` sees a `Label` that `select … as` names.
- **Only `where` narrows the search.** A `filter` is tested on each row after the source has given it. A `filter`,
  or a part of one that is joined to the rest by `and` at its top level, that names only fields of the source and
  that the source could have searched for as it is written, runs with a warning that it would narrow the search in
  the `where`. The warning is given only where the condition would not be refused in the `where` and would find
  the same rows there. So it knows every refusal of Data sources, and it is never given for a `has` on an analysed
  field, which finds other rows in a `where`. See Checker and upgrade for the warning.
- **An aggregate**, such as `count()`, can be in `having`. It is refused in `where` and `filter`, which are worked
  out for each row before any grouping, and in the keys of a join.
- **Quoted text alone on the left of a comparison is refused**, as in `'UserId' = 'bob'`, in all three clauses,
  with advice to write `${…}`, as queries used to name fields in quotes. This is an exception to an expression
  meaning the same everywhere, and is for good: text on the left of a comparison is never useful. This is so for
  an address in quotes too, so `'10.0.0.1' = Ip` is refused in these clauses: write the field first,
  `Ip = '10.0.0.1'`.
- **Quoted text alone as an item of `select` is refused**, with or without `as`, for the same reason:
  `select "Event Time"` and `select 'x' as Label`. A column of fixed text is written with a function,
  `concat('x') as Label`. This is a guard for queries written when quoted text was a name.
  `eval Label = 'x'` is text, as it always was.
- **The values of `in`** are in brackets, `x in ('a', 'b')`, and are kept apart: see Comparisons and nulls. `in`
  also takes a list, `x in Groups`, a dictionary, `x in dictionary Words`, and in a `where` a query in brackets,
  `x in (from Teams select team)`. A list among the values in brackets gives its values, so `x in (Groups)` is
  `x in Groups`, and `x in (Groups, 'admin')` is the values of `Groups` and `'admin'`. One value that isn't a list,
  as in `x in 'a'`, is refused. A sign before a number is part of it: `in (-1, 2)`.
- **`not`** can be written before `between`, `in` and the text operators: see Comparisons and nulls.
- **Hidden columns.** Stroom works out the conditions of `filter` and `having` in hidden columns that it names
  `filter_1`, `filter_2` and `having_1`, and so on. A column or an `eval` of a query can have such a name, and
  Stroom then takes the next number.


### Expressions

**Order.** Signs come first, then `^`, then `*` `/` `%`, then `+` `-`, then comparisons and the text operators,
then `not`, then `and`, then `or`. Those at one level go from left to right.

- `-2 ^ 2` is 4, `2 ^ 3 ^ 2` is 64, and `not a = b` is `not (a = b)`.
- A sign is `-` or `+` with nothing before it. Both are checked alike, and take a number, a duration or a period:
  `+'a'` is refused, as `-'a'` is.
- A comparison of a comparison, `a < b < c`, is refused, with advice to write `a < b and b < c`.
- The ends of `x between a and b` are read before any `and` after it.
- A condition with `and` and `or` and no brackets between them, such as `a and b or c`, runs as
  `(a and b) or c`. See Checker and upgrade for the warning.

**What is written.** Values are as in Types and literals. Besides them:

| Written | Is |
| --- | --- |
| `Name`, `${My field}`, `logon.UserId` | A field or column |
| `name(…)` | A function, with expressions between commas |
| `(…)` | Brackets |
| `['a', 'b']` | A list |
| `x[0]`, `doc['user']['name']` | A value picked from a list or JSON, any number of times |
| `=`, `!=`, `<`, `<=`, `>`, `>=` | Comparisons. `==` is `=`, and `<>` is `!=`. |
| `=~`, `!~` | Equal and not equal, ignoring case |
| `between a and b`, `not between` | |
| `in`, `not in`, `in~` | With values in brackets, a list or a dictionary |
| `is null`, `is not null`, `is distinct from`, `is not distinct from` | |
| `is true`, `is not true`, `is false`, `is not false` | After a boolean. See Comparisons and nulls. |
| `like`, `like~`, `matches regex`, `matches regex~` | Two words for `matches regex` |
| `contains`, `starts with`, `ends with`, `has`, and each with `_cs` | Two words for `starts with` and `ends with`, with `_cs` after `with` |
| `startswith`, `endswith`, their `_cs` forms, and `!` before `contains`, `startswith`, `endswith`, `has` and `in` | Kusto's spellings, which mean the same |

- **Each operator has a function**, as `add()`, `subtract()`, `multiply()`, `divide()`, `power()`, `negate()` and
  `equals()`, which is checked as the operator is. `and()` and `or()` take any number of booleans.
- **`param('x')`** takes the name of one parameter, with or without quotes, and is written in any case:
  `param(Feed)`, `PARAM("Feed")`. Anything else in its brackets is refused.
- The same expression means the same in every clause. See Comparisons and nulls, and Functions and operators.


### Constant expressions

The value of a term of a date or a datetime field, an end of a time range, a parameter that is read for a datetime
field, and what is typed in a Date Time box of a dashboard, has no form of its own. It is constant text or a constant
expression. See [Constant values and time ranges](#constant-values-and-time-ranges) for what each means.

The box of a column of a table is not one of these. It takes constant text, and of a constant expression only the
relative forms, and its rule is stated once, in [Column filters](#column-filters).

- **Constant text** is not StroomQL. It is given whole to the [reader](#reading-text) of the type of its field, so it
  takes what data takes, as a lower case `t`, one space in place of the `T`, and a zone in brackets. In the text of
  a query it is in quotes, `Time > '2024-07-01T09:30Z'`, and in a box it has none.
- **A constant expression** is StroomQL, and has an entry rule of its own in the grammar. It is an expression with no
  fields and no aggregates, which is worked out once, when the query runs, and gives a date or a datetime:
  `now() - P1D`, `startOfDay() - 1w`, `floor(now(), 1h)`, `datetime('2024-03-01T00:00Z') + 1d`.
- **Which of the two a value in a Date Time box of a dashboard is**, where there are no quotes to say, is tried in
  that order. A value that the reader of the type reads is constant text. Any other is read as an expression. Where
  it is neither, the refusal is the reader's if the value starts with a digit, and the grammar's if it doesn't.
- A sum needs no spaces: `now()-1d`.
- The values of `between` and `in` are split at the commas that are not inside brackets or quotes, so
  `floor(now(), P1D), now()` is two.
- A constant expression in the text of a query is read with the query, by the grammar, so a mistake is at its place.
- Each refusal names its mend: a whole number, with `fromEpoch(n * 1ms)`; a duration or a period alone, to add it to
  a datetime as in `startOfDay() - 1w` or `now() - P1M`; a date point with no `startOf`, as `day()`, with
  `startOfDay()`; and a field or an aggregate, that the value is worked out once and has no row.


### Parameters as they are written

A parameter is a value. It never gives the name of a field, a keyword or any other part of a query, and its value
is never put into the text of a query. See Types and literals for how its value is read, and Comparisons and nulls
for one that has no value.

- **In StroomQL** a parameter is `param('x')`.
- **In the StroomQL of an Embedded Query pane of a dashboard**, `${x}` is the dashboard's parameter `x`, and is
  read as `param('x')`. With no value it is its default, as text: `${x:-default}`. With neither it is an absent
  parameter, and is not read as the field `x`. So a field with the name of a parameter of the dashboard is named
  there in backticks, `` `x` ``, which are never a parameter. Where `${x}` is written there and `x` is both a
  parameter of the dashboard and a field or column of the query, the query runs with a warning that says the
  parameter is used, and how to name the field. See Checker and upgrade for the warning. Each use has its own
  default, so `${feed:-A}` and `${feed:-B}` differ where `feed` has no value, and
  a value replaces every default. `'${feed}'` in quotes is text, and is left as it is.
- **In the value of a term**, a value of only `${x}` is the parameter, and `${x:-5}` gives it a default. In a list
  of values each `${x}` alone is replaced on its own, so the other values keep their text and types.
- **Text that StroomQL wrote is never changed by a parameter.** `where Message contains '${jndi:'` is those
  characters: the term is marked as one that takes no parameters, and keeps the mark while its text isn't edited.
- **In the expression of a column of a dashboard's table**, `${x}` is replaced by its value as it would be read
  if it were written there. This is the one place in an expression where a value is put into text. A value with the
  shape of a date or a datetime has no literal to be, so is text in quotes, and is written inside its constructor,
  with no quotes around the parameter: `date(${p})` is `date('2024-01-01')`, and `datetime(${p})` is
  `datetime('2024-01-01T09:30:00Z')`. Text in quotes is never changed by a parameter, there as everywhere, so
  `date('${p}')` is the text `${p}`, which is refused as a date. A name in backticks is never replaced. See
  [Types and literals](#parameters).


### The query model

A condition that is saved or sent, as the `where` of a search, the expression of a dashboard's query, a processor
filter, a receipt rule or a retention rule, is an expression tree. StroomQL is its written form.

**Items.** A tree has operators, terms and condition items. What each is and means is in Comparisons and nulls,
and this is how a term's value is saved.

- **Typed.** The value is a StroomQL literal: `'text'`, `10`, `true`. The values of `in` and of `between` are a list
  in brackets, `('a, b', 'c')` and `(1, 5)`, so each is read apart. A typed term that is sent by a caller of the API,
  or is in a saved tree, is checked as one that is written: a value of a kind that doesn't fit its field is refused
  when the search starts. See Comparisons and nulls.
- **A typed value of a date, a datetime, a duration or a period is constant text**, in quotes, in the default form of
  its type: `'2024-01-01T00:00:00Z'`, `'2024-07-01'`, `'1h30m'` and `'P1Y2M'`, and `'P1M-3D'` for a period of mixed
  signs. A datetime always has `Z` or an offset. It is read by the type of the term's field, as
  [constant text against a named field](#what-establishes-a-type) is. A value that is relative is kept as the text of
  its [constant expression](#constant-expressions), with no quotes, as `startOfDay() - 1w`.
- **Untyped.** The value is plain text. StroomQL and the term editor write typed terms. See Comparisons and nulls
  for what an untyped term means and how its values are split, and Checker and upgrade for how old terms become
  typed.
- **A term with both** is its literal. Giving a term plain text takes its literal away. The plain text of a typed
  term, for a client that reads `value`, is its values without quotes, joined by commas.

**What StroomQL writes.** The tree of a StroomQL query is never saved, only its text.

- In `where`, a field compared with a value that names no field is a typed term. The comparisons are `=`, `!=`,
  `<`, `<=`, `>`, `>=`, `between`, `in`, `in dictionary`, `is null`, `is not null`, `has` and `has_cs`. Any other
  condition is a condition item: one with an expression on the left, a name on the right, or another operator, as
  `like`, `contains` or `=~`.
- The term editor's text conditions, *contains*, *starts with*, *ends with* and *matches regex*, are terms.
  StroomQL writes them as condition items.
- A constant value is worked out when the query is compiled, and written as one literal: `Size = 1e5-1` is `99999`.
  It is written as Types and literals says a literal is. One that fails, as `1e308 * 10` or `1 / 0`, is refused. In
  quotes it stays text: `Size = '1e5'`. A name in it makes a condition item, as in `Size = host-1e5`.
- A constant value of a date, a datetime, a duration or a period is worked out then too, and written as constant
  text in the default form of its type. So constants fold: `1w` is `'7d'`, `24h` is `'1d'`, `1h + 30m` is `'1h30m'`,
  `P12M` is `'P1Y'`, `P2W` is `'P14D'`, and `datetime('2024-07-01T09:30', 'Europe/Paris')` is
  `'2024-07-01T07:30:00Z'`. One that reads the time now, as `now() - P1D` or `startOfDay()`, is not worked out then,
  and is kept as its expression.
- A value that is `param('x')`, or a function of the current user, is kept as the parameter, and is read by the
  type of the term's field when the search starts.
- `has(Message, 'login', 'fuzziness', 'AUTO')` and `similar(Vector, 'text')` are terms in a `where`. See
  Functions and operators.
- `not` is an operator of the tree over the terms and condition items in it. A `not` that is written inside a
  condition item is part of the item.
- `filter` and `having` have no condition items. A condition there that a term can't hold is worked out in a
  hidden column, which a term tests for `true`.

**A condition item** is read by the grammar on the server.

- It names every field that it uses, and no other. The server works the fields out from the text, and doesn't
  trust those sent with it: an item whose fields differ, or that uses a field the source doesn't have, is refused.
- One with no text is refused: `A condition has nothing written in it`.
- It can't have an aggregate.
- A `param()` in it is given its value when the search starts, as a term's is, and is read as Types and literals
  says. It is never written into the item's text. An absent one is null, and an item whose value is only absent
  parameters is left out: see Comparisons and nulls. The functions of the current user are given their values when
  the search starts.
- Where a source or a screen needs a term and is given a condition item, the refusal says that the condition isn't
  a field compared with a value. Where it is a field compared with a bare name, as `Feed = TEST_FEED`, it adds
  that text is written in quotes. See Data sources for which sources work out a condition item.

**The editor of terms** writes typed terms. What may be typed as a value, and what is refused, is in Comparisons
and nulls, and what happens to a saved term that is edited is in Checker and upgrade. Its boxes are these.

- An untyped term is marked as one before it is edited, so it is seen which terms are still read the old way.
- Beside `!=`, wherever it offers that, it offers *not equal (or no value)*, which is true of a row with no
  value too, and is `is distinct from`. See Comparisons and nulls.
- A date or a datetime field takes constant text or a [constant expression](#constant-expressions). A duration and a
  period each have a box of their own, which reads what the `parse…()` of its type reads. The value must be in the
  range of its type.
- The box of `in` has values separated by commas. Quotes, single or double, keep a comma or the spaces at an end
  in a value. Blank text is written `''`, and is kept as a value, and nothing between two commas is left out.
  `between` needs a value to start from and one to end at. The value of `contains`, `starts with`, `ends with` and
  `has` is text.
- A condition item is edited, and added, as one line of StroomQL, which the server reads as it is typed and when
  its editing ends, giving the reason if it is refused. Adding one is offered only where the screen's sources can
  work one out.


### What Stroom writes

Where Stroom writes an expression or a value as StroomQL, it reads back as the same value of the same type.

- Text has its escapes, so a line break is `\n`.
- An operator is written as an operator: `a =~ b`, and not `=~(a, b)`. It is written in StroomQL's first spelling:
  `!=` and not `<>`, `=` and not `==`, `sort by` and not `order by`.
- A number, a list and JSON are written as Types and literals says.
- **A datetime** is written `datetime('2024-07-01T09:30:00Z')`: its instant in UTC, in the default form, with no
  fraction for a whole second and otherwise 3, 6 or 9 digits, the fewest that lose nothing. **A date** is written
  `date('2024-07-01')`.
- **A duration** is written as its literal in the short form, from days down, with no weeks: `1h30m`, `1d2h30m` and
  `7d`. A negative one has a sign before it, `-1h30m`.
- **A period** is written as its literal, with whole years taken out of its months, and no weeks: `P1Y2M3D`, `P14D`.
  A negative one has a sign before it, `-P1M`.
- **A period of mixed signs has no literal**, so in a query it is written `period(0, 1, -3)`, by its months and its
  days, with a 0 for the years.
- **As constant text against a named field**, as in the value of a typed term and a parameter that is read by its
  type, each of the four is the text of its default form: a datetime with `Z` or an offset, `2024-07-01`, `1h30m`
  and `P1Y2M3D`. A period of mixed signs is there the mixed form, `'P1M-3D'`, which `parsePeriod()` reads and a
  literal can't be.
- A name is bare, or in `${…}`, and never in backticks. One with the shape of a period or of an ISO duration is in
  `${…}`: `${P1D}`.
- The `timezone` clause is written after the join lines, with its zone in one of the three forms.


### Completion and colouring

The editor and the grammar are kept the same.

- **Completion** reads what is typed so far with StroomQL's own lexer, so a word is what the grammar says it is,
  and offers the clauses that can come next by the [order](#clauses-and-their-order) above.
- Nothing is offered inside quoted text, or inside the SQL of a `sql` clause. Names of fields are offered inside
  backticks, as they are inside `${…}`.
- `sort by` is offered after `select` too, and `offset` after the number of a `limit`. `order by` is read, and
  not offered. `timezone` is offered after `from` and the join lines, where it can be written.
- Fields are offered after `is distinct from`, whose `from` is not a clause. Dictionaries are offered after
  `dictionary`, after every spelling of `in`: `in`, `in~`, `!in` and `!in~`. An alias named `sql` is not a `sql`
  clause.
- Operators, as `like` and `starts with`, aren't offered as functions. `contains()` and `has()` are both.
- **Colouring** is a copy of the lexer's rules, in the browser, and a test fails if its words differ from the
  lexer's. Keywords are coloured in any case, and units with their case. A literal is coloured only as far as the
  lexer reads it, as the type it reads it as, and what is refused for what comes straight after it, as `07` or
  `1D`, is marked as wrong. A word that means something in one place only, as `desc`, `within`, `timezone` and
  `sql`, is coloured there only: `starts`, `with`, `by`, `on`, `distinct` and `order` are among them, and are
  coloured as names anywhere else. A name in backticks is coloured as a name. A keyword that a bracket follows and
  that is a function, as `contains(`, is coloured as one.
- **A literal of a period, `P…`, is coloured as one literal**, as a duration is. What the lexer reads as one word and
  its reader refuses is marked as wrong: `1M`, `1y`, `1.5h`, `PT1H`, `P1DT2H`, `p1d`, and a bare date or datetime.


### Messages

A mistake in what is written is refused in Stroom's own words, and not the parser's.

- It names the field, column or argument, says the reason, and suggests what to write, in StroomQL's own
  spellings.
- It has the place of the text that is wrong, so the editor can mark it. Places count characters as the editor
  does, so are right after an emoji.
- A literal is checked by its reader, which gives the reason: `Number is out of range`, which unit is unknown or in
  the wrong case, which part of a period is out of order.
- A keyword where a name is wanted is told as one, with how to write the name: `${from}`.
- **A spelling of another language is told as one**, with what StroomQL writes for it. It is not accepted. A word
  of these that is a clause, as `extend`, is told where a clause is expected, and is a name anywhere else.

  | Written | The message names |
  | --- | --- |
  | `\|` | No pipes: each clause is written after the last |
  | `;` | No end mark: a query ends where its text does |
  | `--`, three backticks | `//` and `/* … */` |
  | `extend` | `eval` |
  | `project` | `select` |
  | `summarize` | `group by`, with its aggregates in `select` |
  | `take` | `limit` |
  | `kind=` after `join` | The kinds of join, written before `join`: `left join` |
  | `\|\|` | `+` and `concat()` |
  | `avg()`, `iff()`, `strcat()` | Stroom's function for each: see Functions and operators |
  | `datetime_add()`, `DATEADD()` | `addPeriod()`, or `+` with a period or a duration: `Time + n * P1M`, and `Time + n * 1d` for exact days |
  | `datetime_diff()`, `dateDiff()` | `daysBetween()`, `periodBetween()`, or a division, `(b - a) / 1h` |
  | `ago(x)` | `now() - x` |
  | `bin(x, s)` of a date, a datetime or a duration | `floor(x, s)`. `bin()` of a number is StroomQL. |
  | `endOfDay(x)`, `endOfDay()` | `startOfDay(date(x) + P1D)`, `startOfDay(today() + P1D)`, as the end of a unit is the start of the next |
  | `startOfWeek(x, n)`, and the like with a number of units | `startOfWeek(x) + n * P1W` |

- **A literal of a time that is written wrongly is told what to write.**

  | Written | The message names |
  | --- | --- |
  | `1H`, `100MS` | The unit in lower case: `1h`, `100ms` |
  | `1M` | `P1M`, as `M` is the month of a period, and a minute is `1m` |
  | `1y`, `1Y` | `P1Y`, as a duration has no unit for a year |
  | `3mon` | `P3M` |
  | `1.5h` | `1h30m`, as the number of a unit is whole |
  | `3m1h`, `1h1h` | The units with the largest first and each once: `1h3m`, `2h` |
  | `PT1H`, `PT1H30M` | `1h`, `1h30m`, as ISO 8601 is not a literal of a duration. As text it is read: `parseDuration('PT1H30M')`. |
  | `P1DT2H` | To add each to the date or the datetime: `Time + P1D + 2h` |
  | `p1d`, `P` | A period in upper case with its parts: `P1D` |
  | `P1M-3D`, `-P1M-3D` | `P1M - P3D`, or `period(0, 1, -3)` |
  | `2024-07-01`, `2024-7-1` | `date('2024-07-01')` |
  | `2024-07-01T09:30:00Z` | `datetime('2024-07-01T09:30:00Z')` |
  | `datetime('2024-07-01')` | `startOfDay(date('2024-07-01'))` |
  | `date('2024-07-01T09:30Z')` | `date(datetime('2024-07-01T09:30Z'))` |
  | `datetime('2024-03-01T24:00')` | The next day's 00:00: `2024-03-02T00:00` |
  | `'1h'` against an expression of durations, `'2024-07-01'` against one of dates | The literal or the constructor: `1h`, `date('2024-07-01')` |

- **A name that is not a function is told the spelling to use**, and never runs.

  | Written | The message names |
  | --- | --- |
  | `hours(n)`, `minutes(n)`, `seconds(n)`, `milliseconds(n)`, `microseconds(n)`, `nanoseconds(n)` | `n * 1h`, `n * 1m`, `n * 1s`, `n * 1ms`, `n * 1us`, `n * 1ns` |
  | `years(n)`, `months(n)` | `n * P1Y`, `n * P1M` |
  | `days(n)`, `weeks(n)` | Both meanings: `n * P1D` for days of the calendar or `n * 1d` for 24 hours, and `n * P1W` or `n * 1w` |
  | `day()`, `week()`, `month()`, `year()` and `hour()` with no argument | `startOfDay()`, `startOfWeek()`, `startOfMonth()`, `startOfYear()` and `startOfHour()`, so the old `day()`, the start of today, is never read as `day(x)`, the day of the month |
  | `minute()`, `second()` with no argument | `floor(now(), 1m)`, `floor(now(), 1s)` |
  | A pattern of Java, as `'yyyy-MM-dd HH:mm'` | That a pattern has its placeholders in braces, with the braced form where the conversion is exact: `'{year}-{month}-{day} {hour}:{minute}'` |
  | A pattern of another tool, as `'%Y-%m-%d'`, and a placeholder with no braces, as `'h hours'` | That text with no braces must be the name of a style: see [Patterns](#patterns) |
  | A time zone in another spelling, as `'GMT'`, `'Z'`, `'+0100'` or `'CET'` | Its spelling in one of the three forms, or to name a place or an offset: see [names of time zones](#names-of-time-zones) |

  The names that were functions once, as `toDate()`, `getYear()`, `floorDay()`, `dateTimeDiff()`, `makeDate()`,
  `humanDuration()` and `parseISODuration()`, are in [Calendar functions](#calendar-functions) and
  [Casts](#no-casts-of-times), each with its hint.

- A name in a `where` that an `eval` makes is told to be tested in a `filter`. An expression in a `group by` or a
  `sort by` is told to be named in an `eval`. A `sort by` after a `limit` is told to come before it. A `group by`
  with no `select` is told to name its columns.
- A doubled quote and an unknown escape in text are each told what to write: see Types and literals.
- Text with no quote to end it, a bracket that is missing, and a query that ends before it is finished are each
  said as that.
- A fault of Stroom's own is never shown as a mistake in the query, and no message names this record.

## Functions and operators

Operators and functions follow one set of rules. Each says what types it takes and what it gives, and text is read as
another type only by a cast, `to…()`, or by a `parse…()`. No cast reads text as a date, a datetime, a duration or a
period: a constructor, `date('…')` or `datetime('…')`, takes constant text, which is checked when the query is
compiled, and a `parse…()` reads the text of a field. Constant text against a named field of one of the four is the
one other reading: see [Types and literals](#what-establishes-a-type).

The casts and the tests of type are in [Types and literals](#types-and-literals). The calendar functions, and the
rounding of dates and durations, are in [Dates and time zones](#dates-and-time-zones). Comparisons, the text
operators, `and`, `or`, `not`, nulls and errors are in [Comparisons and nulls](#comparisons-and-nulls). The order in
which operators are worked out is in [Grammars](#grammars). The functions of lists and JSON are in
[Lists and JSON](#lists-and-json).

### Operators

| | Types | Result |
| --- | --- | --- |
| `+` `-` `*` `%` | Longs | Long, exactly |
| `+` `-` `*` `/` `%` | Decimals, or decimal and long | Decimal |
| `+` `-` `*` `/` `%` | A double, and a long, double or decimal | Double |
| `/` | Longs | Double, so `5 / 2` is 2.5 |
| `^` | Numbers | Double |
| `+` | Text | Joined text |
| `+` | Lists | Joined list: see [Lists and JSON](#lists-and-json) |
| `+` `-` `*` `/` `%` | Dates, datetimes, durations and periods | See [Dates and time zones](#arithmetic) |
| `-` or `+` with nothing before it | Number, duration or period | The same |
| Comparisons, `in`, `between`, `and`, `or`, `not` and the text operators | See [Comparisons and nulls](#comparisons-and-nulls) | Boolean |

- **Anything else is refused**: `'a' + 5`, `1h + 5`, `P1M + 2h`, `P1M + 30d`, `1000 / 1s`, `1h * 1h`, `1h * 1d`,
  `Time / 1h`, `Date + Date`, `Time + Time`, `Date + 6h`, `Time - Date`, `1h - Time`, `1h ^ 2`, `P1M / 2`, `P1M % 2`,
  `true + 1`, `true + 'a'`.
- **A refusal of times says what to write.**

  | Written | Hint |
  | --- | --- |
  | `Day + 6h`, `Day + 1d`, `Day - 1d` | The three things that it could mean: the next day is `Day + P1D`, a time on that day is `atTime(Day, 6h)`, and time that has passed since the start of the day is `startOfDay(Day) + 6h` |
  | `Time - Day`, `Day - Time` | `Time - startOfDay(Day)`, which is a duration, or `date(Time) - Day`, which is a period of days |
  | `1h - Time`, `P1D - Time`, `P1D - Day` | Turned round: `Time - 1h`, `Time - P1D`, `Day - P1D` |
  | `Time + Time`, `Day + Day` | A datetime and a date are places in time and not amounts. The time between two is `End - Start`. |
  | `P1M / 2`, `P1M % 2`, `Elapsed / P1M`, `Elapsed % P1M` | A period is not divided, as `P1M / 2` has no meaning. A count of days is `daysBetween()`. |
  | `Elapsed % 1000` | `Elapsed % (n * 1ms)` |
  | `End - Start > 30`, of dates | `daysBetween(Start, End) > 30`, as a difference of dates is a period of days, and a period has no order |
  | `Time + 1000`, `1h + 5`, `Elapsed > 1000` | To give the number a unit, as `1000 * 1ms` or `1s`, and `fromEpoch(n * 1ms)` where a datetime is meant |
  | `P1M + 2h`, `P1M + 30d`, `P1M = 30d` | A period has no fixed length. Add each to the date or the datetime in turn: `Time + P1M + 2h`. |
  | `'At ' + Time`, `Elapsed + 'h'` | The `format…()` of the type: `'At ' + formatDatetime(Time)` |

- **Days and weeks are durations**, of exactly 24 and 168 hours, so they follow the rows of durations. `1d + 2h`
  is `1d2h`, `Time + 1d` is 24 hours later, `(now() - Time) / 1d` is a number of days of 24 hours, `Elapsed % 1d` and
  `3d % 2d` are durations, `1d / 2` is `12h`, `1d * 2` is `2d` and `1d * 2.5` is `2d12h`. The same time on the next
  day of the calendar is a period, as `Time + P1D`.
- **A duration that is multiplied or divided by a number is rounded to the nanosecond**, a tie going up, towards plus
  infinity: `10ms / 3` is `3ms333us333ns`. `%` of durations has the sign of the first, as for numbers.
- **A period and a duration never mix.** A period is of years, months, weeks and days, and has no length. It is added
  to a date or a datetime, or taken from one, added to another period, or multiplied by a whole number, on either
  side, as `n * P1D`, and one is rounded by it. It is not added to a duration, and `/` and `%` of one are refused, as
  `P1M * 2.5` is. A whole number from a field that isn't whole, and a result that a period can't hold, are errors for
  the row. Where a type isn't known until the query runs, each refusal is an error for the row. No function makes a
  period a duration. See [Dates and time zones](#arithmetic).
- **Types widen only as ground rule 2 says.** A long with a decimal gives a decimal, and either with a double gives a
  double, so `Price * 1.1` is a double and `Price * toDecimal('1.1')` is exact.
- **A boolean and a date are not numbers.** `true + 1`, `-Date` and `Date ^ 2` are refused.
- **A value whose type isn't known when the query is compiled is not checked then**, as one of `any`, which a store
  of mixed types gives. Where it turns out to be of a type that the operator or function doesn't take, that row is an
  error, with the message and the cast that the refusal would have had.
- **A field of a source that gives only text is text**, as one of an extraction, of a CSV, or of events that are
  searched with no index. Its type is known, so `Size + 1` is refused when it is written, with the cast:
  `toLong(Size) + 1`. See [Data sources](#data-sources).

Arithmetic of dates, datetimes, durations and periods is in [Dates and time zones](#arithmetic), with how a period
is added at the end of a month and where the clocks change.

### Arithmetic of numbers

- **Longs are exact.** A result that is out of range is an error, and never wraps: `9223372036854775807 + 1` says
  `The result of 9223372036854775807 + 1 is out of the range of a long`.
- **Arithmetic of constants is worked out when the query is compiled**, and is refused if it fails, with the message
  that the error of a row would have had: `1 / 0` and `9223372036854775807 + 1` are refused in every clause. See
  [Refused, or an error for the row](#refused-or-an-error-for-the-row).
- **`/` keeps the fraction**, so of longs it gives a double. `div(a, b)` is whole division, towards zero: `div(7, 2)`
  is 3 and `div(-7, 2)` is -3. Of longs it is a long, of a decimal and a long a decimal, and with a double a double.
  It agrees with `%` and not with `/`, so `div(1.0, 0.1)` is 9. `div()` of the smallest long by -1 is out of range,
  and of a duration is refused.
- **`%` has the sign of the number before it**, so `-14 % 12` is -2, and `a = div(a, b) * b + a % b` for every type
  of number.
- **Dividing by zero is an error**, by `/`, `%` and `div()`, for a double too. It is never null, and never
  infinity. The guard is `if(Total = 0, null, Errors / Total)`, and the message of the error names it. In a
  condition, `Total != 0 and Errors / Total > 0.5` is a guard too, as an `and` that is decided wins over an error:
  see Errors, in [Comparisons and nulls](#errors).
- **A decimal result** with more digits after the point than a decimal holds is rounded to 38 of them, a half going
  to the even digit, so `toDecimal('0.1') / 3` works, and one smaller than that is `0`. One that is too large for a
  decimal is an error.
- **Arithmetic never gives NaN or infinity.** A result that is out of range, or isn't a number, is an error.
- **A sign.** `-` or `+` before a number, a duration or a period gives the same type, and before anything else is
  refused: `+'a'`, as `-'a'`. Negating the smallest long is out of range, so is an error, and is refused where it
  is a constant, as all arithmetic of constants that fails is: `-(-9223372036854775808)`.
- `^` gives a double, whatever it is given.

### Joining text

- `+` joins text only to text. `'a' + 5` is refused, with `toString(x)` or `concat()` suggested, even where the type
  of another value isn't known: `'a' + 1 + Untyped`.
- **A date, a datetime, a duration and a period are never joined to text**, by `+` or by `concat()`. Each is refused,
  with the hint `formatDate(x)`, `formatDatetime(x)`, `formatDuration(x)` or `formatPeriod(x)`, as its text depends on
  a pattern, and for a datetime on a zone: `'At ' + formatDatetime(Time)`. See [Casts](#no-casts-of-times).
- Text joined to a null is null, as for every operator.
- `||` is not an operator. It is refused with a message of its own, which names `+` and `concat()`.
- `concat()` takes values of any other type, uses each as it is [shown](#display-and-formatting), and leaves nulls
  out: `concat('a', 5)` is `a5`, `concat('a', null)` is `a`, and `concat(null, null)` is blank.

### What a function takes

- **What a function's help says it takes is what is checked.** The types of its arguments are declared once. A
  constant, or a field or expression whose type is known, of another type is refused, with what would make it one:
  `year('2024-07-01')` says to write `date('2024-07-01')`, or to read a field of text with `parseDatetime(x)`, and
  `year(5)` to use `fromEpoch(x * 1ms)`. The message is
  `name() takes a <type> as its <n>th argument, but is given a <type>`.
- **One known type is enough to refuse.** A use is refused if no value of the type could be used so. What only some
  values of a type can't be used for is an error for the row.
- **A value of a row whose type wasn't known**, and is not one that the function takes, is an error for the row, with
  the same message and the same advice as the refusal.
- **Functions don't read text.** `floor(TextField, 1h)`, `sum(TextField)` and
  `formatDatetime('2024-07-01T09:00:00Z')` are refused. Only `to…()` and `parse…()` read the text of a field, and
  only the constructors `date('…')` and `datetime('…')` read constant text.
- **A boolean argument takes only a boolean.** `if(1, 'yes', 'no')` and `not(2)` are refused, as a condition is a
  boolean everywhere: write `Count != 0`.
- **Functions that take any type** include `count()`, `first()`, `last()` and the tests of type. `toString()`,
  `concat()`, `joining()` and the [text functions](#text-functions) make text of a value, so take any type but a
  date, a datetime, a duration and a period, which they refuse with the `format…()` of the type as the hint.
- **A function that is given a null gives null.** The exceptions are in the table of Nulls, in
  [Comparisons and nulls](#nulls).
- **A function that is given an error gives that error**, and the first if it is given several. It gives the real
  reason, and never hides one error behind another. The exceptions are in
  [Comparisons and nulls](#comparisons-and-nulls).
- **Blank text is text**, and not null, other than to a cast and a `parse…()`. So blank text in a column of `any`,
  given to `year()`, is an error for the row.
- **A date is never taken as a datetime by a function.** A date widens only in a comparison. So the effective time of
  `getState()` given as a date is refused, with the hint `startOfDay(Day)`, as `formatDatetime(Day)` and
  `hour(Day)` are.
- **Arguments that can be left out are told apart by their types, and a time zone is last.** A zone is text. The
  origin of rounding is a date, a datetime or a duration, the start of `floorClock()` is a duration, and the
  reference of `parseDatetime()` is a datetime. Text is never read as another type in an argument, so none can be
  taken for another, and there is no `null()` to hold a place: `floor(Time, P1D, 'UTC')` has a zone and no origin,
  and `startOfDay('UTC')` has a zone and no value. Where the only argument of a `startOf…()` is a field of text, the
  query gets a hint that a value was probably meant, and still runs. See
  [a time zone given to a function](#a-time-zone-given-to-a-function).
- `getState()` gives `any`, as a store holds values of any type.
- **A name of another language is refused with Stroom's name.** `avg()` is not a function, and its message names
  `average()`. So `iff()` names `if()`, and `strcat()` names `concat()`. They are not other names for the
  functions, so none of them runs.

**Constants.** Some arguments must be constants, as a regular expression or a number of decimal places.

- A literal is a constant, and so is a cast of a constant, a constructor of constants, a list of constants, a
  function of only constants, and a column of `eval` that is one.
- A query parameter is a constant, and is text, so it is cast, or read: `floor(x, parseDuration(param('by')))`.
- A value that is worked out when the query runs is not a constant, as `currentUser()`, `random()` and the like.
  One can be in a `filter` and a `having` too, so `filter UserId = currentUser()` works.
- A field or an aggregate where a constant must be is refused.
- **A size to round to, a pattern of a date or a duration, and a time zone needn't be constants.** Each can come from
  a row, and is then read for each row, and one that can't be used is an error for that row. One that is a constant
  is checked when the query is compiled. The size, the advance and the offset of a `window`, the size of a join's
  `within` and the zone of the `timezone` clause are constants always.
- **An expression that is a constant is worked out when the query is compiled**, wherever it is written, and one
  that fails is refused: see [below](#refused-or-an-error-for-the-row).

### Refused, or an error for the row

Ground rule 6 is applied as follows.

| Refused when the query is compiled | An error for the row |
| --- | --- |
| A use that no value of a known type could be put to: `'a' + 5`, `year(5)`, `Day + 1d` | The same use, by a value whose type wasn't known |
| A cast of a constant other than `null` that would be null: `toLong('abc')` | Text of a row that a `parse…()` can't read, as the text of a datetime given to `parseDate()`. A cast of text of a row is null, and not an error. |
| A constant that a `parse…()` or a constructor can't read, as `datetime('2024-02-30T10:00Z')`, and constant text against a named field of a time that can't be read as its type | |
| A constant pattern or time zone that can't be used: a regular expression, a pattern of a date or a duration, as one with an unknown placeholder or with no braces that isn't a style, a pattern of `has` with no word, and a zone that isn't in one of the three forms | A pattern or a time zone that isn't a constant and can't be used |
| A blank constant where a number, a duration or a time zone is wanted: `formatDatetime(Time, 'iso', '')` | A time zone from a value that is null or blank gives null, and is not an error |
| Arithmetic or a function of constants that fails for their values: `1 / 0`, `1h / 0`, `1h % 0s`, `9223372036854775807 + 1`, `P1M * 2.5`, `abs(-9223372036854775808)`, `-(-9223372036854775808)` | Arithmetic or a function of a row's values that fails: a result that is out of range, dividing by zero, a period multiplied by a number that isn't whole, `abs()` of the smallest long, or negating it |
| A constant size, start or time of day outside its limits: `floor(Time, 0s)`, `floor(Time, P1M1D)`, `floorClock(Time, 7h)`, `atTime(Day, 24h)`. A date that doesn't exist, `date(2024, 2, 30)`, and a fraction where a whole number is needed, `period(0, 1.5, 0)`. | The same from a row |
| A field or an aggregate where a constant must be: `round(x, y + 1)`, `window Time by Size` | |
| A literal that is out of range | |

- The check when compiled is of types, and of the value of every expression that is a
  [constant](#what-a-function-takes). Each is worked out then, and one that fails is refused, with the message that
  the error of a row would have had.
- It is so in every clause: `eval x = 1 / 0` is refused as `where Size > 1 / 0` is, and
  `where Size > 1e308 * 10` says that the result is out of the range of a double. So a saved rule can't fail on
  every row for a mistake that was in its text.
- A constant is worked out wherever it is written, so one in a branch that may never be chosen is refused too:
  `if(Count > 0, 1 / 0, 2)`.
- A value that is worked out when the query runs, as `currentUser()` and `random()`, is not a constant, so what
  fails with it is an error for the row.
- A blank time zone that is a constant is refused, and is not UTC: write `'UTC'`. One that comes from a value and is
  null or blank gives null.
- **A pattern of a date with no braces is refused, and is not warned of.** Text with no braces must be the name of a
  style, so a pattern of Java, as `'yyyy-MM-dd'`, and one of another tool, as `'%Y-%m-%d'`, are refused when the
  query is compiled. For a pattern of Java the refusal gives the braced form where the conversion is exact:
  `'{year}-{month}-{day}'`. See [how a pattern is checked](#how-a-pattern-is-checked).
- **A hint is the third outcome.** What has a meaning, but is probably not the one that was meant, runs with a hint
  when the query is compiled, as ground rule 6 has: `Time = date('2024-03-01')`, a datetime that is rounded by `1d`
  where the context zone isn't UTC, constant text of a time that the clocks skip, and `startOfDay(TextField)`.
- A cast of `null`, as `toLong(null)`, is a null of that type, and is not refused.
- A mistake has the same message when it is refused as when it is an error for a row, and says what to do:
  `Can't add a date and a long, as a number has no unit. Add a period, as in P5D`.

### One type

The branches of `if()` and `case()`, the values of a list (`['a', 'b']`), and what is given to `max(a, b)`,
`min(a, b)`, `least()`, `greatest()` and `coalesce()` are of one type, with the widening of ground rule 2. Null can be
one of them.

- `if(x, 1, 'none')` is refused. `if(x, 1, 0.5)` gives a double.
- **A date and a datetime are not one type.** A date widens to a datetime only in a comparison. As the branches of
  `if()`, `case()` or `coalesce()`, as the items of one list, or as the values of `least()` and `greatest()`, a date
  beside a datetime is refused, with the hint `startOfDay(Day)`, so that the instant that is chosen from the day is
  seen. The tests of `case()` with a value are comparisons, so a date among them is widened as `=` widens it.
- Days and weeks are durations, so they are one type with any other duration: `greatest(90m, 1d)` is `1d`,
  `greatest(1d, 1w)` is `1w`, and `if(x, 90m, 1d)` and `coalesce(Elapsed, 1d)` give a duration.
- A period and a duration are never one type, and neither widens to the other: `if(x, 1h, P1M)`,
  `coalesce(Elapsed, P1M)` and `greatest(90m, P1M)` are refused. Where a type isn't known when the query is compiled,
  a period among durations is an error for the row.
- Periods are one type among themselves, so `if(x, P1M, P1Y)` is a period. A period has no order, so
  `greatest(P1M, P1Y)`, `least()` of periods, and `min()` and `max()` of them, are refused.
- Where the type of a branch isn't known when the query is compiled, the values are checked for each row. A value
  that doesn't fit the others is an error for the row, and the result is widened by the values of that row, so
  `if(a > 0, 1, b)` gives a long for one row and a double for another. The type of the result is `any`, each row's
  value being as it comes.

Each of these works out only what it needs, other than `max()`, `min()`, `least()` and `greatest()`:

| Function | Gives | Works out |
| --- | --- | --- |
| `if(test, a, b)` | `a` if the test is true, and `b` if it is false or null. An error if the test is one. | The test, and the branch that it gives |
| `case(x, test, result, …, otherwise)` | The result of the first test that `x` is `=` to, or else the last value. A null `x` matches no test. | `x`, the tests in order up to the match, and the one result |
| `case(condition, result, …, otherwise)` | The result of the first condition that is true, or else the last value. A condition that is false or null is passed over. An error if a condition that is reached is one. | The conditions in order up to the first that is true, and the one result |
| `decode(x, pattern, result, …, otherwise)` | As `case()` with a value, by regular expressions | As `case()` with a value |
| `coalesce(a, b, …)` | The first that isn't null. It needs two values or more, and gives the widened type: `coalesce(null, 2, 0.5)` is the double 2. | Each value up to the first that isn't null |
| `max(a, b, …)`, `min(a, b, …)` | The greatest or the least of numbers, leaving nulls out. Null only if every value is. Dates, datetimes and durations are refused, with `greatest()` and `least()` as the hint. | Every value, so an error in any is the error |
| `least(a, b, …)`, `greatest(a, b, …)` | The smallest or the largest of dates, of datetimes or of durations, all of one type. Null if any value is null. Periods are refused, as they have no order. | Every value, so an error in any is the error |

- **`least()` and `greatest()` are functions of one row**, and are apart from the totals `min()` and `max()`, which
  run over the rows of a group. The time that two ranges overlap is
  `greatest(least(End, WinEnd) - greatest(Start, WinStart), 0s)`. They differ from `max(a, b)` and `min(a, b)` in
  their nulls, which is why those refuse a time and name them.

- **`case()` has two forms, told apart by the number of its arguments.** An even number is a value, pairs of a
  test and a result, and a last value: `case(Status, 200, 'ok', 404, 'missing', 'other')`. An odd number is pairs
  of a condition and a result, and a last value, as Kusto's `case()` is:
  `case(Size > 100, 'big', Size > 10, 'mid', 'small')`. It needs three arguments or more, and each condition is a
  boolean, as the test of `if()` is.
- **Conditions with no last value are refused**, as Splunk's `case()` is written:
  `case(Size > 100, 'big', Size > 10, 'mid')`. Where the first and third arguments are booleans and the second
  isn't, the message says to add a last value for when no condition is true.
- The tests of `case()` with a value are `=` with each value, so they aren't made one type first, and numbers
  compare by their exact value whatever their types: `case(Price, 1, …)` matches the double 1. The results of
  both forms are of one type.
- A branch that isn't chosen isn't worked out, so can't be an error for the row. A constant in it is still
  worked out when the query is compiled, and is [refused](#refused-or-an-error-for-the-row) if it fails. An `and`
  or an `or` that one condition decides isn't an error for another either, so a condition can be a guard too: see
  Errors, in [Comparisons and nulls](#errors).

### Totals

| Function | Takes | Gives |
| --- | --- | --- |
| `count()` | Nothing, as it counts rows. `count(x)` counts the rows where `x` isn't null. | Long, and 0 for no rows |
| `sum()` | Long, double, decimal, duration or period | The same type. A sum of periods adds their months and their days. |
| `average()`, or `mean()` | Long, double, decimal, duration, datetime or date | A double for longs, a decimal if any value is a decimal and none is a double, a duration for durations, a datetime for datetimes and a date for dates |
| `stDev()`, `stDevP()` | Long, double, decimal, duration or datetime | A double for numbers, and a duration for durations and for datetimes |
| `variance()`, `varianceP()` | Long, double or decimal | A double |
| `min()`, `max()` | A type that has an order, as a date, a datetime and a duration have | The same type |
| `percentile(x, p)`, `median(x)` | Duration, datetime or date | The same type |
| `countDistinct()`, `dcount()` | Anything | Long: see [below](#counting-distinct-values) |
| `first()`, `last()`, `nth()`, `any()`, `joining()`, `distinct()`, `top()`, `bottom()` | Anything. `joining()`, `distinct()`, `top()` and `bottom()` make text, so each refuses a date, a datetime, a duration and a period, with the `format…()` function of the type as its hint, as `concat()` does. | The values, or their text joined |
| `makeList()`, `makeSet()`: see [Lists and JSON](#list-and-json-functions) | Anything but a list or JSON | A list of the values, or of each value once, up to a limit of values |

- **`stDev()` and `variance()` are of a sample**: they divide by one less than the number of values, as the
  functions of those names do in Kusto, Splunk and SQL. `stDevP()` and `varianceP()` are of a population, and divide
  by the number of values. A deviation is the square root of its variance.
- **They are null where there is nothing to divide by.** All four are null for no values, and `variance()` is never
  0 for none. `stDev()` and `variance()` are null for one value too, where `stDevP()` and `varianceP()` are 0, or
  the duration `0s`.
- `stDevP()` and `varianceP()` take, refuse and leave out what `stDev()` and `variance()` do, in every rule below.
  `stDev()` and `variance()` were of a population before: [Checker and upgrade](#checker-and-upgrade) says how
  a saved query keeps its figures.

**Totals of times.** A total that gives a time gives a typed value: the type of what it was given, or a duration for a
spread. Nothing is made a number on the way.

| Total | Durations | Datetimes | Dates | Periods |
| --- | --- | --- | --- | --- |
| `sum()` | A duration | Refused | Refused | A period |
| `average()` | A duration | A datetime | A date | Refused |
| `stDev()`, `stDevP()` | A duration | A duration | Refused | Refused |
| `variance()`, `varianceP()` | Refused | Refused | Refused | Refused |
| `min()`, `max()` | A duration | A datetime | A date | Refused |
| `percentile()`, `median()` | A duration | A datetime | A date | Refused |

- **`sum()` of periods** adds their months and their days apart, so a sum of `P1M` and `P10D` is `P1M10D`. A sum of
  datetimes or of dates is refused, as places in time have no sum.
- **`average()` of datetimes is a datetime, and of dates a date**: the mean of places in time is well defined, though
  their sum is not. It is worked out exactly. A datetime is rounded to the nanosecond, and a date to the day, a tie
  going up: the average of `2024-03-01T10:00:00Z` and `2024-03-01T10:00:01Z` is `2024-03-01T10:00:00.500Z`, and of 1
  and 2 March it is 2 March.
- **`average()` of periods is refused**, as half of `P1M` means nothing. Average a count of days:
  `average(daysBetween(Start, End))`.
- **A deviation of durations is a duration**, rounded to the nanosecond. **Of datetimes it is a duration too**, the
  spread of the instants. It is worked out exactly, from the distance of each value to the mean: of
  `2024-03-01T10:00:00Z` and `2024-03-01T10:00:02Z`, `stDevP()` is `1s`, and `stDev()` is `1s414ms213us562ns`, which
  is √2 seconds.
- **A deviation of dates is refused**, as a spread is a length of time and not a day, and rounded to whole days it
  would mean nothing. The hint is `stDev(startOfDay(Day))`.
- **`variance()` and `varianceP()` of durations, datetimes and dates are refused**, as their unit would be a duration
  squared. The hint is the variance of a number, as `variance(Elapsed / 1s)`, and for durations and datetimes the
  deviation too, which is a duration. It doesn't name the deviation for dates, which is refused as well.
- **`percentile(x, p)` and `median(x)`** take durations, datetimes and dates, and give the same type. A result that
  falls between two values is interpolated in a straight line, and then rounded: a duration and a datetime to the
  nanosecond, and a date to the day, a tie going up. The median of `1s` and `2s` is `1s500ms`, and of 1 and 2 March it
  is 2 March. Slow requests are `percentile(EndTime - StartTime, 95) > 2s`. Percentiles of numbers, the range of `p`,
  and `median(x)` as `percentile(x, 50)`, are for the wider design of the language.
- **`min()`, `max()`, percentiles and the median refuse a period**, as a period has no order.
- **Wherever a total is rounded to the nanosecond, a tie goes up**, towards plus infinity, as in
  [arithmetic](#arithmetic).
- **Dividing by zero is a rule of `/` and `%`, and not of a total.** A total with nothing to divide by is null, as
  above.
- Days and weeks are durations, so are totalled as any duration is.

**What a total refuses and leaves out.**

- **Text is refused** where a column is known to be text when the query is compiled, with the cast advised:
  `sum(toLong(x))`. Text is never read as a number by a total. A field of a source that gives only text is text,
  so `sum(Size)` of an extraction is refused until it is written `sum(toLong(Size))`. Text that the cast can't
  read is then null, and is left out. It isn't one of the errors of the total: the search counts it with the casts
  of text that gave null.
- **The values of a total are of one kind.** A number among durations is refused, as `1h + 1000` is, and the number
  is not read as milliseconds.
- **One rule for these totals and for every kind.** `sum()`, `average()`, the deviations, the variances and the
  percentiles refuse a type that they don't take where it is known when the query is compiled: text, a boolean, an IP
  address, a list, JSON and XML, and of the types of time those that the table above refuses.
- **A value that a total doesn't take, met when the query runs**, as text or a boolean in a column of `any`, is an
  error for that value. It is left out and reported, as other errors are. It is never passed over in silence, and
  never makes the whole total an error.
- **Nulls are left out**, other than by `count()` with nothing in its brackets. All but the counts are null for no
  values, so a group with only errors in it is null.
- **Errors are left out and reported**, so that one bad row doesn't spoil a total. `sum()`, `min()`, `max()`,
  `average()`, `stDev()`, `variance()`, `stDevP()`, `varianceP()`, `percentile()`, `median()`, `joining()`,
  `distinct()`, `countUnique()`, `countDistinct()` and `dcount()` count what they leave out, and the search warns once
  for each when a node has finished, naming the total as it was written:
  `Values left out of sum(Size) as errors: 2, the first: …`. A null is not counted, and a row is counted once however
  many depths of groups it is given to.
- **An error of the total itself is kept.** A `sum()` of longs that goes out of range is an error, as arithmetic is,
  and so is a sum of durations or of periods that goes beyond what its type holds.
- **An `average()` keeps its total exactly**, so is never out of range where the average itself fits. An average of
  durations is to the nanosecond: of `1ms` and `2ms` it is `1ms500us`. One of decimals rounds as decimal division
  does.
- **`min()` and `max()` compare in the order of a [sort](#sorts-grouping-and-joins)**, so numbers are compared by
  their exact value and text by its code points. Text is never read as a number. In a column of `any`, values of
  different kinds are in the order of a sort too, so the result doesn't depend on the order of the rows.
- **`min()` and `max()` need a type that has an order.** A column whose type is known to have no `<`, as a boolean,
  a period, a list, JSON or XML, is refused when the query is compiled. In a column whose type isn't
  known, the order of a sort decides, and such a value has its place in it. The place that a sort gives a period is
  for sorting alone, so a period that is met there is an error for that value.

**Several values of one row.** Given two or more values, a total works on those values of the row and is not a total
of a column. These forms take numbers only.

- `sum(a, b)` is `a + b` of numbers, with nulls left out. Text and lists are refused, as they are of a column, and
  are not joined: `sum('a', 'b')`.
- `average(a, b)`, `stDev(a, b)`, `variance(a, b)`, `stDevP(a, b)` and `varianceP(a, b)` take numbers, and leave
  nulls out. `average(a, b)` is null only if every value is. `stDev(a, b)` and `variance(a, b)` are of a sample here
  too, so are null where only one value isn't null.
- `max(a, b)` and `min(a, b)` are of [one type](#one-type), and take numbers.
- **A date, a datetime, a duration and a period are refused by all of them**, each with what to write. A sum is `+`:
  `Time + 1d`, `1d + 2h`, `P1M + P1Y`. The greatest and the least are `greatest(a, b)` and `least(a, b)`, which give
  null if any value is null. The middle of two datetimes is `Time1 + (Time2 - Time1) / 2`, and of two durations
  `(a + b) / 2`. A deviation of the values of one row is of numbers, as `stDevP(a / 1ms, b / 1ms)` and
  `stDevP(sinceEpoch(A) / 1ms, sinceEpoch(B) / 1ms)`. The upgrade rewrites each saved use of times: `sum(a, b)` to
  `a + b`; `average(a, b)` to that sum as a number, divided by the count; `max(a, b)` and `min(a, b)` to
  `greatest(a, b)` and `least(a, b)`, with a warning, as a null is treated differently; and `stDev(a, b)` to
  `stDevP(a / 1ms, b / 1ms)`. See [Datetimes and durations as numbers](#datetimes-and-durations-as-numbers).
- A value of a type that they don't take is refused, or is an error for the row.

### Counting distinct values

- `countDistinct()` is exact up to a limit for each group, which is a setting, and is an estimate above it.
  `dcount()` is always an estimate, takes less space, and can be given its accuracy: `dcount(UserId, 2)`.
  `countUnique()` is deprecated.
- **The search says where `countDistinct()` became an estimate.** It warns once for each total, as it does for
  values left out, with the number of groups that passed the limit, and the limit:
  `countDistinct(UserId) is an estimate for 3 groups, above the limit of 10000`. So a count with no warning is
  exact. The help of `countDistinct()` says so too.
- **Values are the same as they are for [grouping](#sorts-grouping-and-joins).** Numbers that are equal count once
  whatever their types, so long `5`, double `5.0` and decimal `5.00` are one value, and text `'5'` is another.
  `1d` and `24h` are one value, being the same duration, `P1Y` and `P12M` are one value, being the same period, and
  a period is never the same value as a duration.
- Nulls and errors are left out, and the errors are reported, as for totals.
- Values are counted by a hash of the form that grouping keys them by.
  [Sorts, grouping and joins](#sorts-grouping-and-joins) says what that changed for counts that were stored before.

### Numbers: `abs()`, `sign()` and rounding

- `abs()` of a number or a duration is of the same type, as in `abs(EndTime - StartTime) > 1h`. `sign()` of one is
  the long -1, 0 or 1. Both refuse a period, whose months and days can have different signs, so that it has no size.
  The hint of `abs()` is `abs(daysBetween(a, b))`.
- `abs()` of the smallest long is out of range, so is an error.
- **`round()`, `floor()` and `ceiling()` of a number give the same type**, as Kusto's and SQL's do: a long stays a
  long, a double a double and a decimal a decimal. `round(5.5)` is the double 6.
- **`round()` of a number goes to the nearer, and a tie goes away from zero**, as it does in Splunk and for
  SQL's `numeric`: `round(5.5)` is 6 and `round(-5.5)` is -6. `floor()` goes to the lesser and `ceiling()` to the
  greater, so `floor(-5.5)` is -6. The tie of a date, a datetime or a duration is in
  [Dates and time zones](#rounding), and is not changed by this.
- **A second argument that is a long is a number of decimal places**, from 0 to 308, and must be a constant.
  `round(x, 0)` is the whole number, as in Kusto and SQL.
- **Rounding to decimal places is exact**, of the value as its shortest decimal text: `round(5.55, 1)` is 5.6,
  `round(-5.55, 1)` is -5.6, `ceiling(1.1, 2)` is 1.1 and `floor(4.35, 2)` is 4.35. A value that has no such
  decimals comes back as it is, so `floor(5, 2)` is the long 5. `round(-0.0, 2)` is 0.
- **Decimal places for a long are warned of.** Where the value is known to be a long when the query is compiled,
  places can change nothing, so `floor(Size, 100)`, `round(Size, 2)` and `ceiling(Size, 1)` warn, and the warning
  names `bin()`. A second argument that is a number is never a multiple to round to.
- **`bin(x, size)` rounds a number down to a multiple of the size**, as Kusto's does: `bin(250, 100)` is 200,
  `bin(-5, 10)` is -10 and `bin(7.6, 0.5)` is 7.5. Its type is that of arithmetic of the two, so of longs it is a
  long, and it is exact as rounding to decimal places is: `bin(0.7, 0.1)` is 0.7. The size is greater than 0. One
  that is 0 or less is refused where it is a constant, and is an error for the row where it isn't. It is how a
  number is put in buckets: `eval Band = bin(Size, 1000)`, and then `group by Band`.
- **`bin()` of a date, a datetime or a duration is refused**, with `floor(x, size)` as its hint: `bin(Time, 1h)` gets
  `floor(Time, 1h)`. It is Kusto's spelling of what `floor()` does, and is not another name for it. A number with a
  duration, as `bin(5, 1h)`, is refused too.
- **A double that isn't a number**, which no value should be, is an error from `round()`, `floor()` and `ceiling()`,
  as it is from `abs()` and `sign()`.
- A second argument that is a duration or a period rounds a date, a datetime or a duration, and an origin and a time
  zone can follow it, `floor(x, size[, origin][, zone])`: see [Dates and time zones](#rounding).

### Text functions

- **The text functions take a value of any type but a time, and use it as it is shown**, as `concat()` does:
  `upperCase()`, `lowerCase()`, `substring()`, `substringBefore()`, `substringAfter()`, `stringLength()`,
  `indexOf()`, `lastIndexOf()`, `replace()`, `match()`, `include()`, `exclude()`, `decode()` and the like. So
  `substring(EventId, 0, 3)` works on a long.
- **A date, a datetime, a duration and a period are refused by every function that takes text**, with the
  `format…()` of the type as the hint, as their text depends on a pattern, and for a datetime on a zone:
  `substring(formatDatetime(Time), 0, 10)`.
- **Their patterns can be of any type that they take too**: `include(x, 404)`.
- **Lengths and positions count code points, from 0.**
- **`substring(x, start, end)` takes a start and an end**, and not a length. The end is not included, so
  `substring('abcdef', 2, 3)` is `c`, where Kusto, Splunk and SQL take a length, and would give three characters.
  Its help says so.
- **`contains(a, b)` is `a contains b`**, so it takes text and ignores case, as Kusto's does. `contains_cs(a, b)`,
  `has(a, b)` and `has_cs(a, b)` can be called as functions too. A [text operator](#text-operators) takes
  only text: a constant that isn't text is refused, and a value of a row that isn't is an error for the row, with
  `toString(x)` suggested. JSON is the exception, and is read as the text that it holds: see
  [Lists and JSON](#json).
- **`like`**: `%` and `_` match any character, a new line included.
- `normalise()`, `fieldIfExists()` and `parseXml()` don't exist: see [Not covered](#not-covered).
- `split(text, separator)` makes a list from text, and `joinList(list, separator)` joins a list to text: see
  [Lists and JSON](#list-and-json-functions).
- `inSubnet(Source, '10.0.0.0/8')` tests whether an IP address is in a network. The address is an IP address, and
  the network is text in CIDR notation, IPv4 or IPv6, which can be any text expression, so a field of networks can
  be used. An address of text is refused, with `toIp(x)` advised. A null address gives null. A network that is a
  constant and can't be read is refused, and one of a row that can't be read is an error for the row, as ground
  rule 6 has.

### `has`, and a source's own searches

**`has` finds words**: `Message has 'failed login'`.

- **Every word of the pattern must be a whole word of the text**, in any order, so `'login' has 'log'` is false.
- **Words in double quotes inside the pattern are a phrase**, which must be there in that order, one after another:
  `Message has '"failed login" admin'`.
- **A word is a run of letters and digits.** A mark that combines with a letter is part of its word. `_` and
  punctuation end a word. Blank text has no words.
- **Case is ignored**, or matters with `has_cs`. It is ignored as every operator ignores it, by the one folding of
  each code point, and accents are not: `'Crème brûlée' has 'BRÛLÉE'` is true, and `has 'crème'` doesn't find
  `creme`. `has` alone composes the text first (NFC), as it has to find the ends of words, so a decomposed `crème`
  is one word, and is found by `has 'crème'` however either was typed. A code point is folded to its upper case and
  then to the lower case of that, so `'İstanbul' has 'istanbul'` is true.
- **A pattern with no word, or with a double quote that isn't closed, is refused** where it is a constant, and is an
  error for the row where it isn't. An empty phrase in a pattern is left out, and a pattern of only that is refused.
- **It works on any text, in every clause**, as in Kusto, and is written `a has b`, `a not has b`, `a !has b` or
  `has(a, b)`.
- **On an analysed field in a `where` it is the source's own search**, which is the exception of ground rule 7: the
  text is split by the field's analyser, with the analyser's case. A word of the pattern that the analyser drops is
  left out, and a pattern of which it keeps none is refused, by a Lucene index, a streaming rule, Elasticsearch and
  Solr alike, or is warned of where the source can't be asked which words it keeps. [Data sources](#data-sources) says
  how each source searches it and what Stroom checks.
- **A `has` on an analysed field is not advised into a `where`.** The warning that a `filter` could have been a
  `where`, and so have narrowed the search, leaves such a `has` out, as moving it changes the rows that it finds.

**A source's other searches are functions** that only it has, and are written only in a `where`. Anywhere else they
are refused, as options of the source's own search.

- **`has(Message, 'login', 'fuzziness', 'AUTO')`** gives the options of Elasticsearch's search of a text field, as
  names and values in turn. The first argument is a field, the pattern is constant text, and a name is text that is
  given once. It takes only the options that keep its meaning, as its quotes say what is a phrase and it finds
  every word: `fuzziness`, `fuzzyPrefixLength`, `fuzzyMaxExpansions` and `phraseSlop`, which is for the phrases in
  quotes. Any other option, as `defaultOperator`, and a value that an option can't have, as a `fuzziness` of `3`, are
  refused by name. A Lucene or Solr index has no options of `has`, so refuses them all. Options are refused with
  `has_cs` too, and in any part of a `where` that Stroom checks, as only the source's search can use them.
- **`similar(Vector, 'text')`** finds the rows whose vector is nearest to that of the text. A field of vectors takes
  only `similar()`: `Vector = 'text'` and `Vector != 'text'` are refused, with it suggested, and `similar()` of a
  field that isn't of vectors is refused. `similar(Vector, '*')` finds the rows that have a vector.
  `not similar(Vector, 'text')` needs a threshold of similarity and another condition that narrows the rows. Where
  Stroom checks another part of the `where`, the nearest matches are found first, so fewer may be shown, and the
  search warns of it.
- **Saved terms.** A saved term of a text field with these options is the same search as `has()` with them, and
  one of a field of vectors is `similar()`. The options of a keyword field, its case and the fuzziness of whole
  values, stay on the `=` of a term, and have no form in StroomQL. They change what an untyped term finds, and
  only narrow a typed one, whose `=` stays exact: see [Data sources](#data-sources).

### `parse…()` and `format…()`

The text of a field is read by a function that is told the form, and a date, a datetime, a duration or a period is
written as text by the function of its type. Each type has its pair. [Reading text](#reading-text) has what each reads
with no pattern, [Calendar functions](#calendar-functions) the default form that each writes, and
[Patterns](#patterns) what a pattern is and how one writes and reads.

| Function | Reads | Gives |
| --- | --- | --- |
| `parseDatetime(text[, pattern[, reference][, zone]])` | With no pattern, or with `'iso'`, the one form of ISO 8601 that the [reader of datetimes](#the-reader-of-datetimes) reads. With a pattern, text in that pattern. | Datetime |
| `parseDate(text[, pattern[, reference]])` | With no pattern, `YYYY-MM-DD` only. With a pattern, text in that pattern, which names no time and no zone. | Date |
| `parseDuration(text)` | The short form, `1h30m`, or the time form of ISO 8601, `PT1H30M`, each with a sign before it if it has one. It takes no pattern. | Duration |
| `parsePeriod(text)` | The date form of ISO 8601, `P1Y2M3D`, with a sign before it or on any of its parts. The parts are added. It takes no pattern. | Period |
| `parseJson(text)` | JSON: see [Lists and JSON](#lists-and-json) | JSON |

- **Each reads exactly what the reader of its type reads.** There is no cast of a time for it to agree with. Text
  that can't be read is an error for the row, with the text and the form that was expected, as the author has named
  the form. So `parseDuration(X)` of the text `1000` is an error, as a plain number has no unit, and so is one of
  `1.5h` and of `P1D`.
- **A constant that a `parse…()` can't read is refused** when the query is compiled.
- **`parse…()` reads only text.** A number, a date, a datetime and a duration are refused, with what to write: a
  number is made a duration by its unit, as in `x * 1s`, and a datetime by `fromEpoch(x * 1ms)`, and a date is made a
  datetime by `startOfDay()` or `atTime()`. `parseJson()` of JSON is refused too, with advice to drop the call, and
  is an error for the row where the type isn't known until the query runs.
- **Blank text is null**, with or without a pattern and whatever the other arguments, from `parseJson()` as from
  every other `parse…()`. **White space before and after the text is ignored, with a pattern too.** White space
  inside is part of the text.
- **The reason is the real one**: a unit in the wrong case, months or years in a duration, which are a period's, a
  date part in the ISO text of a duration, whose message suggests `PT24H`, `1d` or a period, a time part in a period,
  or a length that is out of range.
- **`parseDate()` gives a date, and never a datetime.** A constant pattern with a placeholder of a time or a zone, or
  a zone argument, is refused, with the advice to use `parseDatetime()`. Text with a time is bad text for its row,
  and is never cut to its date: the date of the text of a datetime is `date(parseDatetime(x), zone)`.
- **`parseDatetime()` never reads date-only text**, which is an error for the row, with the hint
  `startOfDay(parseDate(x))`. A pattern with no time is refused, with the hint
  `startOfDay(parseDate(x, pattern)[, zone])`.
- **A reference gives a year that the text doesn't have.** A pattern with no `{year}` needs one, a datetime for
  `parseDatetime()` and a date for `parseDate()`. It is told from the zone by its type, and is refused where the text
  has a year of its own. See [reading with a pattern](#reading-with-a-pattern).
- **Text with no offset is read in the zone that is given**, or else in the context zone. A zone is refused beside a
  pattern that has `{offset}` or `{zone}`, and beside constant text that has an offset or a zone of its own, as it
  could never apply.
- **`parseDuration()` and `parsePeriod()` take no pattern**, and read their short and ISO forms only. A second
  argument is refused, and so text of a clock, as `01:30:00`, is not read as a duration by anything.
- `parseJson()` of text that isn't JSON is an error for the row too, and `parseJson('null')` is null. `jsonValue()`
  of text is the same: see [Lists and JSON](#list-and-json-functions).

**Writing.**

| Function | Takes | Writes, with no pattern |
| --- | --- | --- |
| `formatDatetime(x[, pattern[, zone]])` | A datetime | `2024-03-01T10:00:00Z`, or with the offset of the zone that is given, or of the context zone |
| `formatDate(x[, pattern])` | A date | `2024-03-01` |
| `formatDuration(d[, pattern])` | A duration | The short form, from days down, with no weeks: `1d1h` |
| `formatPeriod(p[, pattern])` | A period | ISO 8601, with no weeks: `P1Y2M3D` |

- **A pattern has its placeholders in braces**, as `'{h} hours, {m} minutes'`, `'{d}d {h:2}:{m:2}:{s:2}'` and
  `'{day} {month:short} {year}'`, **or is the name of a style.** Text with no braces that isn't a style is refused,
  which catches a placeholder that was written with no braces, as `'h hours'`, a pattern of letters, as `'hh:mm'` and
  `'yyyy-MM-dd'`, and a zone alone, as `formatDatetime(Time, 'UTC')`, whose hint is
  `formatDatetime(Time, 'iso', 'UTC')`.
- **The styles** are `'iso'` for all four. A duration has `'short'`, which is its default, `'iso'`, `'long'`,
  `'largest'` and `'clock'`: `1d1h`, `PT25H`, `1 day, 1 hour`, `1 day` and `25:00:00`. A period has `'long'` too. See
  [Styles](#styles).
- **A pattern needn't be a constant.** One that is a constant is checked when the query is compiled, and one that
  isn't is read for each row, where a bad one is an error for that row.
- **What a pattern writes is cut, and never rounded**, so that no part reaches its limit: 1h59m with `'{h} hours'` is
  `1 hours`. To round, round the value first: `formatDuration(round(Elapsed, 1h), '{h} hours')`.
- **`'iso'` of a duration keeps every digit**, to the nanosecond, with its hours as the total and never days:
  `PT25H30M15.250S`.
- **What is read back.** The default form of each type, and its `'iso'` style, are read back by its `parse…()` as the
  same value. `'long'`, `'largest'` and `'clock'` aren't: `'largest'` has lost the smaller units, and `'clock'` looks
  like a time of day.
- **Each takes only its own type.** Text and a number are refused, with what to write: `parseDuration(x)`, or
  `x * 1ms`. `formatDuration()` of a period, and `formatPeriod()` of a duration, are refused, each with the other
  named. `formatDate()` refuses a datetime, as a datetime has no day until a zone picks one: write
  `formatDatetime(Time, pattern)` or `formatDate(date(Time[, zone]), pattern)`. `formatDatetime(Day)` is refused in
  the same way, with a hint to `formatDate()` or `startOfDay()`.
- **`toString()` refuses all four**, each with its `format…()` as the hint, so `formatDuration(d)` and not
  `toString(d)` is how a duration is made text.
- **A period whose pattern leaves a part out is an error for the row**: `'{days} days'` on `P9D` is `9 days`, and on
  `P1M3D` is an error, as the month would be hidden. It isn't refused when the query is compiled, as `'{days} days'`
  on a difference of dates is the commonest use.

**Names that are not functions.** `parseISODuration(x)` is refused with `parseDuration(x)` as its hint,
`formatISODuration(d)` with `formatDuration(d, 'iso')`, and `humanDuration(d)` with `formatDuration(d, 'largest')`,
which cuts where it rounded. `parseDateTime()` is not one of them: as the names of functions ignore case, it is
`parseDatetime()`, which is how Stroom writes it. `parseDuration()` and
`formatDuration()` with a pattern of letters, as `'hh:mm'`, are refused as any text with no braces is. The meaning of
`formatDate()` and `parseDate()` changed, from a datetime to a date, and that of `formatDuration(d)` from one rounded
unit to the short form. The upgrade rewrites the saved uses of each, or lists them: see
[Checker and upgrade](#checker-and-upgrade).

How a value is shown with no function is in [Display and formatting](#display-and-formatting).

## Data sources

A source works out what it can of a `where`. What it can't work out exactly it narrows, finding at least the right
rows, and Stroom checks those. So a condition gives the same rows whatever the source, and only the work differs.
The exceptions are named in this section, and are these:

- [`has`](#has-and-similar-on-a-source) on an analysed field in a `where` is the source's own search.
- [A row that can't be checked](#rows-that-cant-be-checked) is kept, and counted in a warning.
- [A processor filter and a retention rule](#places-with-no-rows-to-check) have no rows to check, so choose by the
  source's search alone, and refuse what it can't work out exactly.
- An untyped term keeps the meaning that its source gave it before, other than on a field of a date, a datetime, a
  duration or a period: see [Untyped terms on a source](#untyped-terms-on-a-source).
- What is listed under [Not covered by data sources](#not-covered-by-data-sources).

### What a source declares

The type of a field is what its data source declares: see Types and literals. A source declares one of these field
types for each field.

| Field type | Shown as | Name in configuration | Type |
| --- | --- | --- | --- |
| `ID`, `INTEGER`, `LONG` | Id, Integer, Long | Id, Integer, Long | `long` |
| `FLOAT`, `DOUBLE` | Float, Double | Float, Double | `double`. A float is the double nearest to its shortest text. |
| `DECIMAL` | Decimal | Decimal | `decimal` |
| `BOOLEAN` | Boolean | Boolean | `boolean` |
| `DATE` | Datetime | Date | `datetime` |
| `DAY` | Date | Day | `date`, and only where the source truly holds a day of the calendar |
| `DURATION` | Duration | Duration | `duration` |
| `IPV4_ADDRESS` | IP address | IpV4Address | `ip`, IPv4 or IPv6 |
| `TEXT`, `KEYWORD` | Text, Keyword | Text, Keyword | `string` |
| `DOC_REF`, `USER_REF` | | DocRef, UserRef | `string`: the name of the document or user |
| `JSON` | Json | Json | `json` |
| `DENSE_VECTOR` | | DenseVector | A list of numbers, which only `similar()` searches |
| `ANY` | Any | Any | `any`: the type of its values differs from row to row |

- The saved names don't change, so that saved content, exports, older proxies and an older Stroom still read them:
  `DATE` is a datetime and `IPV4_ADDRESS` is any IP address.
- **In configuration and pipelines a type is found only by its name in configuration**, which is fixed for good. A
  type that Stroom had before keeps the name that it had, and a new type has a name of its own. So "Date" there is
  still a datetime field, and a date field is "Day". The names that are shown are never used to find a type, as
  "Date" would then find two.
- **Which of the four types of time a source can declare.** A datetime and a duration can be the declared type of a
  field. A date can be one only where the source truly holds a day of the calendar, as a `DATE` column of a Data
  Connection does, and a field that an index is set to hold as a day. A source that holds instants declares a
  datetime, and the day of one is taken in the query, by `date(Time[, zone])`. A period is never declared, so there
  is no field type for one: text of a period is declared as text, and is read with `parsePeriod()`. A column that is
  worked out, and a stored result, hold all four. See [Types and literals](#types).
- A field that is set as having [many values](#fields-with-many-values) is a list of its type.
- A field with no declared type, and one declared `ANY`, is not checked when the query is compiled. See Types and
  literals.
- **A source that only gives text declares its undeclared fields as text**: a field that only an extraction pipeline
  gives, events searched with no index, and a CSV. So a use of one that needs another type is refused when it is
  written, with the cast in the message, as `toLong(${Bytes}) > 5`, or the `parse…()` where a date, a datetime, a
  duration or a period is needed, as `parseDatetime(${Logged}) > now() - 1h`, as nothing is cast to one of those.
  `any` stays for a store whose values differ in type, as Plan B and a state lookup.
- A dashboard column added from a field of durations has the Duration format, from decimals the Number format, and
  from days the Date Time format, which shows a day as its date.

| Source | What it declares |
| --- | --- |
| Lucene index | The types set on its fields: text, keyword, long, integer, float, double, boolean, datetime, date, duration, decimal, IP address and dense vector. A duration is held exactly, to the nanosecond, a date as its day, and an IP address, IPv4 or IPv6, exactly. A decimal is indexed as the nearest double, which narrows, and its exact text is stored for Stroom's check, as for a float. A datetime is held to the millisecond. |
| Elasticsearch | From its mapping. `ip` is an IP address, `object` and `flattened` are [JSON](#json-fields), `dense_vector` is a list of numbers, and `date` and `date_nanos` are datetimes. A mapping type that Stroom has no type for is refused by name, as `Field 'where' has an unsupported mapping type 'geo_point'`. A name that the mapping doesn't have has no declared type, so is `any` in an expression, and a term of it in a `where` is refused: `Field not found in index`. |
| Solr | From Solr's own type of the field, as `plong`, `pdate`, `pdouble`, `boolean` or `string`, which is what Solr gives for it. A field that Solr's schema declares `multiValued` has [many values](#fields-with-many-values). A type that Stroom doesn't know is searched and indexed as it was before. |
| Data Connection | From the columns of its SQL. `DECIMAL` and `NUMERIC` are a decimal; a whole one that fits a long is a long, and one of more than 38 digits is a double. `DATE` is a date. A column of datetimes that has an offset or a time zone is its instant, and one that has none, as SQL's `TIMESTAMP`, is the reading of a clock in the zone that the source declares, or in UTC where it declares none. `TIME` is a duration since midnight, read from its text, as MySQL's can be negative or more than 24 hours. Athena's `time with time zone` is text, as a time with an offset isn't a duration. Its fields depend on its SQL, so a field that isn't known when a query is compiled has no declared type. |
| Plan B | The key and the value of each store, from its schema, and `any` for a variable schema, a lookup table or tags. The values of a metric and of a histogram are longs, and a resolution is text. |
| The Meta Store | `Duration` is a duration, and its times are datetimes, each to the millisecond. A feed, type, pipeline and status are text. |
| The task list | `Age` is a duration. |
| SQL Statistics | `Value` is a double and `Precision ms` a duration. Tags are text. |
| Annotations | `UUID` is text, and `StreamId` and `EventId` are longs. |
| Received data, in receipt rules | Stroom declares the headers it knows, such as `EffectiveTime` (datetime), `Size` (long) and `RemoteAddress` (IP address). Others are text. A rule's conditions may name only the receipt fields. |
| Events searched with no index, a CSV, a field that only an extraction pipeline gives, and any source that only gives text | Text, as their values are: see above. |

- **A value is read as its field's type, once, by the one reader**, wherever it comes from: a search, extraction, the
  indexing filter and a matcher that is given a row's values as text, as received data's headers are. `'6'` of a
  long field is 6, `TRUE` of a boolean field is true, and `yes` and `12abc` are null.
- **Each type of time has its reader**, which is the one that [Types and literals](#reading-text) has, and reads
  what the `parse…()` of the type reads with no pattern.

  | Field | Text that is read | Bad text, as |
  | --- | --- | --- |
  | Datetime | The one form of ISO 8601 of the [reader of datetimes](#the-reader-of-datetimes): `2024-07-01T09:30:00Z`, `2024-07-01 09:30:00.250+01:00` | Date-only text, an hour of 24, a day that the calendar doesn't have, more than 9 digits of a second, and a plain number |
  | Date | `YYYY-MM-DD` only | Text with a time, which is never cut to its date, and `20240701` |
  | Duration | The short form, `1h30m`, or the time form of ISO 8601, `PT1H30M`, with a sign before it if it has one | `P1D`, which is a period, `1.5h`, a clock, as `01:30:00`, and a plain number |

  Bad text is null, and is counted and warned of: see [Values that can't be read](#values-that-cant-be-read). A
  source that holds a time as a number of a unit, as the Meta Store holds its `Duration` and its times in
  milliseconds, gives the value that it holds, and no text is read.
- **Stored text with no offset is read in the zone that its source declares, and in UTC where it declares none.** It
  is never read in the context zone, so that a stored value doesn't depend on who reads it, or on who indexed it.
  This is so for text that is read as a field's declared type when it is indexed and when it is read, for a header
  of received data, and for a line of a dictionary. Text with an offset, or a zone in brackets, is its instant
  whatever the source. Text that the author of a query reads with `parseDatetime()` is the author's, and is in the
  context zone or the zone that the function names. The reading of a clock is made an instant by
  [one rule](#reading-a-clock-in-a-zone). See [What is read in which zone](#what-is-read-in-which-zone).
- **Data is never read as an expression**: see Types and literals.
- An Elasticsearch boolean field is offered only `=`, `!=`, `is null` and `is not null`, as it has two values.

### How a `where` is worked out

- **Stroom checks only what a source says it narrowed.** The `where` is split at its top-level `and`s, and each part
  that holds a narrowed condition is checked whole. Only the fields of those parts are fetched. A `where` of only
  exact parts has no check.
- **The query's info says what was done with each part of the `where`**: searched exactly by the source, narrowed by
  the source and checked by Stroom, or checked by Stroom on every row that the rest left. So a part that costs a
  fetch of every row can be seen, and not only guessed at.
- **The value that is checked is the one the query shows**, so a row never contradicts its condition. It is the value
  that the extraction pipeline gives, or the one that the index stored for the row's event if the pipeline gives
  none. A stored field that the event has no value of is null.
- **A condition that has to be checked is refused if the value can't be fetched**, as for an indexed field that isn't
  stored and has no extraction pipeline, or a field of Elasticsearch that is disabled or virtual. This is found
  before the search starts, the message names the fields, and it suggests `has` in place of `=`. `is null`, and a
  `not` of only a `has`, never refuse a search for this.
- **A condition that the source can't narrow is allowed**, and every row that the rest of the query leaves is checked.
  `!=` on an analysed field is one, as is `=` with text that the field's analyser drops, such as `10` for an Alpha
  field, and a condition item, such as `where lowerCase(UserId) = 'a'` or a pick from a
  [JSON field](#json-fields). It is warned about only if nothing else narrows the rows.
- **`date(Field[, zone]) = constant` on a datetime field is narrowed**, though it is a condition item, as is its
  `in`: `where date(Time) = date('2024-07-01')`. A source searches it as the range of the datetimes of that day,
  from `startOfDay(d)` up to, and not including, `startOfDay(d + P1D)`, in the zone that is given, or else in the
  context zone, which is the same rows. The step is taken on the date, so the range is right on a day whose midnight
  the clocks skip: see [The time now](#the-time-now).
- **A typed term whose value isn't of its field's kind is refused when the search starts**, for a tree that is
  saved or sent to the API as for one that is written, where the field's type is known: see Comparisons and nulls.
  No source searches or checks one.
- **The warning of a `filter` that could have been a `where`**, and so narrowed the search, is in Grammars. It is
  not given for a condition that a `where` of the source would refuse, or would read in another way: a `has` on an
  analysed field, which is [the source's own search](#has-and-similar-on-a-source) in a `where`; a `has` that
  Elasticsearch or Solr would refuse beside a part that Stroom checks; a condition whose value can't be fetched for
  the check; a name that an Elasticsearch mapping doesn't have; `is null` on a virtual field; and a nearest-match
  search inside a part that Stroom must check.
- **`!=` is never searched by a source that only narrows**, as its `!=` would leave out rows that differ only in
  case or share a word. Every index also finds the rows with no value for a `!=`, so narrows it. Stroom checks
  both.
- A `not` of anything narrowed is checked by Stroom, and an `or` with a part that Stroom must check is checked
  whole.
- **A limit of rows counts the rows kept.** Where a source has a greatest number of rows, as SQL Statistics has, it
  is of the rows that pass Stroom's check, and not of those the source found. A row left out by the check is still
  counted as found by the source.
- **If a pipeline has been changed since the data was indexed** then a row whose value only matches since isn't
  found, as the index doesn't have it. The help says to rebuild an index if its pipeline changes.
- **A join that narrows a source's search** gives it only the keys that are of the field's kind, numbers for a number
  field and text for any other, as a key of another kind matches no row.
- **If an index's query can't be built**, the error is reported once and the shards of that Lucene version are left
  out. The rest of the search runs.
- **Constant text with no offset is read in the context zone on every source**, as all that the author of a query
  writes is: the value of a term, an end of a time range and text in a `where`. No source has a zone of its own for
  the text of a query, and a search of Stroom's own stores, as the Meta Store, has the context zone of the search.
  The zone that a source declares is for its stored data alone: see
  [What a source declares](#what-a-source-declares). So a term means the same instant whatever source it is run
  on. Text that was saved for a source that once read it in UTC is given its `Z` when Stroom is upgraded: see
  [Untyped terms on a source](#untyped-terms-on-a-source).

| Source | `=` on text | How |
| --- | --- | --- |
| Plan B, rule results, the task list, `filter`, `having` | Exact | Stroom compares |
| Data Connection | Exact | The database narrows, in the SQL that Stroom wraps the connection's SQL in, and Stroom checks, as its collation may ignore case and accents |
| SQL: the Meta Store, processor tasks, annotations, index shards | Exact | The database, with a test of the bytes beside the one that uses the column's index, as its collation ignores case and accents |
| SQL Statistics | Exact | The database narrows by the tags, and Stroom checks them |
| Elasticsearch `keyword`, `wildcard` and `constant_keyword`, a Solr `string`, and a Lucene Keyword field with case | Exact | The index. A Lucene index narrows text with a `*`, a `?`, a space or a comma, and Stroom checks. |
| An Elasticsearch `keyword` with a normaliser or `ignore_above`, an Elasticsearch `version`, and a Lucene Keyword field that ignores case | Exact, if the value can be fetched | The index narrows, and Stroom checks |
| An analysed field: Lucene, Solr or Elasticsearch `text` | Exact, if the value can be fetched | The index narrows by the words, and Stroom checks |

The other conditions on text work in the same way. Whole numbers, dates, datetimes, durations and IP addresses give
exact results in every source that has them. A source narrows by a float or a decimal, by `!=`, and by a
[datetime finer than it holds](#part-of-a-millisecond), and Stroom checks. A source that holds floats narrows by the
nearest float, including it. If only the source has the value, the float by its shortest text is the value.

#### Lucene indexes

- Text in a Keyword field with case is exact for `=` and `in`, unless it has a `*`, a `?`, a space or a comma, which
  the index reads in its own way; such text narrows, and Stroom checks. Text that ignores case, and plain words that
  an analysed field's analyser keeps, narrow `=` and `in`. Any other condition on text, and text with other characters,
  as `crème`, on a field that ignores case or is analysed, is checked on every row that the rest leaves.
- Whole numbers, datetimes to the millisecond, durations, dates and IP addresses are exact, other than `!=`. A float
  or a decimal narrows `=` and `in`, with the nearest value and including it, and its other conditions are checked.
- `is null` and `is not null` are checked by Stroom.
- Shards of both Lucene versions follow these rules. In an older shard an IP address is searched by ranges of its
  text, which sorts as addresses do, with the same results.
- A network in CIDR notation is the range of its addresses for `=`, `!=` and `in`: see Comparisons and nulls.

#### Elasticsearch

- A typed term on a `keyword`, `wildcard` or `constant_keyword` field is searched for its exact values, so a `*` or
  a quote is itself, and `= ''` finds the empty values. An option of a term that ignores case or is fuzzy narrows `=`
  and `in`: Stroom's check then keeps only the rows whose value is exactly equal, so the option finds no other
  rows in a typed term. In an untyped term it matches as it did.
- A `keyword` with a normaliser narrows. One with `ignore_above` leaves a longer value, and `is not null`, to
  Stroom's check, and narrows `is null`. A `version` narrows, as Elasticsearch compares versions by precedence. If
  a field's mapping parameters can't be read, a keyword is taken to have neither.
- A typed `=` or `in` on a `text` field is a `match` of its values, read as text and not as query syntax, with the
  phrase and fuzziness options of the term, and narrows. A `match` with no words finds every row for the check. Its
  other conditions are checked on every row that the rest leaves.
- `is null` and `is not null` are exact, by whether the field exists, and the term editor offers them on the fields
  of Elasticsearch. `is null` on a virtual field, which has only groups, is refused: `can't be compared with null`.
- The values offered for a field are of the rows that Elasticsearch's search narrowed to. A term of the time that
  Elasticsearch didn't search is left out of that scope.
- Each hit is checked at the source, against every value of each field that has
  [many values](#fields-with-many-values) and the first value of any other, before it is given to the tables. A
  value that an extraction pipeline gives is checked as the row shows it.

#### Solr

- A typed term of a `string` field is its exact value, in which nothing is an operator: an empty value, and the
  words `AND`, `OR` and `NOT`, are values. `!=` narrows.
- On any other text field, `=` and `in` are a phrase of the text's words, or each word where the field has no
  positions of words, and narrow if the text has a letter or a digit. The other typed conditions on text are
  checked.
- A long is searched as a long, so two values over 2^53 are told apart, and a float or double as a double. A hit's
  float is a float, so it equals the literal it was written as. A datetime of Solr's date type is searched by its
  text, and one that Solr holds as a number by its milliseconds, and either is read as a datetime.
- `is null` and `is not null` are exact on an indexed field of whole values: a string, number, date or boolean. On
  an analysed field, whose value may have no words, `is null` narrows and `is not null` is checked. The term editor
  offers both on the fields of Solr.
- A `not` alone is every row less what it negates.
- If every field of the check is stored, each hit is checked as it arrives, against all the values of a field that
  has [many values](#fields-with-many-values) and the first value of any other. If one isn't, rows are checked
  after extraction, against the value the row shows.

#### Stroom's SQL stores

The Meta Store, processor tasks, annotations and index shards.

- A typed `=` or `in` on text is the column's own comparison, so that its index is used, and a comparison of the
  bytes beside it. `!=` is true only for a value that is not null and is none of the values. `<`, `<=`, `>`, `>=`
  and `between` compare text by its bytes, which is the order of code points. A `*` is itself, and empty text is a
  value.
- **A field that is held as a name is its stored name.** A typed `=` on a feed, type, pipeline, index, label or
  collection finds exactly the stored name: `Feed = 'test1'` doesn't find `TEST1`, and `'TEST*'` is those five
  characters. A status is as it is shown, `'Unlocked'` and not `'UNLOCKED'`. Data received for a feed that is named
  in another case doesn't change which name a typed term finds.
- A typed `contains`, `starts with` or `ends with` narrows, as the collation may ignore accents, and a regular
  expression, whose syntax the database may not share, is checked by Stroom. So are a condition item and a
  condition that a field doesn't offer. A typed term whose value isn't of its field's kind is refused when the
  search starts, as [above](#how-a-where-is-worked-out).
- In a StroomQL search of a store, a condition that neither the store nor Stroom can work out is refused, with the
  reason.

#### SQL Statistics

- A typed `=` or `in` of a tag narrows, as the database ignores case and accents, and Stroom checks it. A typed
  `!=` of a tag, a typed term of the count, value or precision, and a condition item are checked by Stroom on the
  rows that the rest finds.
- A typed term of the time bounds the search exactly where every row must pass it, under `and`s from the top. Under
  an `or` or a `not`, Stroom checks it.
- A rolled-up tag is found only by `= '*'` alone, as it chooses the statistic of the roll-up. A `*` in an `in` finds
  none.
- A condition that the store can't search and Stroom can't check is refused, with the reason.

#### Data Connections

A Data Connection of a database runs its SQL as a sub-select, and Stroom adds to it the parts of the `where` that
the database can work out.

- **A part that the database works out as Stroom does is searched exactly**, and isn't checked: a comparison of a
  whole number, a boolean, a date, and a datetime to the precision of its column, and `is null` and `is not null`.
- **A typed `=` or `in` on text narrows**, as the database's collation may ignore case and accents, and Stroom
  checks it.
- Any other condition is tested by Stroom on each row that the SQL gives: the other conditions on text, a float, a
  decimal, a duration, and a condition item.
- Only the parts under the top-level `and`s are added. A part under an `or` or a `not` that holds a condition for
  Stroom to test is tested whole.
- A connection that has no database to ask, as of a CSV, has every row tested by Stroom.

#### Sources that test each row

Plan B, rule results, the task list and streaming rules have every value, so Stroom compares, and every condition
is exact. They narrow nothing, so every row is read: exact here says nothing of the work.

- **A streaming rule** has no index, so searches the event in an index in memory by the same plan as a Lucene index,
  and checks the rest from the event's values. It finds the same events as a scheduled rule does, for every
  analyser.
- It works a condition item out for each event, inside the `and`, `or` and `not` around it. A rule of only a
  condition item, or of one that uses no field, as `1 = 1`, still matches, and can match an event that has nothing
  to index.
- A part of only untyped terms is matched against an empty index where nothing of the event is indexed, so an
  untyped `not Feed = 'X'` is true for it.
- A typed `!=`, and a `not` of a typed term, never find an event that has no value of the field: see Nulls, in
  Comparisons and nulls.
- A streaming rule judges each event alone, so one with `expand` or `window` is refused.
- **A search of a rule's results** leaves a condition on the time to Stroom, so a result with no time is found by
  neither `=` nor `!=`. It warns once for each rule that has no time column, and once for each whose results have a
  time that can't be read, whether or not the row matches.

### Rows that can't be checked

A row is never left out because it couldn't be checked. It is kept as the source found it, and counted.

- A row with neither an extracted nor a stored value of a field of the check is kept. So is a row whose pipeline
  gives no event ID, so that the index's stored values can't be found for it; its missing fields stay missing, and
  are not read as null.
- The search warns once for each reason, with the count and an example that names the row by its stream and event,
  as in `Rows not checked as UserId had no value after extraction: 12`. A streaming rule logs it.
- **Where no row had a value of a field of the check, the warning gives the cause** and not only the count, as in
  `No row was checked for UserId, as the extraction pipeline gives no UserId: store the field in the index or add it
  to the pipeline`. The condition is then only the source's search, which the warning says.
- A scheduled rule shows the count with its other counts of what was left out: see Comparisons and nulls.

These are the only cases in which a search shows a row that its `where` doesn't hold for.

### Places with no rows to check

**A processor filter and a retention rule choose by the source's search alone.** They are of the Meta Store unless a
processor filter names another source.

- A typed term there is exact in SQL itself, as said for [Stroom's SQL stores](#strooms-sql-stores).
- A typed `contains`, `starts with` or `ends with` on text, which a search only narrows, as the collation may
  ignore accents, is made exact in SQL there, by a comparison that the collation doesn't change. A condition that
  SQL can't work out exactly, as a regular expression, whose syntax the database may not share, is refused when
  the filter or rule is saved, as it would choose more than it says.
- A parameter with no default has no value there, so is refused when the filter or rule is saved: see Types and
  literals.
- A condition item, which the database can't work out, is refused in a processor filter when the filter is created
  or imported, or its expression is changed. A filter that was saved with one before can still be disabled or given
  another priority. A disabled condition item is not refused. A retention rule refuses one when its rules are
  saved.
- A retention rule of a Solr index deletes by Solr's query. If its expression has a part that Solr can't search
  exactly, it deletes nothing and logs an error, as it would otherwise delete too much.
- A value [finer than the store holds](#part-of-a-millisecond) has its bounds worked out exactly.

A matcher that isn't a search, as of receipt rules, retention rules, processor filters and the task list, has no
search to report an error to: see Comparisons and nulls for what it does with one.

- **Its `now()` follows the clock.** It lives longer than a search, so it works `now()`, `today()` and the
  `startOf…()` out again as time passes, in a constant expression of a term and in a condition item. One
  evaluation for one item is a run, and every `now()` within a run is the same instant. One that is given a time to
  keep, as a search is, keeps it. See [The time now](#the-time-now).
- **Its context zone is never a user's.** Where nobody is present when it runs, as for a receipt rule, a retention
  rule and a processor filter, the context zone is UTC, and for a rule that matches items as they arrive it is the
  rule's own zone, or else UTC. It is never the zone of the server. So text with no offset in such a tree is read
  in UTC, and its `startOfDay()` is midnight in UTC. See [Time zones](#time-zones).

### Part of a millisecond

A store can hold less precision than a type. The Meta Store, Stroom's other SQL stores, a Lucene datetime field,
Elasticsearch's `date` and SQL Statistics hold milliseconds. Elasticsearch's `date_nanos` holds nanoseconds, a Lucene
duration field holds nanoseconds, and a Data Connection's column holds what it declares. See Dates and time zones
for the precision of times.

**A value that is finer than its store holds is never refused and never cut.** What is read from a store is what it
stored, with zeros after it, so a value with finer digits is never equal to it. Where `x.000` stands for the whole
millisecond next below a value `x.0005`, each of them a datetime or a duration:

| Condition | Is worked out as |
| --- | --- |
| `= x.0005`, and such a value of `in` | Finds nothing |
| `!= x.0005` | Every row that has a value |
| `> x.0005`, `>= x.0005` | `> x.000` |
| `< x.0005`, `<= x.0005` | `<= x.000` |
| `between a and b` | Each end as `>=` and `<=` are |

- **A constant of `=` or `in` that is finer than its field's store holds is warned of** when the query is compiled,
  as it finds nothing unless an extraction pipeline gives the finer digits. The warning names the precision of the
  store and suggests a range. For `Time = datetime('2024-07-01T09:30:00.000500Z')` it is
  `Time >= datetime('2024-07-01T09:30:00Z') and Time < datetime('2024-07-01T09:30:00.001Z')`, and for
  `Elapsed = 1s500us` it is `Elapsed >= 1s and Elapsed < 1s1ms`. It is still worked out as the table says.
- This is so for a datetime and for a duration, typed or not, in every source that holds milliseconds: a search, a
  processor filter, a retention rule and a matcher of rows, and so for the Meta Store's `Duration`.
- Where there are rows to check, a source may instead narrow to the millisecond and leave the rest to Stroom's
  check, which compares to the nanosecond, with the same result. A value that an extraction pipeline gives with
  nanoseconds is checked with them. If only the index has the value then its milliseconds are the value.
- A value of data that is finer than the store has its digits cut off when it is stored, as Dates and time zones
  says.

### Values that can't be read

Each case here is one of the outcomes that [Errors](#errors), in Comparisons and nulls, has for a row.

- **Text that can't be read as its field's type is null.** It may simply not be a value of that type: text in an
  Elasticsearch `ip` field that isn't an address is null, by a search and by extraction alike. This is stored data
  that can't be read as the declared type of its field: nobody named a form to read, so the value is null, and is
  counted and warned of. It is reported with the casts of text that gave null, with the field: see
  [Types and literals](#casts). It is so for the four types of time as for any other: date-only text or an hour of 24
  in a datetime field, text with a time in a date field, and `P1D`, a clock or a plain number in a duration field.
  Blank text is null, and is not counted.
- **A value that the source holds as the type, but that Stroom's type can't hold, is an error for that cell**, and
  the rest of the row and of the search carry on. This is a value that is out of range, which is an error and never
  null, as a wrong value must never be shown and a missing one would hide it. It is so for a stored datetime or a
  SQL `DATE` outside the years 0001 to 9999, as the largest value once used for never, in results, Plan B, an index,
  reference data and Stroom's own stores, and for an Elasticsearch value too big for any type, as an
  `unsigned_long` above the largest long.
- **A NaN or an infinity that a source holds is an error for that cell**, counted and reported as any error of a
  row is, and never null, as the language has neither: see Types and literals. It is so for a float or double of an
  index, of a column of a Data Connection and of a store.
- **A value of an Elasticsearch date field that isn't a time is an error for that cell**, and not null, as Stroom
  asks Elasticsearch for a date as a number of milliseconds, and never as text. A `date` comes back as whole
  milliseconds, and a `date_nanos` as milliseconds with the part of a millisecond after the point, so that its
  nanoseconds are kept. So anything else is a fault of the answer and not text of the data.
  No reader was given text, so it is not the case of stored data that can't be read.
- **Text of a JSON field that isn't JSON is an error for that cell.**
- If one value of a [list](#fields-with-many-values) can't be held, the cell is that error in place of the list.
- **When data is written, a value that can't be read is an error of the pipeline and isn't stored.** At indexing,
  text that can't be read as its field's type makes no field in the index and is reported, as in `'nonsense' can't
  be read as a duration`, which names the type as `typeOf()` does, and so does a value of another type than its
  field's, as a long given to a
  field of durations. A record of a Plan B store whose time or timeout can't be read, as 30 February, `soon` or a
  year over 9999, isn't stored, and the rest are; it is never given the time of another record or of its stream. A
  record with no time has its stream's. A bad date for a statistic is left out and reported in the same way.

### Fields with many values

**A field gives a list only if it is set as having many values.** It is a setting of a field of a Lucene index and
of Elasticsearch, so that the field's type is known when the query is compiled. A field of Solr has it if Solr's
schema declares the field `multiValued`, so it is read and never set by hand. See Lists and JSON for lists, and
for a list compared with one value.

- Such a field is a list in every row, even of one value, whether its values are stored or extracted, and whether
  they come from an array or from nested objects. It is null, and not an empty list, in a row that has none.
- **Any other field gives its first value** where a row has more, from the index and from extraction alike. The
  search warns once for each such field, in all its streams and slices, that it should be set as having many
  values. A rule has no search to warn, so warns in the server's log, once for each rule and field until Stroom
  restarts, naming the rule.
- **A row is never found by a value that it doesn't show.** An index finds a row by any of its values, so a
  condition on a field without the setting is checked against the row's first value, even where the source
  searched it exactly. `where Port = 443` never shows a row whose `Port` is 80. A source says that it narrowed such
  a condition once the field has been seen with many values, so a field that never has more than one has no check.
- **The types that the query was compiled with decide**, in every node, and the field's own setting only where the query
  has no type for it. The query's types are those of the database, at most a minute old. A field that has been set since
  then still gives its first value, and the warning says to run the query again. One that has been unset since then
  still gives a list.
- **A field keeps the form it was declared with**, so the type of a saved query's field changes only when a person
  changes it. Dynamic indexing sets a field as having many values only as it makes the field, from a document that
  gives it more than once. It never sets or unsets a field that exists. A later document that gives a field without
  the setting more than one value is indexed with them all and warned of, as values that don't fit the field.
- **A field without the setting that is given more than one value is marked as seen with many values**, by indexing
  and by the search that warns of it, for Elasticsearch too. The list of fields shows the mark, so that a person
  decides whether to set the field.
- An Elasticsearch `dense_vector` is always a list of numbers. A multi-field, as `tags.keyword`, has the setting of
  the field it belongs to. A JSON field, a virtual field, a mapped field whose name a virtual field holds, and a
  field with a type conflict can't be set.
- A field without the setting is exported as it was before there was one.
- **Every source finds a row if any value matches**, and Stroom's check of a field that has the setting agrees: each
  comparison holds if it does for any value of its field, `!=` only if no value is equal, and `is null` only if the
  row has no value. A `not` holds only if its part, worked out so, is false. That is the rule for a list compared
  with one value in every clause.
- Stroom's check works each comparison out over the whole list, as a `filter` does, and does not try one value of a
  field for the whole of a part. So where `A` has the values 1 and 10, `A > 5 and A < 3` is true, as an index finds
  it and as a `filter` has it. An error from any value of a comparison that no value makes true is counted and
  reported, as any error of a row is.
- A condition item is given a field of many values as its list, as a `filter` is, and is not tried one value at a
  time: see Lists and JSON.

### JSON fields

An Elasticsearch `object` or `flattened` field is JSON, read with `doc['name']`. Lucene and Solr have none.

- **A JSON field can be in a `where`, as a condition item.** A pick from it is compared with a value of a known
  scalar type, as `where user['name'] = 'bob'`, or cast first: see Lists and JSON. Elasticsearch doesn't search it,
  so Stroom checks it on every row that the rest of the `where` leaves, and it is warned about only if nothing else
  narrows the rows, as for any condition that a source can't narrow.
- As a condition item, it is refused in a processor filter and a retention rule: see
  [Places with no rows to check](#places-with-no-rows-to-check).
- A JSON field never has many values, as its JSON is whole.
- Once a path crosses an array of objects its value is always an array, with a null for each element that has none,
  so it has the same shape in every hit and its positions are the array's.
- A name with dots is found whether the source holds its parts as objects or as one name, as `{"host.name": "a"}`.
- A virtual field that has an object's name keeps it, and the object's JSON field is left out. A new virtual field
  can't take a mapped field's name.
- Text that an extraction pipeline gives for a JSON field is read as JSON.

### `has` and `similar()` on a source

`has` finds words in any text, anywhere: see Functions and operators. This is what a source does with it.

- **On an analysed field in a `where`, `has` is the source's own search.** The text is split by the field's
  analyser, which can find other rows than the same `has` in a `filter`. Its case is the analyser's. The help for a
  field says how it is analysed.
- A word of the pattern that the field's analyser drops is left out. In a phrase it keeps its place, so
  `"fox in the box"` on a field that drops `in` and `the` finds `a fox on a box` and not `a fox box`.
- **A pattern of which the analyser keeps no word is refused**, alike in a Lucene index, a streaming rule,
  Elasticsearch and Solr, as it would mean nothing: `Message has 'the'` on a field whose analyser drops `the`.
  Stroom knows the analyser of a Lucene index and of a streaming rule. Elasticsearch and Solr analyse the pattern
  themselves, so Stroom asks the source which words its analyser keeps of each constant pattern when the search
  starts, and refuses a pattern of which it keeps none, naming the field.
- **Where a source can't be asked, the search warns.** The search runs, Elasticsearch finds every row for the
  pattern and Solr gives what its parser makes of none, and the search warns that no word was searched for,
  naming the field and the pattern. It is never silent. Only then is this an exception to the rule that a
  condition gives the same rows whatever the source.
- `has_cs` on a field whose analyser lowers case, as Lucene's standard and English analysers do whatever the field
  says, is narrowed by the index and checked by Stroom, so needs the value to be fetched. Solr has `has_cs` checked
  by Stroom, as its analyser's case isn't known.
- A phrase on a field with no positions of words is narrowed and checked.
- Elasticsearch searches for all the words between the phrases, and for each phrase, leaving out a part with no
  word. Solr searches each word and each phrase through the field's own analyser.
- On any other field, as a keyword field or a field of a SQL store, Stroom checks `has` with its own words on the
  rows that the rest finds.
- **Where Stroom must check a part of a `where` that holds the source's own `has`**, it keeps the source's meaning.
  A `not` of only that `has` is searched by the index, and Stroom checks only that the row has a value of the field.
  An index can't tell a value of no words, as `''`, from none, so a `not` of `has` leaves out a row whose value the
  analyser makes no word of. For any other part, Lucene gives Stroom the test of its analyser, by its words and
  their positions. Elasticsearch and Solr, whose analysers Stroom can't run, refuse `has` in an `or` or a `not`
  with a part that Stroom checks, with the reason. The refusal names the part that Stroom checks and the way out:
  where that part's field has a `.keyword` field beside it, which is searched exactly and so has no check, it says
  to use that, as `User.keyword = 'Bob Smith'`.
- **A streaming rule** uses the field's analyser on the event in memory, with its case, as the index would: on a
  field that keeps case `has 'apple'` doesn't find `Apple`, and on one that splits only at spaces it doesn't find
  `apple*`.
- **A source's other searches**, `has()` with options and `similar()`, and saved terms with options, are in
  Functions and operators.
- The editor of terms offers `has` and `has_cs` on the text and keyword fields of Lucene, Elasticsearch and Solr,
  and not on text fields of Stroom's SQL stores, statistics or receipt rules. In StroomQL `has` works on those by
  Stroom's check.

**A field of vectors is searched only by `similar()`**: see Functions and operators. On Elasticsearch, a
nearest-match search inside a part that Stroom must check is refused.

### Untyped terms on a source

A term saved before these rules, or made with plain text, is untyped, and keeps the meaning it had in each source,
other than on a field of a date, a datetime, a duration or a period: see
[Comparisons and nulls](#typed-and-untyped-terms) for the rule. In a source that means:

- It is searched as it always was. Its `=` ignores case and has `*` and `?`, its `!=` and `not` find what they
  found, which in some sources includes the rows with no value, and an index reads it with its own query syntax.
  Only a typed term, a condition item and `is null` are narrowed or checked.
- Where an untyped term is in a part that Stroom checks, it is read as an expression tree in memory reads it, which
  can differ from the index for an analysed field.
- The table of Comparisons and nulls holds in every source: for a field of decimals, and for a text operator on a
  field that isn't text.
- **On a field of a date, a datetime, a duration or a period it keeps no old meaning**, in any source. Its value is
  constant text that is read as the type of the field, or for a date or a datetime a constant expression, exactly
  as the value of a typed term is, and every source is given the value that was read. So text with no offset is in
  the context zone, and no source reads it in a zone of its own; a plain number is refused, as it is not a datetime
  or a duration; and datetime text on a date field is refused.
- **The terms of times that were saved before these rules are rewritten, or listed, when Stroom is upgraded**, and
  the rule goes by the source. A term that is rewritten silently finds what it found. One that is listed with a
  warning may find other rows, as its warning says: see
  [Constants that were not read](#constants-that-were-not-read) and [Outcomes](#outcomes).
  - Text with no offset on a source that read it in UTC, which are the Meta Store, annotations, processor tasks,
    index shards, credentials, reference data and the task list, is given its `Z`. On any other source it was read
    in the user's zone, as it is now, and is left.
  - A number on a field that becomes a duration at the upgrade, as the Meta Store's `Duration`, which was
    milliseconds, is written as a literal: `Duration > 1000` becomes `Duration > 1s`.
  - A date point and the steps after it were in UTC on every source, so `day() - 1w` becomes
    `startOfDay('UTC') - 1w`.
  - A number on a datetime field, which no source read, is listed as an error, and text that no source read but the
    reader now reads, as date-only text, is left and listed as a warning.
  - Inside an analytic rule or a report nothing is given a zone, as UTC stays its context zone.

  [Comparisons and nulls](#typed-and-untyped-terms) has the rule, and [Checker and upgrade](#checker-and-upgrade)
  each rewrite.
- In Solr an untyped term has only its whitespace escaped, so is one value, and any other syntax of Solr in it is
  read as it was. A range with spaces in it, as `[1 TO 5]`, is not read as a range.
- In SQL Statistics the untyped terms of the time that are the top level's own, or under its `and`s, bound the
  search, others are ignored, and a condition that can't bound it, as a term of the value, is refused.
- `<` and `<=` on a Lucene float or double field find negative values and zero, and `>` leaves out the value
  itself, for untyped terms too.

### Receipt rules and proxies

- A rule with no expression matches everything, as does one whose root is disabled. A rule's conditions may name only
  the receipt fields, so an unknown name is refused. A rule with a typed term or a condition item can be saved and
  imported. A parameter with no default is refused when a rule is saved, as there is no search to give it a
  value: see Types and literals.
- **A proxy of this version asks for the typed form of the rules** and is sent them as saved, typed terms and
  condition items included. Any other request gets the old form: each value as plain text, and no condition items.
- **In the old form, an older proxy refuses more and never less, and never drops more.** A rule that rejects has
  each enabled condition item read as whichever of true or false makes it match more, true unless under a `not`, so
  it may match everything, or nothing and be left out. A rule that drops with an enabled condition item is sent as
  a rule that rejects, read in the same way, so an older proxy drops nothing that the rule would have kept, and the
  sender can send it again. A rule that receives with a condition item is left out, so what it would receive falls
  to the rules after it. Each is logged once for each version of the rules.
- **The editor of receipt rules warns of a rule that drops with a condition item**, as an older proxy can't run the
  condition and rejects in place of dropping.
- A proxy gives the proxies after it the form that each asks for, in the same way. A proxy's health check asks for
  the typed form, so it logs nothing.
- **On an obfuscated field**, the values of a typed *equals*, *not equals* and *in*, and of their forms that match
  case, are hashed, as they compare whole values with case. Any other condition on one is sent in clear, as a
  condition that can't be hashed always was. In the old form a hashed typed `=` is the untyped `=` of the hash,
  which matches as it did. A proxy works out a typed term of an obfuscated field against the hashed attribute that
  it adds, and a condition item against the attributes in clear.
- **A typed datetime that is sent as plain text carries `Z` or an offset**, as a typed term saves it, so an older
  proxy reads the same instant whatever zone it reads text in.
- A disabled condition item is never sent.

### Not covered by data sources

- A nanosecond datetime field of a Lucene index, which would reach only the years 1677 to 2262, is not built. A
  Lucene datetime field holds milliseconds, and Elasticsearch's `date_nanos` is the only index of nanosecond
  datetimes.
- Plan B keys time by day, hour, minute, second, millisecond or nanosecond, but a datetime or duration goes into it,
  and its state is looked up, as milliseconds with any part of one cut off, and its time keys come back as
  milliseconds. It should take and give a value at the resolution of its key.
- Solr's editor of fields offers no date, duration, decimal or IP address type.
- Elasticsearch doesn't search a pick from a `flattened` field, as `labels['env'] = 'prod'`, by the key's own term,
  so it is checked on every row that the rest leaves.
- Plan B doesn't seek by `=`, `in` or a range of its key or time, so reads every row.
- A Lucene index doesn't narrow a range of a float or decimal field, `is null` or `is not null`, exact text of a
  Keyword field with a space, a comma, a `*` or a `?`, which it could search as one term, or text with characters
  outside plain words on a field that ignores case or is analysed. The results are right, and the query's info
  shows the work.
- A table that doesn't extract, in a search where another table does, is checked by stored values only.
- Elasticsearch's statistics of a field's values count the rows that its search narrowed to, with no check.
- An untyped term of the time in SQL Statistics under a top-level `or` or `not` still bounds the search as if it
  were under `and`.
- On annotations, a typed `!=` on a status, label, collection, comment or history also finds an annotation that has
  none, which is a named exception to ground rule 3.
- A decimal of more than 17 digits in an Elasticsearch JSON field is rounded by Elasticsearch's client.
- `is null` on a field of vectors.
- A Solr phrase of only stop words may find no row where Solr can't be asked which words its analyser keeps. It
  is then warned of, and is otherwise refused, as a Lucene index refuses it.
- A column of a Data Connection whose rows are of more than one type.
- A store of Stroom's own that tests rows itself logs the rows it leaves out as errors, and doesn't report them to
  the search.
- The name lookups of analytic execution schedules aren't exact, as StroomQL doesn't search them.
- The term editor gives a field of days a plain text box, with no picker. It reads a date as `YYYY-MM-DD`, or a
  constant expression that gives a date, and refuses text with a time: see
  [Comparisons and nulls](#typed-and-untyped-terms).
- Which sources can declare a zone for their stored text, and where it is set. A source with no such setting
  declares none, so its text with no offset is read in UTC.

## Quick and column filters

Boxes that people type into are not the language. They need no quotes, ignore case, and are forgiving, as a search
box is. There are two kinds, which share one grammar of terms and match types, the [types](#types-and-literals) and
the one reader of each type, other than for a number, which is read as the type of what it is compared with, and
are otherwise as said here.

| | StroomQL | Quick filter | Column filter |
| --- | --- | --- | --- |
| Where | Queries and rules, and the expression trees of dashboards, processors and receipt rules | The box above a list or tree of things that Stroom holds | The box, ticks and settings of a column of results |
| Chooses | Events and rows of data sources | Things in the list | Rows of the results that have been found |
| Is for | Being saved and run again | Finding something now | Looking through results now |
| Fields | Any, by name | The list's own: those it looks in by default, or one that is named, `type:Feed` | Its column |
| Text | In quotes | Bare. Quotes keep a space in a value. | Bare. Quotes keep a space in a value. |
| With no operator | Refused | Contains, for text, with `*` and `?` as wildcards. Equals, for anything else. | Contains, for text, with `*` and `?` as wildcards. Equals, for anything else. |
| Case | Matters for `=`, `in`, `like` and regular expressions, and not for `contains` and the like | Ignored, unless the match type says | Ignored, unless the match type says |
| No value, with `!=` | Not found | Found | Found |
| Functions and expressions | Yes | No, other than a constant expression for a field of dates or datetimes | No, other than a constant expression in a column of dates or datetimes |
| A mistake | Refused when compiled, or an error for the row | Said at the box, and nothing is found | Said at the box, and nothing is found |
| How it was read | Warnings of the compiler | A note under the box | A note under the box |
| Worked out by | The source, which narrows, and Stroom, which checks | The database or Stroom, with the same result | Stroom, from the results that are stored |

A wrong filter is never mistaken for a right one: where a box holds something that can't be used, the list or table
shows nothing until it is put right, and the box says what is wrong and where in the text it is. A filter that is
only [unfinished](#a-filter-that-is-unfinished) keeps the last good result while it is typed. A filter that can be
read, but perhaps not as it was meant, is not a mistake, and [a note under the box](#the-note-under-a-box) says how
it was read.

### The grammar of a filter

Quick filters and column filters are read by one grammar. A column filter has no names of fields, and is otherwise
the same.

- **Terms.** Spaces separate terms, and every term must match. A term is everything up to a space or a bracket, so
  `12:30`, `http://host` and `O'Brien` are one term each. There are no comments, so `//` and `/*` are text.
- **The parts of a term**, in order, are a name and `:` if it has one, `!` if it has one, the match type, and the
  value: `enabled:!=0`. `!` alone is the value `!`.
- **Combining.** `and`, `or`, `not` and brackets combine terms, with `not` first, then `or`, then `and`, as in
  Splunk's search bar, and a space is the same as `and`. So `a b or c` and `a and b or c` are both `a and (b or c)`.
  StroomQL is the other way about, as its expressions are. The three words ignore case, and are words only on their
  own, so `android` is a term and `"and"` is a value. `and` and `or` need a term on each side and `not` one after it,
  and each mistake is said at the word: `'or' needs a term after it`.
- **Quotes**, single or double, keep a space in one value, as in `"failed login"`, and keep its first characters
  from being a match type, and do nothing else, so `"5"` is `5`. Quoted text has no match type: a value that starts
  with a quote is matched as a term with no match type is, so `"/api"` contains `/api`, `"$HOME"` contains `$HOME`
  and `"=abc"` contains `=abc`. A match type is typed before the quote, as in `="a b"`. A term
  that starts with a quote has no name of a field either, so `"type:abc"` is that text. `*` and `?` are still
  wildcards inside quotes. A quote counts only where it starts a value, so `O'Brien's` and `say"hi"` are as typed.
  The value can be in quotes after a name, `!` or a match type: `type:"a b"`, `!"a b"`, `="a b"`. Inside quotes `\"`
  is a quote. A space or the end must follow the closing quote, so `"a b"c` is a mistake, as is a quote that isn't
  closed.
- **Brackets** group terms, and `and`, `or` and `not` can have one straight after them, so `not(a)` is `not (a)`. A
  bracket inside a term is part of it where its other bracket is in the same term, so `x(y)`, `=startOfWeek()`,
  `>startOfDay()-1w` and `/(a|b)` are one term each, `x(y z)` is `x (y z)`, and `(x)(y)` is `(x) (y)`. `()`, a bracket
  that isn't closed and one that closes nothing are mistakes.
- **`\`** makes the next character part of the value, so `\=abc` contains `=abc` and `type\:abc` contains
  `type:abc`. A `\` alone is a value. A regular expression keeps its own escapes, and the value of `=`, `==`, `!=`
  and `<>`, and of a term with no match type, keeps `\*`, `\?` and `\\` for the wildcards.
- **Match types** are the first characters of a term, after its name and `!`. The longest that fits is taken.

| Typed | Finds |
| --- | --- |
| `abc` | Contains `abc`, for text, with `*` and `?` as wildcards. Equals it, for anything else. |
| `=abc` | Equals `abc`, with `*` and `?` as wildcards |
| `^abc` | Starts with `abc` |
| `$abc` | Ends with `abc` |
| `/a.c` | Has a match of the regular expression anywhere |
| `~abc` | Has the characters in order, with anything between: `xaxbxc` |
| `?ABC` | Has words that start with them: `AlphaBravoCharlie` |
| `>5`, `>=5`, `<5` and `<=5` | Is after or before the value in order |
| `!` before any of these | Doesn't match it. `!=abc` is not equal. |
| `<>abc` | Is not equal, as `!=abc` |
| `==abc`, `=+abc`, `=^abc`, `=$abc` and `=/a.c` | Equals, contains, starts with, ends with and the regular expression, with case |

- **A value is needed** by every match type but `=`, `==`, `!=` and `<>`, so `^` alone is a mistake: `'^' needs a
  value after it`. `=` alone finds what is blank or has no value, and `!=` alone finds what has a value. `==` alone
  is as `=` alone, as case means nothing where there is no value.
- **`<>`** is `!=`, as a spreadsheet and SQL write it, in every box, so `<>abc` is `!=abc` and `<>` alone is `!=`
  alone. It is never an order with `>abc`.
- **`+` is not a match type**, so `+abc` contains `+abc`.
- **Wildcards.** `*` is any characters and `?` is one, in a term with no match type and in the value of `=`, `==`,
  `!=` and `<>`. `\*` and `\?` are the characters. `=`, `==`, `!=` and `<>` match the whole value, so `=fail*` finds
  what starts with `fail`. A term with no match type still contains: it is found anywhere in the text, so `fail*`
  finds `failed` and `a*b` finds `xaYYbx`, a `*` at its start or end changes nothing, and a term with no wildcard
  is as it was. `*` alone finds everything that has a value. In a field that is equal with no match type, such as
  a number or a status, a term with a wildcard matches the whole value, as `=` does, so `id:5*` finds 5, 50 and
  512. A `?` that starts a term is the match type of the starts of words, so a wildcard `?` comes after the first
  character. `*` and `?` are themselves in every other match type, so `^a*` starts with `a*`, and `%` and `_` are
  always themselves, so `=a_b` doesn't find `axb`. A value with a wildcard is compared as text.
- **Regular expressions.** The brackets of a regular expression are its own, and must close as many as they open:
  `/a(` is a mistake and `/a\(` is not. One with a space is in quotes after the `/`. One that can't be read is said
  at the box with the reason, as `'[abc' isn't a regular expression: Unclosed character class`.
- **`~`** takes every character after it as itself, so `~(x)` looks for `(`, `x` and `)` in order.
- **`?`** finds the starts of words. A word starts after a space or a mark such as `.`, `_`, `-`, `/` or a bracket,
  at a capital letter after a lower-case one, and at a digit after a letter. Each capital typed starts a word, and
  the lower-case letters after it must follow it in that word. Words between those typed can be skipped. A first
  part in lower case is found anywhere. A value of one word is matched from its start. `\?` at the start of a term
  is the character.
- **Case** is ignored unless the match type says, in equals, in order and in the rest alike, and for every letter
  and not only those of ASCII, in a regular expression too. Accents are not ignored, so `cafe` doesn't find `Café`.
  See Comparisons and nulls for how case is ignored. It is ignored in what text is matched, and not in how a value
  is read: the units of a duration and the letters of a period are read as their readers read them, so `1H` is not
  `1h` and `p1d` is not `P1D`.
- **Not the language.** There are no functions, expressions, casts, `in`, `between` or dictionaries. The one
  exception is a [constant expression](#constant-expressions) that is typed for a date or a datetime, which is how
  a relative time is typed: see [column filters](#column-filters).

#### A filter that is unfinished

Boxes filter as a person types, and a right filter passes through wrong ones on the way: `a or` before `a or b`,
`"failed` before `"failed login"`, `(a` before `(a b)`, `^` before `^abc` and `>` before `>5`.

- A filter is unfinished where its only mistake is at the end of the text, and is a word, a match type, a quote, a
  bracket or a regular expression that still needs something after it.
- While a filter is unfinished the list or table keeps the last good result, which is that of the last text that
  was read without a mistake, and the box is marked as unfinished and doesn't yet say the mistake.
- Once typing stops, or the box is left, an unfinished filter is a mistake as any other is: it is said at the box
  and nothing is found.
- A mistake anywhere else in the text is said at once, and nothing is found.
- This is only for a box that is typed into. A filter that is saved or run unattended, as that of a column of a
  rule's table, is never unfinished: it is right or it is a mistake.

#### The note under a box

A filter that is read without a mistake can still not be what was meant, as characters that are ordinary in a value
are match types at the start of a term. So a box says how it read what was typed, in a note under it. A note is not
a mistake, changes no result, and goes when the text does. A box with nothing to say has no note.

| Typed | The note says |
| --- | --- |
| A term read as a regular expression, as `/api/v1/users` | That it is a regular expression, and how to find the text: `"/api/v1/users"`. Where the expression ends with a `/` that isn't escaped, as `/error/`, it says that no closing `/` is needed. |
| A term read by `^`, `$`, `~` or `?`, as `$HOME` | What it was read as, as `ends with 'HOME'`, and how to find the text: `"$HOME"` |
| A term such as `tpye:feed`, whose name isn't a field of the list, and which finds nothing | That `tpye` isn't a field of the list, so that the whole term was read as text, and the names of the fields that the list has |
| `and`, or a space, with `or` and no brackets to say which is first, as `a and b or c` | How they were grouped: `a and (b or c)` |
| An order, as `>1000`, whose value reads as a number, a datetime or a duration, in a column with a General format whose values are text | `Compared as text`, with an offer to give the column a Number format, which compares numbers. For a datetime or a duration it names the Date Time or Duration format. |

- The notes are the same for a quick filter and a column filter, other than the note of a name, which only a quick
  filter has, and that of an order of text, which only the box of a column has.
- A box with several things to say says each of them.
- A note is made by the reader of the filter, with the result, so that a list filtered through the server has the
  same notes as any other.
- A conditional formatting rule, and include and exclude, have no notes.

### Quick filters

The box above a list or tree of things that Stroom holds, such as the explorer, users and groups, API keys,
processors, tasks, dependencies, annotations, properties, and the values of a column's ticks. It is for finding
something by what a person remembers of it.

- **Fields.** Each list says which fields it has, and which of them a term with no name looks in. `name:abc` looks
  only in that field. Names ignore case, so `TYPE:feed` is `type:feed`, and the help of the box lists them. A name
  that isn't one of the list's fields is part of the value, so `12:30` and `http://host` need nothing more.
- **Types.** A field of a list has a type, such as text, a whole number, a boolean, a date, a datetime, a duration,
  a user or a document. Equals and order compare values, so what is typed is read as the field's type by its reader:
  `id:>100`, `id:1e3`. A boolean is `true`, `false`, `1` or `0`, in any case. The other match types look at the text
  that the list shows. A user or a document is its name.
- **Times.** No list has a field of dates, datetimes or durations today, so nobody can yet type
  `created:>2024-07-01`. Once a list has one, the field is read as the box of a [column filter](#column-filters)
  reads a column of that type. What is typed is constant text that is read as the type of the field, or for a date
  or a datetime a constant expression: `created:>2024-07-01`, `created:>startOfDay()-1w`, `age:>1h30m`. A datetime
  that is typed with equals covers the span that was typed, and a duration is in the short form or the ISO form
  only. A list has no format, so text with no offset is read in the context zone, which is that of the person who
  types.
- **With no match type**, a term contains for a field of text, and equals for a number, a boolean, a date or a field
  that can only be equal, such as a status: `id:5`, `enabled:true`, `status:OK`.
- **A match type that a field can't do** is a mistake, said at the whole term with what the field can do:
  `'status' can't be matched by 'starts with'`.
- **Text is compared as text.** `>` on a field of text is in the order of text, ignoring case, as in a column
  filter, so `name:>2024` is never a mistake. `=` ignores case whatever the database's column does. In a list that
  the database filters, the order of text is that of the database's collation, which is the named exception to a
  list giving the same result however it is filtered.
- **What can't be read** as the type of a named field is a mistake, which says the field and its type:
  `'5.5' can't be read as 'id', which is a whole number`.
- **A term with no name** is found if any of the fields that the list looks in by default matches, and with `!` only
  if none of them does. A field whose type can't read the value isn't looked in, so `=abc` looks in the text fields
  and not in a number. If none of them can read it, it is a mistake, which names every field that was tried. In a
  list that has no such fields, a term with no name is a mistake, which says to name a field.
- **Several values.** A field can have several values, as a document's tags have. A term matches if any one of them
  does, so `tag:=foo` finds a document with two tags. `!` before a term, and `not`, find a thing only if none of its
  values matches.
- **No value.** A field with no value matches nothing, and so `!` before anything finds it, as it reads "doesn't
  contain". The exception is `=` or `==` alone, which finds it.
- **The same result.** A list gives the same result whether the database or Stroom filters it. Where the database's
  collation ignores accents it is given an exact test as well, as a data source is. See Data sources.
- **A screen's own conditions**, such as those of the users list, are not part of what is typed, and are not read by
  these rules. The document permission screens filter as the explorer does, apart from the screen's own conditions.
- An annotation tag's UUID is text, and is matched as an ID is.
- **An editor of the filter**, where a list has one, writes the text that this section reads: the match types above,
  `~abc` for characters in order, and no `+`.

#### Lists filtered through the server

Every quick filter is read by the server, so that there is one reader. A list whose rows only the browser has sends
the text, its fields and its rows to the server, which reads the box as any quick filter and gives back the rows
that match, or the mistake. Every field of such a list is text, and can have several values, so `area:=lobby` finds
a member in two areas.

| List | Fields |
| --- | --- |
| The fields of an Elasticsearch index | `name`, `type` |
| The text fields of an Elasticsearch index's rerank | `name` |
| The column chooser of a dashboard's table, with the counts, custom and annotation columns that it adds | `name` |
| The known tags of the tags dialog | `tag` |
| The members of a floor map's cluster | `name`, `id`, `type`, `area`, `group` |
| The members of a group | `name`, `type`, `id` |
| The Saved Query Problems screen | `kind`, `type`, `document`, `part`, `problem`, `owner`, `severity` |

- With nothing typed every row matches, and the server isn't asked.
- A reply to text that has since changed or been cleared is dropped.
- A request that fails shows every row, with why at the box.
- The fields of an Elasticsearch index keep their tree: a multi-field that matches shows its parent, open.
- The box of the tags dialog still adds what is typed as a tag, as it is.
- **The Saved Query Problems screen** is a quick filter as the others are. A term with no name looks in all seven
  fields, so `kind:error type:dashboard` narrows the list, and a row with nothing in a field, as one with no
  document, is not found by a term of that field. See Checker and upgrade for the screen.

**A picker is not a quick filter.** The popup of a selection box, key bindings, keyboard shortcuts and the words of
a list input find what contains the text typed, ignoring case, in the browser, as a typeahead does, and have no
other syntax.

### Column filters

The filters of a column of a table of results, on a dashboard or in a query: the box below its heading, the ticks of
its values, and the include and exclude of its settings. A row is shown only if every filter of the table matches it.

The box and the ticks choose from the results that are stored, after grouping. So totals are filtered and not
changed, and changing them doesn't run the search again. [Include and exclude](#include-and-exclude) are different.

**The box** has the [grammar of a filter](#the-grammar-of-a-filter), on its one column, with no names of fields, so
a `:` is always part of the value. It differs from a quick filter only in what a value is read as.

| | |
| --- | --- |
| Type | The column's format, if it is Number, Date Time, Duration or Text. It says how to read what is typed and the values too: see the Formats table in Display and formatting. A column with no format has the format of its type: see Display and formatting. With a General format it is the type of each value: a number, a date, a datetime, a duration or a period is compared as what it is, and anything else as text, so `5` is text against text and a number against a number. So a number that is held as text, as a field of a source that only gives text is, is compared as text until the column is given a Number format or is cast, and [the note under the box](#the-note-under-a-box) says so where an order is typed. |
| What is typed | Constant text, which is read as the type of the column, with no quotes, or in a column of dates or datetimes a relative time, as the next row says. Nothing else of the language is read in a box. In a column of dates or datetimes it is read by the pattern of the column's Date Time format first, so that a person can type what they see, as `>01/07/2024` on a column shown by `'{day}/{month}/{year}'`, and then by the [reader](#reading-text) of the type, as `>2024-07-01` and `>2024-07-01T09:30Z`. In a column of durations it is read by the reader of durations alone: see Durations, below. What has a space is in quotes, as any value is: `>"01/07/2024 09:30"`. |
| A relative time | In a column of dates or datetimes, what neither the pattern of the format nor the reader reads is read as a relative time, which gives a date or a datetime: `now()`, `today()` or a `startOf…()`, alone or with a literal of a duration or a period added to it or taken from it, as `>startOfDay()-1w`, `>now()-P1D` and `<startOfMonth()`. These are the only forms of a [constant expression](#constant-expressions) that a box takes, and each means what it means everywhere, so `1w` is 168 hours and `P1D` is a step of the calendar. It needs no spaces, and one with spaces is in quotes: `>"startOfDay() - 1w"`. A date point with no `startOf`, as `day()` or `week()`, is a mistake, said at the box with its new spelling. Anything else of the language, as `floor(now(), 1h)` or `datetime('2024-03-01T00:00Z') + 1d`, is a mistake too. So a box is tried in this order: the pattern of the column's Date Time format, the reader of the type, and a relative time. |
| Numbers | A number that is typed is read as a double when it is compared with a double, and otherwise as a decimal, so `0.1` finds either and `>2.5` works on whole numbers. |
| Numbers and times | A number is never a datetime or a duration, typed or in the column, so `5000` in a column of durations is not five seconds, and a datetime, a duration or a boolean is never a number in a column with a Number format. A day that is typed is 24 hours, so `>1d` is `>24h`. A period is never a duration, so the box of a column of durations doesn't read one: `>P1D` there is a mistake. |
| Durations | The box of a column of durations reads the short form and the time form of ISO 8601 only, with a sign before it if it has one, as `parseDuration()` does: `>1h30m`, `>PT1H30M`, `<-5m`. It never reads a clock, or text by the pattern of the column's Duration format, whatever the column shows, as a clock looks like a time of day and a pattern can leave out the smaller units. So on a column that shows `01:30:00`, `>1h30m` is typed. A fraction, as `1.5h`, and a unit in upper case, as `1H`, aren't read, and `1M` is not a minute. Each is a mistake, said at the box with what to type, whatever its match type and with none, so `=1.5h` and `1.5h` are never compared as text: `1h30m` for `1.5h`, `1h` for `1H`, and for `1M` either `1m`, or `30d` if a fixed length was meant, with a note that a period can't be typed in the box of a column of durations. |
| Periods | A column of periods has the General format, and its values are compared as periods. What is typed is all that `parsePeriod()` reads, so `=P12M` finds `P1Y`. A period has equals only: no match type, `=`, `==`, `!=` and `<>`. An order is a mistake, said at the box, as a period has no order. A period is never equal to a duration. |
| Dates | A column of dates is compared by day, with no zone. What is typed is a date, by the format's pattern or as `2024-07-01`, or a relative time that gives a date, as `>today()-P1W`. Text with a time is refused, as a column of days takes a date and not a datetime: it is a mistake, said at the box with the date to type. A date is its own span, so equals is that day. |
| Time zone | Text with no offset that is typed, a day included, is read in the zone that the column is shown in: that of its Date Time format, where the format has one, and otherwise the context zone. So what is typed is read as the column shows it. There is no zone of a table. Text with an offset, or with a zone in brackets, is its instant. Text in the column that is read as a datetime is read in the same zone. This is so for the box and for conditional formatting rules, and for each value of a list. In a rule or a report the context zone is the rule's or the report's own, and never that of a user. A relative time is in the context zone, as a constant expression is everywhere, unless a zone is written in it: `>startOfDay('Europe/Paris')`. |
| Precision | Datetimes and durations are compared to the nanosecond, other than a datetime that is typed with equals. |
| A datetime typed with equals | With no match type, or after `=`, `==`, `!=` or `<>`, text of a datetime that is typed covers the span that was typed, down to the smallest part that it gives: `2024-07-01` is that whole day, in the time zone above, from the start of the day up to the start of the next, `2024-07-01T09:30` is that minute, `2024-07-01T09:30:15` that second, and one typed to the nanosecond that instant. So `"01/07/2024 09:30"` on a column shown by `'{day}/{month}/{year} {hour}:{minute}'` finds every row that shows it, and not only those on the minute. `!=` and `<>` find what is outside the span. An order is with the whole span: `>2024-07-01` is after the end of the day and `<=2024-07-01` up to its end, `>=2024-07-01` is from its start and `<2024-07-01` before it. A relative time is the instant that it gives, and has no span, so `=startOfDay()` is the first instant of today. A number and a duration are equal only to the value typed. StroomQL's `=` stays exact, so `Time = '2024-07-01'` there is the first instant of the day, with a hint: see [a date compared with a datetime](#a-date-compared-with-a-datetime). |
| With no match type | Text contains what is typed, and so does a value that the format can't read, as `N/A` in a column of numbers. Anything else is equal to it, so `5` finds 5 and not 15, and `5s` finds five seconds however it is shown. `*` and `?` are wildcards: text with one is still found anywhere in the value, and anything else with one is matched as `=` matches it. |
| Equals | `=` and `==` compare values as the format reads them, so `==60m` finds `1h`. Case matters to `==` only for text. |
| What can't be read | If what is typed can't be read by the format, or a value can't, `=` and `!=` compare the text, so `N/A` finds `N/A`. The exception is the box of a column of durations, where a duration that is written in a way that isn't read, as `=1.5h`, `=1H` or `=1M`, is a mistake with its hint, as Durations says, above. `>` and the like with what can't be read are a mistake: `'abc' can't be read as the format of the column, Number, so can't be put in order with its values`. A value that can't be read is not found by an order. |
| Order of text | `>` on a column of text is in the order of text, ignoring case, so the rows it finds needn't be together when the column is sorted. Give the column a Number format, or cast it, to compare numbers. Where what is typed reads as a number, a datetime or a duration, and the column has a General format, [the note under the box](#the-note-under-a-box) says that it was compared as text, and offers the format. |
| Wildcards | `*` and `?` in a term with no match type, and in the value of `=`, `==`, `!=` and `<>`, are matched against the text of the value. |
| The other match types | Look at the text of the value. |
| Not equal | `!=`, `<>`, and `!` before anything, show rows with no value too, as `is distinct from` does. |
| No value | `=` alone, or `==` alone, finds a row whose value is null or blank text, and `!=` alone finds the rest. A value that the format can't read, as `N/A` in a column of numbers, is a value here, as the cell shows it. |
| Lists | A term is worked out for each value of the list, by the column's format. The row passes if any value does, and `!=` only if none is equal. A list has no value if none of its values has, as an empty list. See Lists and JSON. |
| XML and errors | Compared as the text that the column shows, whatever its format, in equals and in order alike. |
| JSON | Read by the column's format, as any other value is. With a General format it is its text. |
| Blank | No filter |

The text of a value is what is shown in the column, with its format. A value that the format can't read, as text
in a column of numbers, is shown as it is, so is its own text.

A mistake in one column's box is said at that box. The other columns' boxes are still read, and the table shows no
rows until it is put right. While the box is only [unfinished](#a-filter-that-is-unfinished), the table keeps the
rows of the last good filter.

A box that is saved with its dashboard or query is read by these rules when it is opened, so a `*` or `?` in a
saved term with no match type is a wildcard, whatever it was when it was saved. A value of a date, a datetime or a
duration that was saved in a box before these rules is rewritten, or listed, when Stroom is upgraded. One that old
Stroom read as a term is rewritten as a saved constant of a `filter` is, so `>day()-1w` becomes
`>startOfDay('UTC')-1w`. One that it matched as text against a column of datetimes or durations is always listed: as
a warning where the box now reads it, and as an error where it doesn't. Saved text with no offset on a column whose
format names a zone was read in the user's zone, and not the format's, so is listed as a warning. See
[Checker and upgrade](#checker-and-upgrade).

#### Ticks

The ticks list the values that the column has, as the text that it shows, so values that are shown alike, as `1` and
`1.0` with one decimal place, are one tick. No value is a tick of its own, after the others.

- A row is shown if its value is ticked, compared exactly as text. So unticking `bob` doesn't hide `Bob`.
- A tick also matches a value whose text with no format is the same, so ticks saved before these rules still work. New
  ticks are saved as the text shown.
- **The shown text of a time has changed**, so a tick of one that was saved before these rules would match nothing. A
  duration in its default form was `1.5h` and is `1h30m`, and a datetime with no format was fixed text in UTC,
  `2024-03-01T10:00:00.000Z`, and is the default form in the context zone, with its offset. When Stroom is upgraded,
  a saved tick of a column whose shown text changes is rewritten to the new shown text of the value that the old
  text reads, and is always listed as a warning. See [Checker and upgrade](#checker-and-upgrade).
- A datetime that is shown in the context zone has the text of that zone, so its ticks are of that text. A column
  whose Date Time format names a zone shows the same text to everyone.
- In a column of lists each value of the lists is a tick, a row is shown if any of its values is ticked, and an
  empty or null list is the tick of no value.
- A tick is coloured only by a conditional formatting rule that its own value matches, and not by one that another
  value of its list matches.
- The list of ticks has a [quick filter](#quick-filters) of its own, over the text of each tick, whose mistake is
  said at its own box. Its order is of text, so `>2024-01-01` over a column of colours is not a mistake. The tick of
  no value is left out when anything is typed in it.

#### Include and exclude

Lines of regular expressions, and dictionaries, in a column's settings. A value is kept if an include line has a
match anywhere in it, or there are none, and no exclude line does. Case matters. A dictionary's lines are whole
values, with `*` as a wildcard. Blank lines, of a dictionary and of the settings, are not values.

- They act on values as they are found, before grouping, so they change totals and need the search to run again.
- They look at the text of a value with no format, and no value is empty text.
- In StroomQL they are a `where` with `matches regex`, or a `filter` for a column of `eval`, and the help says so.
- On a column that totals, such as `count()`, which has no value before grouping, they are ignored, and the search
  warns of it and points to the box, or to `having`, as Kusto and Splunk filter after `summarize` and `stats`. The
  settings still offer them, as the browser can't tell which columns total.

#### Parameters in the box

A dashboard's `${param}` in the box of a column filter, or in a line of include or exclude, is replaced in the text
before it is read, as these are not StroomQL and what is typed has no type of its own. So a value that starts with `>`
or `!` is read as a match type. In the box, a value with a space is put in quotes, so that it is one value, as ground
rule 10 names, and, as quoted text has no match type, it is then found as text whatever it starts with. In a line of
include or exclude it is put in as it is, as quotes there would be part of the regular expression.

A term of the box, or a line of include or exclude, whose value is only parameters, all of them absent, is left out,
as a condition is everywhere. So a box of only `${x}` is blank, and is no filter, and `>${x}` is left out, and is not
the mistake `>`. An absent parameter beside other text puts nothing in. A quick filter has no parameters.

A parameter in a column's expression is not as these are: see Types and literals.

### Conditional formatting rules

A conditional formatting rule is a condition made of terms, as an expression tree is, but it is on a column and not
a field, and colours what a person sees. So it is the exception among such conditions: its terms match as a column
filter does, and not as StroomQL. See Comparisons and nulls for expression trees, and the Formats table of Display
and formatting for how a column's format reads a value for a rule.

- **As a column filter.** A term compares the values of its column as the column's format reads them, and reads its
  own value as the box of the column does: constant text by the type of the column, a date or a datetime by the
  format's pattern first, a duration in the short form or the ISO form only, and for a date or a datetime a constant
  expression. `=` and `!=` with a datetime cover the span that was typed, as [the box](#column-filters) does, so
  `= 2024-07-01` is that day, and an order is with the whole span, as there, so `> 2024-07-01` is after the end of
  the day. Each value of `in` covers its span, and `between` runs from the start of the span of its first value to
  the end of the span of its second, so `between 2024-07-01 and 2024-07-02` is both days. A constant expression is
  the instant that it gives. A period has `=` and `!=` only, and a column of dates refuses text with a time. Case is
  ignored unless the condition says, `*` and `?` are wildcards of `=`, with `\*` and `\?` the characters, and `\`
  escaping only those two and being otherwise itself, `!=` finds a row with no value, `=` compares what can't be
  read with the text that the column shows, an order with a value that the format can't read is refused, and a list
  passes where any of its values does. A column with a General format compares each value as its own type.
- **Typed and untyped terms match alike**, as the value of either is what a person typed.
- **One value.** The values of `in` and `between` are kept apart, so can hold commas and spaces. The value of any
  other condition is one value, commas and all, so `= Smith, John` compares the whole text. `in` ignores case, as
  `=` does. `between` needs two values, and one value of a list must be in the range. A datetime among them
  covers the span that was typed, as above.
- **Is null and is not null** test for no value, which is a null. A value that the column's format can't read, as
  `N/A` in a column of numbers, is a value, as the cell shows it and as it is to the box of the column, so `is null`
  is not true of it. A list has no value if none of its values has.
- **What a column filter hasn't.** A term of `in dictionary`, `has` or the starts of words, and a condition item,
  have no match type of a column filter, so are worked out as StroomQL works them out.
- **A datetime** can be a [constant expression](#constant-expressions), such as `startOfDay() - 1w`, which is in the
  context zone unless a zone is written in it. Text with no offset is read in the zone that the column is shown in,
  which is that of its Date Time format, or else the context zone, as in [the box](#column-filters).
- **A value that was saved before these rules** is rewritten, or listed, when Stroom is upgraded, as a saved box is:
  `day() - 1w` becomes `startOfDay('UTC') - 1w`. See [Checker and upgrade](#checker-and-upgrade).
- **A parameter** in a term's value is written into it as text, which the column's format reads. A term whose
  value is only absent parameters is left out, as Comparisons and nulls says of every condition. A rule whose
  conditions are all left out does not then match every row: it is a rule that can't be worked out, so matches
  nothing and is reported, as below.
- **A term with no value** is refused, and can't be saved.
- **A rule that can't be worked out**, as one of a column that the table hasn't, or one that is saved with no value,
  matches nothing and is reported, and the table is still shown. The exception is a rule that hides rows, which
  fails the table, so that a scheduled rule doesn't alert on rows that it would have hidden.
- **A rule that hides rows** chooses the rows that are left as a `having` would, but by the rules of a column
  filter, so case is ignored and `!=` keeps a row with no value. Its meaning is as said here, and its editor points
  to `having` as the exact form, by the rules of StroomQL, for a query whose rows an analytic rule or a report
  acts on. In a rule or a report its text with no offset is read in the zone of the column's format, or else in the
  context zone of the rule or report, which is its own zone or UTC, and never that of a user.
- **The editor** of a rule offers the conditions that fit the column's format, and takes as a value what the box of
  the column's filter reads: `1.5` for a Number column and `1h30m` for a Duration column, and not only a whole
  number. It offers a column of periods equals and not equals only.
- **The editor shows which rules apply.** Under its conditions it says that they match as the column's filter does:
  case is ignored, `*` and `?` are wildcards of `=`, and `!=` includes a row with no value. It marks each condition
  that is worked out as StroomQL instead, as `in dictionary` and `has` are, so that a person can tell the two sets
  of rules apart in one rule.

## Lists and JSON

A list is values in order, and JSON is a parsed document. Neither is text, so neither is split, joined or searched
as text: text is split into a list by `split()`, and a list is joined into text by `joinList()`.
How each is shown is in [Display and formatting](#display-and-formatting), how each is sorted, grouped and
stored is in [Sorts, grouping and joins](#sorts-grouping-and-joins), and what each source does with a field of many
values or of JSON is in [Data sources](#data-sources).

### Lists

- **A list is written in square brackets**: `['a', 'b']`. Its values are expressions of [one type](#one-type), with
  the widening of arithmetic, as the branches of `if()` are: `[1, 2.5]` is a list of doubles. Null can be one of
  them: `[1, null, 3]`. `['a', 1]` and `[1h, P1M]` are refused. A list of constants is a constant. A value of a row
  that isn't of the type of the others is an error for the row.
- **A date beside a datetime in one list is refused**, as `[Day, Time]` is, with the hint `startOfDay(Day)`, so that
  the instant that is chosen from the day is seen. A date widens to a datetime in a comparison only: see
  [a date compared with a datetime](#a-date-compared-with-a-datetime). Days and weeks are durations, so
  `[90m, 1d, 1w]` is a list of durations, and `[P1M, P1Y]` is a list of periods.
- **The type of a list's values** is that of its values that aren't null: one kind, or `any` where they are of more
  than one kind or there are none. So two lists of the same values are the same list however they were made. A
  `byte`, `short` or `integer` in a list is a long and a `float` is a double.
- `[]` and `[null]` are lists of whatever type is wanted where they are used, and of `any` if none is, as a column
  of only `null` is.
- **A list holds nulls but no errors.** A value that is an error makes the error in place of the list:
  `[X, 1]` is the error of `X`.
- **The values of a list can be lists**: `[[1, 2], [3]][0][1]` is 2.
- **`+` joins two lists** into one of one type, widening as a written list does: `['a'] + ['b', 'c']` is
  `['a', 'b', 'c']`, and `[1] + [2.5]` is a list of doubles. `[1] + ['a']` is refused, and so is a list of dates
  joined to one of datetimes. `+` joins a list only to a
  list, so `['a'] + 'b'` is refused, with `x + [y]` suggested, and is an error for the row where the type is known
  only then. A list joined to null is null. No other arithmetic takes a list.
- **`typeOf()` of a list is `list`**, whatever its values are.

### JSON

- **JSON comes from `parseJson(text)` and from a field of JSON.** There is no literal for it. A field of JSON is
  one that its source declares as JSON, as Elasticsearch's `object` and `flattened` fields are. Text that an
  extraction pipeline gives for a field of JSON is read as JSON, and is an error for that cell if it isn't JSON.
- **JSON is held as it was read**, with no spaces between its parts, its names in their order and its numbers as
  they were written, so `1.10` stays `1.10`.
- **A name that is twice in an object is kept twice**, as it was read, and a pick or a path gives the last of them.
- **JSON's null is null.** `parseJson('null')` is null, and so is a pick of a name whose value is JSON's null.
- **JSON is not a list, a number or text.** `isList()` of JSON that is an array is false, and JSON can't be added,
  sorted as a number or put after `in` in place of a list. It is cast, as
  [below](#casts-and-tests-of-type), or compared as the value that it holds.
- **JSON is compared with a value of a known type as the value that it holds.** Where the other side is text, a
  boolean, a number or an IP address, JSON that is text, a number or a boolean is cast to that type, as
  [below](#casts-and-tests-of-type), and then compared as that type is: `doc['user'] = 'bob'`, `doc['bytes'] > 100`
  and `doc['user'] in ('bob', 'alice')`. So JSON that is the text `"1234"` is greater than 100. This is so for `=`,
  `!=`, `<` and the like, `between` and the values of `in`.
- **JSON that is compared with a date, a datetime, a duration or a period is read, and not cast**, as nothing is cast
  to one of those. JSON that is text is read as the `parse…()` of that type reads text with no pattern, so
  `doc['ts'] > now() - 1h` compares as `parseDatetime(toString(doc['ts'])) > now() - 1h` does, and
  `doc['took'] > 1h30m` as `parseDuration()` of its text does. Text with no offset is read in the context zone, as
  `parseDatetime()` reads it. Text that can't be read is an error for the row, with the text and the form that was
  expected, and is never null, as the comparison named the form. JSON that is a number or a boolean is an error for
  the row there too, as a number is never a datetime or a duration: a JSON number of milliseconds is compared as a
  number, `sinceEpoch(Time) / 1ms > doc['ms']`. Blank text is null.
- **A text operator reads JSON as the text that it holds.** JSON that is text is its text, without its quotes, so
  `doc['msg'] contains 'x'` and `doc['user'] like 'b%'` need no cast. JSON that is a number or a boolean is its
  text as it was written, as `toString()` gives it. JSON that is an object or an array is null to a text
  operator, as it is in a comparison. This is so for `=~`, `in~`, `like`, `matches regex`, `contains`,
  `starts with`, `ends with` and `has`.
- **JSON that is a number is compared with a number as the number that was written.** It is the one exception to
  the cast: it isn't cut to the type of the other side first, so `doc['n'] = 5` is false for `5.7`, though
  `toLong(doc['n'])` is 5.
- **JSON that is an object or an array is null in a comparison**, and so is JSON that can't be cast to the type of
  the other side, as `doc['user'] > 5` where the user is `"bob"`. The cast is counted with the casts of text that
  gave null: see [Types and literals](#types-and-literals). Against one of the four types of time, text that can't
  be read is an error instead, as above.
- **JSON against JSON is refused**, for `=`, `<` and the like, as for XML, with advice to cast one side to the type
  that it holds: `toString(a['user']) = toString(b['user'])`. Whether `1.10` equals `1.1`, or two objects with
  their names in another order are equal, has no one answer. JSON as the key of a join is refused where its type is
  known: see
  [Sorts, grouping and joins](#sorts-grouping-and-joins).
- **JSON against a list is refused**, as `doc['user'] = Tags` and `doc['user'] in Tags` are, with advice to cast
  the JSON to the type of the list's values: `toString(doc['user']) = Tags`. A list of JSON against one value that
  isn't JSON is compared as any list is: see [Comparing lists](#comparing-lists).
- **JSON against a value whose type isn't known until the query runs is compared by value when it runs.** Nothing
  is refused when compiled. For each row the JSON is compared as the value that it holds, by the type that the
  other value turns out to have, as it is with a value of a known type: `doc['n'] = SomeAny` is true where both
  are 5. Where the other value turns out to be JSON or XML, it is an error for the row, as JSON against JSON is
  refused.
- **A field of JSON can be in a `where`**, as a condition item that Stroom checks for each row:
  `where user['name'] = 'bob'`. No index searches it, so the source doesn't narrow by it, and reads every row that
  the rest of the `where` leaves. See [Data sources](#data-sources).

### Picks

`x[i]` picks one value from a list or from JSON.

| From | By | Gives |
| --- | --- | --- |
| A list | A whole number, from 0, or from -1 for the last | The value, of the type of the list's values |
| JSON that is an array | A whole number, as for a list | JSON |
| JSON that is an object | A name in quotes: `doc['user']['name']` | JSON |

- **Null, and not an error**, is given by a number past either end, a name that isn't there, a pick from JSON of the
  wrong shape, as a name from an array or a number from an object, a pick of JSON's null, and a pick from null.
  `['a', 'b'][2]`, `['a', 'b'][-3]`, `doc['missing']['name']` and `doc['groups']['a']` are null.
- **Refused**: a pick from anything but a list or JSON, as `'abc'[0]`; a pick from a list by a name, `Groups['a']`;
  and a pick by anything but a whole number or text, as `x[0.5]` or `x[true]`. Where the type isn't known until the
  query runs, each is an error for the row.
- A pick from a written list that has a value of a row in it is of `any`, as that value can widen the list:
  `[1, X][0]` is a double where `X` is one.
- A pick from JSON is JSON, which is compared, and read by a text operator, as the value that it holds, and is cast
  for any other use: `doc['user']['name'] = 'bob'`, `doc['user']['name'] starts with 'b'`,
  `upperCase(toString(doc['user']['name']))`.
- **Lists count from 0**, as lengths and positions of text do.
- **A dot never picks.** A dot is only ever in a name: of a joined source's field, `logon.UserId`, or of a field
  whose name has dots, as Elasticsearch's nested fields do, `source.geo.city`. Where `doc.user.name` names no field
  and `doc` is JSON, the refusal gives the corrected text, `doc['user']['name']`, and names `jsonValue()`.
- `jsonValue(doc, '$.user.name')` picks by a path and gives text, and `jsonQuery()` picks by a path and gives JSON,
  as [below](#list-and-json-functions).

### `in` and lists

- **`x in (a, b)` is `=` with each value in the brackets**, joined by `or`, so a value that matches wins over an
  error among the others. Each value is an expression with its own type, so the
  values aren't made one type first and each compares exactly: `1 in (1.0, 2.5)` is true. A value of another kind
  than `x` is refused, other than a constant that is read as the type of `x`, as quoted text is beside an IP
  address, and as constant text is beside a named field of a date, a datetime, a duration or a period:
  `Time in ('2024-07-01T09:30Z', '2024-07-02T09:30Z')`. See [Comparisons and nulls](#comparing-across-kinds).
- **`in (…)` widens a date, and one list doesn't hold a date beside a datetime.** Each value in the brackets is
  compared on its own, and `in` is a comparison, so `Time in (date('2024-03-01'), datetime('2024-03-02T09:00Z'))`
  is allowed: its date is the start of its day in the context zone, with the hint that `=` gets for a date against a
  datetime, as it is true for one instant only. The values of a list are of one type, so `Time in [Day, Time2]` is
  refused, as `[Day, Time2]` is, with the hint `startOfDay(Day)`. A list of dates after `in` is compared as `=`
  compares, so each of its dates is widened: `Time in Days`. See
  [a date compared with a datetime](#a-date-compared-with-a-datetime).
- **The values are kept apart**, in a query and in a term of an expression tree or rule alike, as are the two ends
  of `between`: see [Comparisons and nulls](#comparisons-and-nulls).
- **`x in Groups` and `x in ['a', 'b']`, with no brackets, look in a list**, as `=` compares: true if `x` equals a value
  of it. `x in []` is false. `x in Groups` is null if `Groups` is null. A value of another kind than `x` in a list of
  `any` is not equal, and isn't an error, which is a named exception to ground rule 2. Where the list's values are known
  to be of another kind than `x`, it is refused: `1 in ['a']`. A list of JSON is not of another kind: each of its
  values is compared with `x` as JSON is, so `'a' in toList(doc['groups'])` is true if the array holds the text
  `a`.
- **What is after `in` with no brackets must be a list.** `1 in 2` is refused, and a value of a row that isn't a
  list is an error for the row. JSON that is an array is not a list: cast it with `toList()`.
- **A list among the values in brackets gives its values**, so `x in (Groups)` is `x in Groups`, and
  `x in (Groups, 'root')` is true if `x` is `root` or a value of `Groups`. It is a named exception to `in (…)`
  being `=` with each value, by which it would be `x = Groups`. Only the list itself is opened, and not lists within
  it: the values of a list of lists are lists. A list in brackets that is null gives one null.
- **Where `x` is a list, `x in (…)` is true when any value of `x` matches**, as each `=` is then
  [a list compared with one value](#comparing-lists): `Tags in (Groups)` is true if any tag is a value of `Groups`,
  and `['a'] in (['a'], ['b'])` is true. A list is opened whatever `x` is, so the reading doesn't wait for the type
  of `x`. Whole lists are compared by `=`, or with a list of lists: `x in ([['a'], ['b', 'c']])`.
- **A null among the values of a list is left out**, by `in`, `not in`, `hasValue()` and `in (Groups)` as by `=`
  and `!=`: `'c' in ['a', null]` is false and `'c' not in ['a', null]` is true. So a cast that failed within a
  list, as in `toList(['1', 'x'], 'long')`, doesn't change what `not in` finds. Text that can't be read as a date, a
  datetime, a duration or a period is an error and not a null, so `toList(['1h', 'x'], 'duration')` is that error,
  in place of the list. A value that is written among the
  values in brackets and turns out to be null is still SQL's, so `'c' in ('a', y)` is null where `y` is null, and
  a written `null` there is refused. `x in Groups` is null if `x` is null, and a
  written `null` before `in` is refused. See [Comparisons and nulls](#comparisons-and-nulls).
- `in~` ignores the case of text, and `not in` and `!in` are the opposite, for a list as for brackets.
- `hasValue(Groups, 'admin')` is `'admin' in Groups`.
- **JSON among the values in brackets** is compared with `x` as JSON is compared with any value. JSON that is an
  array is not opened, as it is not a list.
- **In a term of a dashboard's expression tree**, each bare `${x}` among the values of `in` is replaced on its own,
  so the other values keep their text and their types, and `${x}` in quotes is text. A parameter that holds several
  values separated by commas gives each of them. This is the one place where a value is split with no `split()`,
  as a parameter may hold a list on purpose. `param('x')` in StroomQL is always one value:
  `in (param('a'), param('b'))`. A parameter that holds several values is made a list by `split()`:
  `UserId in split(param('users'), ',')`.
- `in dictionary` is in [Comparisons and nulls](#comparisons-and-nulls), and `in (from …)` in
  [Sorts, grouping and joins](#sorts-grouping-and-joins).

### Comparing lists

| | `=` | `!=` | `<` and the like |
| --- | --- | --- | --- |
| Two lists | The same values in the same order, with nulls in the same places | Not that | Refused: a list has no order |
| A list and one value of the kind of its values | Any value of the list is equal | No value of the list is equal | True if it is true of any value |
| A list of JSON and one value that isn't JSON, XML or a list | Any value of the list, compared as JSON is, is equal | No value of the list is equal | True if it is true of any value |
| A list and a value of another kind | Refused | Refused | Refused |

- **Two lists are compared exactly.** They are of one kind if their values are, and compare value by value as `=`
  does, other than that nulls in the same places are the same, so that lists compare as they group:
  `['a', null] = ['a', null]` is true and `['a', null] = [null, 'a']` is false. Values of two kinds in lists of
  `any` are never equal. JSON or XML in a list is equal where its text is the same, though neither has an `=` of
  its own.
- **A list compared with one value means any value**, in `where`, `eval`, `filter`, `having` and `select`, in the
  terms of expression trees and rules, and in column filters and conditional formatting rules alike:
  `Tags = 'beta'` is true if any of the tags is `beta`. It is what an index finds for a field of many values. The
  one value can be on either side: `'beta' = Tags` is the same.
- **A list of JSON compared with one value means any value too.** Each value of the list is compared with the one
  value as [JSON is compared](#json), as the value that it holds, so `toList(doc['groups']) = 'a'` and
  `'a' in toList(doc['groups'])` are true if any value of the array is the text `a`. A value of the list that is
  an object or an array, or that can't be cast to the type of the one value, is left out, as a null is. Where the
  one value is a date, a datetime, a duration or a period, a value of the list that can't be read as it is an error,
  as [JSON compared with one](#json) is.
- **`!=` means none**, as SQL's `not in` does and as every index reads it: `Tags != 'a'` leaves out a row whose
  tags are `a` and `b`. `not` before a condition that is true of any value is the same: it is true only if the
  condition is true of no value.
- **Every other condition reads the same way, in every clause**: an order, `between`, where one value must be in
  the range, and the text operators are each true if they are true of any value, so `Bytes > 100` finds a row that
  has one value over 100, in a `filter` and an `eval` as in a `where`. `Tags in ('a', 'b')` and the tests of
  `case(Tags, 'a', …)` are `=` with each value, so follow.
- **`is distinct from` is the exception.** It compares the whole value, and never means any, so a list against one
  value is refused, as two kinds are: `Tags is distinct from 'a'`. The term editor's *not equal (or no value)* on
  a field of many values is `!=` or `is null` in its place.
- **So two conditions on one list can be true of different values.** `A > 5 and A < 3` is true of `[1, 9]`, and
  `Tags = 'a' and Tags = 'b'` is true of `['a', 'b']`. `A between 3 and 5` is not `A >= 3 and A <= 5`, as one value
  must be in the range. `not (Bytes > 100)` is true if no value is over 100, and `Bytes <= 100` is true if some
  value is 100 or less. `not (Tags != 'a')` is true if some value is `a`, as `Tags = 'a'` is.
- **Nulls among the values of the list are left out**: `['a', null] = 'c'` is false and `['a', null] != 'c'` is
  true. A source can't hold a null among the values of a field, and no index finds one. `in`, `not in` and
  `hasValue()` leave them out in the same way, [above](#in-and-lists): see Nulls, in
  [Comparisons and nulls](#nulls).
- A comparison with a list that is null is null.
- So `Tags = 'beta'`, `'beta' in Tags` and `hasValue(Tags, 'beta')` find the same rows, and `Tags = ['beta']` finds
  only a row whose one tag is `beta`.
- **A column filter and a conditional formatting rule** work out each condition for one value, read by the column's
  format, and a list with no values, or only nulls, has no value there. Their ticks have each value of a list. See
  [Quick and column filters](#quick-and-column-filters).

### Casts and tests of type

| From | To | |
| --- | --- | --- |
| A list | The type of its values | Its value if it has one value, and null if it has more or none. A list of `any` is always null. |
| A list | Text | As it is shown. A list of dates, datetimes, durations or periods is refused, as `toString()` of one of its values is: see below. |
| A list | Any other type | Refused, with `x[0]` suggested: `toLong(Names)` for a list of text. `toInteger()` and `toFloat()` refuse a list in the same way. |
| JSON that is a boolean | Any type that has a cast, but text and list | As a boolean is cast, so JSON `true` is the long 1 |
| JSON that is a number | Any type that has a cast, but text and list | Read as a decimal would be, and then cast as a number is: `toLong(parseJson('5.7'))` is 5, and JSON `0` is false |
| JSON that is text | Any type that has a cast, but text and list | As that text is cast: `toLong(parseJson('"1234"'))` is 1234, and `toIp(doc['addr'])` reads the text |
| JSON that is an object or an array | Any type that has a cast, but text and list | Null |
| JSON | A date, a datetime, a duration or a period | There is no cast: see [No casts of times](#no-casts-of-times). Its text is read by a `parse…()`: `parseDatetime(toString(doc['ts']))`, `parseDuration(jsonValue(doc, '$.took'))`. |
| JSON | Text | Its text. JSON that is text is without its quotes. |
| A list | List | The same list |
| JSON that is an array | List | A list of JSON. Other JSON is null. |
| Anything else | List | A list of that one value: `toList(5)` is `[5]` and `toList('a')` is `['a']` |
| Null | List | Null |

- **`toList(x, 'string')` names the type of the values**, and casts each as the cast to that type does. The type is
  a constant in quotes, one of `string`, `boolean`, `long`, `double`, `decimal`, `date`, `datetime`, `duration`,
  `period`, `ip` and `json`, and any other is refused. A value that can't be cast is null in the list:
  `toList(['1', 'x'], 'long')` is `[1, null]`. A type that the values can never be cast to is refused, as
  `toList([1h], 'long')`. `toList(5, 'string')` is `['5']`.
- **`toList(x, 'date')`, `'datetime'`, `'duration'` and `'period'` read, and don't cast**, as there is no cast to one
  of those. Each item of text, and each item of JSON that is text, is read as the `parse…()` of that type reads text
  with no pattern, with text that has no offset in the context zone. An item that can't be read is an error, and is
  not null, and a list holds no errors, so the result is that error in place of the list:
  `toList(parseJson('["2024-07-01", "x"]'), 'date')` is the error of `x`, and
  `toList(split('1h,90m', ','), 'duration')` is `[1h, 1h30m]`. An item that is already of the type is kept, a blank
  or null item is null, and an item of another type, as a number, is refused where its type is known and is an
  error where it isn't. A date is not made a datetime here, nor a datetime a date: `toList(Days, 'datetime')` is
  refused, with the hint `startOfDay()`.
- **JSON that is text, a number or a boolean casts as the value that it holds, for every type that has a cast.** It
  is one rule, for a cast, for a comparison, other than of a number with a number, as [above](#json), and for each
  value in `toList()`: `toList(parseJson('["1", 2]'), 'long')` is `[1, 2]`. Text in JSON that can't be cast gives
  what a cast of that text gives, and is counted with the casts of text that gave null: see
  [Types and literals](#types-and-literals). The four types of time have no cast, and are read: see above.
- **JSON that is a boolean or a number, cast to a type that such a value can't be cast to, is null**, as
  `toIp(parseJson('true'))` is. It isn't refused, as what the JSON holds isn't known when the query is
  compiled, and it is counted with the casts of text that gave null.
- **A list of dates, datetimes, durations or periods is not made text**, by `toString()`, by `+` with text, by
  `concat()` or by `joinList()`, as none of its values is: each is refused, with the hint `formatDate(x)`,
  `formatDatetime(x)`, `formatDuration(x)` or `formatPeriod(x)` for one value, as the text of a time depends on a
  pattern, and for a datetime on a zone. Where the type of the list isn't known until the query runs, it is an error
  for the row. A list of times is shown by its column's format, which applies to each value, and `expand` gives a
  row for each value, which a `format…()` then takes.
- **A cast of a list of more than one value that gives null is reported.** Each search reports how many there
  were, as it does for casts of text, and names `x[0]`, `expand` and the comparison with no cast, as
  `toLong(Sizes) > 5` leaves out a row of two sizes that `Sizes > 5` finds. A cast of a list with no values is
  null and isn't reported.
- `isList()` tests for the type, and is false for JSON that is an array.
- **`isJson()` tests JSON and text.** It is true for JSON, and for text that `parseJson()` would read, and false
  for any other text, for blank text and for any other type, so it guards a field that is JSON only in some
  events: `if(isJson(Message), parseJson(Message), null)`. It is null for null. `typeOf(x) = 'json'` tests for
  the type alone.
- The other casts and tests are in [Types and literals](#types-and-literals).

### List and JSON functions

| Function | Takes | Gives |
| --- | --- | --- |
| `length(x)` | A list, or JSON | The number of values of a list, nulls included, or of JSON that is an array. Null for other JSON. |
| `hasValue(list, x)` | A list and a value of the kind of its values | As `x in list`, and null where that is |
| `toList(x[, type])` | Anything | A list, as [above](#casts-and-tests-of-type) |
| `isList(x)`, `isJson(x)` | Anything | Boolean |
| `split(text, separator[, trim])` | Text, the text that separates its values, and whether each value is trimmed | A list of text |
| `joinList(list[, separator])` | A list, and the text to put between its values | Text |
| `makeList(x)` | A total: a value of each row of a group | A list of the values of the group |
| `makeSet(x)` | A total: a value of each row of a group | A list of the values of the group, each of them once |
| `parseJson(text)` | Text | JSON |
| `jsonValue(doc, path)` | JSON, or text that is read as JSON first, and a path | Text, or null if nothing is there |
| `jsonQuery(doc, path)` | As `jsonValue()` | JSON, or null if nothing is there |
| `jq(doc, expression[, delimiter])` | JSON, or text that is read as JSON first, and a jq expression | Text |

- **`parseJson()` reads the whole of its text as one JSON value.** Text with anything after the JSON, as `[1]]` or
  `{"a":1} junk`, isn't JSON. Text that isn't JSON is an error for the row, with the reason, as for the other
  `parse…()` functions, and written text that isn't JSON is refused. Blank text gives null, as it does from every
  other `parse…()`, as a field that is JSON in some events is blank in others. A null gives null. `isJson()` asks
  first whether text is JSON.
- **`parseJson()` reads only text**, as every `parse…()` does. JSON that is given to it is refused where its type
  is known, with advice to drop the call, and is an error for the row where it isn't.
- **`jsonValue()` gives text**, as SQL's `JSON_VALUE` does: the text of JSON that is text, without its quotes, and
  of a number or a boolean as it was written. JSON that is an object or an array gives null, and so does JSON's
  null. So `jsonValue(doc, '$.user.name') = 'bob'` compares text, and `toLong(jsonValue(doc, '$.bytes'))` casts
  it.
- **`jsonQuery()` gives the JSON** that the path finds, of any shape, as a pick does:
  `jsonQuery(doc, '$.groups')[0]`.
- **`jsonValue()` and `jsonQuery()` of text read it as `parseJson()` does**, so text that isn't JSON is an error
  for the row, and blank text and a null give null. Neither is a `parse…()`, so each takes JSON as well.
- **A path** starts with `$`, and then has steps of `.name`, `['name']` or `["name"]`, and `[0]`:
  `$.user.name`, `$.groups[1]`, `$["first name"]`. A number counts from 0, or from -1 for the last, as a pick
  does: `$.groups[-1]`. A name that is twice in an object gives the last. A path that isn't one, as `user.name`,
  `$.`, `$..a` or `$[]`, is refused. A step that finds nothing gives null, as a pick does.
- **`jq()` gives text**: the text of each value that its expression gives, joined, with the delimiter between them
  if one is given. It reads text as `parseJson()` does, and takes JSON as well. An expression that is a constant
  and isn't one that jq reads is refused. `jsonValue()` and `jsonQuery()` are for one value at a path, and `jq()`
  for what a path can't say.
- **`split()` makes a list of text** from text and the text that separates its values: `split('a,b', ',')` is
  `['a', 'b']`. The separator is plain text, and not a pattern, and can't be blank. Values are as they are
  between the separators, so `split('a, b', ',')` is `['a', ' b']` and `split('a,,b', ',')` is `['a', '', 'b']`.
  Text without the separator gives a list of that one value, blank text too, so `split('', ',')` is `['']`, and a
  null gives null. The values are cast, or read, by `toList()`: `toList(split('1,2', ','), 'long')` is `[1, 2]`.
- **`split()` is exact, and trims only where it is asked to.** `split('alice, bob', ',')` is `['alice', ' bob']`,
  so `UserId in split(param('users'), ',')` finds only `alice` where the box holds `alice, bob`. The spaces are
  taken off by the option of `split()` that trims each value, `split('alice, bob', ',', true)`, or by `trim()`
  of the list, which trims each of its values: `trim(split('alice, bob', ','))`. Each gives `['alice', 'bob']`.
  A separator that has the space, `split(x, ', ')`, does the same where every value is typed so.
- **`split()` of an absent parameter leaves its condition out.** A condition that chooses rows, and whose list is
  `split()` of only parameters, all of them absent, is left out and is reported, as a condition of a lone absent
  parameter is: `UserId in split(param('users'), ',')` chooses every user when `users` isn't given. See
  [Comparisons and nulls](#absent-parameters).
- **`joinList()` makes text of a list**, each value as `toString()` gives it, with the separator between them, or
  nothing if none is given: `joinList(['a', 'b'], ', ')` is `a, b`. Text in it has no quotes, and a null among the
  values is left out. A list with no values gives blank text, and a null gives null. It gives the text that a
  field of many values had before it was a list. A list of dates, datetimes, durations or periods is refused, as
  `toString()` refuses each of them, with the `format…()` of the type as its hint:
  see [above](#casts-and-tests-of-type).
- **`makeList()` is a total that gives a list** of the values of a group, in the order that they were read, with
  repeats, and with nulls left out, as the other totals leave them out. Its values are of one type, as those of
  any list are. A group with no values gives null. It is the opposite of `expand`.
- **`makeSet()` is a total that gives a list of distinct values**: each value of a group once, in the order that it
  was first read, with nulls left out. Values are the same where grouping would put them in one group, so `P1Y` and
  `P12M` are one value, and `1d` and `24h`. It takes what `makeList()` takes, and a group with no values gives null.
  "Every user seen for each host" is `makeSet(UserId)` grouped by the host.
- **`makeList()` and `makeSet()` have a limit of values.** Each keeps at most a stated number of values for a
  group, which the configuration of search sets and the help of each function gives. Values past the limit are
  left out, and the search warns that the limit was reached, once for each total, with the number of groups that
  reached it. It is never silent.
- A function that takes a list or JSON is refused for any other type, and is an error for the row where the type
  isn't known until the query runs: `length('abc')`. The refusal of `length()` of text names `stringLength()`.
- The totals don't take a list or JSON: see [Functions and operators](#functions-and-operators).
- Not covered: the other functions of lists that other tools have, as a part of a list, its sort, its values with
  no repeats, a total of one row's values, and the names of an object.

### `expand`

`expand` gives a row for each value of a list.

- **`expand Groups`** names a field or the name of an `eval`. **`expand g = <expression>`** names an expression, as
  `eval` does: `expand g = parseJson(Doc)['groups']`.
- **It is written among the evals**, after `where` and before `filter`. Clauses after it read the name as the one
  value of the row, and evals before it read the whole list. A later `expand` can read the one value of an earlier
  one.
- **A list that is empty or null gives one row, with null**, so that no event leaves the counts.
  `filter Groups is not null` leaves those rows out.
- **A value that isn't a list is as a list of one**, and gives one row of itself: so does JSON that is an object,
  and so does an error, whose row has the error.
- **JSON that is an array gives a row for each of its values**, as JSON.
- **`expand Groups with index i`** also names the position of the value, from 0. It is null only where the list was
  empty or null, and is 0 for a value that isn't a list.
- **Two `expand` clauses give every pair** of their values.
- **An event gives at most `maxExpandedRowsPerEvent` rows**, 1,000 by default, in searches and in scheduled and
  table builder rules alike, a setting of each. Every `expand` clause counts towards it, and so does each copy of a
  row that a `window` makes, so an event gives at most that many rows divided by the copies of each, and never
  fewer than one. An event that has more gives its first rows, and the search warns once that rows were left out.
  The copies that a `window` makes of one row have a cap of their own, which a query is refused for passing when it
  is compiled: see [Windows](#windows).
- **Refused**: an aggregate or a function of the window in `expand`, as the rows are made before they are grouped
  or put into windows; and a streaming rule with `expand`, as one with `window` is, as it judges each event alone.
- `expand` is a keyword, so a field or name `expand` is written `${expand}`. See [Grammars](#grammars).

### Fields of many values

- **A field gives a list only where its settings say that it has many values.** Which sources have the setting,
  what a field without it gives, and which types decide are in [Data sources](#fields-with-many-values).
- **A condition on a field of many values is a list compared with one value**, as [above](#comparing-lists), in a
  `where` as in a `filter`. A source narrows by it as its index does, and Stroom checks.
- **In a condition item of a `where` the field is its list**, as it is in a `filter`, and not each of its values
  in turn. So `where length(Groups) > 1` counts the values of `Groups`, and `where toLong(Sizes) > 5` casts the
  list, which gives its value only where it has one.
- **A query that groups by a list groups by the whole list**, as in
  [Sorts, grouping and joins](#sorts-grouping-and-joins), and is given a hint that `expand` counts each value.
- The rows that Stroom keeps without its check are in [Data sources](#rows-that-cant-be-checked).

### Lists and JSON in tables and visualisations

- **A column's format applies to each value of a list**, and the cell keeps the list's form:
  `[2026-01-01T00:00:00Z, null]`. This is so in tables, downloads and the output of rules alike. Text in a
  formatted list is always in quotes, as it would be lost among the list's commas:
  `[1970-01-01T00:00:00Z, 'a, b']`. A value that the format can't show is as the list shows it. A datetime with no
  pattern is in its default form, which has no fraction for a whole second: see
  [Display and formatting](#display-and-formatting).
- A column with no format, or with a Text format, shows a list or JSON as it is
  [shown](#display-and-formatting).
- **A visualisation, and a flat result, as the API gets, is given a list as an array** of its values, each converted as
  the column's format says, with a null for a null, and **JSON as the object or array that it is**, with its names in
  their order and its numbers as they were read. A column with a Text format gives the text of either.
- **A column with no format takes the format of the values of its lists**, other than for text, so a list of
  datetimes is given as an array of datetimes are given and a list of text is an array of text. JSON, a list of
  JSON and a list of values of more than one kind have none. It takes it from the type that the column is checked
  to have, and only for a column of `any` from its first value that is neither null nor an error, once, so a later
  row can't change it.
- The minimum, maximum and sum that a visualisation is given for a column count each number of a list.
- A list in a column of durations that is grouped by is an array of each value's key, as it is where it isn't
  grouped.

## Sorts, grouping and joins

Sorting follows `<`, and grouping and joining follow `=`, as [Comparisons and nulls](#comparisons-and-nulls) has
them. The exceptions are all here:

- Nulls and errors each have a place in a sort and a group of their own, and never match in a join.
- Values that have no `<` still have a place in a sort.
- JSON and XML, which have no `=` of their own, are grouped by their text. As the keys of a join they are
  refused where their type is known.
- A date is never grouped or joined with a datetime, though a sort puts one among the others, at the start of its
  day in the context zone.
- A period has no `<`, and `min()` and `max()` refuse one, though a sort has a place for it.
- A list is grouped and joined only as a whole list, though `=` compares a list with one value.
- A sort can ignore case, and a column's format says how its values are read for a sort of its table.


### Sorting rows

`sort by Name desc nulls first ignoring case`. [Grammars](#grammars) has how the direction and the options are
written. `order by` is `sort by`.

- A sort is ascending unless `desc` is given, as in SQL and Splunk, where Kusto's is descending.
- A sort on several columns is by the first, and then by the next where the first are the same.
- The order of rows whose sort values are the same, or are both null, is not promised, as in SQL. It is the same
  for every fetch of one result, so a row is never on two pages of a table, or on none.

**Each kind**, ascending:

| Kind | Order |
| --- | --- |
| Boolean | False before true, though a boolean has no `<` |
| Number | By exact value, whatever their types, so long `5`, double `5.0` and decimal `5.00` are together |
| Date and datetime | Dates by day, and datetimes by instant. A date among datetimes is at the start of its day in the context zone. |
| Duration | By length, as `<` puts them: `1d` is with `24h`, after `23h` and before `25h` |
| Period | By months and then days, though it has no `<`: `P1M` is before `P2M`, `P12M` is with `P1Y`, and `P1M` is before `P1M1D`. This order is for sorting alone. |
| IP address | IPv4 before IPv6, and then by number, so `10.0.0.2` is before `10.0.0.10` |
| Text | By its code points, so `'Z'` is before `'a'` and `'10'` is before `'9'` |
| List | By its values, one by one, each as a sort puts it. A null in a list is before any value, and a list that is the start of another is before it, so an empty list is first. |
| JSON, XML | By their text, though they have no `<` |

- **A column of `any`** is in order of kind first: boolean, number, date, duration, period, IP address, text, list,
  JSON and XML. A date and a datetime are one kind. A duration and a period are two kinds, so every period is
  after every duration, even `-P1M`. Nothing of two kinds is an error here.
- **Periods are never put in order by an estimated length.** A month is not counted as a number of days.
- **Nulls** are first ascending and last descending, as if they were the smallest value. `nulls first` and
  `nulls last` put them there whatever the direction. A value that a row doesn't have, and one that the column's
  format can't read, are with the nulls.
- **Errors** are always last, whatever the direction and wherever the nulls are, after the nulls if they are last
  too, so that they never push the values a sort is for down the table. Among themselves they are in the order of
  their messages, which follows the direction of the sort.
- **Case.** A `sort by` of text matches case. `sort by Name ignoring case` ignores it by the one folding of each
  code point, as `=~` does, which is what a sort of an `eval` of `lowerCase(Name)` gives for nearly all text. A
  sort made in the sort menu of a table's column ignores case unless it is told to match it: see a saved sort,
  below.
- **`sort by` and `group by` take names**, and not expressions. An expression is sorted or grouped by naming it
  in an `eval`: `eval Lower = lowerCase(Name) sort by Lower`. The refusal of an expression says so.
- **A date among datetimes**, in a column of `any`, is at the start of its day in the context zone, as it is where
  `<` compares the two. The context zone is always set, so the sort never fails for want of one. A date whose day
  starts before the range of datetimes is before every datetime: see
  [a date compared with a datetime](#a-date-compared-with-a-datetime).
- `min()` and `max()` of a column use this order, other than for periods, which they refuse, as a period has no
  order: its place in a sort is for sorting alone. See [Functions and operators](#totals).

**A column's format** says how its values are read for a sort, as for its filters: see the Formats table in
[Display and formatting](#display-and-formatting). A table has one sort, however it was set, by `sort by` or in a
column's menu, and it reads each column by its format.

- A column with a Number, Date Time or Duration format reads text as one of those, and a column with a Text format
  sorts by the text that it shows.
- A column with no format has the format of its type: see [Display and formatting](#column-formats). For a column
  of text that is General, which sorts its values as they are, so numbers that are held as text sort as text: `1`,
  `10`, `2`. Give the column a Number format, or cast it.
- What the format can't read is with the nulls.
- A time zone of the column's format that can't be used is UTC for sorting, as it is for showing and filtering,
  and the search warns of it: see [Display and formatting](#column-formats).
- **A format is for its table only.** How it reads values is for the table's sort, its filters and what it shows.
  It never changes `min()`, `max()`, a group, a count of distinct values or the key of a join, which use the values
  as they are.
- The format of a type reads a value of that type as it is, so it changes nothing of the sort of a column of one
  type. A column of `any` with no format is sorted in order of kind first, as above: the format that it takes from
  its first value is for what it shows, and not for its sort or its filters.

**A saved sort** has a direction, and can say whether case matters and where nulls go.

- A sort with no direction is ascending. A sort that doesn't say where nulls go puts them first ascending and last
  descending.
- A sort made in StroomQL says that case matters unless it is told to ignore case.
- A sort made in the sort menu of a table's column says that it ignores case, until Ignore Case is unticked. A
  column's header is a box and not the language, as ground rule 10 has its filter: the column's own filter ignores
  case, and so does its sort.
- **The sort menu** of a column, in a dashboard's table and in a query's, has ticks for Ignore Case, Nulls First
  and Nulls Last. They can't be used until the column is sorted, and Ignore Case is ticked when it is. A change of
  the direction, or of the column's place among the sorts, keeps how the sort treats case and nulls. Choosing
  Nulls First or Nulls Last where the sort already puts nulls there clears it. The column's tooltip says how it
  treats case and where its nulls go.
- A sort that doesn't say whether case matters ignores case. That is a dashboard's sort saved before a sort could
  say, and one from a client of the API that leaves it out. So a sort saved before these rules and one made in the
  sort menu now are the same.
- A sort that says case matters keeps saying so, whichever way it was made.
- Only how it treats case is kept for a sort saved before these rules. Its nulls, its errors and its numbers held
  as text are placed as these rules say.
- StroomQL is read again each time it runs, so a saved query's, report's or rule's `sort by` of text matches case
  unless it says `ignoring case`.

**A table that is fetched from stored results** matches each of its columns to a stored one: an equal column, else
one with the same id and expression, else one with the same expression. The rows shown and the sort both read the
stored column. So a sort follows its column wherever it is moved, a copied column shows the values it is sorted by,
and a column whose expression has changed is null until the search is run again.

**A sort that can't be done in full says so.**

- A result held in memory keeps, for each group, the order and the rows of the sort that it was made with, so it
  couldn't give the true first rows of another sort without keeping every row. Where its sort is changed after the
  search, the table doesn't show an order that it doesn't have. It says that the result can't be sorted again, and
  offers to run the search again: `This result was sorted when the search ran and can't be sorted again. Run the
  search again to sort by Name.`
- A result held in LMDB sorts at most `maxSortedItems` rows of a group at each fetch. A fetch of a group with more
  warns, with the number: `Only the first 500,000 rows were sorted.`

Not covered: a changed sort of a result held in memory, and a sort of more than `maxSortedItems` rows. They are for
an issue of their own, with [sort tables](#sort-tables). Nor is a sort by the rules of a language, by accents or by
the numbers in text, as `file9` before `file10`: text sorts by its code points only.


### Grouping

Values are in one group if they are `=`. Then:

- **Numbers.** Long `5`, double `5.0` and decimal `5.00` are one group, and text `'5'` is another. A double and a
  decimal that are not `=` are two groups, as the double `0.1` and the decimal `0.1` are, and one group only where
  the double holds the value exactly, as `0.5`. `-0` is `0`.
- **Text** is exact, so case matters. Blank text is a value, and is not with the nulls.
- **A date and a datetime** are never the same here, as which instant a date is depends on the context zone. A
  sorted column of `any` can so show a date beside the datetime that it equals, as two groups.
- **A period** is the same only as a period of the same months and days, as `P12M` and `P1Y` are, and `P2W` and
  `P14D`. It is never the same as a duration, so `P1D` and `24h` are two groups. `1d` and `24h` are one duration, so
  one group.
- **JSON and XML** are the same if their text is, as it was written, so `{"a":1}` and `{"a": 1}` are two groups.
- **Lists** are the same if each of their values is, in the same order, with nulls in the same places. `[1.0, 2]`
  and `[1, 2]` are one group. A list is never the same as one value. A query that groups by a list is given a hint
  that the group is of the whole list, and that `expand` gives a group for each value: see
  [Lists and JSON](#lists-and-json).
- **Nulls** are one group, as in Kusto and SQL, where Splunk leaves out a row with no value for the field.
  `where User is not null` leaves them out.
- **Errors** with the same message are one group. The message is taken without the value that it names, so
  `Can't read 'abc' as a long` and `Can't read 'xyz' as a long` are one group, and a table of bad data doesn't
  have a group for each bad value. The group shows the message without the value.

Where types meet, in a column of `any` or in the keys of a join, each value is keyed in one form so that values
that are `=` have the same key:

| Value | Key form |
| --- | --- |
| A number that is whole and fits a long, whatever its type | A long |
| Any other number whose exact value fits a decimal | A decimal |
| A double whose exact value fits no decimal of 38 digits, as most that aren't whole | Itself, which no other number equals |
| A list | A list of the key forms of its values |
| Anything else | Itself |

A column of one type is grouped by its values as they are stored, each of which has
[one form](#stored-values-keys-and-hashes).

**Counts of distinct values** count values that are the same here once: see
[Functions and operators](#counting-distinct-values). A list of values kept from before these rules, or from a node
that doesn't have them yet, is merged by the same rule.

How a group's value is shown, and a list in a grouped column, are in
[Display and formatting](#display-and-formatting) and [Lists and JSON](#lists-and-json).


### Join keys

The keys of a join are one or more pairs, `on a = b and c = d`. Either side of a pair can be an expression, but
not an aggregate. The kinds of join, their limits and how they run are in `stroom-query/JOINS_DESIGN.md`.

- **A `join` gives every pair of rows whose keys match**, as SQL's does. Kusto's plain `join` keeps one row of the
  left for each key, and Splunk's keeps one match for each row, so a query brought from either can give more rows
  here. The kind of join is a word before `join`. Kusto's `kind=` after it is refused, with Stroom's words: `The
  kind of a join is written before it, as in left join, and not as kind=leftouter.`
- **Keys match as rows are grouped**, and not as text. Long `5`, double `5.0` and decimal `5.00` match. Text `'5'`
  doesn't match number `5`, a boolean doesn't match its text, and a date doesn't match a datetime. Text matches
  with its case. Lists match value by value. A period never matches a duration.
- **A double and a decimal match only where they are exactly `=`**, so `0.5` and `2.25` match, and `0.1` and
  `19.99` never do. The keys are not refused, as every number is one kind. Where both types are known, and one key
  is a double and the other a decimal, the search warns when it starts, once for each join line: `A double and a
  decimal match only where the double holds the value exactly, as 0.5 does and 0.1 doesn't. Cast one, as in
  toDecimal(x): Price = b.Price`.
- **A list is one key.** It matches only a list that is equal to it value by value, and never by any one of its
  values, which is the named exception to a list compared with one value. A list against text is refused where
  both types are known. To join on each value of a field of many values, `expand` it first. A group's key is the
  same.
- **Blank text is a value**, so blank text matches blank text.
- **A null or an error never matches.** A row with either in any of its keys has no key. So a `left join` keeps it
  with no values for the joined fields, an `anti join` keeps it and a `semi join` drops it.
- **Keys of different kinds are refused**, as is a date with a datetime, where both types are known. Every number
  is one kind. A duration and a period are two kinds, as they never compare. The refusal is made
  when the search starts, names the keys as the query writes them and says to cast one side: `The keys of a join
  must be of one kind, but are a long and a string, which never match. Cast one, as in toString(x) or toLong(x):
  Id = b.Code`.
- **The refusal of a date with a datetime** suggests the date of the datetime first, as that is nearly always what
  is meant, and the start of the day of the date second: `The keys of a join must be of one kind, but are a date and
  a datetime, which never match. Take the date of the datetime, as in date(x), or the start of the day of the date,
  as in startOfDay(x): d.Day = e.Time`. Neither is a cast, as there is no cast of a time. It names what the hint of
  [a date compared with a datetime](#a-date-compared-with-a-datetime) names. A key is not a comparison, so a date
  is not widened in one.
- **A period with a duration** is refused with `A period has no fixed length`, and nothing is advised that would make
  one of the other, as nothing does.
- **A key that is JSON or XML is refused** where its type is known, whatever the other key is. JSON is kept as it
  was written, so a join by its text would depend on its white space: `{"a":1}` would not match `{"a": 1}`. The
  refusal says to cast it or to pick a value: `A key of a join can't be JSON, as it would match only by its text as
  written. Cast it, as in toString(x), or pick a value, as in jsonValue(x, '$.id'): a.Doc = b.Doc`. A group is
  still by the text, as a group shows what it was grouped by.
- **A key's type is known** where its source declares its fields' types: the first source, a joined source, by name
  or by alias, and the source of an earlier join, with or without a time window. A source that only gives text, as
  a CSV, an extraction and events that are searched with no index do, declares its fields as text, so their type
  is known too.
- **A column of a bracketed query has the type of its expression** in the query's `select`: the declared type of a
  field, the type of a cast, of a total or of any other expression, as an `eval` of the same expression has. So
  the keys of a join to a bracketed query are checked when the search starts, as those of a named source are.
- A key's type is not known only where it is `any`: a field of a store that holds values of mixed types, as Plan B
  and a state lookup do, and an expression whose type is `any`.
- **A key whose type isn't known** is not refused, and never matches a key of another kind. The search warns of it
  once for each join line: `A row's key is a number but the keys of 'hr' are text, which never match. Cast one
  side, as in toLong(x) or toString(x).` `any` is not refused with anything but `any`, as that would refuse every
  join on a store whose values are of mixed types. A key of `any` whose value is JSON or XML is matched by its text, as
  it is grouped.
- A key that joins a field of a source that only gives text to a number is refused when the search starts, with
  the cast in the message, and is cast: `on StreamId = toLong(s.Id)`.
- A join that narrows a source's search gives it only keys of the field's kind: see [Data sources](#data-sources).
- A field of a `semi` or `anti` join has no value outside its keys: see `stroom-query/JOINS_DESIGN.md`. `==` is `=`
  in keys, as it is everywhere.

**A time window.** A join line can end with `within <size> after | before <time field>`, as
`within 10m after logon.EventTime`, which keeps only the pairs whose times are that near. It is not a key.

- **The size** is a positive constant, and is a duration or a period. A duration is exact, so `within 1d` is within
  24 hours. A period is a step of the calendar, as `within P1M` and `within P1D`, and can have several parts of one
  sign, as `P1M1D`. One of mixed signs, one that isn't positive, and the old spellings `1M` and `1y`, are refused
  when the query is compiled, at the size.
- **The anchor** is the time field that is named, a field of the first source. The far bound is the anchor with the
  size added, after `after`, or taken away, after `before`, as `+` and `-` work it out. For a period that is
  `addPeriod()`, on the calendar of the context zone.
- **A duration beside an anchor that is a date is refused**, with the hint `within P1D`.
- Both ends are included.
- A saved `within` in `M` or `y` is written as `P…M` or `P…Y` when Stroom is upgraded, and one in `d` or `w` stays
  the duration that it was: see [Checker and upgrade](#checker-and-upgrade).

[Windows](#windows), in Dates and time zones, has the rule, and [Grammars](#clauses-and-their-order) has how it is
written and its ends.


### `in (from …)` and `exists`

`x in (from …)`, `x not in (from …)`, `exists (from …)` and `not exists (from …)` in a `where` keep the rows that
have, or don't have, a match in another source. They are a `semi join` and an `anti join`, and their keys follow
the rules of join keys, and not those of `in (…)` with written values.

- `x in (from S select k)` is a key of `x = k`. Each `=` in the `where` of an `exists` between a field of the first
  source and one of the query in brackets is a key.
- **A null never matches.** So `x not in (from …)` keeps a row whose `x` is null, and nulls among the values that
  the query gives change nothing. This differs from SQL, and from `x not in (1, 2)`, which leaves such a row out:
  see Nulls in [Comparisons and nulls](#comparisons-and-nulls). `not exists` is as in SQL.
- Keys of different kinds are refused, or never match and are warned of, as those of a join line are. The columns
  of a query in brackets have the types of the expressions of its `select`, so the keys of these forms are checked
  when the search starts: `UserId in (from Users select Name)`, a long against text, is refused with the cast in
  the message. Only a key of `any` relies on the warning.
- A key that is JSON or XML is refused, and a double against a decimal is warned of, as in a join line.
- Where these forms can be written, and what the query in brackets can have, is in [Grammars](#grammars).


### Stored values, keys and hashes

Values are stored in results, in Plan B and in messages between nodes. Each has a byte for its type before it.

| Value | Bytes |
| --- | --- |
| Null, boolean | 0, 1 |
| Long, double | 8 |
| Decimal | 1 of scale, 1 of length, and the digits as a whole number in as few as it needs, up to 16 |
| Date | 4 |
| Datetime | 8 of milliseconds, or with a part of a millisecond 8 for microseconds and 9 for nanoseconds |
| Duration | 8 of milliseconds, for one of whole milliseconds that fit them. Any other has a byte before it that is not the number of a type, and then 12: 8 of whole seconds and 4 of nanoseconds. |
| Period | 8: months and days, 4 each |
| IP address | 1 of length, and 4 or 16 |
| Text, JSON, XML, error | Its own. JSON is stored as its text, so `1.10` stays `1.10`. |
| List | The type of its values, or -1 for `any`, their number, and then the values |

- **The numbers of types that were stored before are kept**, so old data is still read: type 6, a date of
  milliseconds, is read as a datetime, type 10 as a duration, and a byte, short, integer or float as a long or a
  double. The numbers that were stored before end at 13, which is XML. New values have new numbers: a period is 14, a
  decimal 15, an IP address 16, a date 17, a list 18 and JSON 19.
- **Each value has one form**, so that rows are grouped by their bytes. A decimal has no zeros at its end, `-0` is
  `0`, and an IPv4 address is never in its IPv6 form. The type of a list's values is the one kind of those that
  aren't null, or `any`, so two lists of the same values are stored, hashed and grouped the same however they were
  made.
- **A value that could be stored before keeps its bytes**, so a datetime or duration of whole milliseconds, a
  number and text are stored as they always were. Their bytes are also who they are: the keys of Plan B's hash and
  UID lookups, the keys of the groups that table builder rules store, and what the hashes of distinct counts are made
  from. New bytes for the same value would give Plan B a second key, split a group in two and count a value twice.
- **The one exception is where number types meet.** A group's key in a column of `any`, the key of a join and the
  hash of `countUnique()`, `countDistinct()` and `dcount()` are made from a value's [key form](#grouping). So a
  whole double, float, integer or decimal is keyed and hashed as a long.
  There is no version on the hashes. A group or a count that was stored before these rules keeps its old key, so
  such a value can be in two groups, or be counted twice, where old and new meet. A count is out by this only once,
  where the old and the new are merged. A table builder rule's store that groups by a column of `any` stays split
  for as long as it is kept, so is built again. The upgrade check lists the table builder rules that group by a
  column of `any`, so that there is a list of stores to build again: see
  [Checker and upgrade](#checker-and-upgrade).
- **An error that is a group's key** is keyed by its message without the value, as [Grouping](#grouping) has it.
  A group of errors that was stored before these rules keeps its old key, so is apart from a new group of the same
  message.
- **Hashes** of distinct counts are of a value's type and its bytes in its key form, and text is not cut short before
  it is hashed. They are stored and are sent between nodes. A date, an IP address, a period, a list and JSON each
  hash in their own form.
- **Stored values don't have to sort by their bytes.** [Sort tables](#sort-tables) are for that.
- A datetime with a part of a millisecond has a byte before it that is not the number of a type, and is compact: 39
  bits of the seconds since the start of year 1, a bit that says whether there is more, 10 bits of milliseconds,
  another such bit, 10 of microseconds, another, and 10 of nanoseconds, filled with zeros to a whole byte. It ends
  as soon as the rest is zero. Every value has one form, which marks its own end. The 39 bits hold every second of
  the years 0001 to 9999.
- **A stored duration holds every duration that the language has, to the nanosecond.** A duration runs to about 292
  billion years either way: see [Precision and range](#precision-and-range). That is whole seconds in 64 bits, with
  a sign, and the nanoseconds of a second beside them. This is so in results, in Plan B, in messages between nodes,
  and in the keys and hashes that are made of a duration, so that no duration that an expression can give is cut,
  wrapped or refused when it is stored.
- **A duration of whole milliseconds that fit 64 bits is stored as it always was**: its type, 10, and 8 bytes of
  milliseconds, which reach about 292 million years either way. These bytes are who it is, so they never change,
  and each store writes them in the byte order that it always did.
- **Any other duration is in a long form**: one with a part of a millisecond, and one of more milliseconds than
  64 bits hold. It has a byte before it that is not the number of a type, 65, and then 12 bytes: 8 of whole
  seconds with a sign, counted towards the lesser length so that what follows is never negative, and 4 of the
  nanoseconds after them, from 0 to 999,999,999, each with its most significant byte first. The long form is the
  same bytes in results, in Plan B and in messages between nodes.
- **Each duration has one form.** The long form is never written for a duration that fits the 8 bytes of
  milliseconds, so `1d` and `24h` are the same bytes, and a duration is hashed and keyed by the form that it is
  stored in. Each form has a fixed length, so marks its own end.
- **Stored bytes of the long form that can't be a duration**, as nanoseconds that are not those of a second, are
  read as an error for that value, and the rest of the read carries on.
- **The JSON of a duration** is `{milliseconds}`, as it always was, for one of whole milliseconds that fit 64
  bits, and `{seconds, nanos}` for any other.


### Sort tables

Not built. Sorting in LMDB is an issue of its own, as it needs testing and profiling. Until it is built, every
result is sorted in memory: one held in LMDB reads every row of a group at each fetch and keeps at most
`maxSortedItems` of them, and says so where there were more, as [Sorting rows](#sorting-rows) has it.

The design that was decided for that issue is not part of these rules. It is in
`stroom-query/SORT_TABLES_DESIGN.md`, and can change once its benchmark has run. These rules bind it:

- The results are never written again for a sort. A sort is a table of its own, so it can be changed after the
  results are collected.
- A sort table gives the order of [Sorting rows](#sorting-rows) exactly: errors are always last, nulls are where
  the sort puts them, and a column's format is applied before its values are put in order.
- Only a result that is held in LMDB has sort tables. A result held in memory is sorted in memory.

## Display and formatting

How a value becomes text, and what a column's format does. A value has one text, which a column with a General format
shows, and which `toString()` and `concat()` give for every type but a date, a datetime, a duration and a period,
which they refuse. The text never depends on who reads it, with one exception: a datetime that is shown with no format
function is in the context zone, always with its offset, so its text can differ from one reader to the next and is
the same instant to each. A column's format changes how its values are shown, sorted and filtered in its table, and
never the values or their type.


### Showing values

`toString()`, `concat()` and a column with a General format show a value in the same way, other than a date, a
datetime, a duration and a period. Each of those four is shown in the default form of its type, which is what the
`format…()` of the type writes with no pattern: see [`parse…()` and `format…()`](#parse-and-format). `toString()` and
`concat()` refuse the four, each with its `format…()` as the hint, as the text of one depends on a pattern, and for a
datetime on a time zone. Casting the text of any type but a list, JSON, XML, an error or one of the four gives the
same value back. The text of one of the four is read back by the `parse…()` of its type, as no cast reads a time. A
column with no format is shown by the format of its type, as [below](#column-formats).

| Type | Shown as |
| --- | --- |
| Text | As it is |
| Long | Digits |
| Double | The shortest digits that are that value, with an exponent if its size is below 0.000001 or from 1e21 up: `0.1`, `5`, `0.000001`, `1e-7`, `1e+300` |
| Decimal | Digits, with no zeros at the end: `0.1` |
| Boolean | `true`, `false` |
| Date | `2024-07-01` |
| Datetime | `2024-07-01T09:30:00Z`, or with the offset of its zone, `2024-07-01T10:30:00+01:00`. It has no fraction for a whole second, and otherwise 3, 6 or 9 digits. |
| Duration | `1d2h30m`, exactly, with a part of a second as `ms`, `us` and `ns` |
| Period | `P1Y2M3D`, which is its literal |
| IP address | `10.0.0.1`, or the shortest form of IPv6 |
| List | `['a', null, 'it\'s']` |
| JSON | Its text, with no spaces and its numbers as they were read. JSON that is text is shown without its quotes. |
| XML | Its text |
| Null | Nothing. `toString()` of it is null. |
| Error | `ERR: ` and the message. `toString()` of it is the error. |

**Doubles** are shown as JSON and JavaScript show them, and not as Java does.

- A whole double has no point: `5.0` is shown as `5`.
- The exponent starts where JSON's does. `1e20` is shown in full, `100000000000000000000`, and `1e21` as `1e+21`.
  `0.0000015` has no exponent and `1e-7` has. A positive exponent has its sign.
- The digits are Java's shortest. They differ from JavaScript's only for the smallest double, which is `4.9e-324`.
- A float is shown by its own shortest digits, so the float 0.1 is `0.1`. Its exponent has a sign too: `3.4e+38`.
- Negative zero is the value 0, and is shown as `0`.
- No double or float is NaN or infinite, so none is shown. A source's NaN or infinity is an error for its cell, and
  is shown as an error is.

**Datetimes** are shown in the one form of ISO 8601 that the [reader of datetimes](#the-reader-of-datetimes) reads,
so that what is shown reads back as the same instant.

- A whole second has no fraction. Any other has 3, 6 or 9 digits, the fewest that lose nothing:
  `2024-07-01T09:30:00Z`, `2024-07-01T09:30:00.250Z`. A fixed 3 digits would lose nanoseconds, and wouldn't read back.
- It always has `Z` or an offset, so it is never the reading of a clock that could mean two instants. An offset of
  zero is `Z`, whatever the zone, so London in winter is `Z`.
- Shown with no format function, as in a column of the General format, a download of values or a list, it is in the
  context zone: see [below](#time-zones-and-offsets-in-output).
- `formatDatetime(x)` with no pattern writes the same form, in the zone that it is given, or else in the context
  zone.

**Durations** are shown in the short form, in the units `d`, `h`, `m`, `s`, `ms`, `us` and `ns`, and never in weeks:
`8d`.

- Parts that are zero are left out: `1m1s`, `1ms500us`.
- Zero is `0s`.
- A negative duration has one sign, at the start: `-12h`, `-1d1h1m1s1ms`.
- A day is 24 hours, so `24h` is shown as `1d` and `36h` as `1d12h`.
- `parseDuration()` reads this text, and it is the literal of the duration: `1d2h30m` and `8d` are durations, and
  each reads back as the value that was shown.

**Periods** are shown as ISO 8601 writes them, which is how a period literal is written.

- Whole years are taken out of the months, and days are never shown as weeks: 14 months is `P1Y2M`, and `P2W` is
  shown as `P14D`.
- Zero is `P0D`.
- A negative period has one sign in front: `-P1M`, `-P182D`.
- A period whose months and days have different signs is shown in the mixed form, in which a negative part has `-`
  before its number and a positive part has none: `P1M-3D`. Years and months are one amount and share a sign, so 14
  months back and 3 days on is `P-1Y-2M3D`.
- `parsePeriod()` reads every one of these, so a period that is shown reads back. The mixed form is not a literal: in
  a query it is written `P1M - P3D` or `period(0, 1, -3)`. See [Types and literals](#types-and-literals).

**Lists** are shown as their literal is written. Text is in quotes, as its literal, a null is `null`, and any other
value is as it is shown. JSON in a list is its JSON text, so `["5"]` isn't mistaken for a list of the number 5.

How a value is written back into an expression is in [Types and literals](#types-and-literals).


### Time zones and offsets in output

- **A datetime that is shown as a result with no format function** is in its default form in the context zone,
  always with `Z` or its offset. That is so in a column with a General format, in a column with no format, in a
  download of values and in a list. Two people whose context zones differ see different text for one instant, and
  each text reads back as that instant.
- **Text that no query makes stays in UTC**, with `Z`: a record of the audit log, a detection's `DetectTime` and
  the times in a stream's meta.
- `toString()` and `concat()` don't show a datetime: they refuse one, with `formatDatetime(x)` as the hint. There is
  no text of a datetime that is made without a zone being chosen, by the function or by the context.
- `formatDatetime()` writes a datetime in the zone that it is given, or else in the context zone:
  `formatDatetime(Time, 'iso', 'Europe/London')` is the default form in that zone.
- A column with the Date Time format shows a datetime in the format's time zone. See [Column formats](#column-formats).
- An offset is written as ISO 8601 writes it, `+01:00`, with seconds only where the offset has them, in table cells,
  in emails and in the information sheet of a report. Where it is zero it is `Z`. The exception is a file name, which
  can't hold a colon, where it is `+0100`, as in `2024-07-01T10#00#00,000+0100`. A pattern chooses another form with
  `{offset:basic}` and the like: see [Patterns](#patterns).
- **An analytic rule or a report writes its datetimes in its own time zone**: in the values of a detection, in report
  files and their names, and in emails. It is never the zone of a user. A detection's `DetectTime` is not one of these:
  no query makes it, so it stays in UTC, with `Z`, as above. A rule or a report that was saved before these rules keeps
  UTC, so what it writes is in UTC as it was. See [Rules and reports](#rules-and-reports) for which zone a rule or
  report has.
- A date has no time zone, and is shown as the same day everywhere.


### Column formats

A column of a table of results has one of five formats.

| Format | Shows |
| --- | --- |
| General | Every value as it is [shown](#showing-values) |
| Text | Every value as it is shown |
| Number | A number with the format's number of decimal places, or with its own digits if the format sets none, and with separators of thousands if it says. Text that is a number is shown as that number. Anything else, as other text, a boolean, a datetime, a duration and a period, is shown as it is. |
| Date Time | A datetime by the format's pattern, in the format's time zone. With no pattern it is the default form of a datetime, in that zone and with its offset: `2024-07-01T10:30:00+01:00`. A date is shown as its date. Anything else is shown as it is. |
| Duration | A duration, and text that reads as one, in the format's [style or pattern](#the-duration-format). Anything else, as a period, is shown as it is. |

- **The pattern of a Date Time format has its placeholders in braces**, or is the name of a style, as
  `formatDatetime()` takes: see [Patterns](#patterns). Its time zone is in one of the three forms of
  [a time zone's name](#names-of-time-zones), and the editor of the format offers only those. A pattern or a zone
  that was saved in an older form is rewritten when Stroom is upgraded: see
  [Column filters and formats](#column-filters-and-formats).
- The pattern and time zone of a Date Time format are its own, or those of the user's preferences if it says to use
  them. A format with no zone uses the context zone. There is no zone of a table. In a rule or report the context
  zone is that of the rule or report, and never that of a user.
- A time zone of a format that can't be used, as one that an import brings in a spelling that isn't read, is UTC, for
  showing, filtering and sorting, and the search warns of it, as a rule or report logs a warning for its own.
- **A number is never a time.** A Date Time or a Duration format doesn't show, sort or filter a number, or text that is
  only a number, as a datetime or a duration of its milliseconds. A number in such a column is shown as it is, and
  [is not read](#formats) by the format. `fromEpoch(x * 1ms)` makes a number a datetime and `x * 1ms` makes it a
  duration. See Checker and upgrade for what is done to a saved column that relied on it.
- **A time is never a number, and nor is a boolean.** The Number format doesn't show, sort or filter a datetime, a
  duration or a period as a number of its milliseconds, nor a boolean as 1 or 0, and [doesn't read](#formats) one.
  Such a value in a Number column is shown as it is. `sinceEpoch(x) / 1ms` makes a datetime a number and `x / 1ms`
  makes a duration one. See Checker and upgrade for what is done to a saved column that relied on it.
- The Number format shows a float by its shortest digits, as `1.2345679`.
- **A Number format that sets no decimal places shows a number's own digits**, as it is [shown](#showing-values):
  0.37 is `0.37`, and not `0`. A format that sets 0 shows none. See Checker and upgrade for what is done to a saved
  format that set none.
- The Number format rounds half away from zero, as `round()` does: with no decimal places 2.5 is `3` and -2.5 is `-3`.
- The Number format's separators are fixed: `,` between thousands and `.` before the decimal places, as `1,234.5`.
  They don't follow the locale of the server, nor that of the reader.
- **A column with no format uses the format of its type**, so that a time is shown as a time, and its filters and its
  sort don't compare text: Date Time for a datetime and a date, Number for a long, a double and a decimal, Duration
  for a duration, and General for anything else, a period included.
  - The type is the one that the checker works out for the column when the query is compiled, so it is the same for a
    column of a field and for one of an expression. `Time`, `max(Time)` and `floor(Time, 1h)` are all shown by the Date
    Time format, in the same time zone, and `count()` is a number. The zone is the context zone, which a Date Time
    format with no zone of its own uses, so there is one rule.
  - Where the type is `any`, the format is that of the type of the column's first value that is neither a null nor an
    error. It is taken once, so a later row can't change it. It decides what the column shows. The column's sort
    and its filters go by each value as it is, as General reads it, so they never depend on which row came first: a
    column of `any` is [sorted](#sorts-grouping-and-joins) in order of kind first.
  - This is so in the table, in its sort and its filters, in downloads, and in visualisations and flat results. The
    one difference is that a visualisation and a flat result are given a value that is not a time or a number as
    [Text gives it](#visualisations-and-flat-results), and not as General does.
  - A column that is given the General format shows each value as it is [shown](#showing-values), so a datetime in
    its default form in the context zone, as a Date Time format with no pattern and no zone shows it.
- A format never changes a type. `typeOf()` of a column, and an expression that reads it, see the value and not what
  the column shows.
- A format bears on its table only: on what the table shows, in a download and to a visualisation too, and on the
  table's own sort and filters. The table has one sort, which reads a column by its format however it was set, by
  `sort by` or in the column's menu. `group by`, a join, `min()`, `max()` and a count of distinct values in the
  query read the value, and not the format.


### Formats

How a column's format reads a value, for column filters, the ticks, conditional formatting rules and sorting. What it
can't read is as a null to an order, which doesn't match it, and to a sort, which puts it with the nulls. It is still
a value, as the cell shows it, to a term with no match type, to `=` alone and to a rule's `is null`: see Quick and
column filters. The same reading is used by all four, so a filter and a sort agree with each other. See Quick
and column filters, and Sorts, grouping and joins, for what they do with what is read.

| Format | Reads |
| --- | --- |
| General | Every value as it is |
| Text | Every value as the text it is shown as |
| Number | Numbers as they are, and text as a decimal, or a double if it doesn't fit one. A boolean, a datetime, a duration and a period aren't read. |
| Date Time | Dates and datetimes as they are, and text by the format's pattern, or else as the [reader of datetimes](#the-reader-of-datetimes) reads it. A number, and text that is only a number, isn't read. Nor is text of a day with an offset, as `2024-07-01+01:00`. |
| Duration | Durations as they are, and text in the short form or the time form of ISO 8601, as `parseDuration()` reads it. Text in any other style of the format, as a clock, and text in its pattern, aren't read. A number, and text that is only a number, isn't read. Nor is a period, as nothing makes a duration of one. |

- What a person types in the filter of a Date Time column is read in the same way: by the format's own pattern first,
  so that they can type what they see, and then by the reader of the format's type. A bare number that is typed in a
  Date Time or a Duration column is not milliseconds.
- **A Duration format never reads what it shows**, other than in its `'short'` and `'iso'` styles. A clock looks like
  a time of day, `'largest'` has lost the smaller units, and a pattern can leave units out. So what is typed in the
  filter of a Duration column is the short form or the ISO form, whatever the column shows: on a column that shows
  `01:30:00`, `>1h30m` is typed. See [Column filters](#column-filters).
- A day, or a datetime with no offset, that is text in the column or is typed, is read in the zone that the column is
  shown in: that of the column's format if it has one, and otherwise the context zone. So text of
  `2024-02-29T10:00:00` in a Date Time column is read, in that zone. This is so for the box, the ticks, conditional
  formatting rules and sorting, and for each value of a list.


### The Duration format

The Duration format has one of the five styles of a duration, or a pattern. They are those that `formatDuration()`
takes, and mean what they mean there: see [Styles](#styles) and [Patterns](#patterns).

| Style | Shows 2 days, 1 hour and 30 minutes as | |
| --- | --- | --- |
| `'short'` | `2d1h30m` | As a duration is [shown](#showing-values). It is the style of a format that names none. |
| `'iso'` | `PT49H30M` | Hours as the total, and never days, as `P1D` is a period |
| `'long'` | `2 days, 1 hour, 30 minutes` | From days down, with the parts that are zero left out |
| `'largest'` | `2 days` | The largest unit that isn't zero, alone, and cut |
| `'clock'` | `49:30:00` | Hours as the total, of at least two digits, and never days |
| A pattern | `49:30` with `'{h}:{m:2}'` | Placeholders in braces, of which the largest unit that is named carries the total |

- **`'short'` and `'iso'` are exact**, to the nanosecond. `'iso'` writes a part of a second with 3, 6 or 9 digits, as
  `PT1.500S`, and `'clock'` does the same: `-00:00:01.500`.
- **`'clock'` is `[-]HH:MM:SS[.fff]`**, as `02:30:00`, `100:00:00` and `-01:30:00`. It never has days before the
  hours.
- **`'largest'` and a pattern cut what they don't show, and never round**: 1h59m is `1 hour` in `'largest'`, and is
  `1 hours` with `'{h} hours'`.
- **Only `'short'` and `'iso'` are read back.** `'long'`, `'largest'`, `'clock'` and a pattern are for showing, and
  nothing reads them as a duration: see [Formats](#formats).
- A format whose pattern can't be used, as one with an unknown placeholder, one with no braces that isn't a style, or
  a blank one, shows the short form, so the durations are still of use. The format's editor refuses such a pattern.
- Digits are always ASCII, and the words of `'long'` and `'largest'` are English.

`formatDuration(d)` with no pattern is the short form, and is how a duration is [shown](#showing-values), as
`formatDatetime(t)` with no pattern writes a datetime as it is shown. Nothing writes a duration rounded to one unit,
as `1.5h`: `'largest'` gives one unit, cut. A `formatDuration(d)` that was saved before these rules gave that rounded
text, and is listed when Stroom is upgraded: see [Old names](#old-names).


### Lists and JSON in a column

- How a column's format shows a list and JSON is in
  [Lists and JSON](#lists-and-json-in-tables-and-visualisations).
- A list is filtered, ticked and sorted by its values. See Quick and column filters, and Sorts, grouping and joins.


### Visualisations and flat results

What a visualisation, and a flat result, which the API and a StroomQL client get, are given for a value.

| Column's format | Given |
| --- | --- |
| Text | The value's text, for a list and JSON too |
| Number | A number. A value that isn't one, as a datetime, a duration or a boolean, is given as it is. |
| Date Time | A datetime as a number of its milliseconds. A date is given as its text. |
| Duration | A duration as a number of its milliseconds. A column of durations is never text. |
| General | The value as it is: a number and a boolean as themselves, a datetime and a duration as a number of their milliseconds, and anything else as its text. JSON is the object, array or value that it holds, an object in the order of its names and a number as it was read. |
| None | As the format of the column's type gives it: see below. |

- A column with no format uses the format of its [type](#column-formats), as it does in the table, but with Text in
  the place of General: Date Time for datetimes and dates, Duration for durations, Number for numbers and Text for
  anything else. The type is the one that the checker works out. Only where that is `any` is the format taken from
  the column's first value that is neither a null nor an error, once, so a later row can't change it, and a null or
  an error in the first row decides nothing.
  JSON, and a list that takes no format, are given as General gives them.
- **A flat result carries the type of each column**, named as `typeOf()` names it, beside the column's name. So a
  client can tell a datetime from a count, though both are numbers, and a date from a datetime. A column whose type
  is not known is `any`.
- **A datetime and a duration are given in whole milliseconds.** A part of a millisecond is cut off, and not rounded,
  in a visualisation and in a flat result alike. The value in the query keeps it.
- A number of milliseconds has no zone, so a datetime that is given so is the same to every reader.
- What is given for a list, and the format that a column of lists takes, are in
  [Lists and JSON](#lists-and-json-in-tables-and-visualisations).
- **A group's key in a Duration column** must differ for each group. A duration is its milliseconds, a number is
  itself, and anything else, as text, a boolean or a date, is its text, so that `'soon'` and `'later'`, or 1.2 and
  1.7, stay apart, and a date is not a duration of 54 years. The keys are labelled as numbers only if every one is a
  number, and otherwise as text.


### Downloads

A download asks which of two things it is to hold.

| Choice | Holds |
| --- | --- |
| As shown | What the table shows, by each column's format: its decimal places and separators, its pattern and its time zone. It is the choice unless another is made. |
| Values | Each value as it is [shown](#showing-values) with no format, whatever the format of its column: a number in full with no separators, and a date, a datetime, a duration and a period each in the default form of its type. A datetime is in the context zone, with `Z` or its offset. |

- **The values are the same whoever takes them.** Only the text of a datetime follows the context zone of the person
  who takes the download, and it has its offset, so it reads back as the same instant everywhere.
- A list in a download is as the table shows it, by the column's format, or as it is [shown](#showing-values) where
  the values are asked for.
- As shown, a column with no format is downloaded by the format of its [type](#column-formats), as the table shows
  it.
- **The cells of an Excel download have types**, with either choice, so that they can be summed, sorted and charted.
  - A number is a number. As shown, it has the decimal places of the column's format, and with the values it is in
    full. This is so for a column with no format too, so a `count()` or a `sum()` is a number and not text.
  - A datetime is a date and time of Excel. As shown, it holds the clock's time in the time zone of the column's
    format, shown by the column's pattern. Excel has no time zone, so the offset can't be in the cell. So with the
    values the cell holds the time in UTC, which needs no offset to be one instant, and is the named exception to a
    datetime with no format being in the context zone. A cell holds nothing finer than a millisecond. A date is a
    date of Excel.
  - A duration is an elapsed time of Excel, which is a number of days that is shown as `[h]:mm:ss`, so `49:30:00`,
    to the millisecond. As shown, that is the cell of a column whose Duration format has the `'clock'` style. Excel
    has no form for the other styles, nor for most patterns, so as shown the cell of such a column is its text, as
    `2d1h30m`. With the values it is an elapsed time, as any other.
  - Excel can't show an elapsed time below zero, nor one of 2,958,466 days or more, and has no true date before
    1 March 1900. So a negative duration, a duration of 2,958,466 days or more, and a date or a datetime before
    1 March 1900, are cells of text: as shown, the text that the column shows, and with the values, the default text
    of the value, a datetime in UTC. A datetime is tested by the reading of the clock that its cell would hold, and
    not by its instant. The other cells of the column keep their type.
  - Where Excel can't show a cell as the column shows it, as for a pattern of a Date Time format, or a style or a
    pattern of a Duration format, that Excel has no form for, the cell is text as shown, and is a typed cell with the
    values.
  - Anything else is text: text, a boolean, a period, an IP address, a list, JSON, XML and an error. So is a value
    that its column's format can't read, as text in a Number column that isn't a number.
- Not covered: a cell of a CSV download that starts with `=`, `+`, `-` or `@` is written as it is, so a spreadsheet
  can read it as a formula. It is for an issue of its own.


### Messages and logs

- A message shows a literal as it was written: `An offset of '-6h' is refused: write '18h'`, and never as a number of
  nanoseconds.
- A message names a type as `typeOf()` does, so `long` and never a type of storage such as `integer`, and `datetime`
  in that one spelling.
- A constant that is too large for its cast is said to be out of range, and not to be text that can't be read.
- A warning's example names its row by its stream and event, as `Stream 3, event 9`.
- The audit log records a search's expression as it was searched, with its parameters read by the types of the
  fields, as `Count = 5` and not `Count = '5'`, or as text if one can't be read. The values of `between` and `in` are
  taken from the literal, and are not split from text.
- **A datetime that the audit log writes of its own**, as the time of an event, is in UTC with `Z`, as no query makes
  it and it has no context zone. A datetime in a search's expression is recorded as it was searched: constant text
  as it was written, and the value of a typed term with its `Z` or its offset.

## Checker and upgrade

There is one language, and nothing that is saved is run by the rules of an older one. Every saved document carries the
version of the language that it is written in. One with no version, or one that is imported from an old Stroom, is old.
The upgrade is run once for each old document, and never on one that carries the new version, so what is typed afresh is
never rewritten. See [Warnings and versions](#warnings-and-versions).

What no longer reads is refused when it is used: a query when it is run, and a rule or report at its next execution,
which is stopped and reported. What the upgrade rewrites with a warning runs, with the result that its warning names,
and the warning stays listed until a person dismisses it. There is no release that only warns. In its place the check
can be made before the upgrade: `stroomql --check` of the new version reads the database of the old one, of 7.13 or
later, and changes nothing. See "When the fixes are made".

With the rules comes a checker. It reads everything saved that holds a query, an expression, an expression tree, a time
range, or a saved value, pattern or zone of a column. For each part of an old document it works out what the upgrade
does to it, and every saved use has one of three outcomes: it is rewritten, silently where the rewrite is exact; it is a
warning, where it runs and its result may differ or it was probably a mistake; or it is an error, where it no longer
passes the check. A rewrite that warns is still made, so that the query runs. For a date, a time, a duration, a pattern,
a zone and a window nothing is left without an outcome, and the few differences that are accepted with no warning are
named: see [Outcomes](#outcomes). The changes of the rest of the language that are neither rewritten nor listed are
named at the end of "What the checker finds", and are in `BREAKING_CHANGES.md` and in "Upgrading saved queries" of the
user's guide.

### The old form and the new

- A term of an expression tree is typed, with its value saved as a StroomQL literal (`literal` in the JSON), or untyped,
  with its value as plain text (`value`), as everything saved before these rules is. A condition item (`condition`) is
  new. See [Comparisons and nulls](#typed-and-untyped-terms) for what each means, and for the old meaning that an
  untyped term keeps.
- The untyped form is supported, and isn't only for the upgrade: it is the only way that a saved term of text keeps what
  it meant. No term that the checker types, or rewrites silently, changes what it finds by being upgraded. A term of a
  datetime or a duration field keeps no old meaning, and its saved value is rewritten or listed by the rules below. One
  that is listed with a warning may find other rows than it found, as where its constant never read and now does: see
  [Constants that were not read](#constants-that-were-not-read).
- The readers of the JSON take both forms. A term of text, of a number or of any other field that isn't of a time is
  saved again as it was unless a rewrite types it. Imports, and clients of the API, that send the old form keep working,
  and what they send is untyped.
- A request of the API that sends a term in the old form, or a query or an expression that is refused, is logged when it
  is made, with its caller and what was sent. Scripts that are kept outside Stroom are content that the checker can't
  read, so the log is how they are found.
- A typed term whose value is not of a kind that fits its field, as text for a field of numbers, is refused when the
  search starts, whether it is sent by the API, imported or saved. See Comparisons and nulls. The checker lists one that
  is saved as an error.
- StroomQL and the term editor write typed terms only. StroomQL writes a `where` as typed terms and condition items, a
  term whose value is `param()` or a function of the current user too (see Types and literals for how a parameter is
  read). An expression that the server builds, as when streams are reprocessed from the data browser, is still untyped,
  and is to be typed: see [Not covered](#not-covered).
- An untyped term becomes typed in two ways only: when it is edited, and when the upgrade types it, as below. Saving a
  document doesn't type its terms.
- **The version of the language** is a field of the document, which is saved, exported and imported with it. A document
  that is made under these rules carries the new version from the start. An old one is given it by the upgrade, which
  stamps every old document that it reads and can save, whether or not it had rewrites, and whether or not errors are
  left in it. The version never chooses a meaning, as there is one language: it says only which documents the upgrade is
  still to rewrite, so that what is written under these rules is neither rewritten nor listed for a meaning that
  changed.
- Receipt rules are given to an older proxy in the old form. See Data sources.
- A dashboard's sort saved before these rules keeps ignoring case. See Sorts, grouping and joins.

**Editing a term.** The editor of terms keeps a term as it was saved until its field, its condition or its value is
changed. Once one is, the term is typed: its value is written as a literal of its field's type, or for a field of a
date, a datetime, a duration or a period as constant text in the default form of the type. A term that is still untyped
is marked as such in the tree, before it is edited, so that it can be seen which terms keep their old meaning.

- Where the old term was `=`, `!=` or `in` on text, the editor notes what changes: "Now exact: `*` and `?` are
  characters, not wildcards, and case matters" where the value has a wildcard, and "Now exact: case matters" where it
  has letters and none. It notes nothing for a value with no letters, a field that isn't text, or a text condition such
  as *contains*. The note points to *contains*, *starts with*, *ends with* and *matches regex*.
- A value that can't be read as the field's type is kept as it was typed, with the reason under it, as "Must be a whole
  number, as 10". The item is marked, and the query can't be run, the dialog accepted or the document saved until it is
  mended. A disabled term is checked too, as it is saved.
- A typed term shows its literal, and each value of `in` in its own form, so that a value with a comma is in quotes:
  `'a, b', c`.
- A condition item is edited as one line of StroomQL, which the server reads. It can't be kept until the server has read
  it, and an answer for text that has since changed is dropped. Run, OK, Save and Save As, asked for while one is being
  edited, write what is typed, wait for its read and then go on, and aren't refused. A read that fails, as when the
  server can't be reached, gives the condition the reason that it can't be kept, and it is read again at the next Enter,
  Run, OK or Save.
- **An old document that is opened in its editor is upgraded first**, as the upgrade at start-up would upgrade it, and
  its save carries the new version. So what is typed after it is opened is always read as new.

### What the checker reads

The checker reads as the processing user, so it reads every document whatever its permissions.

| Saved in | Parts read |
|---|---|
| A query document | Its query, time range, conditional formatting rules and selection filter |
| An analytic rule or a report, other than a rule written in Sigma | The same parts. One with no time range is All Time. Each parameter of its query, for whether it has a default. For a table builder rule, the types of the columns that it groups by |
| A dashboard | Its time range, and the saved values of its parameters and inputs. For each query pane: its expression and its selection handlers. For each table: each column's expression, its format with the format's pattern and zone, the text saved in its filter box, its ticks, its include and exclude, its conditional formatting rules, its selection filter and its selection handlers. Each table filter's rules. Each embedded query, with its handlers |
| A view | Its filter |
| Data retention rules | Each rule's expression |
| Receipt rules | Each rule's expression |
| A processor filter that isn't deleted | Its expression and its time range. Each filter is checked by itself |

How each kind of part is read:

- **A query** is read as a search reads it. Its columns are then compiled with the types that the data source of its
  `from` declares, so a use of a text field as a number is found. A column that is refused without the types too is left
  to the search, which gives it what it needs. A query that uses `param()`, in a condition or as its data source, is
  read by the grammar alone, as its parameters have values only when it is run. Only `param()` itself counts: a query
  with a function of another name, as `parm('X')`, is read in full. The query of an analytic rule or a report is also
  looked through for a parameter that has no default.
- **A part of an old document is read by the old readers first**, so that each saved use can be rewritten to what it
  meant, and the part is then checked as the upgrade would leave it. A part of a document of the new version is checked
  as it stands.
- **A column's expression** of a dashboard table is read as a table reads it, and compiled with the types of the data
  source of the table's query. A table with no query, and an expression with no data source, have their names and
  grammar checked and not the types of their fields. A dashboard checks an expression in the same way when it is edited.
- **An expression tree** has its old terms looked at for typing, and the old values of its terms of time rewritten. A
  term is one of time if its field is a datetime or a duration and its condition compares: `=`, `!=`, `<`, `<=`, `>`,
  `>=`, *between* or *in*, each value of *between* and *in* on its own. A text condition, as *contains* or *matches
  regex*, reads its value as text, so isn't read as a time.
- **A typed term** has the kind of its value checked against the type of its field, as a search checks it when it
  starts. **A condition item** is compiled as a search compiles it, with the types of the tree's fields.
- **A column's filter box, and each line of its include and exclude,** are read as a table reads them, by the grammar of
  a filter and the column's format. A `*` or a `?` in a term with no match type is a wildcard, whatever it was when the
  box was saved, and isn't listed for it. A value of a time in a box of an old document follows [Column filters and
  formats](#column-filters-and-formats).
- **An end of a time range** is read as a `where` term on the time field of its source is: see [Time
  ranges](#time-ranges).
- **A saved value of a parameter**, a default or a saved input, is a constant, and is read by the rules of the term that
  it lands in: see [Saved parameters](#saved-parameters).

Whatever is compiled gives its warnings and its hints as well as its refusals, and all are findings. See "What the
checker finds".

Which fields a tree is read against:

- A tree of a query pane, a view or a processor filter is of its data source. A processor filter that names no data
  source, and every retention rule, is of the stream store. A receipt rule is of the receipt rules' own fields.
- The terms of a table's conditional formatting rules, selection filter and table filters are of the table's columns.
  A column is a field of the type that the checker works out for it: that of its saved format where one is saved, and
  otherwise that of the format of its type, as [Column formats](#column-formats) says. So a column of datetimes with no
  format is a datetime field, as one with a Date Time format is. A column with no name is left out. A table filter can
  filter the table of an embedded query, and then takes that table's columns.
- The handlers of an embedded query that change its query are of its query's data source, whether the query is its own
  or a query document's. If that query uses `param()` or doesn't read, there is no data source, so no term can be told
  to be one of time and none is read.
- An embedded query that refers to a query document isn't checked with the dashboard, as the document is checked on its
  own.
- The fields of a data source are asked for once in a check, whether or not that fails.

What isn't read, as each is read when it is used or saved:

- a term that is disabled or under a disabled operator, and a disabled selection handler or conditional formatting rule;
- a value whose parameter has no saved value, as `${from}` that is given only when the search runs: see [Saved
  parameters](#saved-parameters) for the one case that is listed;
- a query or an expression with nothing in it;
- a tree with no data source and no fields.

Content templates have only text fields, so have no terms of time to read. A user's preference is not a document and has
no row: a zone in it is written in its new spelling at the upgrade, and the change is logged. See [Old
patterns](#old-patterns).

### What the checker finds

Each finding is of one part of one document. It has the document's type, name and UUID, where in the document the part
is, and the reader's message, in the words of Grammars' messages. It is one of three kinds.

| Kind | What it is |
|---|---|
| Can be fixed | A rewrite that the upgrade would make, as the part's document is still old: one that was imported from an old Stroom since the upgrade ran, or one that the upgrade couldn't read or save at the time. It has the old text and what it would become, and the warning that the rewrite carries, if it has one |
| Error | A part that doesn't read by the rules of this version, so fails when it is used, or one that passes the check and is known to fail on every row, as an old pattern that isn't a constant |
| Warning | A part that runs, where either it was rewritten and its result may differ, or it may not mean what its author meant, as where the old use was probably a mistake |

**A warning of the compiler is a finding.** Every warning and every hint that a query, an expression or a condition item
gives when it is compiled is a finding of kind Warning, in the compiler's words, and no list here limits them. Each has
a severity, which the compiler gives it and the finding keeps:

| Severity | What it is | Such as |
|---|---|---|
| Meaning | The part may find or show other than what its author meant | A datetime field compared with a date by `=`, which is true only at the start of the day, or by `<=`, which leaves out nearly all of the day, and the same with date-only text. Constant text of a time that the clocks skip or repeat. A datetime that is rounded by `1d` where the context zone isn't UTC. A key of doubles joined to a key of decimals. A constant of `=` that is finer than its field's store holds. A name in an embedded query that is both a column and a parameter |
| Advice | The part means what it says, and could be written better | `and` and `or` with no brackets between them. A `filter` that could be a `where`. The two-number form of `limit` in a query with fewer than two levels of grouping. Decimal places given for a long |

What the compiler refuses is an error, as below: arithmetic of constants that fails, as `1 / 0`, a blank zone that is a
constant, and a pattern with no braces that isn't a style, as a pattern of Java or `YYYY-MM-DD`, are each refused when
compiled, so are found by compiling. In an old document the upgrade rewrites a blank zone and a pattern of Java first:
see [Old patterns](#old-patterns).

A part is named as follows.

| Part | Named |
|---|---|
| A query | Nothing but the document |
| A document's time range and selection filter | `time range`, `selection filter` |
| A part of a dashboard's pane | `Pane 'Events', expression`; `Pane 'Events', column 'Count'`; `Pane 'Events', selection filter`. A pane with no name is named by its ID |
| A conditional formatting rule | `Pane 'T', conditional formatting rule 3`: its place among all the rules of its table, disabled ones counted |
| A selection handler | `Pane 'T', selection handler 2`. One of an embedded query that changes its query is `query selection handler 2` |
| A table filter's rule | The pane and the column's name, never the column's ID |
| A column's filter box, its include or its exclude | `Pane 'Events', column 'Count', filter`; `include 2`; `exclude 1`, the number being the line |
| A column's format, and a tick of a column | `Pane 'Events', column 'Time', format`; `Pane 'Events', column 'Time', tick 2` |
| A parameter of a rule or a report, and a saved value of a parameter | `parameter 'User'` |
| A retention or receipt rule | `rule 3 'Name'` |
| A processor filter | The filter's ID and its pipeline, then `expression` or `time range` |
| A view's filter | `filter` |

**Errors** are:

- A query or an expression that is refused. Every refused column of a table or a query is listed, by the column's name,
  not only the first.
- A saved use of a time that has no rewrite and no longer reads, each named with its rule below: a number on a datetime
  field in a `where` or a time range, a constant that neither the old reader nor the new one reads, a size of old
  rounding that has no form, a pattern of Java with a letter that has no placeholder or that isn't a constant, a time
  zone that has no spelling, and a window whose offset has no form, which is one of a size of months or years only, as
  `by 1M offset -1d` and `by 1M offset 36h`: a size in `d` or `w` is written as a duration where its offset needs it.
- A field of a source that only gives text, as an extraction or a CSV, that is used as a number or a boolean. Such a
  field is declared text, so the use is refused when compiled, where it was checked row by row. It is listed with the
  cast that it needs, where the rewrite of [a cast of a text field](#the-other-rewrites) doesn't add the cast. The
  findings of one document for this are together. One that is used as a datetime or a duration follows [Text compared as
  a date](#old-date-and-datetime-text).
- An analytic rule or a report whose query has a parameter with no default. One is refused when it is saved, as a
  processor filter's is, so one that was saved before is listed here, first on the screen as its rule or report has
  stopped: it fails at its next execution, and at each one until it is put right, with the reason, which names the
  parameter, in its execution history. It is never run with the condition left out.
- Anything else that was saved and is now refused, in an enabled rule or report, is the same: the rule or report fails
  at its next execution, with the reason in its execution history, and is listed first.
- A processor filter, a retention rule or a receipt rule that was saved with a parameter that has no default, or with a
  typed term of the wrong kind. Such a tree has no search to refuse, so it matches nothing, and is logged.
- A typed term whose value is not of a kind that fits its field. It is refused when the search starts.
- A column's saved filter box, or a line of its include or exclude, that doesn't read. The table shows no rows until it
  is put right.
- An enabled term with nothing written for its value, and no parameter. It matches nothing where it is used.
- An untyped *between* that hasn't two values, or whose first value is after its second, as a search refuses it. Equal
  ends are allowed.
- A comparison with a written null, which is refused, where the rewrite of [a written null](#the-other-rewrites) doesn't
  mend it, as `x < null()`, or `x = null()` in a `where`.
- A document that can't be read, or whose parts can't be given. The finding gives the reason, or the kind of failure
  where there is no message, and the rest are still read. A store whose documents can't all be read is a finding with no
  document. A document that is no longer there is left out.
- A document that was fixed but couldn't be saved, as it was changed meanwhile. See "What a fix saves".

**Warnings** are:

- Every warning and hint of the compiler, with its severity, as above.
- Every rewrite of a saved time that is made and whose result may differ, and every saved use of a time that is left and
  whose meaning changed, each named with its rule below. Among them are a constant that old Stroom never read and that
  now reads, a zone that is written as the place that it links to, `formatDuration(d)`, a size of old rounding that is
  counted on the local clock, and a window whose starts differ in some zones.
- A condition with `and` and `or` and no brackets between them, in a query or an expression. It is advice, as the
  condition reads as it always did, and nothing saved is rewritten for it. The warning quotes the condition and gives
  the brackets that it is read with. A query that uses `param()` has these warnings too.
- An old term that is left untyped and would find other rows once typed, with why. See "Typing an old term".
- A condition of a saved `where` whose meaning changed and has no exact rewrite. See "A `where` saved before these
  rules".
- A table builder rule that groups by a column of `any`. Its store keeps the keys that it was built with, so a value can
  be in two groups, and the rule is to be built again. See Sorts, grouping and joins.
- A column whose format is Date Time, and whose expression is text, `any` or of a type that isn't known, as the format
  no longer reads a number as milliseconds. See the rewrite of [millisecond columns](#the-other-rewrites).
- A column whose format is Number, and whose expression is a boolean, `any` or of a type that isn't known, as the format
  no longer reads a time or a boolean as a number.
- A column filter or a conditional formatting rule of a column that is so rewritten or listed, whose value is a bare
  number. It is not rewritten, as the number may have meant either.
- A tree whose data source's fields couldn't be read: "Its terms of time weren't checked", with the reason. The check is
  then not complete.

A warning of a meaning that changed is given only for an old document, by its version. It is worked out from the old
form at the upgrade, and is kept: see [Warnings and versions](#warnings-and-versions). A document of the new version
means what it says.

**A `where` saved before these rules.** StroomQL writes a `where` as typed terms, so a condition of a saved query, of a
rule and a report above all, would mean other than it did. The checker reads each `=`, `!=` and `in` of such a `where`
with the types of its `from`, and finds these. A condition on a field of a time follows the rules of saved times, below.

| The condition | Before | Now | The checker |
|---|---|---|---|
| `=` on text that isn't analysed, with a `*` or `?` in its value: `UserId = 'test*'` | A wildcard | The character | Rewrites it to `like`: see [the other rewrites](#the-other-rewrites) |
| `!=` or `in` with a `*` or `?` in a value | A wildcard | The character | Warns, naming `like` and `not like` |
| `=`, `!=` or `in` on text with letters, where the source ignored case, as the feed of the Meta Store | Case ignored | Case matters | Warns, naming `=~`, `!~` and `in~` |
| `!=`, or a condition under a `not`, where the source found the rows with no value of the field | Found them | Never finds them | Warns, naming `is null` |
| `=` on an analysed field of an index | Found a word of the value, by the index's own parser | The whole value, exactly | Warns, naming `has` and `contains` |

- A condition that finds the same rows either way, as `=` on text with no letters and no wildcard on a field that isn't
  analysed, is not listed.
- Where the types of the `from` can't be had, as in a query that uses `param()` for its data source, the condition is
  listed as a warning that says so, with all that may apply.
- The rewrites to `=~` and to `has` are not made, as neither is exact: a store's own way of ignoring case can differ
  from StroomQL's one folding, as where it ignores accents too, and an index's parser read more than words.

Each rewrite is made, and the part is then checked as rewritten, so that what a rewrite mends isn't found as well.
Findings are in the order of document, with those of no document first.

What the checker doesn't list is a part that still reads and whose meaning changed in a way not named in this section.
For a date, a time, a duration, a pattern, a zone and a window there is none, but for the [accepted
differences](#outcomes), which are named. The others are in `BREAKING_CHANGES.md`, and are these.

- A sort of text in StroomQL, which now has case, and the place of nulls and of numbers held as text in any sort.
- Arithmetic with a null, `1 + 2` being a long, and `round()` of a half, which now goes away from zero.
- The Number format's rounding of a half and its separators, and a column with no format, which now takes the format of
  its type.
- `in ('a b', 'c,d')` in a saved `where`, which was split at the comma and at the space, and is now two values.
- An escape in text, as `'a\nb'`, which was `anb` and is now a line break.
- A saved filter box with `a and b or c`, which was `(a and b) or c` and is now `a and (b or c)`.
- A cast whose result changed and is not refused: `toBoolean(x)` of text that is neither `true` nor `false`, and
  `toInteger()` of a number out of its range. Each is now null, and is counted in the search's report of casts that gave
  null. A cast of text that holds a datetime or a duration follows [Datetimes and durations as
  numbers](#datetimes-and-durations-as-numbers).
- A comparison in an expression whose result changed and is not refused: `null() != 5`, which is now null, a float
  within a millionth of another, which is no longer equal to it, `'10' < '9a'`, which is now by the text, and the long
  `5` and the double `5`, which are now one group.
- A null in `+`, in a form of several arguments other than `max(a, b)` and `min(a, b)`, and in a total, and an error in
  a total, each of which old Stroom treated otherwise. The rewrites of times are for type and unit only.

### Outcomes

Saved queries are rewritten when Stroom is upgraded, so that the result of each stays as it was. Every old name, literal
and pattern of a time is dealt with by a rule of this section and those after it. What can't be rewritten exactly is
listed on the Saved Query Problems screen for a person to put right.

**Every saved use has an outcome.** A saved use that no rule here covers is listed on the Saved Query Problems screen:
as an error if it won't pass the check, and otherwise as a warning. Nothing is left without an outcome.

Each saved use has one of three outcomes.

| Outcome | Where |
|---|---|
| An error | The upgraded query won't pass the check, or is known to fail on every row, as a pattern that isn't a constant does |
| A warning | The query runs, and either its result may differ or the old use was probably a mistake |
| A silent rewrite | The four cases below, and no other |

- Errors and warnings are listed on the Saved Query Problems screen.
- **A rewrite that warns is still made**, so that the query runs.
- **A rewrite is silent in four cases only**, as the upgrade can't know the zone that a query will run in.
  1. The new form equals the old in every zone, under the rules of today's tz database.
  2. It differs only where the old result was a fault.
  3. It differs only in named zones, of three kinds (tz database 2026f): a zone whose clocks change by other than a
     whole hour, or at a time not on the hour, which are Lord Howe Island and the Chatham Islands; a zone whose midnight
     repeats, as Havana; and a zone whose midnight is skipped, as Beirut.
  4. It differs only in data that the upgrade can't see, as the text of a field.
- Each such difference is recorded beside its rewrite, and the fourth by name, as an accepted difference.
- **A difference in widely used zones always warns**, with one named exception, where only the text that is shown
  differs: see [Datetimes shown with no format](#datetimes-shown-with-no-format).

**The accepted differences** are these, and no other. None is a row on the screen. Each is in `BREAKING_CHANGES.md` and
in the user's guide.

| Named | What differs | See |
|---|---|---|
| The named zones | Old rounding on Lord Howe Island and the Chatham Islands, on a day whose midnight repeats, as in Havana, and on one whose midnight is skipped, as in Beirut | [Old rounding to a unit](#old-rounding-to-a-unit), [Old rounding to a size](#old-rounding-to-a-size) |
| Old lenient text in a field | A row whose text has a point with no digits, an hour of 24, a day that the month lacks or a year outside 0001 to 9999 was read, and is now an error for the row. Text with more than three digits of a second was cut, and is now kept | [Old date and datetime text](#old-date-and-datetime-text) |
| Old duration text in a field | A row whose text the old `parseDuration()` or `parseISODuration()` read, and the reader of durations doesn't, is now an error for the row: a fraction, `1.5h`, a space before the unit, `5 m`, and ISO text with a date part, `P1D`, or with a sign inside, `PT-1H`. A saved constant of these is rewritten, so only the text of a field differs | [Old names](#old-names) |
| Parts of a millisecond | A part finer than a millisecond that arrives other than in a saved constant or a saved pattern is now kept | [Old date and datetime text](#old-date-and-datetime-text) |
| Casts of date text in a field | A cast of a text field no longer reads a datetime or a duration in it | [Datetimes and durations as numbers](#datetimes-and-durations-as-numbers) |
| Text fields compared as dates | Two text fields that both read as times were compared by instant or by length, and are now compared as text | [Old date and datetime text](#old-date-and-datetime-text) |
| Datetimes shown with no format | A datetime with no format function was fixed text in UTC, and is the default form in the context zone | [Datetimes shown with no format](#datetimes-shown-with-no-format) |
| Durations shown with no format | A duration with no format function was one unit, scaled and rounded, as `1.5h`, and is the short form, `1h30m` | [Datetimes shown with no format](#datetimes-shown-with-no-format) |

### Warnings and versions

- **A rewrite that warns is recorded with what it replaced**, and stays listed until a person dismisses it. A later
  check can't find it again, as the rewritten text is good text of the new version.
- **A warning that can be known only from the old form is worked out at the upgrade and stored**, with or without a
  rewrite. A constant that old Stroom never read and that now reads is left as it is, and its meaning changes; nothing
  in the new text says so.
- **Every document carries the version of the language that it is written in.** One with no version, or one that is
  imported from an old Stroom, is old.
- **The upgrade is run once for each document, and never on one that carries the new version.** Some old forms are good
  new forms with another meaning: `parseDate(x)`, `stDev(x)`, `formatDuration(d)` and `window Time by 1d` each read in
  both. Typed afresh in a document of the new version, none is ever rewritten, and none is a row of kind Can be fixed.
- How this is done is in `stroom-query/SAVED_QUERY_PROBLEMS_DESIGN.md`.

### Stroom before these rules

What the rewrites keep is what Stroom did before these rules, at commit `3d7f4ca611` of 23 November 2026. It was read
from the code, and not run. Stroom then had no date type, no period type and no typed values in a `where`: every
datetime was a number of milliseconds since 1970, and the value of a term was kept as text and read again by each data
source.

- **Numbers.** A datetime and a duration were each a number of milliseconds, and were used as numbers freely.
  `toLong(Time)` gave milliseconds, `Time > 1700000000000` in `eval` compared with them, and `End - Start` was a plain
  number. There were no epoch functions, and none was needed.
- **A StroomQL `where`** had one bare datetime literal, `2024-03-01T00:00:00.000Z`, with milliseconds and an optional
  `Z`. Every other date or datetime was text in quotes. Text in quotes, and a bare number, passed the check and went
  unread to the data source, so a mistake showed only when the search ran.
- **An expression tree**, and text in quotes in a `where`, were read by each data source, which took ISO text with a
  time, with or without an offset. Date-only text, a space in place of the `T`, a year and month alone, and a number, as
  milliseconds or `now() - 1000`, were not read, and the search failed.
- **Zones.** Text with no offset was read in the user's zone. It was read in UTC on the sources that read in UTC, and in
  an analytic rule of any kind, or a report, which had no user.
- **Relative terms** took `now()`, the date points `second()` to `year()`, and signed steps in the units `s`, `m`, `h`,
  `d`, `w`, `M` and `y`. Date points were in UTC, so `day()` was midnight in UTC, and not the user's. After `now()` or a
  date point, `d` and `w` were 24 and 168 hours, and `M` and `y` stepped the calendar of UTC. A step after absolute text
  went by the zone of that text.
- **Field types.** There was no type of a day: `Date` was a datetime in milliseconds.
- **Durations** were milliseconds. In `eval` the units were `ms`, `s`, `m`, `h` and `d` only, so `1w`, `1M` and `1y`
  failed there, though they worked in a `where`. There was no period.
- **Zones differed by place.** `day()` and rounding in `eval` used the user's zone, and `day()` in a `where` was UTC.
  `parseDate()` and `formatDate()` were in UTC unless they were given a zone. A rule or a report ran in UTC throughout.
- **Arithmetic and comparison.** A datetime with a duration added or taken away was a datetime, and a datetime less a
  datetime was a plain number. A datetime or a duration compared with any number, and with each other, without error.
  `+` with any text joined text.
- **Text was read as a time widely.** Text that was compared with a datetime or a number in `eval`, or in an expression
  in `having`, was silently read as a number, a datetime or a duration. A term on a field that was neither a datetime
  nor a number tried a datetime, then a number, then text.
- **There were three readers of ISO text**: one for the text of a `where` term, and of a `filter` term or a `having`
  condition that was read as one; a lenient one for `eval`, and for an expression in `having`; and `parseDate(x)` with
  no pattern, which read one fixed form. The [reader of datetimes](#the-reader-of-datetimes) takes all that any of the
  three read, but for five things: an hour of 24; a day that the month doesn't have; a point with no digits after it, as
  `2024-03-01T10:00:00.Z`; a year that isn't four digits; and an offset that disagrees with its zone in brackets. The
  outcome of each is in [Old date and datetime text](#old-date-and-datetime-text).
- **Dashboard inputs and parameters** were text: `${param}` was replaced in the text of the term before it was read, and
  a Date Time input wrote ISO text in the user's zone.
- **`stDev()` and `variance()`** were of a population: they divided by the number of values.

What the upgrade keeps follows from these.

- Text in quotes against a datetime field was the usual form, and was read by the type of the field. It still is, so it
  stays as it is written, and is now checked when the query is compiled.
- Date-only text against a datetime field, read as the start of that day, is new: it failed in a `where`, and in `eval`
  it was not read. A saved one follows [Constants that were not read](#constants-that-were-not-read).
- The bare literal is rewritten to `datetime('…')`, as there is no literal of a datetime.
- Saved text with no offset on a source that read it in UTC would now be read in the context zone, so it is given its
  `Z`.
- A saved `now() - 1d` and `day() - 1w` were 24 and 168 hours, which a duration still is. A saved `now() - 1M` and
  `- 1y` were steps of the calendar of UTC. As periods they would step the calendar of the context zone, so the rewrite
  keeps the step in UTC.
- `day()` in a `where` was in UTC and `day()` in `eval` was in the user's zone, which the context zone makes one. A
  saved `where` term with `day()` would move by the offset of the zone, so the rewrite keeps it in UTC.
- A saved `Date` with a duration is not touched by the refusal of a date with a duration, as those fields are datetimes.

### Upgrading saved times

The rules of this section say, place by place, how a saved use of a time is upgraded. The sections after it have the
rewrite of each old name, of old rounding, of a time used as a number, of old text and of old patterns.

#### Saved rules and reports

A rule or a report had no user: everything in it, in every clause and in its time range, ran in UTC. That is so for an
analytic rule of any kind, streaming, scheduled or table builder, and for a report.

- **An upgraded rule or report keeps UTC as its context zone**, so its result doesn't change. See [Rules and
  reports](#rules-and-reports).
- **Inside a rule or a report no rewrite adds `'UTC'` to stand for an old default.** A rewrite that is written with
  `'UTC'` elsewhere is written with no zone there: `day()` in a `where` becomes `startOfDay()`, `now() - 1M` becomes
  `now() - P1M`, and `parseDate(x)` becomes `parseDatetime(x)`.
- A zone that the saved text or a saved argument itself carries is written as it is everywhere else, a blank constant
  zone, which becomes `'UTC'`, included.
- Every other rewrite applies.

#### Z by data source

Saved constant text with no offset in a `where` was read by the data source, in either form of query, as StroomQL passed
the text of a `where` through unread.

- **The sources that read in UTC** are the Meta Store, annotations, processor tasks, index shards, credentials,
  reference data and the task list. They were given no zone.
- There the text would now be read in the context zone, so the upgrade writes it with `Z` after it, as
  `'2024-03-01T00:00:00Z'`. The rewrite is exact and silent.
- The rule goes by the data source, in either form of query, an expression tree or StroomQL.
- On any other source the text was read in the user's zone, as it is now, and is left.
- An analytic rule of any kind, or a report, read it in UTC too, and needs no rewrite, as UTC stays its context zone.
- Without the rewrite, a result would change only where a user's zone is now the context zone.

#### Date points and rounding

- **Date points, and the steps after them, in a `where` were in UTC**, and are rewritten with `'UTC'`: see [Old
  names](#old-names). The rule is for these only: a step after absolute text goes by the zone of that text. See [Old
  date and datetime text](#old-date-and-datetime-text).
- **The old rounding functions could not be in a `where` or a `filter`**, so rounding ran only in `eval`, in `select`
  and in an expression in `having`, always in the user's zone, and its rewrites take no zone.
- To set the whole query to UTC would be wrong, as the old `day()` and rounding in `eval` used the user's zone.
- In a rule or a report they ran in UTC, which stays its context zone.

#### Filter and having

A `filter` term was read as a `where` term was. So was a `having` condition whose right side is only constant text,
numbers, `param()`, date points and steps.

- Each was read by the old reader of `where` text: strict ISO, date points and steps in UTC, and text with no offset in
  the user's zone on every data source, or in UTC in a rule or a report.
- **Each takes the rewrites of a `where`, other than the `Z` by data source**, which is never given to a `filter` or a
  `having` term.
- **A bare number is the one other difference.** In a `filter` or a `having` term on a column of datetimes or durations
  it ran, compared as milliseconds, where in a `where` term it failed. So it takes the rule of numbers,
  `fromEpoch(n * 1ms)` or `n * 1ms`, exact and silent: `having Time > 1700000000000` becomes
  `having Time > fromEpoch(1700000000000 * 1ms)`. See [Datetimes and durations as
  numbers](#datetimes-and-durations-as-numbers).
- On a column that had been given the Date Time format the old term failed, and it is listed as an error, as in a
  `where`.
- Any other `having` condition was an expression, and takes the rewrites of `eval`.

#### Datetimes shown with no format

A datetime that was shown with no format function, as in a column of the General format, a download or a list, was fixed
text in UTC with three digits of a second, as `2024-03-01T10:00:00.000Z`. It is now the default form in the context
zone, with its offset: see [Display and formatting](#time-zones-and-offsets-in-output).

- Nothing is rewritten. The instant is the same, and the new text reads back to it, so this is a named accepted
  difference: datetimes shown with no format.
- It is the one difference in widely used zones that carries no warning, as only the text that is shown differs.
- **A duration that was shown with no format function** was one unit, scaled and rounded, as `1.5h`, and is now the
  short form, `1h30m`. Nothing is rewritten here either, as no function was written. The value is the same, and the new
  text is exact, where the old was rounded, and reads back. So this is a named accepted difference too: durations shown
  with no format. A `formatDuration(d)` or a `toString(d)` that was written is a saved use, and is listed: see [Old
  names](#old-names).
- A saved tick of such a column holds the old text, and is rewritten: see [below](#column-filters-and-formats).

#### Column filters and formats

- **A value that is saved in a column's filter box, or in a conditional formatting rule, and that old Stroom read as a
  term** is a saved constant in a `filter` term, and takes the rewrites of a `filter`: see [Filter and
  having](#filter-and-having).
- **A date point in it always becomes `startOf…('UTC')`**, whatever the column's format: `day() - 1w` becomes
  `startOfDay('UTC') - 1w`. Inside a rule or a report no zone is written, as [above](#saved-rules-and-reports).
- **Saved text with no offset in a box on a column whose format names a zone** was read in the user's zone, and not the
  format's, and is now read in the format's. It is listed as a warning.
- **Old boxes matched text by default**: contains, and `^`, `$`, `~` and matches of a regular expression. The text was
  the fixed old text of the value: for a column of datetimes the text in UTC, and for a column of durations the old
  text, as `1.5h`. A saved value of a box or of a formatting rule that old Stroom matched as text against a column of
  datetimes or durations is always listed. It is a warning where the new box reads it, and it is written with `Z` or
  `'UTC'` where that keeps the old meaning in UTC. It is an error where the new box doesn't read it.
- **A saved tick holds the shown text of a value.** Where the shown text of a column changes, as it does for a duration
  in its default form and for a datetime with no format, the tick is rewritten to the new shown text of the value that
  the old text reads, and is always listed as a warning.
- **A Date Time column format holds a pattern of Java and a zone.** Its pattern is converted as any old pattern is, and
  is listed as an error where no form exists. Its zone goes by the rule for the spellings of zones. See [Old
  patterns](#old-patterns).
- **The Duration column format is new with these rules**, so no old document has one, and none is rewritten.
- **A zone and a date pattern in a user's preference** go by the rules for the spellings of zones and for old
  patterns too. A preference has no row on the Saved Query Problems screen, so each is written in its new form at the
  upgrade and the change is logged. A pattern that has no new form becomes the default, which is logged as a warning.

#### Saved constants

A constant that old Stroom read is rewritten to its old value: see [Old duration constants](#old-names), and [Old date
and datetime text](#old-date-and-datetime-text). One that it did not read goes by the next rule.

#### Constants that were not read

A constant that old Stroom did not read is one whose search failed, or whose text sorted last in a comparison.

- **If the new reader of the field's type reads it as it stands, it is left as it is and listed as a warning**, as its
  meaning changes from never matching to a real comparison. So date-only text in a `where`, as `Time > '2024-03-01'`,
  and `'1h30m'` against a duration are each left, with the warning.
- **Otherwise it is listed as an error**, with no rewrite.
- **A number is never a datetime**, so a bare number in a `where` term, or in a time range, on a datetime field is
  listed as an error. Its message can name `fromEpoch(n * 1ms)`.
- In a `filter` or a `having` term a bare number was read, and is rewritten: see [Filter and
  having](#filter-and-having).

#### Saved parameters

A saved value of a parameter, a default or a saved input, is a constant. It takes the rules of the term that it lands
in, the `Z` by data source included. A term on a source that read in UTC whose value arrives only when the search runs
is listed as a warning, and nothing is rewritten.

#### Window clauses

**Sizes.** In a `window` clause, a size, an advance or an offset in `d`, `w`, `M` or `y` becomes `P…D`, `P…W`, `P…M` or
`P…Y`, as old windows of these sizes followed the local calendar: `window Time by 1d` becomes `window Time by P1D`. One
in `ms` to `h` stays a duration. Either is silent where the new count gives the same starts in every zone, as `by 1d`
and `by 5m` do.

**A size in days.** A window whose size was written in `d` was counted from 1 January 1970, and the new count is from
Monday 5 January 1970, four days later: see [Counting multiples](#counting-multiples). So a size of n days takes an
offset that keeps its starts. The old windows started on the wall clock at the multiples of a days from 1 January 1970,
where a is the advance in days, or n if there is no advance, and the new ones start at the multiples of a days from the
Monday. So the window becomes `by PnD offset PkD`, where k is (a − (4 mod a)) mod a: the 4 days to the Monday, with k
more, are a multiple of a.

| Saved | Becomes |
|---|---|
| `by 1d`, `by 2d`, `by 4d` | `by P1D`, `by P2D`, `by P4D`, as k is 0 |
| `by 3d` | `by P3D offset P2D` |
| `by 7d` | `by P7D offset P3D` |
| `by 7d advance 1d` | `by P7D advance P1D`, as a is 1 and k is 0 |
| `by 6d advance 3d` | `by P6D advance P3D offset P2D`, as a is 3 |
| `by 1w` | `by P1W`. A size in `w` was already counted from Monday 5 January 1970, as the new one is, so it takes no offset. |

Each is exact and silent.

**A saved offset beside a size in `d` or `w` that becomes a period** combines with k, which is 0 for a size in `w`.
For a size in `w`, a is the advance, or the size if there is none.

- One in days or weeks is added to k, and the sum is reduced mod a, exact and silent: `by 7d offset 1d` becomes
  `by P7D offset P4D`.
- One in `ms` to `h` is first made the positive offset, less than a, that gives the same windows, as below.
- Where k, so reduced, is 0, and the offset is less than 24 hours, the size stays a period and the offset stays as it
  is, as the reading of a clock: `by 7d advance 1d offset 1h` becomes `by P7D advance P1D offset 1h`, and
  `by 2d offset 6h` becomes `by P2D offset 6h`. It is exact and silent, as the old windows started at that time on the
  local clock too. See [Windows](#windows) for the rules of such an offset.
- Where k isn't 0, an offset in `ms` to `h` can't be written beside a size that is a period, as a shift of both days
  and a time of day is a named limit of `window`. So the size is written as a duration, at 24 hours a day, and the
  window follows the rule of a window whose new size is a duration, below: `by 7d offset 1h` becomes
  `by 168h offset 73h`.
- Where the offset is 24 hours or more, it can't be written beside a size that is a period either, whatever k is, as
  the reading of a clock is below `24h`. The size is written as a duration in the same way: `by 1w offset 30h` becomes
  `by 168h offset 30h`, and `by 2d offset 30h` becomes `by 48h offset 30h`, with the added offset of that rule for a
  size in `d`, which is nothing for `48h`.
- A window that is sent down the route of a duration for its offset is silent in a rule or a report, and carries a
  warning elsewhere, as that rule says.

**A saved offset that is negative, or isn't less than its size**, is now refused. It is rewritten to the positive
offset, less than the size, that gives the same windows, wherever that is exact, and silently. Beside a size in `ms` to
`w` it always is, as those windows were counted in whole multiples of a, so the offset is reduced mod a:
`by 1d offset -6h` becomes `by P1D offset 18h`. Otherwise it is listed as an error, which happens only beside a size of
months or years.

**An offset in `ms` to `h` beside a size of months or years** stays as it is where it is from `0s` up to, and not
including, `24h`, as the reading of a clock: `by 1M offset 6h` becomes `by P1M offset 6h`.

**A window whose offset has no form** is so of a size of months or years only, and is listed as an error. There are two
kinds: an offset that counted back from the first of the month, as `by 1M offset -1d`, which no day of the month gives
in every month, and one in `ms` to `h` of 24 hours or more, as `by 1M offset 36h`, which is a shift of both days and a
time of day. A size in `d` or `w` always has a form, as it can be written as a duration.

**An offset of days beside a size of months or years** becomes a period of days, as `by 1M offset 14d` becomes
`by P1M offset P14D`. A window started in every month that is a multiple of a, where a is the advance, or the size if
there is none. The old start was the first of that month with that many days added, and the new one is that day of the
month or of the year, held to the end of a month that lacks it. The two are the same wherever every month that a window
starts in has the day at the same count. So the threshold goes by a, and not by the size: fewer than 28 days where a is
in months, and fewer than 59 where a is in years. There the rewrite is exact and silent. Otherwise, as for
`by 1M offset 30d` and for `by 1y advance 1M offset 30d`, whose windows start in every month, the rewrite is made and is
listed as a warning.

**A size in `d` or `w` with an advance in `ms` to `h`** doesn't become a period either, as an advance that is a duration
is refused beside a size that is a period. The size is written as a duration: `by 1d advance 1h` becomes
`by 24h advance 1h`, and `by 1w advance 1h` becomes `by 168h advance 1h`.

**A window whose new size is a duration** has one rule, whether it is a size in `ms` to `h` or a size in `d` or `w` that
is written as a duration for its advance or for its offset. An advance in `d` or `w` beside such a size is written in
hours too, at 24 hours a day.

- The windows start on the multiples of a, where a is the advance, or the size if there is none.
- The old count of these was from the start of 1 January 1970, and the new count is from Monday 5 January 1970, 96 hours
  later. So the window takes an added offset that keeps the old starts: (a − (96h mod a)) mod a. `by 7h` becomes
  `by 7h offset 2h`, and `by 7d advance 7h` becomes `by 168h advance 7h offset 2h`.
- The added offset is 0, and none is written, wherever a divides 96 hours, as `1h` and `5m` do.
- A size that was written in `w` was already counted from that Monday, and takes no added offset.
- A saved offset in `d` or `w` is first written in hours, at 24 hours a day. A saved offset is added to the added
  offset, and the sum is reduced mod a: `by 7h offset 1h` becomes `by 7h offset 3h`, `by 7d advance 7h offset 1h`
  becomes `by 168h advance 7h offset 3h`, and `by 7d offset 1h` becomes `by 168h offset 73h`, as the added offset of
  `168h` is `72h`. Beside a size in `w` it is kept as it is. The offset then follows the rules of an offset.
- **In a rule or a report**, which ran in UTC, this keeps the old starts, and is silent.
- **Elsewhere it carries a warning**, as `by 1h` does, other than where the starts are the same in every zone, as for
  `by 5m`. The old count of a size in `ms` to `h` was from midnight in the standard time of the zone, and the old
  windows of a size in `d` or `w` were days of the local clock that started on local hours. The new ones are counted on
  the timeline, from hours of UTC: see [Rounding](#rounding). The two differ in zones whose offset isn't a multiple of a
  and, for a size in `d` or `w`, where the clocks change.

**A join's `within`** was a step on a clock of UTC, and now steps in the context zone: see [Windows](#windows). There
`d` and `w` were 24 and 168 hours, and stay durations, exact and silent. `M` and `y` become `P…M` and `P…Y`, with a
warning. Inside a rule or a report the warning isn't given, as UTC stays its context zone and the step is unchanged.

#### Time ranges

A saved time range is the from and to text of a dashboard, a query, an analytic rule or a report. It became `where`
terms on the time field of its source, so it was read as a `where` term on that source is, in UTC on the sources that
read in UTC, and takes the same rewrites, the `Z` included. The time range of a rule or a report needs no rewrite of its
zone, as UTC stays its context zone.

### Old names

Each old name of a function of time, with what a saved use of it becomes. The names that Stroom didn't have before these
rules, as `ago()`, `toDate()`, `toDateTime()`, `toDuration()` and `humanDuration()`, are in no saved document of old
Stroom, so have no rule here: each is refused, with its hint, as [Grammars](#messages) says.

| Function | Before these rules | Becomes |
|---|---|---|
| `formatDate(x[, pattern[, zone]])` | Of a datetime, with a pattern of Java, in UTC unless it is given a zone | `formatDatetime()`: see [Old patterns](#old-patterns). The name then formats a date. |
| `parseDate(text[, pattern[, zone]])` | A datetime, with a pattern of Java, in UTC unless it is given a zone | `parseDatetime()`: see [Old patterns](#old-patterns). The name then reads a date. |
| `parseISODuration(text)` | Milliseconds, read as ISO 8601 with days of 24 hours | Given text from a field, `parseDuration(text)`. Text that it read, but that the [reader of durations](#reading-text) doesn't, is now an error for the row, as a date part, `P1D`, or a sign inside, `PT-1H`. A part of a millisecond was cut, and is now kept, and the short form, which was an error, is now read. A constant is written as a duration literal: see below. |
| `formatISODuration(d)` | ISO 8601 text, from milliseconds, with a sign on each part, as `PT-1H-30M` | `formatDuration(d, 'iso')`. Given text, `formatDuration(parseDuration(x), 'iso')`, and given a number, `formatDuration(n * 1ms, 'iso')`. What it writes differs for a negative, `-PT1H30M` for the old `PT-1H-30M`, and for a part of a second, `PT1.500S` for the old `PT1.5S`, so each use is listed as a warning. |
| `parseDuration(x)` | Milliseconds, from text of one number and one unit, from ISO text, or from a number | The name stays. A number is rewritten to `n * 1ms`. A constant is written as a duration literal: see below. Text from a field that it read, but that the reader of durations doesn't, is now an error for the row, as a fraction, `1.5h`, a space before the unit, `5 m`, or ISO text with a date part, `P1D`. Old ISO text was cut to the millisecond: `PT0.0005S` was 0, and is now `500us`. |
| `formatDuration(d)` | One unit, scaled and rounded, as `1.5h`, `20h` or `999ms` | The name stays, and now gives the short form, as `1h30m`. No pattern writes the old rounded text, so every saved use is listed. It is a warning and not an error, as the query still runs. The old function also took text and a number: text is rewritten to `formatDuration(parseDuration(x))`, and a number to `formatDuration(n * 1ms)`, each with the same warning. |
| `second()`, `minute()`, `hour()`, `day()`, `week()`, `month()`, `year()` with no argument | The start of the current unit, in UTC in a `where` | `day()`, `week()`, `month()` and `year()` become `startOf…()`, with `'UTC'` in a `where`, as `startOfDay('UTC')`, and with no zone in `eval`. `hour()` becomes `startOfHour('UTC')` in a `where`, and in `eval` the form that `floorHour()` has, `now() - timeOfDay(now()) % 1h`. `second()` and `minute()` become `floor(now(), 1s)` and `floor(now(), 1m)`, which take no zone. The forms of `eval` have the accepted differences of the old rounding functions. The old names with no argument are then refused, with the new spelling as the hint, so the old `day()`, the start of today, is never read as the new `day(x)`, the day of the month. |
| `floorDay()`, `ceilingHour()`, `roundMonth()` and the like | Rounding to a unit | `floor…()` and `ceiling…()` become `floor()` and `ceiling()` with the size that is a period, `P1D`, `P1W`, `P1M` or `P1Y`, as they counted on the local calendar. Hours, minutes and seconds have no size that is a period, and the old `round…()` is not `round()`: see [Old rounding to a unit](#old-rounding-to-a-unit). |
| `floorTime(x, size)`, `ceilingTime(x, size)`, `roundTime(x, size)` | Rounding to a size that is given as ISO text, as `'PT5M'`, counted on the local clock of the user's zone | By the size: see [Old rounding to a size](#old-rounding-to-a-size) |
| `isWeekend(Time)` | True on a Saturday or a Sunday in the user's zone | `dayOfWeek(Time) >= 6` |
| `toString(Time)`, and a datetime joined to text | The fixed form `2024-03-01T10:00:00.000Z`, in UTC, always with three digits of a second | `formatDatetime()` with the fixed pattern that the old `formatDate(x)` gets: see [Old patterns](#old-patterns). A datetime that is joined to text becomes that call joined to the text. `toString()` of a datetime, and a datetime joined to text, are then refused, with the hint `formatDatetime(x)`. |
| `toString(Elapsed)`, and a duration joined to text | One unit, scaled and rounded, as `1.5h`: the text that the old `formatDuration(d)` gave | `formatDuration(Elapsed)`, which gives the short form, as `1h30m`. A duration that is joined to text becomes that call joined to the text. No pattern writes the old rounded text, so every saved use is listed as a warning, as the old `formatDuration(d)` is. `toString()` of a duration, and a duration joined to text, are then refused. |
| `toLong(Time)` and the other casts, and a datetime or a duration used as a number | Milliseconds, as a number | `sinceEpoch()`, `fromEpoch()` or a unit: see [Datetimes and durations as numbers](#datetimes-and-durations-as-numbers) |
| `now() - 1M`, `- 1y` and other steps of the calendar in a `where` | A step of the calendar in UTC | `addPeriod()` with `'UTC'`, as `addPeriod(now(), -P1M, 'UTC')`, which is exactly the old step. A run is rewritten step by step in the order that it is written: `now() - 1d1M` becomes `addPeriod(now() - 1d, -P1M, 'UTC')`. The old short forms of a month and a year are then refused, each with its period as the hint. |
| The bare literal `2024-03-01T00:00:00.000Z` | A datetime | `datetime('2024-03-01T00:00:00.000Z')`. With no `Z`, in a `where`, it becomes `datetime('2024-03-01T00:00:00.000')` and is then treated as saved text with no offset, the [`Z` by data source](#z-by-data-source) included. In `eval` it never ran. Bare datetimes are then refused. |

- **Inside a rule or a report** each `'UTC'` of this table that stands for an old default is left out, as [Saved rules
  and reports](#saved-rules-and-reports) says: `startOfDay()`, `startOfHour()` and `now() - P1M`.
- **`formatDate()` and `parseDate()` change their meaning**, from a datetime to a date. That is safe, as an old use
  can't pass the check unnoticed: see the end of [Old patterns](#old-patterns).
- **`typeOf()`.** `typeOf(Time)` gave `date`, and now gives `datetime`. A saved test of it against constant text with
  `=`, `!=` or `in`, as `typeOf(Time) = 'date'`, is rewritten to `'datetime'`. Any other use of its result is listed as
  a warning.
- **Functions that take text.** A datetime or a duration that is given to `concat()`, or to any other function that
  takes text, is now refused, as one that is joined to text is. Each saved use takes the rewrite and the outcome that
  the joined use has in the table: a datetime becomes the `formatDatetime()` call with the fixed pattern, and a duration
  becomes `formatDuration(Elapsed)`, with its warning.
- **Field names like a period.** A saved bare name of a field whose shape is that of a period or of an ISO duration, as
  `P1D` or `PT1H`, is rewritten as `${P1D}` or `${PT1H}`, as a bare token of that shape is never a name. Exact and
  silent.
- **Old duration constants.** Old constants of a duration were worked out when the query was built, so they ran. A
  constant is read by the old reader at the upgrade and written in the short form: `parseISODuration('P1D')` becomes
  `1d`, and `Elapsed > '1.5h'` becomes `Elapsed > 1h30m`. Each is exact and silent. Only text from a field that the new
  reader refuses is an error for the row. This is the rule for every constant that old Stroom read: see [Saved
  constants](#saved-constants).
- **`stDev()` and `variance()`** were of a population, and are now of a sample, which divides by one less than the
  number of values. So every saved `stDev()` is rewritten to `stDevP()`, and every saved `variance()` to `varianceP()`,
  which keeps the figure. The rewrite is exact and silent.
  - A saved use over durations or datetimes is also rewritten for its unit: `stDev(Elapsed)` becomes
    `stDevP(Elapsed / 1ms)` and `stDev(Time)` becomes `stDevP(sinceEpoch(Time) / 1ms)`, and `variance(Elapsed)` becomes
    `varianceP(Elapsed / 1ms)` and `variance(Time)` becomes `varianceP(sinceEpoch(Time) / 1ms)`.
  - The new name is given to every form, that of several arguments included, so a saved `stDev(1, 3)` becomes
    `stDevP(1, 3)` and stays 1. Over datetimes or durations the form of several arguments takes the rewrite of its unit
    too: see [Datetimes and durations as numbers](#datetimes-and-durations-as-numbers).
  - With no values `varianceP()` gives null, where the old `variance()` gave 0. That is a rule of nulls of the whole
    language, and not of this rewrite.

### Old rounding to a unit

`floorDay()`, `ceilingDay()`, `roundDay()` and their like, for the second, the minute, the hour, the day, the week, the
month and the year, rounded on the local clock of the user's zone. Each has a new form that is exact, but for three
accepted differences.

| Unit | `floor…(x)` becomes | `ceiling…(x)` becomes |
|---|---|---|
| Day, week, month, year | `floor(Time, P1D)`, and the same with `P1W`, `P1M` and `P1Y` | `ceiling(Time, P1D)`, and the same with `P1W`, `P1M` and `P1Y` |
| Hour | `Time - timeOfDay(Time) % 1h` | `Time + (1h - timeOfDay(Time) % 1h) % 1h` |
| Minute, second | `floor(Time, 1m)`, `floor(Time, 1s)` | `ceiling(Time, 1m)`, `ceiling(Time, 1s)` |

- Hours, minutes and seconds have no size that is a period.
- **The forms of the hour work from the reading of the local clock and keep the value's own offset**, as the old
  functions did. `startOfHour()` is not used: in the second pass of an hour that repeats it gives the start of the first
  pass, where the old `floorHour()` gave the start of the value's own. See [origins and clock
  changes](#origins-and-clock-changes).
- A size that is a duration is exact for a minute or a second.
- `floorTime()` and `ceilingTime()` with `'PT1H'` take the same forms of the hour, and `roundHour(x)` and
  `roundTime(x, 'PT1H')` each keep a rewrite of their own: see [Old rounding to a size](#old-rounding-to-a-size).

Three differences are accepted, each with no warning, as [Outcomes](#outcomes) allows:

- **A midnight that the clocks skip**, as in Beirut. After it the old `ceilingDay()`, `ceilingWeek()`, `ceilingMonth()`
  and `ceilingYear()`, and their `round…()` forms, landed an hour late. That was a fault, and isn't kept.
- **A midnight that repeats**, as in Havana. From the second 00:00 on, the old `floorDay()` gave the second 00:00, and
  `floor(Time, P1D)` gives the first, an hour earlier, as the day is one bucket. `floorWeek()`, `floorMonth()` and
  `floorYear()` differ in the same way where that midnight starts a week, a month or a year, and each old `round…()`
  follows its floor. A value exactly on the second 00:00 was left alone by the old `ceiling…()`, and is now moved to the
  next multiple. `roundDay()` also turns an hour sooner on that day.
- **A zone whose clocks change by other than a whole hour, or at a time not on the hour**: Lord Howe Island and the
  Chatham Islands. The forms of the hour can differ from the old functions for a value within an hour after a change.
  For `ceilingHour()` they differ only where the old result was a fault. For the other forms of the hour not every old
  result was a fault, and the difference is accepted for these two zones.

**The old `round…()` is not `round()`.** It went up only when the value was after a fixed point past the floor, so a tie
went down, where `round()` goes up at a tie. The point was fixed on the clock, and was not always the real middle. So
each gets an `if` of its own, which is exact but for the differences above.

| Old name | Went up when the value was more than | Becomes |
|---|---|---|
| `roundSecond(x)` | 500 milliseconds after the second | `if(Time - floor(Time, 1s) > 500ms, ceiling(Time, 1s), floor(Time, 1s))` |
| `roundMinute(x)` | 30 seconds after the minute | `if(Time - floor(Time, 1m) > 30s, ceiling(Time, 1m), floor(Time, 1m))` |
| `roundHour(x)` | 30 minutes after the local hour | `if(timeOfDay(Time) % 1h > 30m, Time + (1h - timeOfDay(Time) % 1h), Time - timeOfDay(Time) % 1h)` |
| `roundDay(x)` | 12 real hours after local midnight | `if(Time - floor(Time, P1D) > 12h, ceiling(Time, P1D), floor(Time, P1D))` |
| `roundWeek(x)` | 3 days of the calendar and then 12 real hours after Monday's midnight | `if(Time > floor(Time, P1W) + P3D + 12h, ceiling(Time, P1W), floor(Time, P1W))` |
| `roundMonth(x)` | 15 days of the calendar after the start of the 1st | `if(Time > floor(Time, P1M) + P15D, ceiling(Time, P1M), floor(Time, P1M))` |
| `roundYear(x)` | 6 months of the calendar after the start of 1 January | `if(Time > floor(Time, P1Y) + P6M, ceiling(Time, P1Y), floor(Time, P1Y))` |

### Datetimes and durations as numbers

A datetime was a number of milliseconds since 1970, and a duration a number of milliseconds. Each was used as a number
without error in `eval`, in `select`, or in an expression in `having`. A number is now never either, so the upgrade
rewrites each such saved use, by the types of its fields. These rules cover these uses, and a bare number in a `filter`
or a `having` term: see [Filter and having](#filter-and-having). A bare number in a `where` term, or in a time range, is
listed as an error: see [Constants that were not read](#constants-that-were-not-read).

**One rule.** Wherever the old result was a number, each datetime in it becomes `sinceEpoch(x) / 1ms` and each duration
`x / 1ms`, so that the old arithmetic runs on the same numbers.

- `Time + 1000` becomes `sinceEpoch(Time) / 1ms + 1000`, and `average(Elapsed)` becomes `average(Elapsed / 1ms)`, with
  the unit inside the total.
- `End - Start` is written `(End - Start) / 1ms`, which is the same number.
- **Where a number was used as a datetime or a duration**, it becomes `fromEpoch(n * 1ms)` or `n * 1ms`. That is a
  number that is compared with one, given to a function that takes one, or added where the old result kept its type. So
  `Time > 1700000000000` becomes `Time > fromEpoch(1700000000000 * 1ms)`, and `n + Elapsed`, which was a duration,
  becomes `n * 1ms + Elapsed`.
- **A use whose old result already had the type that these rules give it is unchanged**, as `Time + d`, `d1 / d2`,
  `sum()`, `min()` and `max()` of durations, and `min()` and `max()` of datetimes.

These uses have outcomes of their own.

- **Casts.** `toLong()` of a datetime or a duration is the number of the one rule inside `floor()`, as
  `floor(sinceEpoch(Time) / 1ms)`. `toDouble()` and `toFloat()` are the number alone. `toInteger()` is rewritten as
  `toLong()` is, and is listed as a warning: the old value was cut to 32 bits, so it wrapped. The old `toFloat(Time)`
  was coarse to about two minutes. That was a fault, and isn't kept.
- **A cast of text** that holds a datetime or a duration no longer reads it. A cast of constant text is written as its
  old value, as `toLong('2024-03-01T10:00:00Z')` becomes `sinceEpoch(datetime('2024-03-01T10:00:00Z')) / 1ms`: exact and
  silent. A cast of the result of a format function is listed as a warning, whose message names
  `sinceEpoch(parseDatetime(x)) / 1ms` or `parseDuration(x) / 1ms`. The upgrade can't see the text of a field, so a cast
  of a text field is a named accepted difference: casts of date text in a field.
- **A datetime compared with a duration**, as `Time > Elapsed`, becomes `sinceEpoch(Time) > Elapsed`. It is exact, with
  a warning, as it was probably a mistake.
- **`max(a, b)` and `min(a, b)`** with datetimes or durations become `greatest(a, b)` and `least(a, b)`, each listed as
  a warning, as a null is treated differently: the new functions give null if any value is null. A number among the
  values takes the rule of numbers first, with the same warning: `max(Time, n)` becomes
  `greatest(Time, fromEpoch(n * 1ms))`, and `min(Elapsed, n)` becomes `least(Elapsed, n * 1ms)`. Values of mixed type
  are a datetime with a duration only. They are listed as an error, as `greatest()` and `least()` need one type.
- **`sum(a, b, …)` and `average(a, b, …)`** with datetimes or durations. `sum(a, b, …)` was the old `a + b + …`, and is
  rewritten as that is. `average(a, b, …)` is that rewrite as a number, divided by the count. Neither carries a warning:
  the old `average(a, b, …)` gave null if any value was null, as its rewrite does.
- **`stDev(a, b)` and `variance(a, b)`** with datetimes or durations are rewritten by the one rule, with the new name.
  Over durations they become `stDevP(a / 1ms, b / 1ms)`, and over datetimes
  `stDevP(sinceEpoch(A) / 1ms, sinceEpoch(B) / 1ms)`, and likewise with `varianceP()`. Each is exact and silent. A
  datetime that is mixed with a duration is rewritten in the same way, with a warning, as it was probably a mistake.
  These forms of several arguments [take numbers](#totals), so the rewrite stands.
- **`sum(Time)`** is rewritten by the one rule, and is listed as a warning. For a group in which only one row has a
  value, the old function gave that datetime, and its rewrite gives its milliseconds since 1970.

**A field that becomes a duration.** A field whose declared type becomes a duration at this upgrade was a number before,
as the Meta Store's `Duration` was, in milliseconds.

- A bare number in a term on it becomes a literal, as `Duration > 1000` becomes `Duration > 1s`, in a `where` term too,
  as the old term ran.
- A use of it as a number becomes `Duration / 1ms`.
- Each is exact and silent.

**Nulls are not part of these rewrites.** Old Stroom's treatment of a null in `+`, in the forms of several arguments
other than `max(a, b)` and `min(a, b)`, and in totals, and of an error in a total, differs from that of these rules.
That is a rule of the whole language, and is in `BREAKING_CHANGES.md`. The rewrites here are for type and unit only.
`max(a, b)` and `min(a, b)` alone carry a warning for a null here, as the new functions give null if any value is null.

### Old rounding to a size

`floorTime()`, `ceilingTime()` and `roundTime()` took a constant size as ISO text, read with a day as 24 hours, so
`'P1D'` was 24 hours. Multiples were counted on the local clock of the user's zone, from midnight on 1 January 1970, and
`roundTime()` went up at a tie. The rewrite depends on the size.

| Size | Becomes | Outcome |
|---|---|---|
| Divides 15 minutes, as `'PT5M'` | `floor(Time, 5m)`, `ceiling(Time, 5m)` or `round(Time, 5m)` | Exact in every zone in use today, as each offset is a multiple of the size. One difference is accepted: see below. |
| Another size that divides an hour, as `'PT10M'`, `'PT30M'` or `'PT1H'` | `Time - timeOfDay(Time) % 30m` for `floorTime()`, and `Time + (30m - timeOfDay(Time) % 30m) % 30m` for `ceilingTime()`. For `roundTime()`, `if(timeOfDay(Time) % 30m >= 30m - timeOfDay(Time) % 30m, Time + (30m - timeOfDay(Time) % 30m) % 30m, Time - timeOfDay(Time) % 30m)`, which goes up at a tie, as the old function did. With `'PT1H'`, the forms for `floorTime()` and `ceilingTime()` are the rewrites that `floorHour()` and `ceilingHour()` have. | Exact, but on Lord Howe Island and in the Chatham Islands, whose clocks change by other than a whole hour, or at a time not on the hour. That is accepted with no warning. `ceilingTime()` and `roundTime()` have the one accepted difference, below. |
| One day, `'PT24H'` or `'P1D'` | `floor(Time, P1D)` or `ceiling(Time, P1D)`. For `roundTime()`, `if(timeOfDay(Time) >= 12h, ceiling(Time, P1D), floor(Time, P1D))`. | Exact, but for a day whose midnight repeats, and for one instant on a day whose midnight the clocks skip, as in Beirut: a value exactly on the moment of the change was moved to the next midnight by the old `ceilingTime()`, and `ceiling(Time, P1D)` leaves it. Both are accepted with no warning. |
| A whole number of days, as `'P7D'` or `'PT48H'` | `floor(Time, P7D, date('1970-01-01'))`, and the same for `ceiling()` and `round()`. The origin keeps the count from 1 January 1970. | `floor()` and `ceiling()` are exact, but for the same two accepted differences, where such a midnight starts a window. `round()` differs near the middle of a window that holds a change of the clocks, so each use of `roundTime()` is rewritten and is also listed as a warning. |
| Any other size that divides a day, as `'PT6H'` or `'PT90M'` | `floorClock(Time, 6h)` for `floorTime()`, and `ceilingClock(Time, 6h)` for `ceilingTime()`. For `roundTime()`, `if(timeOfDay(Time) % 6h >= 3h, ceilingClock(Time, 6h), floorClock(Time, 6h))`, which goes up at a tie, as the old function did: `3h` is half the size. | Not exact in every zone. The rewrite is made so that the query runs, and each use is also listed as a warning: see below. |
| The rest: any other size, as `'PT7M'` or `'PT5H'`, and a size that isn't a constant | No rewrite | Listed as an error |

- **One accepted difference.** Going up in the first pass of an hour that repeats, the old `ceilingTime()` and
  `roundTime()` could land an hour late. In London on 27 October 2024, `ceilingTime()` of 01:58 BST with `'PT5M'` gave
  02:00 GMT, 62 minutes later, where `ceiling(Time, 5m)` gives 01:00 GMT, 2 minutes later. The old result was a fault,
  and isn't kept.
- **Other sizes that divide a day.** `floorClock()` and `ceilingClock()` count on the local clock, as the old functions
  did. They take a boundary that happens twice as one instant, the earlier, where the old functions kept the value's own
  offset: see [buckets on the local clock](#buckets-on-the-local-clock). So a result differs around a boundary that the
  clocks repeat, as 02:00 in Paris, and at the one instant of a boundary that they skip. Such boundaries are in widely
  used zones, so every use gets a warning and not an error.

### Old date and datetime text

The old readers took some text that the [reader of datetimes](#the-reader-of-datetimes) refuses. The upgrade deals with
it by what it can see. It sees a constant, and rewrites it. It can't see the text of a field. A constant that the old
readers did not read is left or listed by the one rule: see [Constants that were not
read](#constants-that-were-not-read).

| Saved constant | Before these rules | Becomes |
|---|---|---|
| A point with no digits after it, as `'2024-03-01T10:00:00.Z'`, in a `where`, `eval` or `having` | Read as the whole second | The point is dropped. Exact and silent. |
| An hour of 24, as `'2024-03-01T24:00:00Z'`, in `eval`, or in an expression in `having`, constant text given to `parseDate()` included | The next day's 00:00 | The next day's 00:00, `'2024-03-02T00:00:00Z'`. Exact and silent, as 24:00 is ISO 8601's own spelling of the next midnight. |
| A day that the month doesn't have, as `'2024-02-30T10:00:00Z'`, in `eval`, or in an expression in `having`, constant text given to `parseDate()` included | Held to the last day of the month, 29 February | The date that it was held to, `'2024-02-29T10:00:00Z'`, with a warning, as a day that the month doesn't have was probably a mistake |
| A year outside 0001 to 9999, as `'+12024-03-01T10:00:00Z'` | Read | Listed as an error, with no rewrite |
| In a `where`, an offset that disagrees with its zone in brackets, as `'2024-03-01T10:00+05:00[Europe/Paris]'` | The instant of the offset, 05:00 in UTC | The brackets are dropped, `'2024-03-01T10:00+05:00'`. Exact, with a warning, as the text was probably a mistake. A step after it goes by the zone in brackets, as `addPeriod(datetime('2024-03-01T10:00+05:00'), P1D, 'Europe/Paris')`. |
| Number text against a datetime or a duration field in `eval`, or in an expression in `having`, as `Time > '1700000000000'` | Read as that number of milliseconds | Number text is that number of milliseconds: it is written as a duration or with `fromEpoch()` where that is exact, or is kept as a number, as `Elapsed / 1ms > n`, where it isn't. Exact and silent. |
| Text of the other kind, in `eval`, or in an expression in `having`: duration text against a datetime field, as `Time > '5m'`, or datetime text with an offset against a duration field, as `Elapsed > '2024-03-01T10:00:00Z'` | Milliseconds since 1970 against milliseconds | `sinceEpoch(Time) > 5m`, or `Elapsed > sinceEpoch(datetime('2024-03-01T10:00:00Z'))`. Exact, with a warning, as it was probably a mistake, as `Time > Elapsed` has. |

**Text from a field.** A row whose text has a point with no digits, an hour of 24, a day that the month doesn't have or
a year outside 0001 to 9999 was read before. It is now an error for the row. A row whose text has more than three digits
of a second was cut to the millisecond, and is now kept in full. The upgrade can't see such text, so this is a named
accepted difference: old lenient text in a field.

**Milliseconds.** Old durations and datetimes were whole milliseconds.

- A saved constant with a finer part is cut to the millisecond at the upgrade, and a saved pattern that reads more than
  three digits of a second is wrapped as `floor(parseDatetime(…), 1ms)`. Both are exact and silent.
- A finer part that arrives in any other way is now kept, as in `n + Elapsed` with a field `n` that holds a fraction.
  That is a named accepted difference: parts of a millisecond.
- Text of a field that the old lenient forms read is part of the named accepted difference above, old lenient text in a
  field.

**Text compared as a date.** Three rules cover a text field that old Stroom read as a datetime or a duration in a
comparison.

- **A text field against a value of a datetime or a duration**, in `eval` or in an expression in `having`, is rewritten
  with `parseDatetime(Text, 'iso', 'UTC')` or `parseDuration(Text)`, by the type of the other side, and is listed as a
  warning. Text that did not read sorted last, and text that read as another kind, as a number, was compared in
  milliseconds. Each is now an error for the row. Text with no offset did not read, and is now read in UTC. The warning
  names this, and it is accepted as a widening that is recorded.
- **A text field against constant text** that reads as a datetime, in `eval` or in a `filter` or a `having` term on a
  column of text, or as a duration, in `eval`, is left as a comparison of text. It is listed as a warning that names
  `parseDatetime()` or `parseDuration()`, as a constant whose meaning changes is.
- **Two text fields**, as `TextA > TextB`, were compared by instant or by length where both read, and are now compared
  as text. The upgrade can't see their text, so this is a named accepted difference: text fields compared as dates.

**White space.** The readers ignore white space before and after text. Most old readers ignored it too. The old
`parseDate()` and `parseISODuration()` did not, so some rows that were errors are now read.

**Steps after absolute text.** A step after a date point was taken on a clock of UTC. A step after absolute text was
taken in the zone of that text, where `d` and `w` were days of the calendar: in London, `'2024-03-30T12:00' + 1d` was 23
hours later. So each step is rewritten by the zone of the text. `s`, `m` and `h` are durations in every case.

| The text has | `d` and `w` become | `M` and `y` become |
|---|---|---|
| No offset | `P1D` and `P1W`, as `datetime('2024-03-30T12:00') + P1D`, which steps in the context zone | `addPeriod()` with no zone, as `addPeriod(datetime('2024-03-30T12:00'), P1M)` |
| `Z` or a fixed offset | Durations, `1d` and `1w`, which are exact, as a day at a fixed offset is 24 hours | `addPeriod()` with the offset as its zone, as `addPeriod(datetime('2024-03-30T12:00+01:00'), P1M, '+01:00')`, and with `'UTC'` for `Z` |
| A zone in brackets | `addPeriod()` with that zone, as `addPeriod(datetime('2024-03-30T12:00+01:00[Europe/Paris]'), P1D, 'Europe/Paris')` | `addPeriod()` with that zone |

- Steps nest in the order that they are written, as the runs after `now()` do.
- Text that gets its `Z` by data source takes the row for `Z`.
- The zone of each row is one that the saved text itself carries, so it is written inside a rule or a report too.
- **There is one exception.** After an offset with seconds, which has no spelling as a zone that is an argument, `d` and
  `w` are durations, and a step of `M` or `y` is worked out and written as one constant, with a warning, as the step no
  longer shows in the query.
- A zone in brackets that an argument refuses is written by the rule for the spellings of zones: see [Old
  patterns](#old-patterns).

### Old patterns

The old `formatDate()` and `parseDate()` took patterns of Java, as `'yyyy-MM-dd HH:mm'`, and were in UTC unless they
were given a zone. The upgrade rewrites each saved use so that its result is unchanged for every row that was read
before, with two named exceptions. A day that the month doesn't have was held to the last day of the month, and a
pattern with `HH` read `24:00` as the next day's 00:00. Each is now an error for the row, and is part of the accepted
difference of old lenient text in a field.

- **Names.** `formatDate()` becomes `formatDatetime()`, and `parseDate()` becomes `parseDatetime()`. A pattern of a date
  alone, given to `parseDate()`, took the start of the day in the zone that was given, or in UTC. With that zone, or UTC
  where none was given, it becomes `startOfDay(parseDate(x, pattern), zone)`.
- **Letters.** Each group of letters of Java in a constant pattern becomes the placeholder that writes and reads the
  same text: the same part, the same width and the same form of name. Text in quotes is carried over. So
  `'yyyy-MM-dd HH:mm'` becomes `'{year}-{month}-{day} {hour}:{minute}'`, and the table below has more. Where no such
  placeholder exists, the use is listed as an error. So are the letters of weeks, `w`, `Y` and `e`, as the old weeks
  were not those of ISO 8601.
- **A pattern that isn't a constant is listed as an error too.** It passes the check, and a pattern of Java fails on
  every row.
- **Reading is wider than before**, so some rows that were errors are now read: names are read in any case, and `{day}`
  takes one digit.
- **Padding.** A pad of spaces of Java becomes `:space`, as `ppd` becomes `{day:space}`. A pad that is wider than the
  default width of the part, as `pppd`, has no braced form, and is listed as an error.
- **Offsets.** A letter of an offset becomes the form of `{offset}` that writes the same text, as `XXXXX` becomes
  `{offset}`. The shorter letters, as `XXX`, take the forms of the longer. They differ only when an offset that has
  seconds is written, where the old text cut them. That was a fault, so the rewrite is silent. An offset of hours alone,
  `X` or `x`, has no form, and is listed as an error.
- **Zones.** `'UTC'` is passed where no zone was given, other than inside a rule or a report. `formatDate()` always
  keeps its zone. For `parseDate()`, a zone beside a pattern that reads an offset or a zone is dropped, and no `'UTC'`
  is added, as the text's own offset or zone gave the instant before.
- **No pattern.** `formatDate(x)` wrote UTC, always with three digits of a second and `Z`, so it becomes
  `formatDatetime(x, '{year}-{month}-{day}T{hour}:{minute}:{second:.3}{offset:basic}', 'UTC')`. `parseDate(x)` becomes
  `parseDatetime(x, 'iso', 'UTC')`. For constant text that has an offset, no `'UTC'` is added, as a zone is refused
  beside it. For a field, text with no offset was an error for the row, and is now read in UTC. Nothing that was read is
  lost, but for the two named exceptions.

| Letters of Java, for example | Becomes |
|---|---|
| `yyyy`, `MM`, `dd`, `HH`, `mm`, `ss` | `{year}`, `{month}`, `{day}`, `{hour}`, `{minute}`, `{second}` |
| A single letter, as `M`, `d` or `H` | `{month:1}`, `{day:1}`, `{hour:1}` |
| `MMM`, `EEE` | `{month:short}`, `{dayOfWeek:short}` |
| `hh` with `a` | `{hour12}` with `{ampm}` |
| `ss.SSS` | `{second:.3}` |
| `SSS` after any other separator, as `ss,SSS` | `{millisecond}`, as `{second},{millisecond}` |
| `ppd`, `ppM`, `ppH`, and so on for each number part | `{day:space}`, `{month:space}`, `{hour:space}` |
| `XXXXX`, `XXX` | `{offset}` |
| `XXXX`, `XX` | `{offset:basic}` |
| `xxxxx`, `xxx` | `{offset:numeric}` |
| `xxxx`, `xx`, `Z` | `{offset:basicNumeric}` |
| `X`, `x` | No form: listed as an error |
| `w`, `Y`, `e` | No form: listed as an error |

**The spellings of zones.** A constant zone whose spelling is now refused is rewritten to the spelling to use: see
[names of time zones](#names-of-time-zones).

| Saved | Becomes | Outcome |
|---|---|---|
| A fixed offset, however it was spelled: `'+0400'`, `'Etc/GMT+1'` | `'+04:00'`, `'-01:00'` | Exact and silent |
| A blank constant zone, `''` | `'UTC'`, which is what it meant | Exact and silent |
| A spelling of UTC, as `'GMT'` | `'UTC'` | Exact and silent |
| Any other id that the rule of names refuses, as `'CET'` | The id that it links to in the tz database in use, as `'Europe/Brussels'` | A warning |
| `'EST5EDT'`, `'CST6CDT'`, `'MST7MDT'`, `'PST8PDT'`, which link to nothing | `'America/New_York'`, `'America/Chicago'`, `'America/Denver'`, `'America/Los_Angeles'` | A warning, that results differ for datetimes before 1967 |
| `'Factory'`, an id that the tz database doesn't have, and an offset with seconds, as `'+01:00:15'` | No rewrite | Listed as an error |

- The rule covers a zone in a column's format, on a rule or a report and in a user's preference too. A preference has no
  row on the Saved Query Problems screen, so it is written in its new spelling at the upgrade and the change is logged.
- From then on a zone is picked in the three forms only.
- A blank zone that isn't a constant is left. One from a field or a value gives null: see [a time zone given to a
  function](#a-time-zone-given-to-a-function).

**After the upgrade, `formatDate()` and `parseDate()` mean dates.** The change of meaning is safe, as an old use can't
pass the check unnoticed: a pattern of Java has no braces and is refused, and `formatDate()` refuses a datetime.

- For a pattern of Java that is typed afresh from habit, the refusal prints the braced form where the conversion is
  exact, as `'{year}-{month}-{day}'` for `'yyyy-MM-dd'`.
- An old `parseDate(x)` with no pattern has neither guard, as its text looks the same either way. So its safety rests on
  the upgrade rewriting every saved use to `parseDatetime()`, and on the version of each document, by which no old use
  is ever read as new. One that is typed afresh from habit gets a date, and a hint when the query is compiled wherever a
  datetime is then expected.

### The other rewrites

The rewrites of the rest of the language, which are not of times. Each is made only where what is saved means the same
after it, but for the differences that are named with it, and each is silent. That is the only test: what the author may
now prefer is no reason to leave an exact rewrite unmade, as what is saved was written for the old meaning. Text that
doesn't read is left, as its error says why. Each is made to an old document only, by its version, as every rewrite is.

| Rewrite | Before | After | Where |
|---|---|---|---|
| A written null | `x = null()`, `x == null()`; `x != null()` | `x is null`; `x is not null` | Queries and expressions, other than in `where`, `having` and `filter` |
| Typing an old term | An old term whose typed form finds the same rows: `Count = 10` as plain text | The typed term `Count = 10` | Expression trees |
| Millisecond columns | A column of numbers shown as datetimes: format Date Time, expression `x`. A column of times shown as numbers: format Number, expression `x`. | `fromEpoch(x * 1ms)`. `sinceEpoch(x) / 1ms`; `x / 1ms`. | Columns that have a format |
| A wildcard in a saved `where` | `=` on text with a wildcard: `where UserId = 'test*'` | `where UserId like 'test%'` | Queries |
| `contains()` | `contains(a, b)` | `contains_cs(a, b)` | Queries and expressions |
| A Number format with no places | A Number format with no decimal places set | The same format with 0 decimal places | Columns |
| A cast of a text field | A field of a source that only gives text, compared with a number: `${Bytes} > 5` | `toLong(${Bytes}) > 5` | Queries and expressions |
| An unquoted word that was text | A word with no quotes that old Stroom read as text, and that is the name of a field: `where UserId = user5`, where there is a field `user5` | `where UserId = 'user5'` | Queries |

**An unquoted word that was text.** Old Stroom read a word with no quotes on the right of a condition as text, so
`where UserId = user5` compared the field with the text `user5`. A bare word is now a name. Where a field of that name
exists, the saved condition would compare two fields, with no error, and find other rows. So the upgrade puts the word
in quotes. The rewrite is silent, as the meaning is kept exactly: the word is text, as it was.

- It is made for that case only: a word that the old version read as text and that the new language would read as a
  field. Where there is no field of that name the word is refused, as it is when it is typed afresh, and the part is
  listed as an error, with the advice to put text in quotes.
- The condition is then checked as rewritten, as any saved condition of text in quotes is: see "A `where` saved before
  these rules".
- No other value that the old version read otherwise is rewritten for it. `true`, `.5`, `5` and `'a\nb'` are left as
  they are written, and are not listed: see the end of [What the checker finds](#what-the-checker-finds).

There is no rewrite that adds brackets to `a and b or c`. The condition reads as it always did, so the brackets would
change no meaning, and a document isn't rewritten and saved for advice. It is a warning.

There is no rewrite of a literal of days or weeks that follows `now()` or a date point. `1d` was a duration of 24 hours
and `1w` one of 168 hours there, and each still is, so `now() - 1d`, `now() - 1d2h` and `Time > now() - 7d` mean what
they did. A step of `M` or `y`, a step after absolute text and a size of a `window` are rewritten: see [Old
names](#old-names), [Old date and datetime text](#old-date-and-datetime-text) and [Window clauses](#window-clauses).

**A written null.** `null()` can be on either side. Where `null()` is second, only the operator and `null()` are
replaced, so comments are kept: `x /* a */ = /* b */ null()` becomes `x /* a */ is /* b */ null`. Where it is first,
what is between it and the value is dropped, as the value moves in front. Left: a bare `null`, which a `where` read as
text; `null(1)`; any other operator, as `x < null()`; a chain, as `x = y = null()`; `null() = null()`, which was true;
and every such comparison in `where`, `having` or `filter`, where the old reader refused a function, so it never ran and
has no meaning to keep. Casts are still rewritten in those clauses.

**Typing an old term.** See the next heading.

**Millisecond columns.** A format no longer reads a number as a time, nor a time as a number (see Display and
formatting), so a saved column that relied on it is given the unit that the format gave it, and shows what it showed.

- Where the column's format is Date Time and its expression is declared a number, the expression becomes
  `fromEpoch(x * 1ms)`, with `x` in brackets where it needs them.
- Where its format is Number and its expression is declared a datetime, it becomes `sinceEpoch(x) / 1ms`, and where it
  is declared a duration, `x / 1ms`.
- "Declared" is by the types that the column's data source declares, as the checker compiles a column.
- The columns are those that have a format: of a dashboard's table, of the table settings of a query document, and of an
  embedded query. The format is one that is saved with the column. A column with none takes the format of its type, so
  never relied on a format reading milliseconds, and is left.
- A column whose format fits its type, as a Date Time column of datetimes or a Number column of numbers, is left, and
  isn't listed.
- A column that may have relied on it and can't be rewritten is left, and listed as a warning for its author: a Date
  Time column whose expression is declared text or `any`, or is of a type that isn't known, and a Number column whose
  expression is declared a boolean or `any`, or is of a type that isn't known.
- A saved sort of such a column needs nothing, as it sorts what the column now holds.
- A column filter or a conditional formatting rule of such a column, whose value is a bare number, is listed as a
  warning and is not rewritten, as the number may have meant either.

**A wildcard in a saved `where`.** An `=` on text whose value has a `*` or a `?` becomes `like`, with `*` as `%` and `?`
as `_`, and with a backslash before each `%`, `_` and backslash that the value had.

- It is `like` where the source compared the old term with case, and `like~` where it ignored case.
- Left, and listed as a warning: `!=` and `in`; a field that is analysed, or whose type isn't known; a source of which
  it can't be told whether it ignored case; and a value with a parameter.

**`contains()`.** The function had case, and now ignores it, so each call becomes `contains_cs()` with the same
arguments. The operator `contains` ignored case before, so is left.

**A Number format with no places.** A Number format with no decimal places set showed none, and now shows the number's
own digits. It is given 0 decimal places, written, so the column shows what it showed. The columns are those of
millisecond columns whose saved format is Number. The one difference is of every Number format: a half is rounded away
from zero, where it went to the even digit, and the separators no longer follow the server's locale. See Display and
formatting.

**A cast of a text field.** A field of a source that only gives text is declared text, so comparing it with a number is
refused, where it was checked for each row. Where such a field is compared with a number that is written in the query,
by `=`, `!=`, `<`, `<=`, `>`, `>=`, `between` or `in`, the field is cast: with `toLong()` where each number is whole,
and with `toDouble()` where one has a fraction.

- The cast is of the field alone, so `${Bytes} > 5` becomes `toLong(${Bytes}) > 5`.
- Left, and listed as an error with the cast that it needs: a field in arithmetic, in a function that takes a number, or
  compared with another field or a parameter, as the type that was meant can't be told; and a use as a boolean.
- A use as a datetime or a duration is not cast, as no cast reads a time. It follows [Text compared as a
  date](#old-date-and-datetime-text).

**The rewrites of one term.** A term of a time has its value rewritten, and is then typed where it can be. The two are
listed as one rewrite, with the old text and the new. The values of a typed *between* or *in* are written as a list in
brackets: `(1, 5)`.

### Typing an old term

An old term becomes a typed term of the same value where all of these hold.

- Its field is a number, an ID, a datetime, a duration, a boolean or an IP address.
- Its condition is `=`, `<`, `<=`, `>`, `>=`, *between* or *in*.
- The old reader took its value, and the value is written as a literal of the field's type. The values of *between* and
  *in* are split as the old term split them. An IP address or a network is written as text in quotes, `'10.0.0.1'` or
  `'10.0.0.0/8'`.
- On an index, the index would search the typed term exactly. A term that an index only narrows, or leaves to Stroom,
  needs the field's value to be fetched, so a search that runs could be refused. This is judged by the general plan of
  an index, not each source's own. A whole number, a double, a boolean, a duration, an IP address and a datetime are
  searched exactly, so are typed. Away from an index the term is typed.

**A term of a datetime or a duration field** has its value rewritten by the rules of saved times, whether or not the
term is then typed, as an untyped term of a time reads its value exactly as a typed one does.

- Its text with no offset is given its `Z` on a source that read in UTC, its date points and steps are rewritten, and a
  constant that is finer than a millisecond is cut to the millisecond. A number on a field that becomes a duration is
  written as a literal.
- The value of a typed term is saved as constant text in the default form of its type, a datetime always with `Z` or an
  offset, or as the text of its expression where it is relative. Where the old text had no offset and is left so, as on
  a source that read it in the user's zone, it is kept as it was written, and is read in the context zone as it was.
- A value that old Stroom did not read is left or listed by [Constants that were not
  read](#constants-that-were-not-read), and its term is not typed.

A term is never typed, and keeps its old meaning, if:

| It | Why |
|---|---|
| is disabled | The checker doesn't read it |
| has no value | It is listed as an error, as it matches nothing |
| has a parameter | Its value is known only when it is used |
| has a document, or options of a source's own search | A typed term would read them otherwise |
| has a quote in its value | The quote was read as part of the value |
| has a value that the old reader refused: `Count = 0x10`, an integer out of the int range, a *between* with its ends out of order | It never ran, so has no meaning to keep |
| is of a text field | A typed `=` on text can need the value to be fetched, so a query that runs could be refused. This holds even where it would mean the same, as for digits only |
| is `!=`, or is under a `not` at any depth | Some sources found the rows with no value of the field, which a typed term never finds |
| is `=` on an analysed field of an index: text, or a keyword whose analyser isn't the keyword analyser | Its value went through the index's own query parser, so `AND`, `OR`, `field:value` and the like were query syntax and a hyphenated word was an `or` of its parts. The analyser can also drop every word of it, when `has` is refused, which can't be told without running the analyser. It is not made `has` |
| is, on an index, of a float or a decimal field | The index wouldn't search the typed term exactly. It narrows `=` and `in` on a float or a decimal by the nearest value, and leaves their order to Stroom's check: see [Lucene indexes](#lucene-indexes) |

A *between* with equal ends, as `Count between 5,5`, is typed, though the old reader refused it: it never ran, and it
now has one meaning.

A term that is left, and would find other rows once typed, is listed as a warning. The warning starts with the term,
says that it is left as it was saved, and says why it would differ once its value is edited:

| Reason | Advice in the note |
|---|---|
| It is `!=`, so would no longer find the rows with no value of the field | Use *not equal (or no value)*, or add `is null`, to find them too |
| It is under a `not`, the same | Add `is null` to find them too |
| Its `*` or `?` wouldn't be a wildcard, or the case of its text would matter (the editor's note) | *contains*, *starts with*, *ends with* or *matches regex* |
| It is `=` on an analysed field, so would be exact text | Use `has` to find the words |

- The note of the rows with no value covers text fields too, joined with the note of case where both hold.
- A `!=` whose value doesn't read has no note, as it is an error already.
- A term that would find the same rows either way, as `User = 123` on a text field, has no note.
- Most old `=`, `!=` and `in` terms of text with letters have a note, so the list of a large system is long.

A datetime is compared to the nanosecond, where the old term was compared in milliseconds. A saved constant was whole
milliseconds, or is cut to them, so its term finds what it found, other than for a value of a field that is finer than a
millisecond, which is now kept: see [Milliseconds](#old-date-and-datetime-text).

### When the fixes are made

A fix is the making of a document's rewrites. It is made once for each old document, and the document is then of the new
version.

**Once after an upgrade**, by itself, to a version whose rules change what is saved.

- A migration of the database notes that the fixes are due. The node that gets the lock of the cluster makes them, as
  the processing user, and then notes that they are made. A later version that needs the fixes again notes them as due
  again.
- They are made after the cluster and its event bus have started, so that other nodes hear of what is saved, and before
  the scheduled jobs.
- The start-up of the other nodes waits for the lock, so that no node runs its jobs on what is still to be fixed. The
  web application keeps serving meanwhile. A long fix delays processing on every node by that long.
- What is found once the fixes are made is kept as the result of a check, as a check from the screen keeps it, with the
  warnings and the errors that are known only from the old form. So the screen has its list from the first start, and
  imports are checked from then on.
- The fixes stay due, and are tried again at the next start, if a store failed, a part couldn't be read or saved, or the
  fields of a tree's data source couldn't be read. Each is logged, with a warning that the fixes will be tried again at
  the next start, or by `stroomql --fix` now. So a source that was down at the upgrade is fixed later. One that is gone
  for good has every document that is still old read again at each start, until its content is mended or deleted.
- A zone and a date pattern in a user's preference are written in their new form then, and each change is logged. A
  pattern that has no new form becomes the default, which is logged as a warning.

**By the `stroomql` command**, run as `migrate` and `manage_users` are, without starting the application.

- `stroomql <config file> --check` lists what it finds and each rewrite that it would make, and changes nothing.
- `stroomql <config file> --fix` makes the rewrites, and lists them with what is still found. It keeps what is still
  found as the result of a check, as start-up does, so the screen has it.
- One of the two must be given.
- `--check` of the new version reads the database of the old version, before it is migrated, and changes nothing in it.
  It is the first step of an upgrade, so that what will stop is known, and can be mended, before anything has stopped.
  It reads a database of version 7.13 or later. One of an older version is refused, with the reason, and is checked
  by running `--check` against a copy of it that has been migrated. `--fix` is refused until the database has been
  migrated.

**From Administration > Saved Query Problems**, for the selected documents or for all. See below.

**System Info's `stroomql-checker`** only lists, and changes nothing. It runs only when asked for by name with the
parameter `check=true`, by an administrator, as it shows the queries of every document; a plain fetch, or a fetch of all
system info, gives only how to run it.

Content imported after the upgrade is checked when it is imported, once a whole check has been kept. A document that is
imported from an old Stroom is old, and one that is exported from this version carries its version. The import says what
was found in what it brought in, and offers to make its rewrites there and then. Rewrites that aren't taken up stay on
the screen, as rows of kind Can be fixed, and can be made from it or by the command.

### What a fix saves

- A rewrite changes only the text that it rewrites, and rewrites inside one another are all made. Spaces, comments and
  the rest of the document are kept. A dashboard's pane none of whose parts changed is kept as it was.
- A select item with no name is named by its text, and its column's ID is made from the name. One whose text a rewrite
  changes is given its old text as its name, as `floor(Time, 5m) as 'floorTime(Time, \'PT5M\')'`, so that the table
  settings, rules, selection filter and duplicate check columns that are saved with the query still find it.
- A document's rewrites are made together, and the document saved once, with the new version.
- A processor filter keeps its run-as user, an empty one staying empty. Its dependencies are kept and its audit fields
  are updated.
- A document that can't be saved, as it was changed while it was fixed, is listed as an error that says so. Its rewrites
  aren't listed as made, it stays old, its findings are those of the document as it is saved, the rest are still saved,
  and the fixes are not complete.
- What a rewrite replaced is kept. Before a document is saved by a fix, a record is written for each part rewritten: the
  document, where in it the part is, the old text and the new, the warning that the rewrite carries, if it has one,
  when, and by what: the start-up, the command, an import, or the administrator who asked. The records are in the
  database, are kept until an administrator clears them, and are shown on the screen, so that a rewrite can be put back
  by hand. They are logged too. No copy of a whole document is made.
- Every fix is audited, by an update event for each document fixed, as an edit in its editor would make. One made from
  the screen or at an import is under the user who asked, and one made at start-up is under the processing user. A fix
  made by the command is logged and recorded, and not audited, as the application isn't running.
- A fix gives the document the new version, so it is never fixed twice. The warnings of its rewrites, and those that are
  known only from its old form, are kept with what they replaced, and stay until a person dismisses each.

### The Saved Query Problems screen

The screen lists what the last check found, and makes the same rewrites as the upgrade. Its layout, how its server
works, and how the version of a document and the rows that are kept are held, are in
`stroom-query/SAVED_QUERY_PROBLEMS_DESIGN.md`. Its rules are these.

**Who may see and run what.**

- The screen is on the Administration menu, and is shown only to a user with the Administrator permission. The server
  refuses anyone else, for the list, a check and a fix alike.
- It names every document that has a finding, whatever the document's permissions, as the checker reads as the
  processing user.
- It has no read-only state.

**What it lists.**

- A row for each finding, of kind Can be fixed, Error or Warning, with the document's type, its name, the part and the
  problem. For a rewrite, the problem is the old text and what it becomes, and for one that warned, the warning too.
- A row also has the document's owner, a warning's severity, and whether the part is of an analytic rule, a report or a
  processor filter that is enabled.
- The rows of enabled rules, reports and processor filters are first, as those are what has stopped, or runs unattended
  with another meaning. Within each, the rows are in the order of kind (Can be fixed, then Error, then Warning), then
  type, then document.
- The list can be downloaded, as it is filtered, so that it can be shared out among the owners.
- The rewrites that have been made, at start-up, by the command, at an import or from the screen, are listed apart, each
  with its old text and its new, until an administrator clears them.
- A finding of a whole store is a row with no document, of kind Error.
- A row of kind Can be fixed is a part of a document that is still old: one that was imported from an old Stroom since
  the upgrade ran, or one that the upgrade couldn't read or save at the time.
- **An accepted difference is not a row.** It is recorded in `BREAKING_CHANGES.md` and in the user's guide. A user's
  preference has no row either.
- The status says when the last check ended, who started it, how long it took and how many of each kind it found. It
  says so where some parts couldn't be read, as more may be found once they can be, and where there are rows but no
  whole check yet.
- The filter above the list is a quick filter as every other is, with quotes, negation, regular expressions and
  wildcards, and with the fields `kind`, `type`, `document`, `part`, `problem`, `owner` and `severity`, as each is a
  column of the list. See Quick and column filters.

**Rows that are kept.**

- A warning of a rewrite, and a warning or an error that is known only from the old form, is kept with what it replaced.
  A check replaces every row but these, as it can't find them again in the new text.
- A kept row stays, after its fix and after any later check, until a person dismisses it, or its document is deleted.

**Dismissing a warning.**

- An administrator can dismiss a warning, as where the author means what is written, and any row that is kept. An error
  that the check finds in the text as it stands, and a row of kind Can be fixed, can't be dismissed.
- A dismissal is kept with the document, the part and the part's text, so it outlives a check, and a warning that the
  check finds comes back if the text changes.
- A dismissed warning is left out of the list and of its counts. One that the check finds can be shown again and put
  back.

**Check.**

- A check runs only when an administrator starts it. It is a server task, with its progress shown, and can be stopped
  from Server Tasks. It saves nothing.
- It goes by the version of each document: a part of an old document is checked as the upgrade would leave it, with its
  rewrites as rows of kind Can be fixed, and a part of a new one is checked as it stands.
- Its result replaces the last one, other than the rows that are kept. The result is kept in the database, one result at
  a time, so it is the same from every node and survives a restart.
- A check that fails or is stopped keeps the last result, and says why.
- An import checks the documents that it brought in, and replaces the result's rows for them, once a whole check has
  been kept; before that, its rows alone would look like a check of everything. The check of an import saves nothing,
  doesn't take the lock, and isn't shown as running.

**Fix.**

- Fix makes every rewrite of the documents of the selected rows, as a document's rewrites are made together: every row
  of those documents that can be fixed, selected or not. Fix All does so for every document.
- **Fix makes every rewrite, and not only one that is exact.** A rewrite that warns is still made, so that the query
  runs, and its warning is kept.
- **Fix runs once for each document, and never on one that carries the new version.** So `parseDate(x)`, `stDev(x)`,
  `formatDuration(d)` and `window Time by 1d` that are typed afresh are never rewritten.
- Each asks first, saying how many parts of how many documents will be changed and saved.
- The rewrites are those of the upgrade and no others. Errors and warnings are for the document's author to change, or,
  for a warning, for an administrator to dismiss.
- After a fix, the rows of the fixed documents are replaced by what is found in them as they then are, with the rows
  that are kept.
- A fix that is stopped keeps what it has saved: those documents are audited, and their rewrites leave the list.
- Open goes to the document, not to the part; the row's part says where to look.

**One at a time.**

- One check or fix runs at a time across the cluster. Of two started at once, on any nodes, one runs and the other is
  refused.
- Neither runs with the fixes made at start-up, which hold the same lock; while those hold it nothing is started, and
  the screen says so. A node that starts while a check holds the lock waits for it only while the fixes of its version
  are still due.
- A check or fix whose node stops is taken to have ended once nothing has been heard of it for a minute, so it never
  blocks the next.
- A fix and the check of an import made meanwhile keep each other's rows.

### Not covered by the checker

- A warning for a document's owner, inside the editor of a dashboard or a query, when the document has problems.
- A check on a schedule. The check runs only when it is asked for.
- A limit of rows for the result that a check keeps. It is one result, whatever its size.
- A rewrite of an old `=` on an analysed field to `has`, which isn't exact. The term is left, and listed as a warning.
- `ago()`, and the other names that only the code before this design had, as
  `toDate()`, `toDateTime()`, `toDuration()`, `toEpoch(x, unit)`, `dateTimeDiff()` and `humanDuration()`. None was in
  Stroom before these rules, so no saved document of an old Stroom has one, and there is no rule of the upgrade for
  them. Each is refused, with its hint.

## Why

Each rule with what it follows. Where tools differ, the rules lean towards Kusto and Splunk, which most of Stroom's
users come from, and each rule that differs from them is here. Facts with no source are general knowledge that has
not been checked.

| Rule | Follows | Differs from |
| --- | --- | --- |
| Types don't mix | PostgreSQL, which took out its automatic casts to text as they "too often caused surprising behavior" [1]. Trino: "will not convert between character and numeric types" [2]. Kusto refuses, with "Cannot compare values of types string and real" [3]. | MySQL, where `0 = 'x6'` is true [4]. Splunk, which chooses for each pair of values [5]. |
| Quotes are text. Constant text against a named field or column of a date, a datetime, a duration or a period is the one place where it is read as a type of time. Text against an IP address is read as an address, as that type has no literal. | Kusto, which has brackets for names [6]. ES\|QL, which has backticks [7]. For text against a field of a time, BigQuery [8] and ES\|QL [9], which read quoted text as a date next to a date, and Stroom before these rules, where text in quotes against a datetime field was the usual form. The type is the field's, and is not guessed from the text. | Kusto, where a datetime is written `datetime(…)`. Text against any other expression of a time, and against a number, which is refused with the literal or the constructor as its hint. |
| Null | PostgreSQL [10], MySQL [11] and SQL Server [12] | Kusto: `null != 5` is true [13] |
| `x not in (from …)` keeps a row whose `x` is null | | SQL, where it is left out, and `x not in (1, 2)` |
| Exact equality of text | Kusto: `==`, and `=~` to ignore case [14] | Splunk's `search`, and MySQL, which ignore case [11] |
| Exact equality of numbers | Python, which compares `Decimal` with `float` exactly | PostgreSQL and BigQuery, which widen to a double |
| Casts give null | Kusto [15], Trino's `try_cast` [2] | PostgreSQL's cast fails the query |
| `parse…()` gives an error | | The casts. Kusto, where bad text of a time gives null and a `where` drops the row with nothing said, and Splunk, which gives no error [47]. |
| Longs | Kusto [16] [17]. Out of range is an error in PostgreSQL [18]. | SPL and JavaScript have one number type. SPL2 has `int` and `long`, and `5` is an `int`. |
| `5 / 2` is 2.5 | MySQL, to lose nothing without being asked | Kusto: `1/2` is 0 [17], PostgreSQL |
| A fraction is dropped by a cast of a number, and not of text | Kusto, for numbers [19]. PostgreSQL refuses text with a fraction as an integer. | PostgreSQL, which rounds a number |
| A float is read by its shortest text | None | PostgreSQL, which widens it exactly |
| `date('2024-01-31') + P1M` is 29 February 2024 | PostgreSQL and Java | PHP, which runs over. Kusto and Splunk don't say what a step does at the end of a month [47]. |
| A list equals value by value | PostgreSQL | Kusto, where it has to be cast |
| A list compared with one value is true if any of its values is | | PostgreSQL and Kusto, which have an operator or a function for it |
| No NaN or infinity | MySQL. Out of range is an error in PostgreSQL [18]. | PostgreSQL, which has both [18], and Kusto |
| Escapes | Kusto [20] and ES\|QL [7], both with a raw form | PostgreSQL has none in plain quotes [21] |
| Number forms | PostgreSQL, other than `5.` [21] | Kusto, which has no separators on its page [16] |
| Dates and datetimes have no literals. Each is made by a function with constant text, as `date('2024-07-01')`, which is checked as a literal is. | Kusto's `datetime(…)` [22] and SQL's casts, where a constructor has the name of its type [47]. A bare `2024-03-01` can't be told from arithmetic when it is slightly wrong, as `2024-3-1` is 2020. | A bare ISO literal, which Stroom had. SQL's `DATE '…'`, the name of a type before text in quotes. Durations and periods, which keep bare literals, as `1h` and `P1D` can't be taken for arithmetic. |
| Datetimes are 1 ns, years 1 to 9999 | The range of Kusto [22] and BigQuery [8]. Java's `Instant` [41] and Grafana's server [42] have 1 ns, as do OpenTelemetry's timestamps [30]. | 64 bits of nanoseconds, as ClickHouse at its finest [28] and Elasticsearch's `date_nanos` [29], only reach 1677 to 2262. Kusto: 100 ns. PostgreSQL [23] and BigQuery: 1 µs. |
| One precision | Kusto, Java | Trino: `TIMESTAMP(p)` [31]. ClickHouse: `DateTime64(p)` [28]. |
| Digits are cut off | ClickHouse, for whole seconds [32] | Trino, which rounds [31] |
| A date type | PostgreSQL [23], Trino [31], Parquet [33] and Iceberg [34] | Kusto, where `date` is `datetime` [35] |
| A date widens to a datetime, in a comparison only | BigQuery: `DATE` to `DATETIME` [8] | A date beside a datetime as the branches of `if()` or the items of a list, which is refused, so that the instant that is chosen from the day is seen |
| No time of day | Kusto, where `time` is `timespan` [35] | PostgreSQL, BigQuery and Trino |
| Long and double | BigQuery, where the smaller names are all `INT64` [36] | Kusto: int, long and real [35] |
| Decimal | Kusto: 128 bits [37]. BigQuery and Trino: 38 digits [36] [31]. It widens to double in BigQuery and PostgreSQL. | |
| Names: case matters, and an unknown one is refused | Kusto [6] | SQL ignores case unless a name is quoted |
| An `any` is cast, and is otherwise an error for the row if its kind is wrong | Kusto's `dynamic` [40], which is cast | Splunk, which reads each value by what it looks like [5] |
| One type for `if()` | PostgreSQL and Kusto | |
| Totals keep their type | BigQuery | PostgreSQL, where the sum of longs is numeric |
| Row errors are values | None of them: it is so that one bad event doesn't stop a search | PostgreSQL, which fails the query |
| Text by code points | PostgreSQL in its C collation and Java. Kusto's docs don't say. | Language-aware collations. Splunk, which sorts text that looks like a number as a number. |
| Ignoring case folds each code point to its upper case and then to the lower case of that | | Kusto, which ignores case only for ASCII. Unicode's own simple case folding, which doesn't fold `İ`. |
| IPv4 in IPv6 is IPv4 | Trino, which holds both in one form | PostgreSQL keeps the two apart |
| `date - date` is a period of days | PostgreSQL, which gives the whole number of days, and BigQuery, which gives an interval. The days between two dates are days of the calendar, and have no hours. | Kusto, where it is a timespan, as it has no date type [47] |
| JSON by brackets, then cast, compared with a value, or read by a text operator: `doc['user'] = 'bob'`, `doc['msg'] contains 'x'` | Kusto's `dynamic` [40], PostgreSQL's subscripts. Kusto compares `d.user == 'bob'` with no cast, and allows `d.msg contains 'x'` [46]. SQL's `JSON_VALUE` and Splunk's `spath` give text. | Kusto also has dots. JSON against JSON is refused, as whether `1.10` equals `1.1` has no good answer. |
| Lists count from 0 | Kusto, JSON | SQL counts from 1 |
| IP address | PostgreSQL [38], Trino [31], Elasticsearch [39] | Kusto and BigQuery list none |
| List and JSON | PostgreSQL and BigQuery have both [36] | Kusto has `dynamic` for either [40] |
| No UUID or bytes | | PostgreSQL and Trino have both |
| The context zone, which the text of a query can set | PostgreSQL's session [23] | Kusto, which is always UTC [22] and has no zone of the query. Splunk, which has none either, and says that a snapped range gives users in different zones different events [47]. |
| Dates and numbers don't mix | PostgreSQL: "Comparing a date to an integer should be (and now is) rejected" [1] | |
| A duration literal is whole numbers and units in lower case, the largest first, as `1h30m`, with no fractions | Kusto, where a literal is exact time and `1d` is 24 hours [24]. Each amount has one spelling. | Kusto's `1.5h`, which is written `1h30m` here. Kusto has no weeks and no compounds [24] [47]. |
| A period has `=` and no order, one of days too, so `<`, `min()`, `max()`, `least()` and `greatest()` refuse one, and the refusal names `daysBetween()`. It has a sum, which adds its months and its days. Nothing makes a duration of one. | Java's `Period`, and one rule for the type, with no check of each value: `P1M` against `P30D` has no answer, and an order for periods of days alone would fail for a row whenever a period of both arrived. Months add to months and days to days, so a sum is well defined. | PostgreSQL's `interval`, with a month as 30 days |
| `1d` and `1w` are durations, of 24 and 168 hours in every place. A period is written in ISO 8601 only, as `P1D`, `P2W`, `P1M` and `P1Y`, so `P1D` is the day of the calendar, and `1M` and `1y` are refused, with `P1M` and `P1Y` as their hints. A period never compares or mixes with a duration: `P1M = 30d` and `P1D = 24h` are refused. | Kusto, where `1d` is a timespan of 24 hours [24], and Stroom before these rules. ISO 8601 and PostgreSQL's `INTERVAL '1 day'`, where a day that is written out is one of the calendar. Splunk has the same split, with the letters the other way round: its `1d` is a day of the calendar, and `24h` is "usually but not always" the same [47]. One rule says which is which: a literal that starts with `P` is a step of the calendar, and a short literal is exact time. These rules once made `1d` a day of the calendar where it was added to a datetime, and 24 hours everywhere else, and each place where the two met needed a rule of its own. | PostgreSQL's `interval`, which holds months, days and seconds apart: `'1 day' = '24 hours'` is true there, though the two add differently where the clocks change, and `'1 month' = '30 days'` is true. Java's `Duration.parse()`, which reads `P1D` as 24 hours. |
| A step of the calendar on a datetime is a period: `Time + P1D`, which is `addPeriod()` | PostgreSQL, where adding `interval '1 day'` is the step, and Java's `Period` | Kusto's `datetime_add('day', …)` and SQL Server's `DATEADD(day, …)`, which name a unit as text and have no zones. Neither Kusto nor Splunk says what a step does at the end of a month or where the clocks change [47]. |
| A date and a duration are refused together, whatever the duration, with a hint of the three things that can be meant, as is a date less a datetime. A date is made a datetime first: `startOfDay(Day) + 6h`. | Java, whose `LocalDate` has no hours to add to. A duration of whole days is not let through, as `1d` is 24 hours and not a day of the calendar. | PostgreSQL, where `date + interval '6 hours'` is a timestamp |
| Conditions are booleans, and a number is not one | PostgreSQL and Kusto | MySQL |
| `like` has `%` and `_` | SQL and Splunk's `like()`. Kusto has no `like`. | Elasticsearch, and Splunk's `search`: `*` and `?` |
| `contains`, `starts with`, `ends with` and `has` ignore case, with `_cs` to match it | Kusto. Splunk's `search` ignores case. | PostgreSQL, and Splunk's `like()` |
| `has` works on any text | Kusto | Elasticsearch's `match`, which is for analysed fields |
| A cast of any number but 0 to a boolean is true | Kusto, Splunk and PostgreSQL | |
| A sort is ascending | SQL and Splunk | Kusto, which is descending |
| Kusto's spellings of text operators are accepted | Kusto | |
| `abs()` and `sign()` | Kusto and SQL, and Splunk for `abs()` | |
| `round(x, 0)` is the whole number | Kusto and SQL | |
| `periodBetween()` counts whole units, and `daysBetween()` whole days of the calendar | Java's `Period.between()`. `daysBetween()` agrees with the days that Kusto's `datetime_diff` counts [47]. | Kusto's `datetime_diff()`, which counts the boundaries that are crossed, so 30 December to 1 January is 1 year [47] |
| A double has an exponent outside 0.000001 to 1e21 | JavaScript and JSON | Java, from 0.001 to 10,000,000 |
| A week starts on a Monday, in `floor()`, `window`, `startOfWeek()` and `dayOfWeek()`, which is 1 for a Monday | ISO 8601. Splunk's `%V` and Kusto's `week_of_year()` are ISO weeks too [47]. | Kusto's `startofweek()` and `dayofweek()`, and Splunk's `@w0`, which start on a Sunday [47] |
| `has` with words needs all of them, anywhere | Splunk's words, and Kusto's `has_all` | Elasticsearch's `match_phrase` |
| Grammars in ANTLR 4 | Trino, Spark SQL and ES\|QL | Stroom today, whose parser is written by hand. PostgreSQL uses Bison. |
| `=` is exact for every source, and `has` is the index's own search | ES\|QL, where text fields without a full-text function "are case-sensitive and need to match the full string" [43] and `:` is for full text [44]. Kusto: `==`, and `has` for its term index [14]. Trino doesn't send conditions on text to MySQL, which may ignore case [45]. | Elasticsearch's own queries, where `match` is usual for a text field |
| What the index can't narrow is checked row by row | Kusto, which scans the column [14] | |
| Nulls in order | Kusto [25] | PostgreSQL, the opposite [26] |
| Text with no offset that is in a query, or that a `parse…()` reads, is read in the zone that is named, or else in the context zone. Stored data with no offset is read in the zone that its source declares, or else in UTC, and never in the context zone. | Splunk's `strptime()`, which uses the zone of the user, for what an author writes or chooses to read. Kusto's `todatetime()`, which is UTC, for stored data, so that a stored value never depends on who reads it. | Kusto, which is UTC for both, and Splunk, which is the user's for both. Stroom before these rules, where `parseDate()` was in UTC unless it was given a zone: the upgrade writes `'UTC'` into a saved one. |
| Quick filters and column filters find no value for `!=` | Spreadsheets | SQL, and Splunk's `search`: `!=` leaves them out but `NOT` doesn't [27] |
| A box with a mistake shows nothing, and one that is only unfinished keeps the last good result | Kusto and SQL, where a query with a mistake gives no rows. Grids that keep the last good rows while typing: `a or` is a mistake on the way to `a or b`, and emptied the list for a moment [46]. | Kibana, which runs only on Enter |
| Boxes ignore case and not accents | Kusto's `=~` and `contains`, which ignore case only for ASCII, and Elasticsearch's standard analyser | MySQL's default collation and Windows search, which ignore accents |
| Spaces in a box separate terms that must all match | GitHub's and Google's search, and Splunk's `search` | Spreadsheets' column filters, where what is typed is one value |
| `not`, then `and`, then `or` in StroomQL | Kusto, SQL, Splunk's `eval` and `where`, and XPath | Splunk's `search`, where `OR` comes before `AND` |
| `not`, then `or`, then `and` in boxes, with a space as `and` | Splunk's `search` and Google's search | StroomQL, Kusto and SQL |
| A warning for `and` and `or` with no brackets | Linters, such as ESLint's `no-mixed-operators` | Kusto and SQL, which say nothing |
| Include and exclude are kept, before grouping | Stroom's saved dashboards | |
| A value that could be stored before keeps its bytes | Stroom's stored keys, groups and hashes. In LMDB, which packs entries into pages with no compression and rounds each to an even length, 2 bytes fewer for a datetime was measured to save 0% to 7% of a row, which is too little to give up the keys that are stored. | |
| A datetime or duration with a part of a millisecond is stored in a compact form that marks its own end | A prototype, which was tested on 300,000 of each | |
| Text of a datetime can have one space in place of the `T`, in a field and in constant text alike, as there is one reader | Kusto's `todatetime()` and SQL's databases. It is the form that SQL sources, CSV files and most logs hold, and was a column of nulls with nothing said [46]. | ISO 8601, which has only the `T`. Kusto, which reads RFC 822, RFC 850 and other text silently [47]: here any other form is read with a pattern. |
| A search reports how many casts of text that isn't blank gave null | The rule that a mistake is reported [46] | Kusto and Trino, which say nothing |
| A source that only gives text declares its fields as text | Kusto and SQL, where a use that needs another type is refused when it is written. `any` is for stores that hold values of mixed types. For text alone it turned a refusal with advice into an error for every row [46]. | Splunk, which reads each value by what it looks like [5] |
| A constant of a type that has no literal is read as that type where it is compared alone with a value of it: quoted text against an IP address, a number against a decimal | A parameter, which is read by the type of its field. The type is the field's, and is not guessed from the text. SQL, where `1.1` is exact against a decimal [46]. | Quoted text against a number, which has a literal of its own, and is still refused. Constant text against a named field of a time is read by the same reasoning, as a date and a datetime have no literal either. |
| A constant network after `=` tests the range, in every clause | Splunk's `search` [46]. A `where` and a `filter` would differ otherwise. | `=` between two addresses, and grouping and joins, which are equality |
| Stroom writes a duration into StroomQL as it is shown, `1h30m` and `1d` | The rule that what Stroom writes reads back as the same value of the same type | |
| `floor()` and `window` count by the type of their size, and not by its value. A duration is counted on the timeline, from Monday 1970-01-05T00:00Z, so `1d` is 24 hours from midnight in UTC. A period is counted on the local calendar, so `P1D` is the local day and `P1W` starts on a Monday. | A duration knows no calendar and no zone, and a period follows the calendar, so the type says which count is meant, and `24h` and `1d`, which are one value, can't count differently. A `window` counts as `floor()` does, so that a query that moves from grouping by an `eval` of `floor(Time, P1D)` to a `window` keeps its buckets. Splunk, whose spans under a day count from 1970 in UTC and whose spans of a day or more count from midnight in the user's zone [47]. | Counting by the value of a size, which these rules once had: whole days were buckets of the calendar and a smaller size followed the local clock, which could be predicted only from a table of sizes [46]. Stroom's windows before, where `7d` was every seven days from 1 January 1970, a Thursday: the upgrade writes `by P7D offset P3D`, which keeps those weeks. Splunk's origin for a size that doesn't divide 96 hours, which is 1 January 1970, where the origin here is a Monday, so that `1w` falls on one [47]. |
| A pattern has named placeholders in braces, in English, and writes and reads the same text. Text with no braces that isn't a style is refused. | None of them: a name says what a part is, where the meaning of a letter differs from tool to tool. `YYYY-MM-DD`, `%Y-%m-%d` and `hh:mm` with no `a` were accepted by Java and were wrong [46]. With braces each is refused, and a pattern of Java gets its braced form as the hint. | Java's letters, which Stroom's saved patterns have, and which the upgrade converts. Splunk's POSIX `%` formats, some of which depend on the locale, and Kusto, which has no pattern that reads and no names, offsets or free text in one that writes [47]. |
| A time zone that is an argument has three forms, `'UTC'`, an offset as `'+01:00'` and an id of the tz database as `'Europe/London'`, each spelled exactly | The rule that a zone has few spellings. An abbreviation is refused, as `EST` and `BST` each mean more than one thing, and a short id, as `CET`, doesn't say which place's changes of the clock it follows. | Kusto, which takes every id of the tz database, as `CET`, `EST`, `GMT`, `Etc/GMT+1` and `US/Pacific` [47]. PostgreSQL, which ignores case, and Java's `ZoneId`. A zone in data, which is read more widely, as data can't be corrected. |
| A function that reads a calendar takes a time zone as its last argument, and a datetime is one instant that is never shifted | PostgreSQL's `date_trunc('day', t, zone)` [46] | Kusto, where `datetime_utc_to_local()` gives a shifted value that is still a `datetime` and nothing else takes a zone, and Splunk, which has no zone argument [47] |
| A decided `and` or `or` wins over an error, as over a null, and so does a match in `in` | Kusto and Splunk, where a failure is a null and `true or null` is true, and SQL, where the side that decides usually wins, and where a match in `in` wins over a null among its values. `y = 0 or x / y > 2` is the usual guard, and lost the row that it guards. An error that decides a result is still reported, so no mistake that changed one is hidden [46]. | |
| `is true`, `is not true`, `is false` and `is not false` | SQL. A negative condition leaves out a row with no value, which is the unsafe side for events, where most fields are missing from most rows. `(Feed = 'A') is not true` keeps such a row, for any condition [46]. | Kusto, where `!=` keeps it [13] |
| `isEmpty()` and `isNotEmpty()` | Kusto [46] | |
| `<>` is `!=`, and `order by` is `sort by` | SQL, and Kusto for `order by`. `==` and Kusto's text operators were accepted already [46]. | |
| `x in (Groups)` gives the values of the list | Kusto, where it is the one way to write it, and a list among the values gives each of its values. It was refused only to advise `x in Groups`, and has no other meaning where `x` is one value [46]. | SQL, where a list in a list is one value |
| A pipe, `;`, `--` and Kusto's verbs are refused, each with a message that names StroomQL's clause | The rule that a message suggests what to write. To accept a pipe would promise an order and a repeating of clauses that StroomQL doesn't have [46]. | Kusto and Splunk |
| A query with no `select` shows every column, where it has no grouping | Kusto and Splunk [46] | SQL, which refuses it, as it is refused here with grouping |
| `sort by` can be after `select`, and `eval a = 1, b = 2` | SQL and SPL2 for the sort. Kusto's `extend` and Splunk's `eval` for the comma [46]. | |
| A word that means something only beside another, as `with`, `by` and `on`, is a name elsewhere, and no new word is reserved | Kusto, whose keywords are in lower case only, and SPL, which reserves nothing in `eval`. Each new clause had broken fields of its name [46]. | SQL's reserved words |
| Backticks quote a name that is never a parameter | ES\|QL [7], MySQL, BigQuery and Spark | Kusto's `['…']`, which is a list here |
| `limit 10 offset 100` | PostgreSQL and MySQL | MySQL's `limit 100, 10`, which here is 100 groups and 10 rows of each, and is warned of where the query has fewer than two levels of grouping |
| `stDev()` and `variance()` are of a sample, and `stDevP()` and `varianceP()` of a population | Kusto, Splunk and SQL, which each have the population under another name. A threshold that was copied from one of them fired differently, with nothing said [46]. It is the one change that the comparison with Splunk and Kusto made to the design of the time types [47]. | Stroom before, which divided by n |
| `case()` with an odd number of arguments is a list of conditions and a last value | Kusto. Stroom's own form, a switch on a value, has an even number, so neither can be taken for the other [46]. | Splunk's, which has no last value, can't be told from the switch, and gets a message |
| `bin(x, size)` rounds a number onto a multiple, and a time is rounded by `floor(x, size)` | Kusto, for a number [46]. A time has `floor()`, `ceiling()` and `round()`, with an origin and a zone, so `bin()` of one would be a second name for `floor()`, and is refused with that as its hint. | Kusto's `bin()` of a datetime, and its `floor(x, n)`, which is its `bin()`. Here a number after `floor()` of a number is a number of decimal places. Splunk's snap, which only floors [47]. |
| `round()` rounds a half away from zero: `round(-5.5)` is -6 | Splunk, PostgreSQL's `numeric` and spreadsheets [46] | Java's `Math.round()` and JavaScript, which give -5. The rounding of a datetime, where a tie goes later. |
| Arithmetic of constants that fails, as `1 / 0`, is refused when the query is compiled | SQL and Kusto, which work out constants first. The value of a constant was already worked out then for a cast, a `parse…()`, a term of a `where` and an argument that must be a constant, so one mistake was refused in a `where` and was an error for each row in an `eval` [46]. | |
| `avg`, `iff`, `strcat` and `\|\|` get a message that names Stroom's function, and are not accepted | As the message for Kusto's verbs [46] | Kusto, Splunk and SQL |
| A search says when `countDistinct()` gave an estimate | Kusto, Splunk and SQL, where the function of that name is always exact [46] | Elasticsearch's cardinality, which says nothing |
| `substring(x, start, end)` takes an end | Java, and Stroom's saved content | Kusto, Splunk and SQL, which take a length [46] |
| A JSON field can be in a `where`, as a condition that is checked | The rule that what the index can't narrow is checked row by row. It was the one such condition that was refused [46]. | Elasticsearch's own search of a key of a `flattened` field, which is to be sent to it later |
| A field keeps the form that it is declared with, one value or many, whatever is indexed later | Kusto and SQL, where the schema says and the data can't change it. A saved query was refused once one document repeated a field [46]. | Splunk and Elasticsearch, where any field can have many values |
| `*` and `?` are wildcards in a plain term of a box, other than a `?` that starts the term, and `\*` is the character | Splunk's `search`, Kibana and Lucene, spreadsheets' search boxes and GitHub's code search, and Stroom's quick filters before these rules. Read as a character, `fail*` found nothing and no mistake was said, though a wrong filter is never to be taken for a right one. That reading had no reason of use: it made the filters matched in memory work as those that a database matched [46]. | `like` in StroomQL, which has `%` and `_` |
| A datetime that is typed with equals in a box covers the span that was typed: `2024-07-01` is the day | Kibana, GitHub's search and a spreadsheet's ticks. In a box the precision that was typed is the only sign of what was meant [46]. | StroomQL, Kusto and SQL, where `Time = '2024-07-01'` is the start of the day alone. StroomQL gives a hint for it. |
| A note under a box says how it was read | StroomQL's warning for `and` and `or` with no brackets, and a spreadsheet's mark on a number that is held as text [46] | Kibana and Splunk, which say nothing |
| A JSON scalar casts as the value that it holds | Kusto: `tolong(d.bytes)`. One rule, where JSON that is text was null as a number, refused as a date and read by `toList()` [46]. | |
| `jsonValue()` gives text, and `jsonQuery()` gives JSON | SQL's `JSON_VALUE` and `JSON_QUERY`, as in BigQuery and SQL Server [46] | |
| `split()` makes a list of text, `joinList()` makes text of a list, and `makeList()` and `makeSet()` are totals that give a list, of every value and of each value once, each with a limit | Kusto's `split()`, `strcat_array()`, `make_list()` and `make_set()`, which have a limit too. Splunk's `split()`, `mvjoin()`, `list()` and `values()`. PostgreSQL's `string_to_array()`, `array_to_string()` and `array_agg()` [46]. | |
| A null in a list is ignored alike by `in`, `not in` and `!=` | Kusto and Splunk, which have no third answer here. The spellings were said to find the same rows, and under `not` they didn't [46]. | PostgreSQL's `<> ALL`, and values that are written in brackets one by one, as `x not in ('a', y)` where `y` is null, which keep SQL's rule |
| Blank text is null from `parseJson()`, and `isJson()` tests text | The other `parse…()` functions. SQL's `IS JSON` and Splunk's `json_valid()` [46]. | |
| A sort that is made in a column's menu ignores case, and `sort by` is exact | Spreadsheets and file managers, and the column's own box, which ignores case. Kusto and Splunk for `sort by` [46]. | |
| The `select` of a bracketed query carries the types of its columns | Kusto and SQL, so that `in (from …)` is checked when the search starts [46] | |
| A double key matches a decimal key only where the double is exact, with a warning | Exact equality of numbers | SQL, which makes the decimal a double |
| Errors are grouped by their message without the value | None: a message that had its value made a group for each bad value | |
| A column with no format has the format of its type | Kusto and SQL, where every column has a type and a grid shows each datetime alike. A `max()` of a time showed another hour than the field beside it [46]. | Splunk, which types each value |
| A Number format with no decimal places set shows the number's own digits, and its separators are fixed | Spreadsheets' General, Grafana's `auto` and Kusto's grid [46] | Splunk's `"commas"`, which has 2 places. Java's `DecimalFormat`, which uses the server's locale. |
| A download is as shown or is its values | Grafana, which asks. Kusto gives values [46]. | |
| Flat results carry the type of each column | Kusto's API, and SQL's drivers [46] | |
| A duration of zero is `0s` | Go, Prometheus and Grafana [46] | |
| An analytic rule or a report with a parameter that has no default is refused when it is saved | Kusto, which demands a value. A condition that is left out widens what a rule finds, with nothing said [46]. | Dashboards, where an absent parameter leaves its condition out, as "no filter set" |
| The end of a unit is the start of the next, and there is no `endOf…()` | None of them: a last instant depends on the precision, and the start of the next unit doesn't | Kusto's `endofday()`, which gives 23:59:59.9999999, for an inclusive `between` [47] |
| A reading of a clock that the clocks skip moves forward by the length of the gap, and one that happens twice is the earlier | Java's `ZonedDateTime` [47] | Kusto, where a reading that is skipped is the instant an hour earlier [47] |
| `now()` is one instant for a search, and is the scheduled time of a scheduled run | Splunk and Kusto [47] | |
| A year that the text of a datetime lacks is taken from a reference that is given, and is never assumed | Splunk at index time, which takes the year from the event before or from the clock, and gives 29 February the last leap year [47]. Here the reference is written, and the limit is one day ahead. | Splunk's limit of two days [47] |
| A total of times gives a typed value: the type of what it was given, or a duration for a spread | None of them: nothing is made a number on the way | Splunk, where a total of times is a plain number, and `min` and `max` fall back to the order of text [47] |
| A percentile of times is interpolated, so the median of two values is midway between them | SQL's `PERCENTILE_CONT` [47] | Splunk and Kusto, which take the nearest rank, and are estimates [47] |


## How Stroom differs today

*Today* is Stroom before these rules. It was measured on this branch before they were built, by evaluating about 100
literals, 9 casts of about 75 values, every pair of 27 values with four comparisons and of 16 with four operators, and
about 60 conditions, and by reading the code of the data sources. The rows on `stDev()`, `round()`, windows,
wildcards in boxes, the Number format and columns with no format are from the code and from what was recorded of
Stroom before, and were not measured so. `BREAKING_CHANGES.md` has every change that a person who upgrades needs to
know of. Where saved StroomQL changes its meaning, the upgrade rewrites it, silently where the rewrite is exact, or
lists it as a warning or as an error. The differences that it accepts and doesn't list are named in
[Outcomes](#outcomes), and `BREAKING_CHANGES.md` has each.

| Today | By these rules |
| --- | --- |
| **Writing** | |
| `2024-07-01` is `2016`, and a bare `2024-07-01T00:00:00.000Z` in a `where` is a datetime | Both are refused, with `date('2024-07-01')` and `datetime('2024-07-01T00:00:00.000Z')` as their hints. A saved bare datetime is rewritten to the function at the upgrade. |
| `5` is a double, and `9007199254740993` is rounded | A long |
| `true`, `null`, `.5` and `PT1H` are fields' names | `true`, `null` and `.5` are values. A bare `PT1H` is refused, with the hint `1h`, and `P1D` is a period. A saved name of a field of either shape, in any case, is rewritten as `${PT1H}` or `${p1d}`. |
| `1h30m` and `1.5h` are refused in expressions, and `'1.5h'` is read as a duration against a duration field | `1h30m` is a duration. `1.5h` is still refused, with `1h30m` as its hint, and a saved `Elapsed > '1.5h'` is rewritten to `Elapsed > 1h30m`. |
| `now() - 1d2h` is allowed in conditions and time ranges alone. `now() - 1M` is a step of the calendar in UTC. A day or a week that is added there to a datetime written with no offset is one of the calendar in the user's time zone. | `1d2h` is a duration of 26 hours in every clause, and a saved `now() - 1d` or `day() - 1w` is the instant that it was. A step of the calendar is a period, so a saved `now() - 1M` is rewritten to `addPeriod(now(), -P1M, 'UTC')`, and `1M` is then refused. A saved step of days or weeks after absolute text is rewritten by the zone of the text, as `datetime('2024-03-30T12:00') + P1D`. |
| `'a\nb'` is `anb` | A new line |
| `where X = apple` is text, `where 'X' = 5` is the field and `having Y > Nothing` adds a column | A name, refused, refused. A saved `apple` that was text, and is now the name of a field, is put in quotes at the upgrade. |
| `having Elapsed > 1h` is refused: issue 6115 | A duration. Constant text against a column of durations is read as a duration too, by the column's type, whatever its format. |
| `where X is null` is refused, and `= null` is the text | Works, and is refused, with advice to write `is null` |
| `in (-1)` is refused, and `in ('a b', 'c,d')` is split at the comma and the space | Works, and is two values |
| A condition's value has no type, so `5` and `'5'` are the same | It has the type it is written with |
| Text in quotes in a `where` against a datetime field is read as a datetime, with date points and steps inside it. Text with no offset is read in UTC by most data sources, and in the user's zone by the rest. | Constant text against a named datetime field is read by the [reader of datetimes](#the-reader-of-datetimes), and with no offset is in the context zone. A saved one with no offset is given its `Z` at the upgrade on a source that read it in UTC, and a saved date point or step is rewritten to its function: see [Upgrading saved times](#upgrading-saved-times). |
| **Casts** | |
| `toLong(X)` of text is 3600000 for `1h` and 60000, a minute, for `1M`. `toLong()` of a datetime or a duration is milliseconds. | Null and null for the text. `toLong()` of a datetime or a duration is refused, and a saved one is rewritten at the upgrade to `floor(sinceEpoch(Time) / 1ms)` or `floor(Elapsed / 1ms)`. |
| `toLong(X)` of `1e3` is an error, though `toDouble(X)` is 1000 | 1000 |
| `toInteger(1e10)` is 2147483647, and `toInteger('9223372036854775808')` is -1 | `toInteger()` is deprecated, and of a number that doesn't fit an integer is null. `toLong(1e10)` is 10000000000, and text that doesn't fit is null. |
| For text, `toBoolean(X)` of `a` is false and `toLong(X)` of blank is an error | Null. Written as a constant, as `toBoolean('a')`, it is refused. |
| `parseDuration(5)` and `formatDuration(5)` take a number as milliseconds, and `toString(Time)` and a datetime joined to text give `2024-03-01T10:00:00.000Z` | A number is never a time and a time is never text, so each is refused. A saved one is rewritten at the upgrade, to `5 * 1ms` and to `formatDatetime()` with the fixed pattern that writes the old text. |
| `formatDate()` and `parseDate()` are of a datetime, with a pattern of Java's letters, in UTC unless they are given a zone | They are of a date, and `formatDatetime()` and `parseDatetime()` are of a datetime. A pattern has placeholders in braces, and the zone is the context zone unless one is given. A saved use is rewritten at the upgrade, with its pattern converted and `'UTC'` written: see [Old patterns](#old-patterns). |
| `day()`, `week()`, `month()` and `year()` with no argument are the start of the current unit, in UTC in a `where` | `startOfDay()` and the like, with a zone, and `day(x)` is the day of the month. The old names with no argument are refused, and a saved one is rewritten, as `startOfDay('UTC')`. |
| `floorDay()`, `ceilingHour()`, `roundMonth()` and the like round to a unit on the local clock, and `roundDay()` goes down at a tie | `floor()`, `ceiling()` and `round()` with a size, where `round()` goes up at a tie. A saved one is rewritten to the form that keeps its result: see [Old rounding to a unit](#old-rounding-to-a-unit). |
| `formatDuration(d)` and a duration that is shown give one unit, scaled and rounded, as `1.5h`. `formatISODuration()` and `parseISODuration()` are the ISO forms, where `P1D` is 24 hours. | The short form, exact, as `1h30m`, which `parseDuration()` reads back. The ISO form is the `'iso'` style, and ISO text with a date part is an error, as `P1D` is a period. Every saved `formatDuration(d)` is listed as a warning. |
| `typeOf(Time)` is `date` | `datetime`. A saved `typeOf(Time) = 'date'` is rewritten. |
| A time zone is any id that Java reads, in any case, as `'GMT'`, `'CET'`, `'+0400'` and `'Etc/GMT+1'` | `'UTC'`, an offset as `'+04:00'` or an id of a place, as `'Europe/London'`, each spelled exactly. A saved constant zone is rewritten to its new spelling, with a warning where it is an id that links to another, as `'CET'`. |
| `formatDate(t, 'HH:mm', '')`, with a blank time zone, is UTC | A blank zone that is a constant is rewritten to `'UTC'` at the upgrade, and is refused after it |
| **Operators** | |
| `'5' + 5` is `55` | Refused |
| Whole numbers become doubles, so adding one to the largest long gives 9223372036854776000 | They stay longs, and it is an error for the row, or is refused where both are constants |
| `1h + 5`, `1d + 5`, a datetime and a number, and `1 / 1h` work, on milliseconds | Refused. A saved one is rewritten with its unit, as `sinceEpoch(Time) / 1ms + 1000`: see [Datetimes and durations as numbers](#datetimes-and-durations-as-numbers). |
| `null() + true()` is null and `true() + null()` is an error | Refused |
| `and`, `or` and `not` in `eval` and `select` are only functions: `and(a, b)` | They are operators in every clause, and the functions are kept |
| `round(-5.5)` is -5 | -6, as a half is rounded away from zero |
| `stDev()` and `variance()` divide by n, and `variance()` of no values is 0. Of datetimes or durations each is a number, of milliseconds. | They divide by n - 1, and no values gives null. `stDevP()` and `varianceP()` divide by n, and a saved `stDev()` or `variance()` is rewritten to them at the upgrade. Of times, the deviation is a duration and the variance is refused, so a saved one is rewritten with its unit too, as `stDevP(Elapsed / 1ms)`. |
| **Types and precision** | |
| Datetimes and durations are milliseconds. Plan B's time keys can be nanoseconds, but come back as milliseconds. `1ns` is refused. | Nanoseconds. Plan B's time keys still come back as milliseconds: see [Not covered](#not-covered). |
| Datetimes go to the year 292 million | 1 to 9999 |
| There are six number types, and `5.0` of a float is not a double | Long, double and decimal |
| A database's `DECIMAL` with a fraction is a double | A decimal |
| A field of Elasticsearch with many values is text with `, ` between them. An index gives the first value that is stored, and extraction the last. | A list, if the field is set as having many values, and otherwise its first value with a warning. `=` with one value is true if any of its values is equal. `joinList(x, ', ')` gives the old text. |
| Addresses are text, other than in Elasticsearch, where the field type is IPv4 | IP addresses |
| A database's `TIME` is text | A duration since midnight |
| **Comparing** | |
| `'apple' > 5` and `'apple' < true()` are true, and `'5' = 5` and `1 = true()` are true | Refused |
| `'10' < '9'` is false and `'10' < '9a'` is true | Both true |
| A datetime is more than a duration, as both are milliseconds, and a duration of an hour equals 3600000 | Refused. A saved `Time > Elapsed` is rewritten to `sinceEpoch(Time) > Elapsed`, with a warning. |
| A float and a double are equal within a millionth, and `-0.0 = 0` is false | Exact, true |
| A float of 0.1 is shown as `0.10000000149011612` | `0.1`, as it is read as the double that is nearest to its shortest text |
| `null() = null()` and `null() != 5` are true | Refused, and null for values that are null |
| Text compares with case in expressions, and without in conditions, where `=` has wildcards. `in` has case. | Exact in both. A term that was saved before keeps its meaning until it is typed. Saved StroomQL is rewritten at the upgrade where the rewrite is exact, as `'test*'` to `like 'test%'`, and is a warning where it isn't. |
| `if('a', 1, 2)` is 2, and `if(null(), 1, 2)` and `not(null())` are null | Refused, 2, null |
| `case('5', 5, …)` is not a match, and `inRange(null(), 1, 2)` is an error | Refused, refused |
| **Rows** | |
| Nulls are last ascending, text ignores case, and text that can be read as a number is in its order | First, exact, text order. A sort that is made in a column's menu ignores case unless it is told not to, as one that a dashboard saved before still does. `sort by` in StroomQL is exact. |
| `window … by 7d` is every seven days from 1 January 1970, so from a Thursday, on the local calendar. A size in hours is counted from midnight in the standard time of the zone, so `by 6h` starts at 01:00 in a London summer. | A `window` counts as `floor()` does, by the type of its size: a duration on the timeline from Monday 1970-01-05T00:00Z, and a period on the local calendar. A saved size in `d`, `w`, `M` or `y` becomes a period, with the offset that keeps its starts, as `by P7D offset P3D`. A saved size in hours or less stays a duration, with an offset where it doesn't divide 96 hours, and with a warning where its starts differ in some zone, as for `by 1h`. See [Window clauses](#window-clauses). |
| `floorTime(t, 'P7D')`, `ceilingTime()` and `roundTime()` take a size as ISO text, with a day as 24 hours, and count it on the local clock from 1 January 1970, a Thursday | `floor()`, `ceiling()` and `round()` take a size that is a duration or a period, and the old names are refused. The upgrade writes the form that keeps the result, as `floor(t, P7D, date('1970-01-01'))`, whose origin keeps its weeks: see [Old rounding to a size](#old-rounding-to-a-size). |
| Long `5` and double `5` are two groups, and joins compare text and don't match blanks | One group, by value, match |
| **Data sources** | |
| `=` on an analysed field finds its words in any order and case, on a Keyword field has wildcards, and in SQL ignores case and accents | Exact. `has` is for the words. |
| `!=` matches a row with no value in memory and in Lucene, Solr and Elasticsearch, fails in `ExpressionMatcher` and doesn't match in SQL | Doesn't match |
| `is null` is dropped by Lucene, Solr and Elasticsearch: issue 5914 | Works |
| `not (x != 5)` matches nothing in Lucene: issue 5915 | As `x = 5` where there is a value |
| `<` in a Lucene float field never matches a negative number or zero | Matches |
| A term with no value is dropped, so a receipt rule of only that term matches everything | Refused when it is saved. One that is already saved matches nothing, and is logged. Only a condition whose value is nothing but parameters that are absent is left out, and the search reports each that is. |
| An analytic rule or a report with a parameter that has no default leaves the condition out | Refused when it is saved, as a processor filter is. One that is already saved is listed first at the upgrade, and fails at its next execution, and at each one until it is put right, with the reason in its execution history. A caller of the API can ask for an absent parameter to be refused. |
| A field of an extraction, of a CSV or of events searched with no index is compared by what its value looks like | It is text. A use that needs another type is refused when it is written, with the cast in the message, and a saved comparison with a number is given the cast at the upgrade: `toLong(${Bytes}) > 5`. |
| Extraction reads `5d` and `0x1p3` as doubles, CSV refuses them, and neither trims in the same way | One reader |
| **Filters** | |
| Column and dashboard filters compare datetimes and durations in milliseconds, so a term with a part of one is refused, and a value with a part of one is compared by its millisecond | To the nanosecond |
| A column with a Number format shows, sorts and filters a datetime and a duration as its milliseconds, and a boolean as 1 or 0 | A format never reads a time or a boolean as a number. The column's expression says so, as `sinceEpoch(x) / 1ms` or `x / 1ms`, and what is saved is rewritten at the upgrade where its type is known. |
| A column with a Date Time format shows, sorts and filters a number as milliseconds | A format never reads a number as a time. The column's expression says so, as `fromEpoch(x * 1ms)`, and what is saved is rewritten at the upgrade where its type is known. |
| A `*` in a plain term of a quick filter is a wildcard where the filter is matched in memory, and a character where a database matches it | A wildcard in both, as `?` is after the first character of a term, and `\*` is the character. A `?` that starts a term is still the match type of the starts of words. |
| A Number format with no decimal places set shows none. It rounds a half to the even digit, and its separators are those of the server's locale. | It shows the number's own digits, rounds a half away from zero, and its separators are fixed. A saved format with no places set is given 0 at the upgrade, so it looks as it did. |
| A column with no format, as any column of an expression, shows a datetime as fixed text in UTC with three digits of a second, as `2024-03-01T10:00:00.000Z`, and its count or total is text in Excel | It has the format of its type, in the table, in Excel and in charts. A datetime is in its default form in the context zone, with its offset. Nothing saved is rewritten for it: it is the accepted difference of datetimes shown with no format. |
| A download is what the table shows | It is as shown or is its values, as is chosen, and a cell of Excel is a number, a date or a duration by its type |
| In a quick filter, a space comes after `or` and `and` before it, so `a b or c` is `a and (b or c)` and `a and b or c` is `(a and b) or c` | Both are `a and (b or c)` |
| The boxes of the Elasticsearch index's fields and of its rerank's text fields, the chooser of a table's columns, the known tags and the members of a floor map's cluster and of a group match a lower-case `contains` in the browser, so have none of a quick filter's syntax | As every other quick filter, read by the server. A picker, as of key bindings, keeps a plain `contains`. |


## How this is kept true

1. One reader for each type, and one class that compares, in `stroom-query-language`. Casts, operators, filters, rules
   and data sources use them, and literals use the same checks of range and of the calendar.
2. Tables of cases are the test: `expressions.md` for what an expression gives, with a row for each literal, each cast
   and each pair of types, `reading.md` for what the reader of each type reads, `sources.md` for what a condition
   finds, `filters.md` for what a box reads, and `stroomql-lexer.md` for the tokens of StroomQL. The cases of
   `sources.md` are run against each way of working out a condition that a test can hold: the matchers in memory, the
   SQL that is made, and a Lucene index. Each gives the same result, or refuses the condition where this record says
   that it can. `has` is tested for each analyser on its own. There is not yet a table of sorting, grouping and
   joining, of column filters, or of lists and JSON. Only five cases, of `reading.md` in Europe/London, are run in a
   time zone other than UTC, and `sources.md` is not run against Elasticsearch or Solr. Those are
   [still to build](#still-to-build).
3. A change to a rule changes this record, the tables of cases, the help, the user's guide and `BREAKING_CHANGES.md`
   together, and a change to what can be written changes a grammar.
4. There are two grammars: StroomQL, with entry rules for a query and an expression, and one for the boxes, which
   quick filters and column filters share, a column filter having no names of fields. A date term has no entry rule
   of its own, as its value is a [constant expression](#constant-expressions). Each has a table
   of what it reads and of what it refuses, with the message. The clauses of a query have no table, and are tested in
   `TestConditionReader`. A test checks that the keywords of the editor's colouring are those of the grammar of
   StroomQL.
5. A value gives the same result however it is given: as a literal, as text, in a field, as a parameter or by a named
   expression. `TestDateFunctionInputs` gives every argument of the functions of dates, durations and periods every
   kind of value in each of those ways, and checks that bad input is never silently accepted and that a mistake in a
   constant is reported when the query is compiled. The exceptions are listed in the test.
6. Every example of the user's guide, `stroom-query-common/docs/stroom_ql.md`, is run by a test, so the guide can't
   show what these rules refuse.
7. No message names a stage of the plan or this record.

The tables are Markdown, in `stroom-query-language/src/testFixtures/resources/stroom/query/language/cases`, so that
the tests of the data sources can run them too. Each case says whether its rule is built. A case of a rule that
isn't is not run, unless the system property `testAllCases` is `true`, so a case can be written before its rule is
built. The grammars are in `stroom-query-language/src/main/antlr`.


## Sources

1. <https://www.postgresql.org/docs/release/8.3.0/>, from a search's account of it
2. <https://trino.io/docs/current/functions/conversion.html>
3. <https://techcommunity.microsoft.com/discussions/azureobservability/alert-on-backup-jobs/268165>, from a search's
   account of it. Kusto's own pages don't state the rule.
4. <https://dev.mysql.com/doc/refman/8.4/en/type-conversion.html>
5. <https://docs.splunk.com/Documentation/Splunk/9.2.0/SearchReference/Search>, from a search's account of it, as the
   site refuses automated reading
6. <https://learn.microsoft.com/en-us/kusto/query/schema-entities/entity-names>
7. <https://www.elastic.co/docs/reference/query-languages/esql/esql-syntax>
8. <https://docs.cloud.google.com/bigquery/docs/reference/standard-sql/conversion_rules>
9. <https://www.elastic.co/docs/reference/query-languages/esql/esql-implicit-casting>
10. <https://www.postgresql.org/docs/current/functions-comparison.html>
11. <https://dev.mysql.com/doc/refman/8.4/en/comparison-operators.html>
12. <https://learn.microsoft.com/en-us/sql/t-sql/language-elements/null-and-unknown-transact-sql>
13. <https://learn.microsoft.com/en-us/kusto/query/scalar-data-types/null-values>. It has `null == null` as null,
    though <https://learn.microsoft.com/en-us/kusto/query/logical-operators> has it as false.
14. <https://learn.microsoft.com/en-us/kusto/query/datatypes-string-operators>
15. <https://learn.microsoft.com/en-us/kusto/query/tolong-function>
16. <https://learn.microsoft.com/en-us/kusto/query/scalar-data-types/long>
17. <https://learn.microsoft.com/en-us/kusto/query/numerical-operators>
18. <https://www.postgresql.org/docs/current/datatype-numeric.html>
19. <https://learn.microsoft.com/en-us/kusto/query/toint-function>
20. <https://learn.microsoft.com/en-us/kusto/query/scalar-data-types/string>
21. <https://www.postgresql.org/docs/current/sql-syntax-lexical.html>
22. <https://learn.microsoft.com/en-us/kusto/query/scalar-data-types/datetime>
23. <https://www.postgresql.org/docs/current/datatype-datetime.html>
24. <https://learn.microsoft.com/en-us/kusto/query/scalar-data-types/timespan>
25. <https://learn.microsoft.com/en-us/kusto/query/sort-operator>
26. <https://www.postgresql.org/docs/current/queries-order.html>
27. <https://help.splunk.com/en/splunk-enterprise/search/search-manual/10.2/expressions-and-predicates/difference-between-and-not>,
    from a search's account of it
28. <https://clickhouse.com/docs/sql-reference/data-types/datetime64>
29. <https://www.elastic.co/docs/reference/elasticsearch/mapping-reference/date_nanos>, which is 1970 to 2262
30. <https://opentelemetry.io/docs/specs/otel/logs/data-model/>
31. <https://trino.io/docs/current/language/types.html>
32. <https://clickhouse.com/docs/sql-reference/data-types/datetime>
33. <https://parquet.apache.org/docs/file-format/types/logicaltypes/>
34. <https://iceberg.apache.org/spec/>
35. <https://learn.microsoft.com/en-us/kusto/query/scalar-data-types/>
36. <https://docs.cloud.google.com/bigquery/docs/reference/standard-sql/data-types>, some of it from an account of the
    page
37. <https://learn.microsoft.com/en-us/kusto/query/scalar-data-types/decimal>
38. <https://www.postgresql.org/docs/current/datatype-net-types.html>
39. <https://www.elastic.co/docs/reference/elasticsearch/mapping-reference/field-data-types>
40. <https://learn.microsoft.com/en-us/kusto/query/scalar-data-types/dynamic>
41. <https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/Instant.html>
42. <https://grafana.com/developers/plugin-tools/key-concepts/data-frames>. Its browser has a number with the
    nanoseconds beside it:
    <https://raw.githubusercontent.com/grafana/grafana/main/packages/grafana-data/src/types/dataFrame.ts>
43. <https://www.elastic.co/docs/reference/query-languages/esql/limitations>
44. <https://www.elastic.co/docs/reference/query-languages/esql/functions-operators/operators>
45. <https://trinodb.github.io/docs.trino.io/367/connector/mysql.html>, an older version, from a search's account of
    it
46. The review of each area of these rules against Kusto, Splunk and SQL: types and literals, dates and time zones,
    comparisons and nulls, grammars, functions and operators, data sources, quick and column filters, lists and
    JSON, sorts, grouping and joins, display and formatting, and the checker and upgrade. A row cites it for the
    area that its rule is in. What it says of the other tools is from memory, and was not checked against their
    pages.
47. The comparison of the design of the time types with Splunk and Kusto, area by area: types, a day, duration
    literals, arithmetic, datetimes, the end of a day, calendar steps, measuring between, zones and their names,
    readings that the clocks skip, the current time, rounding, weeks, reading text, patterns, bad text, totals,
    standard deviation and variance, and percentiles. It also has what the design takes from Java, PostgreSQL and
    SQL. It was made when the time types were designed again from first principles, and it changed one rule, that of
    `stDev()` and `variance()`. A row of [Why](#why) that the redesign changed cites it. What it says of Splunk and
    Kusto is from their documentation.


## The plan

[types-and-comparisons-plan.md](types-and-comparisons-plan.md) is the plan by which these rules were built, in
stages, with what was decided while each was built and what was left for later. Where it and the rules above differ,
the rules hold.

Four things that the plan decided were reversed after it, when each area of the rules was compared with Kusto,
Splunk and SQL. The plan still has them as they were decided, and the rules above have what holds:

- The sizes of a `window` were a named exception, read as they were written, so `7d` was not `1w`. A `window` counts as
  `floor()` does.
- Arithmetic of constants that fails, as `1 / 0`, was an error for the row. It is refused when the query is compiled.
- `x in (Groups)` was refused, with advice to drop the brackets. It gives the values of the list.
- A `*` in a plain term of a box was a character. `*` and `?` are wildcards there.

A fifth was reversed after those. The plan made `1d` and `1w` periods, which followed the calendar where they were
added to a datetime and were 24 hours a day against a duration. They are durations, of 24 and 168 hours in every
place, as they were in Stroom before the plan. No period has an order.

A sixth followed, when the time types were designed again from first principles and compared with Splunk and Kusto
[47]. The fifth had left `M` and `y` as the only units of a period, no total of periods, and rounding and windows
that started by the value of their size. What holds is this:

- A period is written in ISO 8601 only, so `P1D` is a literal, the day of the calendar, beside `1d`, the duration of
  24 hours. `1M` and `1y` are refused, with `P1M` and `P1Y` as their hints.
- Periods have a sum, which adds their months and their days.
- `floor()` and `window` count by the type of their size, and not by its value: a duration on the timeline, and a
  period on the local calendar.
- Dates and datetimes have no literals. Each is made by a function with constant text, `date('…')` and
  `datetime('…')`.
- Patterns are named placeholders in braces, and not Java's letters, and `formatDate()` and `parseDate()` are of a
  date, with `formatDatetime()` and `parseDatetime()` for a datetime.

[Why](#why) has the reason for each.
