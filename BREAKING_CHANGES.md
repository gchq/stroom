# Breaking Change Log

All breaking changes to this project will be documented in this file.

The format is based on [Keep a Changelog](http://keepachangelog.com/)
and this project adheres to [Semantic Versioning](http://semver.org/).


## [v8.0]

* Comparisons in expressions are exact and compare values of one kind. A number is compared by its exact value, so
  `0.1 + 0.2 = 0.3` is false, text by its characters, with case, so `'10' < '9'` and `'Z' < 'a'`, and a date with a
  datetime as its midnight in the time zone of the query. Values of two kinds, such as text and a number, are refused
  when the expression is compiled, with the cast to use, or are an error for the row where their types aren't known
  until then, so `'5' = 5`, which was true, is now refused. A period of days is compared with a duration as 24
  hours a day, so `Age > 1d`, where `Age` is a duration, such as the task manager's, still works, but a period of
  months or years has no fixed length, so `Age > 1M` is refused. A period and a boolean have no order, so
  `1M < 2M` and `true < false` are refused. The types of
  fields are those that each data source declares, and a value of a field used as a type that it isn't, such as a
  text field used as a number, is refused when the expression is compiled, as is a query parameter, `param('x')`,
  where a type other than text is needed.

  **Review expressions and `where` conditions that compare durations with months or years**, e.g. change
  `Age > 1M` to `Age > 30d`, and those that compare text with numbers, e.g. change `x = 5` of a text field to
  `toLong(x) = 5`.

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

* The Meta Store's `Duration` field is a duration, where it was a number of milliseconds, though a term can still
  give it in milliseconds, and the field type `Date` is shown as `Datetime`, though configuration that names it
  `Date` still works. IP address fields hold IPv6 addresses too.

  **Review expressions that use the Meta Store's `Duration` as a number**, e.g. change `Duration / 1000` to
  `Duration / 1s`.

* Date terms, such as `EventTime > day() - 1w`, and the ends of time ranges are read by the grammar of expressions,
  where they aren't a datetime that can be read as it is. In the terms of dashboards, processor filters, rules and
  API clients, and in time ranges, any expression of no fields that gives a datetime can be used, as in
  `floorTime(now(), 1h)`, and so can a StroomQL `where` clause. A date is its midnight in the time zone of the
  query. These are refused:
  * Milliseconds, as in `1719820800000`, and a number added to a datetime, as in `day() + 5000`. Write
    `fromEpoch(1719820800000, 'ms')`, or give the number a unit, as in `day() + 5000ms`.
  * A period and a duration in one literal, as in `now() - 1d2h`, and a literal of parts with spaces between them,
    as in `now() - 1d 2h`. Write `now() - 1d - 2h`.
  * A datetime in quotes in a date term, as in `'2024-07-01T00:00:00Z'`. Take the quotes off. In a StroomQL
    `where` clause it is text, which the data source reads as it did before.
  * A time zone in brackets after a datetime, as in `2024-07-01T00:00:00Z[Europe/London]`. Write its offset.

  A period added to a datetime follows the calendar in the time zone of the query, even if the datetime is written
  with an offset, so `2024-06-30T23:30:00Z + 5M` in London is 00:30 on 1 December, where it was 23:30 on
  30 November.

  **Review date terms and time ranges** that are saved in dashboards, queries, processor filters and rules, and the
  terms that API clients send.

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
  format's pattern first, so that `> 01/07/2024` works on a column shown as `dd/MM/yyyy`. A column with no format
  compares each value as its own type. Case is ignored unless the condition says, `*` and `?` are wildcards of `=`,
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
    `UserId = 'user5'`. In `filter` and `having` the name is the column of that name.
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
  * A period of months or years, as in `Elapsed > 1M`, is refused, as a field can't be compared with one. A
    period of days is compared as that many 24-hour days, as before.
  * `where` takes a field compared with a value. The value can be any expression of no fields, as in
    `EventTime > floorTime(now(), 1h)` or `Size = 2 * 1024`. A condition of any other kind, such as
    `lowerCase(UserId) = 'a'`, `UserId = Other` or `UserId in~ ('a')`, is taken by `where` as a condition item,
    which a source that tests each row itself, such as Plan B, a Data Connection, the searchables and analytic
    rules, works out for each row, and an index, Elasticsearch, Solr, a SQL statistic and the stores of Stroom's own
    data refuse, with the reason. Such a search used to end with no rows and no error. `filter` and `having` take
    it too, where it was refused. Its `param()` and functions of the current user are given their values by the
    search.
  * The value of a term that StroomQL makes is a literal, as `'a'`, `10`, `90m` or `('a', 'b')`, as the API says
    above, other than one that is a parameter, as `param('Feed')`, which is plain text, as it has no type of its
    own. A duration that is worked out is written in one unit, as `90m` for `1h + 30m`. Text with `${` in it, as
    `UserId = '${env}'`, is as it is written: its term is marked as one that takes no parameters (`takesParams`
    false in the API), so that a dashboard's parameters are never written into it.

  **Review StroomQL queries and rules** for words that are values and are not in quotes, names in quotes, and fields
  named with a keyword or a symbol.

* Expressions are read by a new grammar, in `eval`, `select`, `having` and the columns of dashboards:
  * A parameter, as `${env}`, in the expression of a dashboard table's column is replaced by its value as StroomQL
    would read it if it were written there: a number, `true` or `false`, a date or a duration as it is, and anything
    else as text in quotes, so `${env}` with `env=prod` is the text `'prod'`. A value already in single quotes, as
    `'prod'`, is kept as it is, and one shaped as a number or date that StroomQL would refuse, as a whole number too
    large for a long or `2024-02-30`, is text. It used to be pasted in as it was, in quotes only if it had a space,
    which the new grammar would read as the name of a field. A parameter that held the
    name of a field, to choose a column's field, is now that name as text; write the field's name in the expression.
  * A whole number written in an expression is a long, so `1 + 2` is the long 3 and `typeOf(1 + 2)` is `long`, where
    it was a double. `5 / 2` is still 2.5. A whole number too large for a long is refused, so write it with a point,
    as in `12345678901234567890.0`.
  * A number that starts with a 0 and another digit (`07`), a number with a point and nothing after it (`5.`), and a
    literal with a letter or digit straight after it (`5L`, `1d2h`, `1.5d`) are refused, as is a date or time that
    there isn't, such as `2024-02-30`, and text with an escape that isn't one, as in `'C:\Users'`, which is written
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

* Functions and operators no longer read text as a number, a date, a duration or a boolean: only the casts, `to…()`,
  and `parse…()` read text. A constant of a type that a function doesn't take is refused when the expression is
  parsed, with the cast that would make it one, and a value of a row of such a type is an error for the row. So
  `'5' * 2`, `getYear('2024-07-01')`, `if('true', 1, 2)`, `round(x, '2')`, `ago('1d')` and
  `floorTime(x, 'PT1H')` are refused, and `getYear(Field)` of a field of text is an error for each row. A number is no
  longer read as milliseconds since the epoch by a function of dates, such as `getYear(1719820800000)` or
  `formatDate(Millis)`, nor as milliseconds by a function of durations, such as `formatDuration(5000)`, nor read by
  `parseDate()`, `parseDuration()` or `parseISODuration()`. `parseDate()` of a datetime is refused too, where it
  read the datetime's text back. `+` joins text only to text, so `'a' + 5` and `'a' + true()` are refused, and text
  joined to a null is null, where the null was left out. A total, an average, a standard deviation or a variance of a
  column leaves out text, where it read text that was a number, and `average(a, b)` of text is an error. An origin of `floor()`,
  `ceiling()` and `round()` is a date or a datetime, and a multiple to round to is a duration or a period. Blank text
  given to a function other than a cast is text, where it was null. The text functions, such as `upperCase()` and
  `substring()`, still take a value of any type, as `concat()` does. The help of each function lists the types that
  each of its arguments takes.

  **Cast text that is read as another type**, e.g. change `getYear(Field)` to `getYear(toDateTime(Field))`,
  `'5' * 2` to `toLong('5') * 2`, `floorTime(x, 'PT1H')` to `floorTime(x, 1h)` or
  `floorTime(x, toDuration('PT1H'))`, `floor(x, param('by'))` to `floor(x, toDuration(param('by')))`, a number of
  milliseconds such as `getYear(Millis)` to `getYear(fromEpoch(Millis, 'ms'))`, `formatDuration(Millis)` to
  `formatDuration(Millis * 1ms)`, `parseDuration(Seconds, 's')` to `Seconds * 1s`, an origin such as
  `'2024-04-01'` to `toDate('2024-04-01')`, `parseDate(EventTime)` of a datetime to `EventTime`, and `'a' + x` to
  `concat('a', x)`.

* The values that `if()` and `case()` give, and those given to `max(a, b)` and `min(a, b)`, must be of one type, with
  the widening of arithmetic: a long widens to a decimal or a double, a decimal to a double, and a date to a date and
  time. Constants that aren't of one type, such as `if(x, 1, 'none')`, are refused when the expression is parsed, and
  a value of a row that doesn't fit the constants, such as a number from `if(x, Count, 'none')`, is an error for the
  row. `max(a, b)` and `min(a, b)` of values that aren't of one type, such as a duration and a period
  (`max(90m, 1d)`), are refused, or an error for the row. A whole number written in the expression, such as the `0`
  of `if(x, Count, 0)` or `max(Count, 0)`, is now a long, so `Count` is no longer made a double. `case()` now works
  out only the tests up to the one that matches and the result it gives, so an error in another is no longer the
  result, and a test that is a number matches a number of another type of the same value, so `case(Count, 1, 'one',
  'other')` matches the long 1. `if()` of a null condition gives its third value, where it gave null.

  **Review expressions whose branches mix types**, e.g. change `if(x, Count, 'none')` to
  `if(x, toString(Count), 'none')`, and `max(90m, 1d)` to `max(90m, toDuration(1d))`.

* `typeOf()` of a date and time, such as `now()`, is now `datetime` and not `date`. `date` is the name of a new type,
  for a day with no time.

  **Review expressions that compare `typeOf()` with `'date'`**, e.g. change `typeOf(x) = 'date'` to
  `typeOf(x) = 'datetime'`.

  A whole number is a `long` and a fraction a `double`, however it is stored, so `typeOf()` of an integer, short or
  byte, such as `toInteger()` gives, is now `long`, and of a float `double`, and `isLong()` and `isDouble()` are
  true for them. `isInteger()` is deprecated: use `isLong()`.

* A date and time and a duration are no longer numbers, so `isNumber()` of one is false. `toLong()`, `toDouble()`,
  `toInteger()` and `toBoolean()` of one are an error, as is arithmetic that mixes one with a plain number, such as
  `EventTime / 1000`, `EventTime + 1000` and `1h + 1000`, and a duration with a period, such as `1d + 2h`. `sum()` of dates and times is an error, `average()` of
  them is a date and time, and `stDev()` of them and `variance()` of durations are null. A period, such as `1d`, is no
  longer a number either: `toLong()`, `toDouble()`, `toInteger()` and `toBoolean()` of one are an error, as is
  `1d ^ 2`, a period is no longer a condition, as in `if(1d, 'a', 'b')`, and `variance()` of periods is null.

  **Review expressions that use a date, duration or period as a number of milliseconds**, e.g. change `EventTime / 1000` to
  `toEpoch(EventTime, 's')`, `toLong(EventTime)` to `toEpoch(EventTime, 'ms')`, `Elapsed / 1000` to `Elapsed / 1s`,
  `1h + 1000` to `1h + 1s`, `1d + 2h` to `toDuration(1d) + 2h` and `toLong(1d)` to `toDuration(1d) / 1ms`.

* `toDate()` now gives a date, a day with no time, and the new `toDateTime()` gives a date and time, as
  `toDate()` did. Text given to `toDate()` must be a day, such as `2024-07-01`. Arithmetic with a date, such as
  `toDate(x) + 1d`, is an error until it is added later in this version.

  Each cast now reads text in one way for its type, and gives null for text that it can't read, as `toLong('5.7')`,
  `toLong('1h')`, `toBoolean('a')`, `toDuration('1000')`, `toDateTime('1719824400000')` and `toPeriod('1 d')` now do.
  Before, some of them were an error, `toBoolean('a')` was false, and text of a number of milliseconds was read as
  a duration or a date. `toDuration()` and `toDateTime()` of a number are errors. `toLong()` of a number that
  doesn't fit is null, as `toInteger()` is of one that doesn't fit an integer, where before it was the largest
  integer. A constant that can't be cast, such as `toLong('abc')`, is reported when the expression is parsed.
  `toInteger()` and `toFloat()` are deprecated: use `toLong()` and `toDouble()`.

  **Review expressions that use `toDate()` and the casts of text and numbers**, e.g. change `toDate(x)` to
  `toDateTime(x)` where its time is wanted, `toDuration(Millis)` to `Millis * 1ms`, `toDateTime(Millis)` to
  `fromEpoch(Millis, 'ms')`, and `toLong(x)` of text with a fraction to `toLong(toDouble(x))`.

* Arithmetic of whole numbers now gives a long, exactly, where before every result was a double: `typeOf(Count + 1)`
  is `long`, and adding one to the largest long is an error rather than a rounded double. Dividing longs still gives
  a double, so `5 / 2` is `2.5`: the new `div()` divides whole numbers. A decimal with a decimal or a whole number
  gives a decimal, to 38 digits, and a double with any number a double. A result that is out of range or not a
  number is an error, as is dividing by zero, with the message `Can't divide by zero`. `sum()` of longs is a long, and
  of decimals a decimal, and `average()` of decimals a decimal. `round()`, `floor()` and `ceiling()` of a long or a
  decimal give the same type, where before they gave a double.

  **Review expressions and formats that rely on arithmetic giving a double**, e.g. a comparison of `typeOf()` with
  `'double'`. A long and a double of the same value are shown the same.

* Dates and times are now from the year 1 to 9999, and durations up to the difference of any two of them. Both are
  held to the nanosecond. A value outside that range, such as `makeDate(10000, 1, 1)` or `fromEpoch(1e15, 's')`, is
  now an error, where before it was a date up to the year 292 million.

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
  the last day of the month. This is so wherever ISO 8601 dates are read, other than by the date functions of XSLT when
  they are given a pattern.

  **Review feeds whose data could have such dates.** A header of received data, such as `EffectiveTime`, is kept as it
  was sent, and data receipt rules treat it as having no time. That is before every date, so it matches `<`, `<=` and
  `!=` and no other condition on dates. A date field of a Lucene index with such a date is left out and reported as an
  error, and so is a record of statistics or Plan B. A reference data lookup for such a time gives a warning and finds
  nothing.

* An analytic rule or a report runs in a time zone, set on its Settings tab, or else that of the preferences of the
  user it runs as, UTC where that is Local. Its query's dates, `day()` and periods are read in it, its cron schedule
  is read in it, so `0 9 *` is nine o'clock in that zone, and the dates in its detections' values, report files, file
  names and emails are written in it, with the zone's offset. They were all UTC. The time of a detection
  (`DetectTime`) stays UTC. The config property
  `stroom.analytics.timezone`, which only the dates of detections were written in, is removed. A datetime with no
  format, wherever it is shown, is written in the time zone of its settings with its offset, where it was always
  written in UTC.

  **Review rules and reports whose run-as user has a time zone other than UTC or Local**, and set UTC on those that
  must stay as they were, and **remove `stroom.analytics.timezone` from config files**, setting its zone on the rules
  instead.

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
  text finds text that contains it and a number, date or duration equal to it, so `5` no longer finds `15` in a
  column of numbers, `*` and `?` are wildcards only of `=`, `>` puts text in the order of text, ignoring case, and
  `==` on a column of durations compares durations. A mistake is said at the box, and the table shows no rows until
  it is put right. The ticks of a column's values are of the text that the column shows, so values shown alike are
  one tick, and match it exactly; ticks saved before still match the values they were of. Include and exclude are
  ignored on a column that totals, such as `count()`, with a warning, as it has no value before grouping.

  **Review dashboards and queries whose column filters relied on plain text finding part of a number**, using `=`
  with wildcards, such as `=*5*`, where they did.

* The filters of lists that are filtered in the browser read what is typed as the other quick filters do: the fields
  of an Elasticsearch index (`name:`, `type:`), the text field names of its rerank, the dashboard table's column
  chooser, the known tags of the tags dialog (`tag:`), and the members of a floor map's cluster (`name:`, `id:`,
  `type:`, `area:`, `group:`) and of a group (`name:`, `type:`, `id:`). Where these took the whole text as one value
  to contain, `a b` now finds what contains both, `or` and `not` are words of the filter, and a mistake is said at
  the box.

* Saved queries, expressions, rules and filters are fixed where the fix is certain, so that what is saved means the
  same under the rules above. The fixes are made once, by the first node to start after the upgrade, as the
  processing user, while the other nodes wait; if anything couldn't be read or saved, such as an index whose data
  source was down, they are tried again at the next start. An administrator can run them at any time, without
  starting the application, with the new `stroomql` command: `stroomql <config file> --check` lists what is found and
  each fix that would be made, and `--fix` makes them; content imported after the upgrade is fixed this way. Each fix
  is logged with the document, where in it, the old text and the new, so that it can be put back by hand. The fixes
  are:

  * a date term, or an end of a time range, in quotes has its quotes taken off where it reads without them;
  * `a and b or c` is given the brackets that say how it was read, `(a and b) or c`;
  * the multiple of `floorTime()`, `ceilingTime()` or `roundTime()` written as text, as `'PT1H'`, is cast, as
    `toDuration('PT1H')`, and a column named by its text keeps its old name;
  * `x = null()` becomes `x is null`, and `x != null()` becomes `x is not null`, other than in `where`, `having` and
    `filter`, where they were refused;
  * an old term of a number, ID, datetime, duration, boolean or IP address field, whose value reads as that type, is
    typed, where the typed term finds the same rows; on an index, only where the index searches the typed term
    exactly.

  What can't be fixed with certainty is left as it was saved, so it still finds what it found, and is listed, by the
  command and by System Info's `stroomql-checker`, as it is typed, and so can find other rows, once it is edited:
  a term of `!=`, or under a `not`, as a typed one doesn't find the rows that have no value of the field (add
  `is null` to find them too); a text term whose case or wildcards would be read otherwise; an `=` on an analysed
  field of an index, which found words, where a typed `=` compares the whole value (use `has` to find words); a term
  of a day field, which compared a datetime with the midnight of each row's day; and whatever no longer reads.

  **After upgrading, review what the `stroomql-checker` lists**, or run `stroomql <config file> --check`, and change
  the queries and rules it names by hand.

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