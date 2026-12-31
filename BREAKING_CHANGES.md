# Breaking Change Log

All breaking changes to this project will be documented in this file.

The format is based on [Keep a Changelog](http://keepachangelog.com/)
and this project adheres to [Semantic Versioning](http://semver.org/).


## [v8.0]

* Comparisons in expressions are exact and compare values of one kind. A number is compared by its exact value, so
  `0.1 + 0.2 = 0.3` is false, text by its characters, with case, so `'10' < '9'` and `'Z' < 'a'`, and a date with a
  datetime as the start of its day in the context time zone, which is the zone that the query sets, or else that of
  the user's preferences. Values of two kinds, such as text and a number, are refused when the expression is compiled,
  with the cast to use, or are an error for the row where their types aren't known until then, so `'5' = 5`, which was
  true, is now refused. A duration, such as `1d`, which is 24 hours, and a period, such as `P1D`, which is a calendar
  day, are two kinds, and neither is a number, so the task manager's `Age`, which is now a duration, where it was a
  number of milliseconds, is compared as `Age > 1d`, and `Age > P1D` and `Age > 86400000` are refused. A duration has
  no months or years, so `Age > 1M` is refused, with the advice to write the period `P1M`, which a duration isn't
  compared with either. A period and a
  boolean have no order, so `P1M < P2M` and `true < false` are refused. Constant text that is compared with a named
  field or column of dates, datetimes, durations or periods is read as that type, as in
  `EventTime > '2024-07-01T00:00:00Z'`, and is refused when the expression is compiled if it can't be. The types of
  fields are those that each data source declares, and a value of a field used as a type that it isn't, such as a text
  field used as a number, is refused when the expression is compiled, as is a query parameter, `param('x')`, where a
  type other than text is needed.

  **Review expressions and `where` conditions that compare text with numbers**, e.g. change `x = 5` of a text field
  to `toLong(x) = 5`.

* A comparison with a null is null, as in SQL, and a condition that is null keeps no row. A comparison with a written
  null, such as `x = null()`, `x != null`, `x in (1, null)`, `x between null and 10`, `case(null, …)` and
  `inRange(x, null, 10)`, is refused with the advice to use `x is null`, as it would now never be true where it was
  once true for a null. A comparison with a value that is null is null, other than by `is distinct from`, which is
  new, so a value with none is neither `= 5` nor `!= 5`. `and`, `or` and `not` follow the logic of nulls, so
  `null or true` is true and `null and true` is null, and every part of them is worked out, so an error in one is
  the result even after a part that decides it: guard with `if()`, as in `if(isNumber(x), toLong(x) > 5, false())`. Every function
  gives null for a null, and the error for an error, other than those that leave nulls out, such as `concat()`,
  `coalesce()` and `max(a, b)`, so `upperCase(null)` is null, where it failed, and `hostName(null)` is null,
  where it was the name of the server. An aggregate, such as `sum()`, leaves out a row whose value is an error, so
  that one bad row doesn't spoil a total, and the search reports what it left out as a warning.

  **Review expressions that compare with a written null**, e.g. change `if(x = null(), 'none', x)` to
  `if(x is null, 'none', x)`, and conditions of `and` and `or` that rely on a part not being worked out.

* A `not` with more than one condition in it is true when none of them is, as an index has always read it, in every
  expression tree. Data receipt rules, data retention rules, content auto-creation, explorer filters and the
  expressions of other trees that Stroom works out itself matched nothing for one, and the processor filters and
  retention of streams, and the other stores in Stroom's database, matched where not all of them were true.

  **Review rules and filters that have a `not` with more than one condition in it**, and put the conditions under
  an `and` or an `or` within the `not` to keep the meaning that was meant.

* A condition whose value has a type, as every condition that a StroomQL query writes, and every one that the API
  sends as a `literal`, finds exactly the rows for which it is true, in every data source. Text is compared whole,
  with case and accents, and a `*` is itself, not a wildcard:
  * `=` on a field that an analyser splits into words compares the whole value, where it found a word in it, so
    `where Description = 'fox'` finds only a description that is `fox`. Use `contains` to find a word.
  * `=` on an Elasticsearch `keyword` and a Solr `string` field is exact, with no wildcards.
  * `=` on the feed, type, pipeline, index or status of Stroom's own stores, such as the Meta Store and processor
    tasks, finds exactly that name, with case, so `Feed = 'test-feed'` doesn't find `TEST-FEED`.
  * A tag of an SQL statistic is compared with case.
  * A condition on the time of an SQL statistic that is `=`, `<` or `<=` finds exactly the times it is true for,
    where `=` found nothing, `<` left out the millisecond before its time and `<=` its own.

  A condition whose value has no type, as is saved in dashboards, processor filters and rules today, is read as
  before.

  **Review StroomQL queries that use `=` to find a word in an analysed field**, e.g. change
  `where Description = 'fox'` to `where Description contains 'fox'`, and queries of Stroom's stores whose names
  differ in case from the stored names.

* A search of Solr sends a value with no type with only its spaces escaped, so a range with spaces in it, such as
  `[1 TO 5]`, is no longer read as a range, and other syntax of Solr in it is read as before. A retention rule of a
  Solr index that has a condition Solr can't search exactly, which would delete too much, deletes nothing and logs
  an error.

  **Review Solr terms and retention rules** that rely on either.

* The Meta Store's `Duration` field, the task manager's `Age` and the `Precision ms` of an SQL statistic are
  durations, where each was a number of milliseconds, and a number is never a duration, so `Duration > 1000` and
  `Age > 86400000` are refused. The field type `Date` is shown as `Datetime`, though configuration that names it
  `Date` still works. IP address fields hold IPv6 addresses too.

  The upgrade rewrites what is saved, silently: a number in a term of such a field becomes a duration, as
  `Duration > 1000` becomes `Duration > 1s` and `Age > 86400000` becomes `Age > 1d`, and the field used as a number
  becomes `Duration / 1ms`, `Age / 1ms` or `${Precision ms} / 1ms`.

  **Review what API clients send for the Meta Store's `Duration`, the task manager's `Age` and an SQL statistic's
  `Precision ms`**, e.g. change `Duration > 1000` to `Duration > 1s`, `Age > 86400000` to `Age > 1d`, and
  `Duration / 1000` to `Duration / 1s`.

* Date terms, such as `EventTime > day() - 1w`, and the ends of time ranges are read by the grammar of expressions. In
  the terms of dashboards, processor filters, rules and API clients, and in time ranges, any expression of no fields
  that gives a datetime can be used, as in `floor(now(), 1h)`, and so can a StroomQL `where` clause. Text in quotes
  that is compared with a field of dates, datetimes, durations or periods is read as the field's type when the query
  is checked, where each data source read it as the search ran, so `EventTime > '2024-07-01T00:00:00Z'` still works,
  and text that can't be read is refused before the search runs. A step with a fraction, as in `now() - 1.5h`, and
  one of parts with spaces between them, as in `now() - 1d 2h`, are still refused: write `now() - 1h30m` and
  `now() - 1d2h`. These have changed:
  * A date or a datetime with no quotes, as in `EventTime > 2024-07-01T00:00:00.000Z`, is refused, as there are no
    date or datetime literals. Put it in quotes, or write `datetime('2024-07-01T00:00:00Z')` or `date('2024-07-01')`.
  * Text with no offset, as in `'2024-07-01T00:00:00'`, is read in the context time zone. The Meta Store, annotations,
    processor tasks, index shards, credentials, reference data and the Task Manager read it in UTC.
  * Text of a date alone against a datetime field, as in `EventTime > '2024-07-01'`, which failed the search, is the
    start of that day in the context time zone.
  * A zone in brackets after a datetime, as in `'2024-07-01T00:00+02:00[Europe/Paris]'`, is read, as before, but its
    offset must now be one that the zone has at that time.
  * Milliseconds, as in `EventTime > 1719820800000`, and a number added to a datetime, as in `now() + 5000`, are
    refused. Write `fromEpoch(1719820800000 * 1ms)`, or give the number a unit, as in `now() + 5000ms`.
  * `day()` and the other starts of the current second, minute, hour, week, month and year are written `startOfDay()`
    and the like, as below, and are in the context time zone, where they were in UTC.
  * A step of months or years, as in `now() - 1M` and `now() - 1y`, is refused, as `M` and `y` are no longer units of
    a duration. Write a period, as in `now() - P1M`, which steps the calendar of the context time zone, where it
    stepped that of UTC. A step of days or weeks after `now()`, as in `now() - 1d`, is 24 or 168 hours, as before.

  The upgrade rewrites saved terms and time ranges so that each finds what it found. These rewrites are silent: a
  datetime with no quotes becomes `datetime('…')`; text with no offset has `Z` added on the sources that read it in
  UTC; `day() - 1w` becomes `startOfDay('UTC') - 1w`; `now() - 1M` becomes `addPeriod(now(), -P1M, 'UTC')`; and a step
  after the text of a datetime keeps its old result, which went by the calendar of the text's own zone, so
  `'2024-03-30T12:00' + 1d` becomes `datetime('2024-03-30T12:00') + P1D`, and `'2024-03-30T12:00Z' + 1M` becomes
  `addPeriod(datetime('2024-03-30T12:00Z'), P1M, 'UTC')`. Text in a `where` term whose offset disagrees with its zone
  in brackets, as `'2024-03-01T10:00+05:00[Europe/Paris]'`, has the brackets dropped, with a warning, as the text was
  probably a mistake. Text that Stroom did not read before, such as that of a date
  alone, is left as it is and listed as a warning where it is now read, as it goes from matching nothing to a real
  comparison, and as an error where it isn't. A number of milliseconds in a `where` term or a time range, which failed
  the search, is listed as an error, and one in a `filter` or `having` term, which ran, becomes `fromEpoch(n * 1ms)`,
  silently. A term of a source that read in UTC whose value is a parameter that is only given when the query runs is
  listed as a warning.

  **Review the date terms and time ranges that API clients send**, and those that the Saved Query Problems screen
  lists after the upgrade.

* The expressions of the API, in search requests, processor filters, rules and dashboards, can hold two new things,
  which a client that reads expressions must know or skip:
  * An item of the type `condition`, beside `operator` and `term`, holds a condition that isn't a field compared with
    a value, written in StroomQL, as `{"type": "condition", "expression": "lowerCase(UserId) = 'a'",
    "fields": ["UserId"]}`. A source that can only search by terms refuses one, with the reason.
  * A term can have its value as a StroomQL literal, in `literal` in place of `value`, so that its type is part of
    it, as `'it\'s'`, `10`, `1h` or `('a, b', 'c')` for `in`. A term with `value` is read as it was.
  * A condition's `fields` must be those that it uses, or a search or processor filter that has it is refused.
  * A receipt rule can have either. A proxy of this version asks for them, and is sent the rules as they are saved.
    An older proxy, which can't read them, is sent each value as plain text and no condition item: a rule that drops
    or rejects has each condition item read as whatever makes it match more, so that such a proxy refuses more
    rather than less, and a rule that receives with one is left out, so that what it would receive falls to the
    rules after it.
  * A dashboard parameter that is a value of a typed term alone, as `${n}` in `Count = ${n}`, is read as the type of
    the term's field, as the data source declares it, where it was text, and a value that can't be read as it, as
    `five` for a number, is refused with the reason. A parameter in the text of a typed term, as
    `Feed = 'host-${n}'`, is joined to the text, where it was kept as it was written, and is refused for a field
    that isn't of text. A value of `in` that a parameter gives is split at its commas, a datetime's at the commas
    that aren't in brackets, as a date term's are. This is so in the query of a pane, its selection query, the
    values that the value picker counts, and the query that the audit log records. The parameters are written in
    once, where each provider of data wrote them in again, so a value with `${` in it is kept as it is given.
  * A term edited in the expression editor is saved as a literal of its field's type, as StroomQL's `where` writes
    one, where it was saved as plain text: `'abc'` for text, `10` for a number, `1h30m` for a duration. Its `=` is
    then exact, so `*` and `?` are characters and case matters, as a note under the term says, where an old term's
    `=` had wildcards and ignored case; `contains`, `starts with` and `ends with`, which ignore case, or `matches
    regex` do what it did. A term that isn't edited is saved as it was. Text that can't be read as the field's
    type, as `lots` for a number, is refused, and the query can't be run or saved, nor the dialog closed with OK,
    until it is put right.
  * A condition item can be edited, and added where the screen's sources can search by one, as on a dashboard's
    query and in receipt rules, as one line of StroomQL, which Stroom reads, giving the fields that it uses, or why
    it can't be read, as when it names a field that the data source hasn't, or, in a receipt rule, one that isn't
    among the rule's fields.
  * A value of an IP address field must be an IPv4 or IPv6 address, or a network in CIDR notation, as
    `10.0.0.0/8`, when the term is edited.
  * `has` and `has_cs` are offered for the text and keyword fields of Lucene indexes, Elasticsearch and Solr,
    beside `contains`.

* A conditional formatting rule matches as a column filter does. A term compares a column's values as its format
  reads them, Number, Date Time, Duration or Text, and what is typed is read by the format too, a datetime by the
  format's pattern first, so that `> 01/07/2024` works on a column shown as `{day}/{month}/{year}`. A column with no
  format compares each value as its own type. Case is ignored unless the condition says, `*` and `?` are wildcards of `=`,
  `!=` finds a row with no value, and `=` compares a value that can't be read as the format, as `N/A` in a column of
  numbers, with the text that the column shows. A rule that can't be worked out, as one with `>` and a value that
  can't be read as its column's format, matches nothing, and is reported, where it failed the whole table; one
  that hides rows still fails the table, so that a scheduled rule doesn't alert on the rows that it would hide. An
  error and XML are compared as the text that the column shows, as `ERR: …`, whatever the format. Plain text is one
  value, commas and all, other than the values of `in` and `between`, and a `\` is an escape only before `*` or `?`.

  **Review conditional formatting rules** that compare text with `=` and relied on its case, or that use `!=` to
  leave out rows with no value.

* StroomQL queries are read by the grammar of StroomQL, the whole of each clause:
  * In a condition of `where`, `filter` or `having`, a word or `${…}` on the right is a name, not text, so
    `UserId = user5` compares the field with the field `user5`, where it was text. Text is written in quotes, as
    `UserId = 'user5'`. In `filter` and `having` the name is the column of that name. The upgrade puts a saved word
    in quotes, silently, where it was read as text and there is a field of that name, so that it stays text. Where
    there is no such field the query no longer reads, and is listed as an error.
  * Quotes make a name only after `from`, `join`, `as` and `dictionary`. Elsewhere quotes make text, so
    `where 'my.name' = 'x'`, the same in `filter` and `having`, `select "Event Time"`,
    `select "annotation:Status" as Status` and `eval "Total Bytes" = sum(Bytes)` are refused. Write `${my.name}`,
    `${Event Time}`, `${annotation:Status}` and `${Total Bytes}`. A column of fixed text is written with a function,
    as `select concat('x') as Label`.
  * The words of the clauses, `from`, `join`, `on`, `where`, `eval`, `filter`, `window`, `group`, `by`, `having`,
    `sort`, `limit`, `select`, `show` and `as`, are keywords, as well as those of expressions below, in any case. A
    field with one of these names, and one whose name has a symbol other than a dot in it, is written in `${…}`
    everywhere, as in `select ${Starts}, ${annotation:Status}`, where a name on its own in `select` needed none.
  * `sort` without `by` is refused, where it was taken as `sort by`.
  * A value of `in` that is empty, or has a comma or a space in it, is refused, as `in` can't yet tell it from two
    values. The values of `between` can't have a comma.
  * `= null` is refused. Write `is null`.
  * A dashboard parameter in the query of an Embedded Query pane, as in `where Feed = ${feed}`, is sent as
    `param('feed')`, so its value is always a value, whatever it holds, where it was pasted into the text of the
    query. One that held a field's name, as in `select ${column}`, or a part of the query, as in `limit ${rows}`,
    no longer does so. A parameter with no value is written as its default, in quotes. One with no value, and no
    default, is still a field, as in `${Event Time}`, but one with a value is a value even where a field of its
    name is meant, as before.
  * A parameter with no value in a value of a condition, as `param('env')` in `Feed = param('env')` or
    `Feed = concat(param('env'), '-EVENTS')`, is refused, where it was empty text or left out.
  * `currentUser()` and the other functions of the current user, as the value of a condition of `where`, are the
    user that runs the query, as in `UserId = currentUser()`, and in `filter` and `having` are worked out for each
    row, as is `random()`. A value worked out from one of them, as `concat(currentUser(), '-admin')`, makes the
    condition one of any other kind, below.
  * A value worked out as a decimal, as `1e20 * 100`, is written out in full, where it was written with an
    exponent.
  * A duration has no months or years, so `Elapsed > 1M` is refused, with the advice to write the period `P1M`,
    which a duration can't be compared with. `1d` and `1w` are durations of 24 and 168 hours, as before.
  * `where` takes a field compared with a value. The value can be any expression of no fields, as in
    `EventTime > floor(now(), 1h)` or `Size = 2 * 1024`. A condition of any other kind, such as
    `lowerCase(UserId) = 'a'`, `UserId = Other` or `UserId in~ ('a')`, is taken by `where` as a condition item,
    which a source that tests each row itself, such as Plan B, a Data Connection, the searchables and analytic
    rules, works out for each row, and an index, Elasticsearch, Solr, a SQL statistic and the stores of Stroom's own
    data refuse, with the reason. Such a search used to end with no rows and no error. `filter` and `having` take
    it too, where it was refused. Its `param()` and functions of the current user are given their values by the
    search.
  * The value of a term that StroomQL makes is a literal, as `'a'`, `10`, `1h30m` or `('a', 'b')`, as the API says
    above, other than one that is a parameter, as `param('Feed')`, which is plain text, as it has no type of its
    own. A duration that is worked out is written in the short form, as `1h30m` for `1h + 30m`. Text with `${` in it, as
    `UserId = '${env}'`, is as it is written: its term is marked as one that takes no parameters (`takesParams`
    false in the API), so that a dashboard's parameters are never written into it.

  **Review StroomQL queries and rules** for words that are values and are not in quotes, names in quotes, and fields
  named with a keyword or a symbol.

* Expressions are read by a new grammar, in `eval`, `select`, `having` and the columns of dashboards:
  * A parameter, as `${env}`, in the expression of a dashboard table's column is replaced by its value as StroomQL
    would read it if it were written there: a number, `true` or `false`, or a duration as it is, and anything else as
    text in quotes, so `${env}` with `env=prod` is the text `'prod'`. A date is never pasted in bare, as there are no
    date literals: it is text, which is read as a date where it is compared with a field of dates, and is written
    `date('${day}')` elsewhere. A value already in single quotes, as
    `'prod'`, is kept as it is, and one shaped as a number that StroomQL would refuse, as a whole number too
    large for a long, is text. It used to be pasted in as it was, in quotes only if it had a space,
    which the new grammar would read as the name of a field. A parameter that held the
    name of a field, to choose a column's field, is now that name as text; write the field's name in the expression.
  * A whole number written in an expression is a long, so `1 + 2` is the long 3 and `typeOf(1 + 2)` is `long`, where
    it was a double. `5 / 2` is still 2.5. A whole number too large for a long is refused, so write it with a point,
    as in `12345678901234567890.0`.
  * A number that starts with a 0 and another digit (`07`), a number with a point and nothing after it (`5.`), and a
    literal with a letter or digit straight after it (`5L`, `1h30`) are refused, as is a duration with a fraction
    (`1.5d`), and text with an escape that isn't one, as in `'C:\Users'`, which is written
    `"""C:\Users"""` or `'C:\\Users'`.
  * A comparison of a comparison, as in `a = b = true()` or `a < b < c`, is refused. Write `(a = b) = true()`, or
    `a < b and b < c`.
  * `true`, `false`, `null`, `and`, `or`, `not`, `between`, `is`, `distinct`, `from`, `like`, `in`, `matches`,
    `regex`, `contains`, `starts`, `ends`, `with`, `startswith`, `endswith` and `has`, in any case, are keywords, so a
    field with one of these names is written `${from}`, though `contains()` and `distinct()` are still functions.
    So is a field whose name has a symbol other than a dot in it, such as `${annotation:Status}`, in an expression,
    where `upperCase(annotation:Status)` is now refused, and in a StroomQL query, as below.
  * `contains(a, b)` ignores case, as the `contains` operator and Kusto's `contains` do. `contains(a, b)` and the text
    operators take text, so a constant that isn't text is refused, and a value of a row that isn't text is an error
    for the row.

  **Review expressions** that do arithmetic of whole numbers and compare `typeOf()` with `'double'`, that chain
  comparisons, that name a field that is now a keyword, or that rely on `contains()` matching case: use
  `a contains_cs b` for that.

* A double whose size is below 0.000001 or from 1e21 up is now shown with an exponent, as JavaScript and JSON show it, so `1e-7`
  where it was `0.0000001`, and `-1e+300` where it was 301 digits. A float is shown by its own shortest digits, so the
  float 0.1 is `0.1` where it was `0.10000000149011612`. This is so in `toString()`, `concat()` and a column with a
  General format.

  **Review expressions and filters that match the text of very small or very large numbers**, e.g. one that compares
  `toString(x)` with `'0.0000001'`.

* Functions and operators no longer read text as a number, a date, a datetime, a duration, a period or a boolean. Text
  becomes a number or a boolean only by a cast, `to…()`. It becomes a date, a datetime, a duration or a period only by
  `parseDate()`, `parseDatetime()`, `parseDuration()` and `parsePeriod()`, which read the text of each row, by
  `date('…')` and `datetime('…')`, which read constant text when the expression is parsed, and where constant text is
  compared with a named field of the type. A constant of a type that a function doesn't take is refused when the
  expression is parsed, with what would make it one, and a value of a row of such a type is an error for the row. So
  `'5' * 2`, `if('true', 1, 2)` and `round(x, '2')` are refused. A number is no longer read as milliseconds since the
  epoch by a function of datetimes, such as
  `formatDatetime(Millis)`, nor as milliseconds by a function of durations, such as `formatDuration(5000)`, nor read
  by `parseDatetime()` or `parseDuration()`. `parseDatetime()` of a datetime is refused too, where `parseDate()` read
  the datetime's text back. `+` joins text only to text, so `'a' + 5` and `'a' + true()` are refused, and text joined
  to a null is null, where the null was left out. A total, an average, a standard deviation or a variance of a column
  leaves out text, where it read text that was a number, and `average(a, b)` of text is an error. An origin of
  `floor()`, `ceiling()` and `round()` is a date, a datetime or a duration, and a size to round to is a duration or a
  period. Blank text given to a function other than a cast is text, where it was null. The text functions, such as
  `upperCase()` and `substring()`, still take a number or a boolean, as `concat()` does, but a date, a datetime, a
  duration or a period that is joined to text, given to `concat()` or to any other function that takes text, or given
  to `toString()`, is refused, with the advice to use `formatDate(x)`, `formatDatetime(x)`, `formatDuration(x)` or
  `formatPeriod(x)`, as its text depends on a pattern, and a datetime's on a zone. The help of each function lists the
  types that each of its arguments takes.

  The upgrade rewrites the saved uses of datetimes and durations. `toString(EventTime)`, and a datetime joined to text
  or given to a function that takes text, becomes `formatDatetime()` with the pattern and zone of the old text,
  silently, and those of a duration become `formatDuration(Elapsed)`, with a warning, as its text has changed, as
  below. Constant text that was read as a datetime or a duration is written as one, silently. A text field that an
  expression compared with a datetime or a duration is read with `parseDatetime(Text, 'iso', 'UTC')` or
  `parseDuration(Text)`, with a warning, as text that couldn't be read sorted last and is now an error for the row.
  Two text fields that were compared as dates where both could be read, as in `TextA > TextB`, are now compared as
  text, which the upgrade can't see and doesn't list.

  **Cast or read text that is used as another type**, e.g. change `'5' * 2` to `toLong('5') * 2`,
  `formatDuration(Millis)` to `formatDuration(Millis * 1ms)`, `parseDate(EventTime)` of a datetime to `EventTime`, and
  `'a' + x` to `concat('a', x)`.

* A date and a datetime have no literal, and a duration and a period are each written in a form that can't be taken
  for the other:
  * A date or a datetime with no quotes, as `2024-07-01` or `2024-07-01T00:00:00.000Z`, is refused, with or without
    its leading zeros. Write `date('2024-07-01')` or `datetime('2024-07-01T00:00:00Z')`, whose text is read when the
    query is checked, or text in quotes compared with a field of the type. `2024 - 7 - 1`, with spaces, is arithmetic.
  * A duration is whole numbers with the units `w`, `d`, `h`, `m`, `s`, `ms`, `us` and `ns`, in lower case, largest
    first and each once, as `1h30m` and `1d2h`. A day is always 24 hours and a week 168. A fraction, as in `1.5h`, is
    refused: write `1h30m`. The units of months and years, `M` and `y`, are gone, so `1M` and `1y` are refused, with
    the period to write.
  * A period, of calendar years, months, weeks and days, is written as ISO 8601 writes one, in upper case, as `P1D`,
    `P2W`, `P3M` and `P1Y`. It has no fixed length, so it is never compared with, added to or made into a duration:
    `P1D` is a calendar day, which is 23 or 25 hours long where the clocks change, and `1d` is 24 hours. A period
    added to a datetime, as in `Time + P1M`, steps the calendar of the context time zone, and is
    `addPeriod(Time, P1M)`, which can name another zone.
  * `PT1H` with no quotes is refused, with the advice to write `1h`, and a field whose name has the shape of a period
    or of an ISO duration, such as `P1D`, is written `${P1D}`. The shape is told whatever its case, so `p1d` and
    `pt1h` are refused bare too, and such a field is written `${p1d}`.
  * Text that `parseDuration()` reads follows the same rules, so `1.5h`, `5 m`, with a space, and ISO text with days,
    as `P1D`, which were read, are errors for the row. ISO text is read to the nanosecond, where it was cut to the
    millisecond, so `PT0.0005S` is `500us`, where it was nothing.

  The upgrade rewrites what is saved, silently: a datetime with no quotes becomes `datetime('…')`, a constant duration
  is written in the new form, as `Elapsed > '1.5h'` becomes `Elapsed > 1h30m`, and a field named like a period is put
  in `${…}`. A step of months or years in a date term is rewritten as above.

  **Review the queries and terms that API clients send**, and feeds whose text of durations has fractions, spaces or
  days in ISO form.

* `formatDate()` and `parseDate()` now write and read a date, a day with no time. A datetime is written by the new
  `formatDatetime()` and read by the new `parseDatetime()`. `formatDate()` refuses a datetime, and `parseDate()` never
  gives one, so text with a time in it is an error for the row. A pattern is written with named parts in braces, as
  `'{year}-{month}-{day} {hour}:{minute}'`, where it was one of Java's, as `'yyyy-MM-dd HH:mm'`. A Java pattern has no
  braces, and is refused, with its braced form as advice where it has one. With no zone, a datetime is written, and
  text with no offset is read, in the context time zone, where both were in UTC. A day that the month doesn't have,
  which a pattern moved to the month's last day, and an hour of 24, which `HH` read as the next day's midnight, are
  now errors for the row.

  The upgrade rewrites every saved use, so that each gives what it gave: `formatDate()` becomes `formatDatetime()` and
  `parseDate()` becomes `parseDatetime()`, each letter of a constant pattern becomes the part that writes and reads
  the same text, and `'UTC'` is given where no zone was. `formatDate(x)` with no pattern becomes
  `formatDatetime(x, '{year}-{month}-{day}T{hour}:{minute}:{second:.3}{offset:basic}', 'UTC')`, `parseDate(x)` becomes
  `parseDatetime(x, 'iso', 'UTC')`, and a pattern of a date alone becomes `startOfDay(parseDate(x, pattern), 'UTC')`.
  These are silent. A pattern that has no braced form is listed as an error: one with the week letters `w`, `Y` or
  `e`, as the old weeks weren't ISO weeks, one with an offset of hours alone, `X` or `x`, one padded wider than its
  part, as `pppd`, and one that isn't constant. More is read than before: names of months and days in any case, a day
  of one digit, and, by `parseDate(x)` with no pattern, text with no offset, which is read in UTC.

  **Review expressions written from habit after the upgrade.** `parseDate(x)` with no pattern now gives a date, and
  isn't refused: write `parseDatetime(x)` for a datetime.

* The functions that gave the start of the current day, hour and the like, and those that rounded to one, are
  replaced:
  * `day()`, `week()`, `month()` and `year()` with no argument are refused, with the advice to write `startOfDay()`,
    `startOfWeek()`, `startOfMonth()` and `startOfYear()`, each of which takes a datetime, which is `now()` if left
    out, and a zone. `hour()` is `startOfHour()`, and `minute()` and `second()` are `floor(now(), 1m)` and
    `floor(now(), 1s)`. They were in UTC in a date term and in the user's zone in an expression, and are in the
    context time zone in both, unless a zone is given, as in `startOfDay('UTC')`.
  * With an argument these names now give a part of a date or a datetime, so `day(x)` is the day of the month, as
    `year(x)`, `month(x)`, `hour(x)`, `minute(x)`, `second(x)`, `dayOfWeek(x)`, `dayOfYear(x)` and `weekOfYear(x)` are
    its other parts. There is no `week(x)`.
  * `floorDay()`, `ceilingHour()`, `roundMonth()` and the others of their family, and `floorTime()`, `ceilingTime()`
    and `roundTime()`, are removed. `floor(x, size)`, `ceiling(x, size)` and `round(x, size)` take a duration, which
    is counted in real time, with no zone, or a period, which is counted on the calendar of the context time zone, or
    of a zone that is given. So `floor(Time, P1D)` is the start of the local day, and `floor(Time, 1d)` is midnight in
    UTC. The new `floorClock()` and `ceilingClock()` round to readings of the local clock, as in
    `floorClock(Time, 6h)`. `round()` goes up at a tie, where `roundDay()` and its like went down.
  * `isWeekend(x)` is removed. Write `dayOfWeek(x) >= 6`.
  * `parseISODuration()` and `formatISODuration()` are removed. `parseDuration()` reads ISO text, and
    `formatDuration(d, 'iso')` writes it.

  The upgrade rewrites every saved use. `day()` becomes `startOfDay('UTC')` in a date term and `startOfDay()` in an
  expression; `floorDay(x)` becomes `floor(x, P1D)`, and likewise for a week, a month and a year; `floorHour(x)`
  becomes `x - timeOfDay(x) % 1h`, which keeps to the local hour; each `round…()` becomes an `if()` that goes down at
  a tie; `floorTime(x, 'PT5M')` becomes `floor(x, 5m)`; `isWeekend(x)` becomes `dayOfWeek(x) >= 6`; and
  `parseISODuration(x)` becomes `parseDuration(x)`. These are silent, and give what they gave, other than at a
  midnight that the clocks skip or repeat, as in Beirut and Havana, and on Lord Howe Island and the Chatham Islands,
  whose clocks change by other than a whole hour, or at a time not on the hour, and other than in the first pass of an
  hour that the clocks repeat, where the old `ceilingTime()` and `roundTime()` could land an hour late, which was a
  fault, and isn't kept. These are rewritten with a warning, as
  the result differs where the clocks change: `floorTime()`, `ceilingTime()` and `roundTime()` by a size that divides
  a day but not an hour, such as `'PT6H'`, which become `floorClock(x, 6h)` and the like, and `roundTime()` by more
  than one day, such as `'P7D'`. So is `formatISODuration(d)`, which becomes `formatDuration(d, 'iso')`, as a negative
  is now `-PT1H30M`, where it was `PT-1H-30M`, and a part of a second `PT1.500S`, where it was `PT1.5S`. Any other
  size, such as `'PT7M'` or `'PT5H'`, and a size that isn't constant, have no new form, and are listed as errors.

  **Review the expressions that API clients send**, and those that the Saved Query Problems screen lists after the
  upgrade.

* The values that `if()` and `case()` give, and those given to `max(a, b)` and `min(a, b)`, must be of one type, with
  the widening of arithmetic: a long widens to a decimal or a double, and a decimal to a double. A date widens to a
  datetime only where the two are compared, by `in` and `between` too, so a date and a datetime as the values of
  `if()`, `case()` or `coalesce()`, or in one list, are refused, with the advice to write `startOfDay(Day)`. Constants
  that aren't of one type, such as `if(x, 1, 'none')`, are refused when the expression is parsed, and a value of a row
  that doesn't fit the constants, such as a number from `if(x, Count, 'none')`, is an error for the row. `max(a, b)`
  and `min(a, b)` of values that aren't of one type, such as a number and text, are refused, or an error for the row.
  `max(a, b)` and `min(a, b)` no longer take datetimes or durations: the largest and smallest of dates, datetimes or
  durations in a row are given by the new `greatest(a, b)` and `least(a, b)`, which give null if any value is null. A
  whole number written in the expression, such as the `0` of `if(x, Count, 0)` or `max(Count, 0)`, is now a long, so
  `Count` is no longer made a double. `case()` now works out only the tests up to the one that matches and the result
  it gives, so an error in another is no longer the result, and a test that is a number matches a number of another
  type of the same value, so `case(Count, 1, 'one', 'other')` matches the long 1. `if()` of a null condition gives its
  third value, where it gave null.

  The upgrade rewrites a saved `max(a, b)` or `min(a, b)` of datetimes or durations to `greatest(a, b)` or
  `least(a, b)`, with a warning, as a null is treated otherwise, and lists one that mixes a datetime with a duration
  as an error.

  **Review expressions whose branches mix types**, e.g. change `if(x, Count, 'none')` to
  `if(x, toString(Count), 'none')`, and `if(x, Day, EventTime)` to `if(x, startOfDay(Day), EventTime)`.

* `typeOf()` of a datetime, such as `now()`, is now `datetime` and not `date`. `date` is the name of a new type, for a
  day with no time, and `duration` and `period` are those of the other two. The upgrade rewrites a saved test of it
  against constant text with `=`, `!=` or `in`, as `typeOf(x) = 'date'` becomes `typeOf(x) = 'datetime'`, silently,
  and lists any other use of its result as a warning.

  **Review expressions that API clients send that compare `typeOf()` with `'date'`**, e.g. change `typeOf(x) = 'date'`
  to `typeOf(x) = 'datetime'`.

  A whole number is a `long` and a fraction a `double`, however it is stored, so `typeOf()` of an integer, short or
  byte, such as `toInteger()` gives, is now `long`, and of a float `double`, and `isLong()` and `isDouble()` are true
  for them. `isInteger()` is deprecated: use `isLong()`.

* A datetime and a duration are no longer numbers of milliseconds, so `isNumber()` of one is false. `toLong()`,
  `toDouble()`, `toInteger()` and the other casts to a number refuse a date, a datetime, a duration and a period, with
  what to write, as does arithmetic that mixes one with a plain number, such as `EventTime / 1000`, `EventTime + 1000`
  and `1h + 1000`, a comparison of one with a number, such as `EventTime > 1700000000000`, and a duration with a
  period, such as `P1D + 2h`. A datetime less a datetime, as in `EndTime - StartTime`, is a duration, where it was a
  number. A datetime becomes a number through `sinceEpoch(x)`, which gives a duration, and a duration by dividing by a
  unit, as in `Elapsed / 1ms`; a number becomes a duration by multiplying by a unit, as in `n * 1s`, and a datetime by
  `fromEpoch(n * 1ms)`. `sum()` of datetimes is refused, `average()` of them is a datetime, `stDev()` of datetimes or
  of durations is a duration, and `variance()` of either is refused. A period is not a number either, nor a condition,
  as in `if(P1D, 'a', 'b')`.

  The upgrade rewrites each saved use, by the types of its fields, so that the old arithmetic is done with the same
  numbers. Where the result was a number, a datetime becomes `sinceEpoch(x) / 1ms` and a duration `x / 1ms`, so
  `EventTime + 1000` becomes `sinceEpoch(EventTime) / 1ms + 1000`, `EndTime - StartTime` becomes
  `(EndTime - StartTime) / 1ms`, `average(Elapsed)` becomes `average(Elapsed / 1ms)` and `toLong(EventTime)` becomes
  `floor(sinceEpoch(EventTime) / 1ms)`. Where a number was used as a datetime or a duration, it becomes
  `fromEpoch(n * 1ms)` or `n * 1ms`, so `EventTime > 1700000000000` becomes
  `EventTime > fromEpoch(1700000000000 * 1ms)`. These are silent. These are rewritten with a warning: `toInteger()` of
  a datetime or a duration, as its old value was cut to 32 bits; a datetime compared with a duration, as
  `Time > Elapsed` becomes `sinceEpoch(Time) > Elapsed`, which was probably a mistake; and `sum()` of datetimes, which
  gave the datetime itself for a group of one value. A cast of the text that a format function gives is listed as a
  warning, with what to write. A cast of a text field no longer reads text that holds a date or a duration, which the
  upgrade can't see and doesn't list.

  **Review expressions that use a datetime or a duration as a number of milliseconds**, e.g. change `EventTime / 1000`
  to `sinceEpoch(EventTime) / 1s`, `toLong(EventTime)` to `sinceEpoch(EventTime) / 1ms`, `Elapsed / 1000` to
  `Elapsed / 1s` and `1h + 1000` to `1h + 1s`.

* `stDev()` and `variance()` are now the sample figures, which divide by one less than the number of values, where
  they divided by the number of values. The new `stDevP()` and `varianceP()` give the population figures, as they did.
  The upgrade rewrites every saved `stDev()` to `stDevP()` and every `variance()` to `varianceP()`, silently, so each
  gives the figure that it gave, and those of datetimes or durations, which were a number of milliseconds, become
  `stDevP(Elapsed / 1ms)` and `stDevP(sinceEpoch(Time) / 1ms)`.

  **Review expressions written after the upgrade, and those that API clients send**: write `stDevP()` and
  `varianceP()` for the figures that `stDev()` and `variance()` gave.

* `formatDuration(d)` now gives the short form of a duration, from days down, as `1h30m`, `1d1h` and `0s`, which
  `parseDuration()` reads back, where it gave one unit, scaled and rounded, as `1.5h`. A duration that is shown with
  no format is written the same way. `formatDuration(d, pattern)` takes a pattern, as `'{h} hours, {m} minutes'`, or a
  style, as `'iso'`. It no longer takes text or a number.

  No pattern writes the old rounded text, so the upgrade lists every saved `formatDuration(d)` as a warning, as it
  does `toString()` of a duration and a duration joined to text, which become `formatDuration(d)`. Text and a number
  given to it become `formatDuration(parseDuration(x))` and `formatDuration(n * 1ms)`, with the same warning.

  **Review whatever reads or matches the text of durations**, such as filters, conditional formatting rules and the
  readers of downloaded results.

* Each cast now reads text in one way for its type, and gives null for text that it can't read, as `toLong('5.7')`,
  `toLong('1h')` and `toBoolean('a')` now do. Before, some of them were an error, `toBoolean('a')` was false, and text
  of a date or a duration was read as its number of milliseconds. `toLong()` of a number that doesn't fit is null, as
  `toInteger()` is of one that doesn't fit an integer, where before it was the largest integer. A constant that can't
  be cast, such as `toLong('abc')`, is reported when the expression is parsed. `toInteger()` and `toFloat()` are
  deprecated: use `toLong()` and `toDouble()`.

  No cast makes a date, a datetime, a duration or a period. A date is made by `date('2024-07-01')`, `date(y, m, d)` or
  `date(EventTime)`, which gives the day of a datetime in the context time zone, a datetime by
  `datetime('2024-07-01T10:00:00Z')`, `startOfDay(Day)` or `atTime(Day, 9h)`, a duration by `duration(h, m, s)` or by
  multiplying by a unit, as in `Millis * 1ms`, and a period by `period(y, m, d)`. `date()` and `datetime()` take
  constant text only: the text of a field is read by `parseDate()`, `parseDatetime()`, `parseDuration()` and
  `parsePeriod()`, which are an error for a row whose text can't be read.

  The upgrade writes a saved cast of constant text that holds a datetime as its old value, as
  `toLong('2024-03-01T10:00:00Z')` becomes `sinceEpoch(datetime('2024-03-01T10:00:00Z')) / 1ms`, silently.

  **Review expressions that cast text and numbers**, e.g. change `toLong(x)` of text with a fraction to
  `toLong(toDouble(x))`, and `toLong(x)` of text that holds a datetime to `sinceEpoch(parseDatetime(x)) / 1ms`.

* Arithmetic of whole numbers now gives a long, exactly, where before every result was a double: `typeOf(Count + 1)`
  is `long`, and adding one to the largest long is an error rather than a rounded double. Dividing longs still gives
  a double, so `5 / 2` is `2.5`: the new `div()` divides whole numbers. A decimal with a decimal or a whole number
  gives a decimal, to 38 digits, and a double with any number a double. A result that is out of range or not a
  number is an error, as is dividing by zero, with the message `Can't divide by zero`. `sum()` of longs is a long, and
  of decimals a decimal, and `average()` of decimals a decimal. `round()`, `floor()` and `ceiling()` of a long or a
  decimal give the same type, where before they gave a double.

  **Review expressions and formats that rely on arithmetic giving a double**, e.g. a comparison of `typeOf()` with
  `'double'`. A long and a double of the same value are shown the same.

* Dates and datetimes are now from the year 1 to 9999, and a duration can be up to about 292 billion years. Datetimes
  and durations are held to the nanosecond, where they were whole milliseconds. A value outside the range, such as
  `date(10000, 1, 1)` or `fromEpoch(1e15 * 1s)`, is now refused, or an error for the row, where before it was a date
  up to the year 292 million. The upgrade cuts a saved constant with a part of a millisecond to the millisecond, as it
  was read, silently, and lists constant text with a year outside the range as an error. A part of a millisecond that
  comes from data, which was cut, is now kept.

  **Review data that uses dates far in the past or future to mean none**, e.g. `9999-12-31` is still in range, but a
  sentinel of the largest number of milliseconds is not.

* `countUnique()` is deprecated, though it works as before. Use the new `countDistinct()` or `dcount()` instead.

  **Don't change an existing table builder rule to use either.** The values that the rule has already stored for
  `countUnique()` can't be read by them, so its counts would be wrong or it would stop. Make the change in a copy
  of the rule and disable the original. The copy has its own store and processes streams again from its minimum
  stream create time, so it can raise detections that the original has already raised. The same applies to
  changing between `countDistinct()` and `dcount()`, or changing the accuracy of `dcount()`.

  Renaming a rule also gives it a new, empty store, but loses what it had stored and doesn't process those streams
  again.

* The `+` operator and the `add()` function now return null if any value is null, the same as the other
  arithmetic operators. Previously they ignored nulls, so `5 + null()` was `5`. Joining text still ignores
  nulls, but numbers before the text are added first, so `5 + null() + 'x'` is now `x` and not `5x`. The
  `sum()` function still ignores nulls, but `sum(a) + sum(b)` is null if either sum is null.

  **Review expressions in dashboards and queries that add fields that may have no value.** Use
  `if(isNull(x), 0, x)` to treat a null as `0`, or `concat()` to join values as text.

* The `+` operator and the `add()` function now give an error if any value is a boolean or XML and no value
  is text, the same as the other arithmetic operators. Previously a boolean counted as `1` or `0`, so
  `true() + 1` was `2`, and XML was ignored. Use `if(x, 1, 0)` to treat a boolean as a number.

* The `sum()` function now gives an error if any value is a boolean. Previously a boolean counted as `1` or
  `0`.

  **Review uses of `sum()` that count booleans**, e.g. change `sum(a = b)` to `sum(if(a = b, 1, 0))`.

* A day that its month doesn't have, such as `2024-02-30T10:00:00Z`, is no longer a date. Previously it was changed to
  the last day of the month. This is so wherever ISO 8601 dates are read, other than by the date functions of XSLT
  when they are given a pattern. In queries and expressions an hour of 24, as in `2024-03-01T24:00:00Z`, which was
  read as the next day's midnight, and a point with no digits after it, as in `2024-03-01T10:00:00.Z`, are no longer
  read either.

  The upgrade rewrites such text where it is a constant of a saved query: a day that the month doesn't have becomes
  the last day of the month, as it was read, so `'2024-02-30T10:00:00Z'` becomes `'2024-02-29T10:00:00Z'`, with a
  warning, as it was probably a mistake; an hour of 24 becomes the next day's `00:00`, and the point is dropped, both
  silently. Such text in a field, which an expression read, is now an error for the row, which the upgrade can't see
  and doesn't list.

  **Review feeds whose data could have such dates.** A header of received data, such as `EffectiveTime`, is kept as it
  was sent, and data receipt rules treat it as having no time. That is before every date, so it matches `<`, `<=` and
  `!=` and no other condition on dates. A date field of a Lucene index with such a date is left out and reported as an
  error, and so is a record of statistics or Plan B. A reference data lookup for such a time gives a warning and finds
  nothing.

* An analytic rule or a report runs in a time zone of its own, which is the context time zone of its query: the zone
  that the text of its query sets, or else the one set on its Settings tab, or else UTC. It never takes the zone of
  the preferences of the user that it runs as, nor that of the server. Its query's dates, `startOfDay()` and periods
  are read in it, its cron schedule is read in it, so `0 9 *` is nine o'clock in that zone, and the dates in its
  detections' values, report files, file names and emails are written in it, with the zone's offset. They were all
  UTC, and a rule or report that is upgraded keeps UTC, so its results don't change: the upgrade rewrites its query as
  it does any other, but adds no `'UTC'` to stand for the old default. A scheduled rule or report uses its scheduled
  time as `now()`, so running it again for the same time gives the same result. The time of a detection (`DetectTime`)
  stays UTC. The config property `stroom.analytics.timezone`, which only the dates of detections were written in, is
  removed.

  **Set a zone on the rules and reports that should follow a local calendar**, and **remove
  `stroom.analytics.timezone` from config files**, setting its zone on the rules instead.

* A datetime that is shown with no format function, as in a column of the General format, a download or a list, is
  written in the context time zone, always with `Z` or its offset, as `2024-03-01T10:00:00+01:00`, where it was fixed
  text in UTC with three digits of a fraction, as `2024-03-01T09:00:00.000Z`. The instant is the same, and the new
  text reads back to it, so the upgrade rewrites nothing for it, and lists only the ticks of such a column, as below.
  Text that no query makes, such as an audit record, stays in UTC with `Z`.

  **Review whatever reads or matches the text of datetimes that are shown with no format**, such as the readers of
  downloaded results.

* A time zone that is written in a query is `'UTC'`, a fixed offset, as `'+01:00'`, or the name of a place in the tz
  database, as `'Europe/London'`, spelled exactly. Every other spelling is refused when the query is checked, with the
  one to use: `'GMT'`, `'Z'` and `'Etc/UTC'`, for `'UTC'`; `'+0100'` and `'GMT+1'`, for `'+01:00'`; `'Etc/GMT+1'`, for
  `'-01:00'`, as the sign of an `Etc` name is reversed; and names such as `'CET'`, `'EST'`, `'EST5EDT'` and `'BST'`,
  which don't say which place's clock changes they follow. A blank constant zone, `''`, which meant UTC, is refused,
  and a blank or null zone from a field gives null. This is so for the zone of a Date Time column format and of a
  user's preferences too, which are picked in the three forms only. A zone in data, as in brackets after the text of a
  datetime, is read more widely, so `[GMT]` is read.

  The upgrade rewrites a saved constant zone to the spelling to use. A fixed offset, however it was spelled, and a
  blank are silent, as `'+0400'` becomes `'+04:00'`, `'Etc/GMT+1'` becomes `'-01:00'` and `''` becomes `'UTC'`. Any
  other name becomes the place that it links to in the tz database, as `'CET'` becomes `'Europe/Brussels'`, with a
  warning. `'EST5EDT'`, `'CST6CDT'`, `'MST7MDT'` and `'PST8PDT'` become `'America/New_York'`, `'America/Chicago'`,
  `'America/Denver'` and `'America/Los_Angeles'`, with a warning that results differ for datetimes before 1967.
  `'Factory'`, a name that the tz database doesn't have, and an offset with seconds, as `'+01:00:15'`, are listed as
  errors. The zone of a user's preferences has no row on the Saved Query Problems screen, so it is changed at the
  upgrade and the change is logged. The date pattern of a user's preferences is converted in the same way, as any old
  pattern is, and one that has no new form becomes the default, with a warning in the log.

  **Review the zones that API clients send**, and the rules, reports and column formats whose zone the upgrade lists.

* The size, advance and offset of a `window` clause are durations or periods, and mean what they mean elsewhere, so
  `by 1d` is 24 hours from midnight in UTC, and a local day is `by P1D`. Sizes in `d`, `w`, `M` and `y` followed the
  local calendar, and those of hours and less were counted from local midnight. Windows are counted as `floor()`
  counts, a duration in real time from Monday 5 January 1970 in UTC, where it was from 1 January 1970, and a period on
  the calendar of the context time zone. An advance is of the same kind as its size, so `by P1D advance 1h` is
  refused, with the advice to write `by 24h advance 1h`. An offset that is negative, or isn't less than its size, is
  refused, and there is no smallest size.

  The upgrade rewrites saved windows so that they start where they did:
  * A size, advance or offset in `d`, `w`, `M` or `y` becomes a period, as `window Time by 1d` becomes
    `window Time by P1D`, with the offset that keeps its starts where one is needed, as `by 7d` becomes
    `by P7D offset P3D`, and `by 1w` becomes `by P1W`. The offset goes by the advance where there is one, as windows
    start on its multiples, so `by 7d advance 1d` becomes `by P7D advance P1D`. This is silent for a size and an
    advance, and for an offset of days or weeks beside a size of days or weeks, as `by 7d offset 1d` becomes
    `by P7D offset P4D`.
  * An offset of hours or less beside a size of days or weeks is kept as it is, silently, where the size needs no
    offset of days and the offset is less than 24 hours, as `by 7d advance 1d offset 1h` becomes
    `by P7D advance P1D offset 1h`. Otherwise the size is written as a duration, as `by 7d offset 1h` becomes
    `by 168h offset 73h`, and `by 1w offset 30h` becomes `by 168h offset 30h`.
  * A size in `d` or `w` with an advance of hours or less is written as a duration, as `by 1d advance 1h` becomes
    `by 24h advance 1h`.
  * A window whose new size is a duration, whether for its own unit, its advance or its offset, is given the offset
    that keeps its starts, as `by 7h` becomes `by 7h offset 2h`. This is silent in a rule or report, which keeps UTC,
    and where the starts are the same in every zone, as for `by 5m`. Elsewhere it is listed as a warning, as `by 1h`
    and `by 168h offset 73h` are, as the windows are now counted from the hours of UTC, which aren't those of a zone
    whose offset isn't a whole number of hours, and a size that was of local days no longer follows the clocks when
    they change.
  * A saved offset that is negative, or isn't less than its size, becomes the offset that gives the same windows,
    silently, where there is one, and is listed as an error where there isn't. Only a size of months or years can
    have an offset with no form, as `by 1M offset -1d` and `by 1M offset 36h` do.
  * An offset of days beside a size of months or years becomes a period of days, as `by 1M offset 14d` becomes
    `by P1M offset P14D`. This is silent below 28 days where the windows start by months, and below 59 where they
    start by years, and is otherwise listed as a warning, as `by 1M offset 30d` is.

  The `within` of a join takes a duration or a period, and a period is stepped on the calendar of the context time
  zone, where it was UTC's. The upgrade leaves `d` and `w`, which were and are 24 and 168 hours, and rewrites `M` and
  `y` to periods, as `P1M`, with a warning, other than in a rule or report.

  **Review `window` clauses written after the upgrade that should follow local days**: write `by P1D`, not `by 1d`.

* The quick filters above lists, such as the explorer, users, API keys, dependencies, annotations and properties, read
  `and` and `or` as Splunk's search bar does: `not` first, then `or`, then `and` and a space, so `a and b or c` is
  `a and (b or c)`, where it was `(a and b) or c`. `+abc` is no longer a match type, so finds text that contains
  `+abc`, and `//` and `/*` no longer start comments. `\` makes the next character part of the value. Brackets
  straight after a term's first character are part of it, `=week()` and `/(a|b)`, and a bracket that starts a term
  groups. A list gives the same result whether the database or Stroom filters it: case is ignored and accents are
  not, so `cafe` doesn't find `Café`, `*` and `?` are wildcards only of `=`, and `=a_b` doesn't find `axb`. A value
  that a named field can't read as its type, as `enabled:abc` or `id:x`, is said at the box, where it found the rows
  that were false or nothing.

  **Review saved quick filter history and links that combine `and` with `or`**, adding brackets where they relied on
  `and` coming first.

* The filter box below a column's heading reads what is typed as the quick filters do, by the column's format: plain
  text finds text that contains it and a number, date or duration equal to it, so `5` no longer finds `15` in a column
  of numbers, `*` and `?` are wildcards only of `=`, `>` puts text in the order of text, ignoring case, and `==` on a
  column of durations compares durations. A mistake is said at the box, and the table shows no rows until it is put
  right. The ticks of a column's values are of the text that the column shows, so values shown alike are one tick, and
  match it exactly. Include and exclude are ignored on a column that totals, such as `count()`, with a warning, as it
  has no value before grouping.

  What is typed in the box of a column of datetimes or durations is read as that type. Text of a datetime with no
  offset is read in the zone that the column is shown in, which is that of its format, or else the context time zone,
  where it was the user's zone. Times that are relative, as in `> now() - 1d` and `> startOfDay() - 1w`, can be used.
  The box of a Duration column reads the short form, as `1h30m`, and ISO text, as `PT1H30M`, and nothing else. The
  pattern of a Date Time format is written in braces, as `{day}/{month}/{year}`, where it was one of Java's, as
  `dd/MM/yyyy`.

  The upgrade rewrites what is saved in a column, and lists what may have changed on the Saved Query Problems screen:
  * A value of a filter box, or of a conditional formatting rule, that was read as a date term is rewritten as one,
    silently, so `day() - 1w` becomes `startOfDay('UTC') - 1w`. Text with no offset in the box of a column whose
    format names a zone, which was read in the user's zone, is listed as a warning.
  * A value that was matched as text against a column of datetimes or durations, which matched the old text of each
    value, as `1.5h`, is always listed: as a warning where the new box reads it, and as an error where it doesn't.
  * A tick of a value whose text has changed, as that of a duration, and of a datetime with no format, becomes the new
    text of the same value, and is listed as a warning.
  * The Java pattern of a Date Time format becomes its braced form, silently, and is listed as an error where it has
    none, and its zone is rewritten as zones are, above.

  **Review dashboards and queries whose column filters relied on plain text finding part of a number**, using `=` with
  wildcards, such as `=*5*`, where they did, and those whose filters, ticks and formats the Saved Query Problems
  screen lists.

* The filters of lists that are filtered in the browser read what is typed as the other quick filters do: the fields
  of an Elasticsearch index (`name:`, `type:`), the text field names of its rerank, the dashboard table's column
  chooser, the known tags of the tags dialog (`tag:`), and the members of a floor map's cluster (`name:`, `id:`,
  `type:`, `area:`, `group:`) and of a group (`name:`, `type:`, `id:`). Where these took the whole text as one value
  to contain, `a b` now finds what contains both, `or` and `not` are words of the filter, and a mistake is said at
  the box.

* Saved queries, expressions, rules, reports, filters and time ranges are upgraded, so that what is saved gives what
  it gave under the rules above. The upgrade is made once, by the first node to start after the upgrade, as the
  processing user, while the other nodes wait; if anything couldn't be read or saved, such as an index whose data
  source was down, it is tried again at the next start. An administrator can run it at any time, without starting the
  application, with the new `stroomql` command: `stroomql <config file> --check` lists what is found and each rewrite
  that would be made, and `--fix` makes them. `--check` can be run before the upgrade, against the old database, of
  7.13 or later. Each document carries the version of the language that it is written in,
  so a document is upgraded once, and one written in this version never is: a document with no version, or one
  imported from an older Stroom, is taken as old. Each rewrite is logged with the document, where in it, the old text
  and the new, so that it can be put back by hand. Each saved use has one of three outcomes, which the entries above
  give for each change:

  * **Rewritten silently**, where the new form gives what the old one gave. Of dates and times these are most
    rewrites: of names, as `formatDate()` to `formatDatetime()`, `day()` to `startOfDay()`, `floorDay(x)` to
    `floor(x, P1D)` and `stDev()` to `stDevP()`; of Java patterns to braced ones; of datetimes and durations used as
    numbers, as `EventTime + 1000` to `sinceEpoch(EventTime) / 1ms + 1000`; of datetimes with no quotes to
    `datetime('…')`; of `Z` added to text with no offset on a source that read it in UTC; of steps of months and years
    to `addPeriod()`; and of the sizes of windows to periods. Of the rest:
    * `x = null()` becomes `x is null`, and `x != null()` becomes `x is not null`, other than in `where`, `having` and
      `filter`, where they were refused;
    * a word with no quotes that was read as text, and is the name of a field, is put in quotes, as
      `where UserId = user5` becomes `where UserId = 'user5'` where there is a field `user5`, so it is still text;
    * an old term of a number, ID, datetime, duration, boolean or IP address field, whose value reads as that type, is
      typed, where the typed term finds the same rows; on an index, only where the index searches the typed term
      exactly.
  * **Rewritten with a warning**, where the query runs, but its result may differ or the old use was probably a
    mistake, as `formatDuration(d)`, whose text has changed, `floorTime(x, 'PT6H')`, which differs where the clocks
    change, a zone such as `'CET'`, and a datetime compared with a duration. The rewrite is still made, so that the
    query runs, and is listed with what it replaced until an administrator dismisses it.
  * **Listed as an error**, with no rewrite, where no new form gives what the old one gave, so that the query won't
    pass the check, or would fail for every row, as a Java pattern with week letters, a pattern that isn't constant,
    `floorTime(x, 'PT7M')`, and a number of milliseconds in a `where` term of a datetime field. Anything saved that no
    rule covers is listed too, as an error if it won't pass the check and as a warning otherwise, so nothing is left
    with no outcome.
  * **Listed as a warning**, with no rewrite: `a and b or c` is not given brackets. It reads as it always did,
    `(a and b) or c`, and the warning advises writing the brackets.

  Errors and warnings are listed on the new Saved Query Problems screen, on the Administration menu, for
  administrators, as well as by the command and by System Info's `stroomql-checker`. Content imported after the
  upgrade is checked as it is imported, and is upgraded from the screen or by the command.

  What can't be typed with certainty is left as it was saved, so it still finds what it found, and is listed, as it is
  typed, and so can find other rows, once it is edited: a term of `!=`, or under a `not`, as a typed one doesn't find
  the rows that have no value of the field (add `is null` to find them too); a text term whose case or wildcards would
  be read otherwise; an `=` on an analysed field of an index, which found words, where a typed `=` compares the whole
  value (use `has` to find words); and whatever no longer reads.

  A few differences are accepted, and are neither rewritten nor listed:
  * a datetime that is shown with no format is written in the context time zone with its offset, where it was UTC;
  * a duration that is shown with no format is written in its short form, as `1h30m`, where it was one unit, scaled
    and rounded, as `1.5h`;
  * text of a field that the old readers of dates took and the new ones don't, such as an hour of 24 and a day that
    the month doesn't have, is an error for the row, as the upgrade can't see the text of a field;
  * old duration text in a field, which the old `parseDuration()` or `parseISODuration()` read and the reader of
    durations doesn't, as `1.5h`, `5 m`, `P1D` and `PT-1H`, is an error for the row too;
  * a cast of a text field no longer reads text that holds a date or a duration;
  * two text fields that were compared as dates are compared as text;
  * a part of a millisecond that comes from data is kept, where it was cut;
  * the rewrites of the old rounding functions differ at a midnight that the clocks skip or repeat, as in Beirut and
    Havana, and on Lord Howe Island and the Chatham Islands, whose clocks change by other than a whole hour, or at a
    time not on the hour, and in the first pass of an hour that the clocks repeat, where the old `ceilingTime()` and
    `roundTime()` could land an hour late, which was a fault.

  **After upgrading, review what the Saved Query Problems screen lists**, or run `stroomql <config file> --check`:
  change by hand the queries and rules that it lists as errors, and look at each warning before it is dismissed.

* The index shard writer cache's properties have been removed. `stroom.index.writer.maxOpenWriters` replaces
  `stroom.index.writer.indexShardWriterCache.maximumSize`, and `stroom.index.writer.idleClose` replaces its
  `expireAfterAccess`. A value set for the old properties in the UI is dropped at the upgrade, with a warning
  in the log, and the new ones start at their defaults, e.g. 100 open writers. A config file that still sets
  `indexShardWriterCache` or `cache` under `appConfig.index.writer` stops Stroom from starting, saying so.

  **If you had changed the old properties, set `maxOpenWriters` and `idleClose` to match after upgrading.**

## [v7.14]

* Wildcard values for Elasticsearch `keyword` fields are now matched **case-sensitively**, so `Admin*` no
  longer matches `admin01`. Previously wildcards always ignored case, which is slow on large indices. Exact
  values and regular expressions were already case-sensitive, so all three now behave the same.

  **Review dashboard and query terms that use wildcards on `keyword` fields.** In a dashboard, open the
  term's query options (the cog to the right of the value) and tick *Case-insensitive* where case should be
  ignored. StroomQL queries have no way to match case-insensitively yet.

* Elasticsearch fields with the `wildcard` mapping type are now searched with term-level queries, the same as
  `keyword` fields, rather than as analysed text. A value is matched against the whole field value, so terms
  that relied on matching a single word need a wildcard pattern instead, e.g. `*powershell*` rather than
  `powershell`.

* The Elasticsearch term suggestions shown while typing a term's value have been replaced by a value picker
  (the button to the right of the value) that lists the field's most common values. The
  `stroom.elastic.search.suggestions.enabled` property now turns the value picker on and off.

## [v7.13]

* A dense vector field on a Lucene index whose rerank model type is OpenAI now applies the field's rerank score
  minimum, as the Jina and Cohere rerank model types already did. The minimum defaults to 0.8. A row scored below
  the minimum is still returned, but its rerank score is empty. Before, OpenAI rerank scores were all kept, so
  queries that sort or filter on the rerank score of such a field may return different results. Lower the
  field's rerank score minimum to keep more scores.

* Account email addresses must now be unique, so that the internal identity provider's 'Forgot password'
  flow can identify an account from the email address the user gives it. An account may still have no
  email address at all, in which case it cannot reset its password by email, and any number of accounts
  may have no email address.

  **If two or more accounts currently share an email address then the database migration will stop with
  an error listing the addresses concerned, and Stroom will not start.** Before upgrading, give each
  account its own email address, or clear the email address of all but one of them, e.g.

  ```sql
  SELECT email, COUNT(1), GROUP_CONCAT(user_id)
  FROM account
  WHERE email IS NOT NULL
  GROUP BY email
  HAVING COUNT(1) > 1;
  ```

  This only affects the internal identity provider. Creating or updating an account with an email address
  that another account already uses is now rejected.

* When Stroom is configured to use an **external identity provider** (Keycloak, AWS Cognito, Google, etc.),
  the OIDC client registered at that provider must now list Stroom's sign-in callback as an allowed redirect
  URI. Add the following (substituting your Stroom public URL) to the client's *Valid redirect URIs*:

  ```
  https://<stroom-host>/api/auth/flow/v1/signin-oidc
  ```

  This is the single `redirect_uri` Stroom sends on the authorization request and exchanges the code
  against. **A provider that does not have this exact value registered will reject the login with an
  "invalid redirect_uri" error.**

  If you also use provider-side logout, add the post-logout landing page to the client's *Valid post logout
  redirect URIs*:

  ```
  https://<stroom-host>/
  ```

  The internal identity provider needs no configuration for this — it matches the callback automatically.

* The internal identity provider's password policy no longer supports a character-class **complexity
  regex**. Password strength is now enforced **on the server** using zxcvbn (the same estimator the sign-in
  UI already shows), governed by `minimumPasswordStrength` (a score of 0–4, default 3) — previously the
  strength policy was advertised but only checked in the browser, so the API accepted weak passwords.

  **If your configuration sets `passwordComplexityRegex` under the internal IdP password policy, remove it**
  — the property no longer exists. Passwords are now judged by estimated strength rather than a regex; if you
  relied on the regex to enforce a policy, review `minimumPasswordStrength` instead.

* The internal identity provider's account lockout is now **time-limited by default**. An account locked
  by exceeding `failedLoginLockThreshold` failed logins is unlocked automatically after the new
  `stroom.security.identity.failedLoginLockDuration` (default **30 minutes**), rather than staying locked
  until an administrator unlocks it. This removes a denial of service in which a few failed logins could
  lock any named user — including `admin` — out permanently.

  **If you rely on lockouts being permanent** (cleared only by an administrator or by completing the
  'Forgot password' flow), set `failedLoginLockDuration` to zero, e.g. `"PT0S"`, to restore the previous
  behaviour.

  **The duration now governs locks that are already held, not just new ones.** It is applied when a lock is
  read rather than baked in when the lock is applied, so shortening it releases people who are already
  locked, and lengthening it extends them. In particular, setting it to zero makes **every lock currently in
  force permanent** until an administrator clears it, where previously it would only have affected locks
  applied afterwards.

* When Stroom is configured to use an **external identity provider**, the audience (`aud`) claim of an
  inbound token is now **validated by default**. Previously, if `allowedAudiences` was not configured no
  audience validation was performed at all, so a token minted for a *different* application at the same
  provider could be replayed against Stroom. Now, when `allowedAudiences` is empty, the token's audience is
  validated against Stroom's configured `clientId` instead.

  **If your provider issues tokens to Stroom whose `aud` claim is not Stroom's `clientId`** (for example an
  API/resource identifier), logins or API calls will now be rejected until you list the expected value(s)
  under `allowedAudiences` in the OpenID configuration, e.g.

  ```yaml
  allowedAudiences:
    - "api://my-stroom-resource"
  ```

  A token that carries no `aud` claim at all is still accepted unless `audienceClaimRequired` is set to
  `true`. To opt out of audience validation entirely (not recommended), set `validateAudience` to `false`.
  This only affects external identity providers; the internal identity provider already validated the
  audience.

* The audience (`aud`) claim is now **mandatory by default** for tokens from an **external identity
  provider** — `audienceClaimRequired` now defaults to `true` (previously `false`). An external access token
  that does not carry an `aud` claim is now rejected.

  **If your external identity provider issues access tokens without an `aud` claim** (some Cognito/Okta
  access-token shapes do this), set `audienceClaimRequired` to `false` under the OpenID configuration to
  restore the previous behaviour:

  ```yaml
  audienceClaimRequired: false
  ```

  Relatedly, when `identityProviderType` is `EXTERNAL_IDP` and `validateAudience` is `true` (the default),
  Stroom now **refuses to start** unless either `allowedAudiences` or `clientId` is configured, so that
  audience validation cannot be silently skipped for lack of anything to validate against. Configure one of
  them, or set `validateAudience: false` to deliberately disable audience validation.

* **Optional hardening — new `requiredAccessTokenType` OpenID setting (not a breaking change).** When Stroom
  uses an **external identity provider**, a JWT `id_token` can otherwise be replayed on the API in place of an
  access token — it is signed by the same keys and, under the default audience handling, carries the same
  `aud`. A new optional setting closes this: set `requiredAccessTokenType` under the OpenID configuration to
  the JOSE `typ` header value your provider stamps on its **access** tokens, and any token of a different type
  (such as an `id_token`) is then refused on the API even if its signature is otherwise valid:

  ```yaml
  appConfig:
    security:
      authentication:
        openId:
          requiredAccessTokenType: "at+jwt"
  ```

  The correct value depends on the provider:
  - **RFC 9068-conformant providers** (e.g. Okta), and Keycloak configured with an `at+jwt` access-token
    header type: `"at+jwt"`.
  - **Keycloak** with default settings: `"Bearer"`.
  - Providers that use the **same** `typ` for both access and id tokens (e.g. AWS Cognito, and some Azure AD
    configurations, use `"JWT"` for both) cannot be separated by this setting — leave it unset and rely on
    audience validation (`allowedAudiences`) instead, ensuring the access token's `aud` differs from the
    id_token's.

  **The default is unset, which preserves the existing behaviour** (any token type is accepted), so no action
  is required on upgrade. This setting applies only to an external identity provider; the internal identity
  provider already requires RFC 9068 (`at+jwt`) access tokens.

* The **`TEST_CREDENTIALS` identity provider type has been removed**, along with the publicly-known
  credentials it shipped with. It provided a fixed, committed key and service-user token so that stroom and
  stroom-proxy could authenticate to each other with no real identity provider — convenient for CI/demo, but
  a security risk because the credentials were baked into the product.

  **If your configuration sets `identityProviderType` to `TEST_CREDENTIALS`, Stroom/stroom-proxy will now
  fail validation on start.** Use `INTERNAL_IDP` (stroom) or `NO_IDP`/`EXTERNAL_IDP` (stroom-proxy) instead.

  For test/demo environments that still need a zero-setup shared credential to wire stroom and stroom-proxy
  together, an opt-in replacement is available that is independent of `identityProviderType`. It is **off**
  unless **both** of these are supplied as an environment variable or system property:

  ```
  STROOM_ALLOW_INSECURE_TEST_CREDENTIALS=true
  STROOM_INSECURE_TEST_CREDENTIAL=<a secret string of your choosing>
  ```

  When enabled, a request whose bearer token equals the secret is authenticated as the service (processing)
  user. Because these are runtime settings rather than config-file properties, they do not travel with a
  copied configuration. **Never set them in production.**

* **Locking an account is no longer something an administrator does.** The internal identity provider's
  three account states now have one owner each: an administrator decides whether an account is **enabled**,
  the sign-in process locks an account after repeated wrong passwords, and the account maintenance job marks
  an unused account **inactive**. An administrator can still *undo* the latter two — unlocking an account or
  making it active again — but can no longer apply them.

  **To prevent an account being used, disable it.** That is now the only administrative control over access,
  and it is what the Locked checkbox was often being used for. On the account edit screen, Locked and
  Inactive are no longer tick boxes: each shows what has happened and offers the one action an administrator
  can take.

  **On upgrade, two kinds of account are converted to disabled** and will appear in the accounts list as
  such:

  - an account that was locked with no expiry, which is how a lock applied by an administrator was stored;
  - an account flagged as a *processing account*, a setting that has been removed.

  Review the accounts list after upgrading and re-enable anything that was disabled in error. If you run
  with `failedLoginLockDuration` set to zero, note that failure locks are also stored without an expiry and
  so cannot be told apart from an administrator's — those accounts will be disabled too, and should be
  re-enabled deliberately.

  A user who is locked out is now told that their account is locked, rather than that their credentials were
  wrong, whether or not the password they typed was correct.

* The internal identity provider's account fields have been **renamed** in the REST API and in the accounts
  screen's quick filter, to name the lockout for the one thing it is for:

  | Was | Now |
  | --- | --- |
  | `loginFailures` | `failureCount` |
  | `failureLocked` | `failureLockedMs` (when the lock was applied, rather than a flag) |
  | `status:Locked`, `status:Enabled`, `status:Inactive`, `status:Disabled` | `locked:true`, `enabled:true`, `inactive:true` |

  **If you have saved quick filters, dashboards or scripts that use `status:` or `loginFailures`, update
  them.** The `status` filter term has been removed rather than renamed: the three states are independent,
  so the accounts list now has a column for each instead of collapsing them into one value.

* The internal identity provider's **authorization endpoint now validates the request**. `/oauth2/v1/auth`
  requires `response_type=code`, a `nonce`, and the `openid` scope, and rejects a request that omits any of
  them. Stroom's own sign-in sends all three, so no change is needed for a normal deployment.

  **If you have set `requestScopes` to an empty list**, Stroom omits the `scope` parameter entirely and
  sign-in through the internal identity provider will now fail. Restore the default, or ensure the list
  contains `openid`:

  ```yaml
  requestScopes:
    - "openid"
  ```

* The unused **`allowPasswordResets` property has been removed from the internal identity provider's `email`
  section**. It was documented as the switch that enabled password reset emails, but nothing read it —
  password resets were, and still are, governed only by `allowPasswordResets` under the **password policy**
  section, which defaults to enabled.

  **If your configuration sets `email.allowPasswordResets`, Stroom will now fail to start** with an unknown
  property error. Remove it. If you set it to `false` believing that password reset emails were switched
  off, they were not — set `allowPasswordResets` under the password policy section to `false` to actually
  disable them.

* **Only affects databases that have run a v7.14 beta.** v7.13 adds the processor database migration
  `V07_13_00_001__processor_filter_dependency_version`, which adds a `dependency_version` column to the
  `processor_filter` table (gh-5979). A processor database that has already run a v7.14 beta has newer
  migrations applied (`V07_14_00_*`), so when it is upgraded to a v7.14 release that includes this migration,
  Flyway will refuse to apply the older one and **Stroom will not start**, reporting:

  ```
  Detected resolved migration not applied to database: 07.13.00.001
  ```

  Databases upgrading from v7.13 or earlier are not affected.

  To fix this, before starting the new version (or after the failed start), run the migration by hand
  against the processor database, then record it in that database's Flyway history so Flyway accepts it as
  applied. The script is safe to run more than once.

  ```bash
  mysql <connection options> <processor database> \
      < V07_13_00_001__processor_filter_dependency_version.sql
  ```

  ```sql
  INSERT INTO processor_schema_history
      (installed_rank, version, description, type, script, checksum,
       installed_by, installed_on, execution_time, success)
  SELECT MAX(installed_rank) + 1, '07.13.00.001', 'processor filter dependency version',
         'SQL', 'V07_13_00_001__processor_filter_dependency_version.sql', -2143125670,
         CURRENT_USER(), NOW(), 0, 1
  FROM processor_schema_history;
  ```

  The script is in the Stroom source at
  `stroom-processor/stroom-processor-impl-db/src/main/resources/stroom/processor/impl/db/migration/`.
  The `checksum` must be exactly as shown or Flyway will report a checksum mismatch.

* **Some dense vector search terms are now refused** (gh-6176), on Lucene and Elasticsearch indexes. The search
  stops with a message explaining why when a vector term is:

  * inside a NOT,
  * used with `!=` or `in` (neither is offered for vector fields any more; use `=` or `in dictionary`),
  * ANDed with another vector term, including one inside a nested OR, e.g. `vec1 AND (vec2 OR x)`.

  These forms used to run, but their results meant little: a negated vector term matched every row except its
  nearest matches, and two vector terms in one AND each found their nearest matches across the whole index
  before the rows common to both were kept. **Saved dashboards, queries and analytic rules that use these
  forms will fail after the upgrade until they are changed.**

* **NOT on Lucene indexes now returns different rows** (gh-6176), for every field type. Three forms used to
  return the wrong rows and have been fixed:

  * NOT over an AND behaved as an AND of NOTs, so `NOT (a AND b)` returned the rows of `NOT a AND NOT b`,
  * NOT inside NOT matched every row,
  * an OR of NOTs matched no rows.

  **Dashboards, queries and analytic rules on Lucene indexes that use NOT in these ways will return different
  rows after the upgrade.** Elasticsearch already handled these correctly and is unchanged.

## [v7.3]
* StroomQL `vis as` keyword combination replaced with `show`.

## [v7.2]

* Quoted strings in dashboard table expressions can now be expressed with single and double quotes. As part of this change apostrophes in text are no longer escaped with `''` but instead require a leading `\` before them if they are in a single quoted string. In many cases it is preferable to use double quotes if the string in question has an apostrophe. Note that the use of `\` as an escape character also means that any existing `\` characters will need to be escaped with a preceding `\` so `\` must now become `\\`.  