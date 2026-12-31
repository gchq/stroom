# StroomQL

StroomQL is the query language of Stroom. A query names a data source, chooses the rows it wants, works out new
values, groups and sorts them, and says which columns to show.

```stroomql
from "Logon events"
where EventTime > now() - 7d
and Outcome =~ 'failure'
group by UserId
having count() > 5
sort by UserId ignoring case
select UserId, count() as Failures
limit 10
```


## Query outline

A query is a list of clauses, usually in this order. Only `from` and `select` are needed.

```
from <DATA_SOURCE> [as <ALIAS>] [sql """<SQL>"""]
[<KIND>] join <DATA_SOURCE> as <ALIAS> on <KEYS> [within <SIZE> before|after <TIME_FIELD>]
[timezone] <ZONE>
[where] <CONDITION>
[eval] <NAME> = <EXPRESSION>
[expand] <NAME> [= <EXPRESSION>] [with index <NAME>]
[window] <TIME_FIELD> by <SIZE> [advance <SIZE>] [offset <SIZE>]
[filter] <CONDITION>
[group by] <FIELD>, ...
[having] <CONDITION>
[sort by] <FIELD> [asc|desc] [nulls first|last] [ignoring case], ...
select <EXPRESSION> [as <COLUMN NAME>], ...
[limit] <MAX_ROWS>
[show] <VISUALISATION>(<NAME> = <VALUE>, ...)
```

A condition is any expression that gives `true` or `false`, made of [comparisons](#conditions) joined by `and`, `or`
and `not`, with brackets to group them.

Clauses, keywords and the names of functions can be written in any case. Names of fields and columns can't. Nor can
[durations and periods](#durations-and-periods): the units of a duration are in lower case, as `1h30m`, and a period
is in upper case, as `P1M`.


## Clauses

### From

The data source to query. A name with spaces in it is in quotes.

```stroomql
from my_source
from "my source"
```

### Sql

The SQL to run against a Data Connection, straight after `from`. In triple quotes the SQL is taken as written. The
columns of the SQL become the fields of the query. `:from` and `:to` take the query's time range, and any other
`:name` takes the query parameter of that name. Values are always bound, never pasted into the SQL.

```stroomql
from "Reporting DB"
sql """
select feed, count(*) as total
from events
where event_time >= :from and event_time < :to
group by feed
"""
select feed, total
```

### Join

Joins another data source to the rows of the query, straight after `from`.

```stroomql
from "Windows events"
left join "HR Users" as hr on UserId = hr.Username
select UserId, hr.Department
```

| Join | Gives |
| --- | --- |
| `join`, `inner join` | A row for each match. Rows with no match are dropped. |
| `left join`, `left outer join` | A row for each match, and rows with no match with blank joined fields |
| `semi join`, `left semi join` | Each row with at least one match, once, with no joined fields |
| `anti join`, `left anti join` | Each row with no match, with no joined fields |
| `right join`, `right outer join` | A row for each match, and the joined rows with no match once |
| `full join`, `full outer join` | A row for each match, and the rows of either source with no match once |

- The joined fields are named `<alias>.<field>`.
- The joined source can be a bracketed query, which needs an alias.
- A right or full join must be the last join line, and can't have a time window.
- Keys match as rows are [grouped](#grouping-and-joining).
- An event-to-event join can have a time window, as in `on logon.UserId = export.UserId within 10m after
  logon.EventTime`. A query with a time window can have only one join line. The size is a duration or a period that
  is more than zero, and one of `before` and `after` is always written. A period steps by the calendar in the
  [context zone](#time-zones), as in `within P1M`, and a field of dates takes a period, as in `within P1D`.
- Both ends of the time window are included: a joined row at the very time of the first, and one exactly the size
  from it, both match.
- Joins can't be used in streaming or table builder analytic rules.

### Where

Chooses the events or rows of the data source. The data source works out as much of it as it can.

```stroomql
where Feed = 'MY-FEED'
and (UserId = 'bob' or UserId = 'alice')
and EventTime >= startOfDay() - 1w
```

A condition finds exactly the rows for which it is true, in every data source. See [Conditions](#conditions) and
[Data sources](#data-sources).

`exists` and `in` with a bracketed query keep the rows that have, or don't have, a match in another data source, as
in SQL. They run as a `semi join` or an `anti join`.

```stroomql
from People as p
where exists (from Teams as t where t.team = p.team and t.on_call = true)
```

```stroomql
from People
where team not in (from Teams select team)
```

The bracketed query names the first source's fields by its alias, can only compare them with `=`, and can only have
`from`, `sql`, `where` and `select`. These forms can only be used at the top level of `where`, joined to the rest by
`and`. A null key never matches, so `not in` keeps a row whose field is null. This differs from SQL.

### Eval

Works out a value and gives it a name, which later clauses can use. A name can be used again.

```stroomql
eval name_prefix = substring(name, 3, 5)
eval Expires = EventTime + P1M
eval Elapsed = LogoffTime - LogonTime
eval my_count = count()
```

### Expand

Makes a row for each value of a list.

```stroomql
from "Logon events"
expand Groups
group by Groups
select Groups, count() as Logons
```

- After `expand`, `Groups` is the one value of each row. Clauses before it still see the whole list.
- A list can be an expression: `expand Team = parseJson(Doc)['groups']`.
- `expand Groups with index i` names the position of each value, from 0.
- An empty or null list gives one row with null, so no event is left out of the counts. A value that isn't a list
  gives one row of itself.
- An event gives at most 1,000 rows by default, counting each copy that a window makes, and the search warns where
  one had more.

### Window

Puts rows into windows of time, and groups them by the window they are in.

```stroomql
from Events
window EventTime by P1D
group by UserId
select windowStart() as Day, UserId, count() as Events
```

- `windowStart()` and `windowEnd()` give the times of a row's window. A window includes its start and not its end.
- A size is a [duration or a period](#durations-and-periods), and windows are counted as [`floor()`](#rounding)
  counts. A period follows the calendar in the [context zone](#time-zones): `by P1D` is the local day, which is 23 or
  25 hours long when the clocks change, `by P1W` is a week from Monday, and `by P1M` a month from the 1st. A duration
  is exact time: `by 1d` is always 24 hours, from midnight in UTC, and `by 1w` is 168 hours, from Monday in UTC.
- `advance` makes windows that overlap: `window EventTime by 1h advance 10m` starts a window of an hour every 10
  minutes, and each row is counted in every window that covers it. An advance is of the same kind as its size, as in
  `by P1W advance P1D`. `by P1D advance 1h` is refused: write `by 24h advance 1h`. For now, the size must be a whole
  number of advances, and a row can be in at most 100 windows. A window then ends where a later window starts, the
  one that is the size divided by the advance further on, so `windowEnd()` is a multiple of the advance too, every
  row is in the same number of windows, and no moment is in none.
- `offset` moves where windows start. Beside a duration size it is a duration: `by 1h offset 15m` starts each window
  at a quarter past the hour. Beside a period size it is a period, or a time on the clock of less than 24 hours:
  `by P1D offset 6h` runs each day from 06:00 to 06:00 on the local clock, `by P1M offset P14D` runs each month from
  the 15th, and `by P1Y offset P3M` each year from 1 April.
- An offset can't be negative, and is less than its size. To start earlier, give the time after the last start:
  `offset 18h` beside `P1D`, and not `offset -6h`. A window that an offset can't make, such as a week from Sunday at
  06:00, is made by grouping by `floor()` with an origin.
- `lag(count(), 1)` is the value of the window one size before for the same group, and `lead(count(), 1)` the one
  after. A third value, as in `lag(count(), 1, 0)`, is given when the other window has no value.
- Rows with no time in the window's field are left out.

A rule judges a window only when it has all of its events. A scheduled rule judges each window once, in the run whose
time range holds the end of the window. Give each run a time range that follows on from the last, such as
`startOfDay() - P1D` to `startOfDay()` for a rule run once a day.

### Filter

Chooses rows after `eval`, for fields that the data source can't search, or for values worked out by `eval`. It
compares values as `where` does.

```stroomql
filter obscure_field = 'some value'
```

### Group by

Groups rows by one or more columns. Several `group by` clauses make nested groups.

```stroomql
group by feed, name
```

### Having

Chooses rows after grouping. A condition can test a column by name, or an expression.

```stroomql
having count() > 3 and max(Bytes) < 1000
having count() > lag(count(), 1) * 2
having max(Elapsed) > 1h
```

A word on the right is a name: the column of that name, or else the field. Text is written in quotes. A row is
kept only if the condition is true, so a row with nothing to compare with
is left out. To keep the first window, give `lag` a value to use, as in `lag(count(), 1, 0)`.

### Sort by

Sorts by one or more columns. See [Sorting](#sorting).

```stroomql
sort by feed, name desc
sort by size desc nulls first
sort by name ignoring case
```

### Select

The columns to show. A name with spaces in it is given in quotes after `as`.

```stroomql
select feed, name as 'My name', count() as Count
```

### Limit

The most rows to give.

```stroomql
limit 10
```

### Show

Shows the selected data with a Stroom visualisation.

```stroomql
show LineChart(x = EventTime, y = count)
show Doughnut(names = Feed, values = count)
```

### Comments

`//` comments to the end of the line. `/*` and `*/` comment out what is between them, over several lines.

```stroomql
from "index_view" // the view to search
/*
where StreamId = 1210
*/
select StreamId
```


## Values and types

How a value is written decides its type. A value in quotes is always text, and a bare word is always a name or a
keyword. Constant text is read as another type in one place only: where it is compared with a field of
[dates, datetimes](#dates-and-datetimes), [durations or periods](#durations-and-periods).

| Kind | Type | Written | Holds |
| --- | --- | --- | --- |
| Text | `string` | `'text'`, `"text"`, `"""text"""` | Characters |
| Boolean | `boolean` | `true`, `false` | True or false |
| Number | `long` | `5`, `0x1F`, `1_000` | A whole number, 64 bits |
| | `double` | `5.5`, `.5`, `1e3`, `1.5E-3` | A binary fraction, about 15 digits |
| | `decimal` | `toDecimal('0.10')` | An exact decimal of up to 38 digits |
| Date | `date` | `date('2024-07-01')` | A day of the calendar, years 1 to 9999 |
| | `datetime` | `datetime('2024-07-01T09:30:00Z')` | An instant, to the nanosecond, years 1 to 9999 |
| Duration | `duration` | `90m`, `1h30m`, `1d`, `250us` | An exact length of time, to the nanosecond. A day is 24 hours. |
| Period | `period` | `P1D`, `P2W`, `P3M`, `P1Y2M` | Calendar years, months, weeks and days |
| IP address | `ip` | `toIp('10.0.0.1')` | An IPv4 or IPv6 address |
| List | `list` | `['a', 'b']` | Values of one type, in order |
| JSON | `json` | `parseJson('{"a": 1}')` | Parsed JSON |
| XML | `xml` | | XML |
| Null | `null` | `null` | No value. Blank text is a value, and is not null. |

`typeOf(x)` gives the name of a value's type. A field's type is what its data source declares. A field with no
declared type is text, or `any` where the source gives values of different types, which has to be cast to be
compared.

### Text

Single and double quotes mean the same, and each can hold the other. The escapes are `\\`, `\'`, `\"`, `\n`, `\r`,
`\t` and `\u0041`. Any other is refused, so `'C:\Users'` is refused: write `'C:\\Users'`, or use triple quotes, which
hold text exactly as written, new lines and backslashes included.

```stroomql
eval Path = """C:\Users"""
```

### Names

A field or column is named by a bare word: `UserId`. A name with a space or a symbol other than a dot in it, or one
that is also a keyword, is written in `${…}`:

```stroomql
select ${Event Time}, ${annotation:Status}, ${from}
```

A name that looks like a period or an ISO 8601 duration, such as `P1D` or `PT1H`, is written so too: `${P1D}`. That
is so whatever its case: a bare `p1d` or `pt1h` is refused, and a field of that name is written `${p1d}`.

Quotes make a name only after `from`, `join`, `as` and `dictionary`. Anywhere else they make text, so
`where 'UserId' = 'bob'` compares two pieces of text and is refused, and `UserId = bob` compares the field `UserId`
with the field `bob`.

Names are case-sensitive. An unknown name that differs only by case is refused with the right one suggested.

The keywords are `true`, `false`, `null`, `and`, `or`, `not`, `between`, `is`, `distinct`, `from`, `like`, `in`,
`matches`, `regex`, `contains`, `starts`, `ends`, `with`, `startswith`, `endswith` and `has`, and the words of the
clauses: `join`, `on`, `where`, `eval`, `expand`, `filter`, `window`, `group`, `by`, `having`, `sort`, `limit`,
`select`, `show` and `as`.

### Numbers

- A whole number is a long, and one with a point or an exponent is a double. There is no literal for a decimal: use
  `toDecimal('0.10')`.
- A whole number too large for a long is refused, so write it with a point, as in `12345678901234567890.0`.
- `07`, `5.`, `1,000`, `5L` and `5f` are refused.
- Arithmetic of longs gives a long, exactly. Going out of range is an error, not a rounded double.
- `5 / 2` is the double `2.5`. `div(5, 2)` is whole division: `2`.
- A decimal with a decimal or a long gives a decimal. A double with any number gives a double.
- Dividing by zero is an error. Arithmetic never gives NaN or infinity.

### Dates and datetimes

A date is a day of the calendar, and a datetime is an instant. Neither has a literal. Each is made by the function of
its type's name, from constant text in ISO 8601, which is checked when the query is checked.

```stroomql
eval Day = date('2024-07-01')
eval Start = datetime('2024-07-01T09:30:00Z')
eval InParis = datetime('2024-07-01T09:30', 'Europe/Paris')
```

Constant text that is compared with a field of dates or datetimes is read as the field's type, so it needs no
function:

```stroomql
where EventTime >= '2024-07-01T09:30:00Z'
and EventTime < '2024-07-02'
```

- A date is `YYYY-MM-DD`. A datetime is a date, then `T` or one space, then `hh:mm`, or `hh:mm:ss` with a fraction of
  1 to 9 digits if it is wanted, then an offset: `Z`, `+01:00`, `+0100` or `+01`. A zone in brackets can follow, as in
  `2024-07-01T09:30+02:00[Europe/Paris]`.
- With no offset, a datetime is a time on the clock in the [context zone](#time-zones), or in the zone that is given
  after it. A zone is refused after text that has an offset or a zone of its own, and after a date.
- Text with only a date is never a datetime: `datetime('2024-07-01')` is refused, and the message suggests
  `startOfDay(date('2024-07-01'))`. Compared with a field of datetimes, it is the start of that day.
- A day that doesn't exist, such as `2024-02-30`, and an hour of 24 are refused. A second of 60 is read as the start
  of the next minute.
- A bare `2024-07-01` or `2024-7-1` is refused, and the message suggests `date('2024-07-01')`. With spaces,
  `2024 - 7 - 1` is arithmetic.
- `date(2024, 7, 1)` makes a date from a year, a month and a day.
- Text is read by a field's type only where it is compared with the field, or a named column, itself. Compared with
  anything else it is refused, with what to write: `date(EventTime) = '2024-07-01'` needs `date('2024-07-01')`. A
  query parameter there is written inside the function, as `date('${day}')`.
- `date()` and `datetime()` take constant text only. The text of a field is read by `parseDate()` and
  `parseDatetime()`, as [below](#reading-text). Two fields of text are compared as text, whatever they hold.

### Durations and periods

A duration is an exact length of time, and a period is an amount of calendar time. They are written differently, so
one is never taken for the other: a short literal, such as `90m` or `1d`, is exact time, and a literal that starts
with `P` is a step of the calendar.

| | Written | Units | A day |
| --- | --- | --- | --- |
| Duration | `90m`, `1h30m`, `1d`, `2w`, `250us` | `w`, `d`, `h`, `m` (minutes), `s`, `ms`, `us`, `ns`, in lower case | `1d` is always 24 hours, and `1w` 168 hours |
| Period | `P1D`, `P2W`, `P3M`, `P1Y2M3D` | `Y`, `M` (months), `W`, `D`, in upper case after a `P` | `P1D` is the same time on the next day, which is 23 or 25 hours away when the clocks change |

- A duration is whole numbers and units with no space between them, the largest unit first and each unit once:
  `1h30m`, `1d2h`. `1.5h` and `30m1h` are refused: write `1h30m`.
- There is no duration of months or years. `1M` and `1y` are refused, and the message suggests `P1M` and `P1Y`. A unit
  in upper case, as `1H`, is refused with `1h` suggested.
- A period is ISO 8601's form for dates, and weeks can be written with days: `P1W2D`. A year is 12 months and a week
  is 7 days, so `P1Y = P12M` and `P2W = P14D` are true. Months and days never convert, so `P1M` is not `P30D`.
- A duration and a period are never mixed. `P1DT2H` is refused: add each in turn, as `EventTime + P1D + 2h`. A bare
  `PT1H` is refused, with `1h` suggested.
- Either can be negative: `-1h30m`, `-P1M`. A period has no sign inside it, so write `P1M - P3D`.
- A number of a unit is made by multiplying: `Count * 1h`, `Count * P1D`. `duration(hours[, minutes[, seconds[,
  nanoseconds]]])` and `period(years, months, days)` make them from numbers too.
- A number is never a duration: `Elapsed > 1000` is refused. Write `Elapsed > 1s`, or `Elapsed / 1ms > 1000`.
- Constant text that is compared with a field of durations or periods is read as the field's type:
  `Elapsed > '1h30m'`, `Elapsed > 'PT1H30M'`.

### Booleans and null

`true`, `false` and `null` are values. `true()`, `false()` and `null()` are still functions that give them.

### Lists

A list holds values of one type, in order.

```stroomql
eval Admins = ['root', 'admin']
eval FirstGroup = Groups[0]
eval LastGroup = Groups[-1]
filter 'admin' in Groups
```

- Lists count from 0. `[-1]` is the last value. A position past either end gives null.
- `length(Groups)` counts the values, and `hasValue(Groups, 'admin')` looks for one.
- `+` joins two lists of one type.
- A field of an index or of Elasticsearch gives a list where its settings say that it has many values. A field that
  isn't set as having many gives its first value, and the search warns that it has more.
- [`expand`](#expand) gives a row for each value.

### JSON

`parseJson(text)` reads JSON. `doc['user']['name']` picks from it and gives JSON, which is cast to be used, or null
if it isn't there. `jsonValue(doc, '$.user.name')` does the same with a path.

```stroomql
eval UserName = toString(parseJson(Doc)['user']['name'])
```

### IP addresses

There is no literal for an IP address: cast text with `toIp('10.0.0.1')`. Two addresses are equal however they are
written, so `::ffff:10.0.0.1` is `10.0.0.1`. IPv4 addresses sort before IPv6 ones.


## Casts

A value is cast to another type by a function. Functions and operators never read text as another type by
themselves. The one exception is constant text that is compared with a field of
[dates, datetimes](#dates-and-datetimes), [durations or periods](#durations-and-periods).

| Cast | Gives |
| --- | --- |
| `toString(x)` | Text, as the value is shown |
| `toBoolean(x)` | `true`, `false`, `1` or `0` in any case for text, and `0` is false for a number |
| `toLong(x)`, `toDouble(x)`, `toDecimal(x)` | A number |
| `toIp(x)` | An IP address |
| `toList(x)` | A list |

- **A cast that can't be done is null.** `toLong(x)` of a field whose text isn't a number is null. A constant that
  can't be cast, such as `toLong('abc')`, is refused.
- Casting a number to a long drops its fraction, and casting text doesn't: `toLong(5.7)` is 5, but `toLong('5.7')`
  is null. Use `toLong(toDouble(x))` to drop the fraction of text.
- Text is trimmed first, and blank text is null.
- **No cast takes or gives a date, a datetime, a duration or a period.** Each is made, read, written and turned into
  a number by a function or an operator that says what is meant, and a cast of one is refused with what to write:

| Want | Write |
| --- | --- |
| A value from constant text | `date('2024-07-01')`, `datetime('2024-07-01T09:30:00Z')`, or a literal: `1h30m`, `P1M` |
| A value from the text of a field | `parseDate(x)`, `parseDatetime(x)`, `parseDuration(x)`, `parsePeriod(x)` |
| Text from a value | `formatDate(x)`, `formatDatetime(x)`, `formatDuration(x)`, `formatPeriod(x)` |
| The day of a datetime | `date(EventTime)` |
| A datetime from a date | `startOfDay(Day)`, or `atTime(Day, 9h)` for 09:00 on that day |
| A datetime from milliseconds since 1970 | `fromEpoch(Millis * 1ms)` |
| Milliseconds since 1970 from a datetime | `sinceEpoch(EventTime) / 1ms` |
| Whole seconds since 1970 from a datetime | `floor(sinceEpoch(EventTime) / 1s)` |
| A duration from a number of seconds | `Seconds * 1s` |
| A number of hours from a duration | `Elapsed / 1h` |
| A number of days between two dates | `daysBetween(Start, End)` |

`sinceEpoch(x)` gives the time since the start of 1970 in UTC as a duration, and `fromEpoch(d)` the datetime that long
after it. Any unit can be used with them.

### Reading text

| Type | Text that is read |
| --- | --- |
| Long | `+5`, `005`, `5.0` and `1e3`, whose value is whole. `5.7` is null. |
| Double | `5.7`, `.5`, `1.5E-3` |
| Boolean | `true` or `false` in any case, or `1` or `0` |
| Date | `2024-07-01` only. Text with a time is not a date. |
| Datetime | ISO 8601, as it is written [above](#dates-and-datetimes). Text with only a date is not a datetime. |
| Duration | The short form, `1h30m`, or the ISO 8601 form for times, `PT1H30M`, where only the seconds can have a fraction: `PT0.5S`. A sign can come first: `-1d1h`, `-PT1H`. `1.5h`, `1d 2h` and `P1D` are not read. |
| Period | ISO 8601: `P1Y2M3D`. A sign can come first, as `-P1M`, or be on its parts, as `P1M-3D`. |
| IP address | IPv4 or IPv6 |

A plain number is not a datetime or a duration, as it has no unit.

The text of a field is read as a date or a time by a function that says so:

| Function | Reads |
| --- | --- |
| `parseDatetime(text[, pattern[, reference][, zone]])` | A datetime, in ISO 8601 or in a [pattern](#patterns) |
| `parseDate(text[, pattern[, reference]])` | A date, in ISO 8601 or in a pattern. Text with a time is an error. |
| `parseDuration(text)` | A duration |
| `parsePeriod(text)` | A period |

- Text that can't be read is an error for the row, with the reason, and not null. A constant that can't be read is
  refused when the query is compiled. Blank text and null give null.
- Spaces before and after the text are ignored.
- Text with no offset is a time on the clock. Text written in the query, or read by `parseDatetime()`, is in the
  [context zone](#time-zones), or the zone given to the function, as in `parseDatetime(x, 'iso', 'Europe/London')`.
  A zone is refused beside text or a pattern that has an offset or a zone of its own.
- The stored values of a field of datetimes are never read in the context zone. Where they have no offset they are in
  the zone that their source declares, or else UTC, so that a value never depends on who reads it.
- To take the day from text of a date and time, write `date(parseDatetime(x))`.

`parseJson(text)` reads JSON, and gives an error for text that it can't read.


## Operators

In order of precedence, from first to last:

| Operators | |
| --- | --- |
| `-` `+` before a value | Signs |
| `^` | Power |
| `*` `/` `%` | Multiply, divide, remainder |
| `+` `-` | Add, subtract |
| `=` `<` `like` `in` `has` … | [Conditions](#conditions) |
| `not` | |
| `and` | |
| `or` | |

So `-2 ^ 2` is 4, and `not a = b` is `not (a = b)`. A comparison of a comparison, as `a < b < c`, is refused:
write `a < b and b < c`.

A condition with `and` and `or` and no brackets between them, such as `a and b or c`, is read as `(a and b) or c`.
It runs, and the checker warns of it. Write the brackets to say what is meant:

```stroomql
where (Feed = 'A' and UserId = 'bob') or Feed = 'B'
```

**Types don't mix.** In arithmetic a long widens to a decimal and either widens to a double. In a comparison, and
nowhere else, a date stands for the start of its day beside a datetime. Anything else needs a function that says what
is meant, or is refused: `'a' + 5`, `1h + 5`, `P1D + 2h`, `Day + 2h`, `EventTime > 1719792000000`, `Size > '5'` and
`1 = true` are all refused. `1d + 2h` is two durations, and gives `1d2h`.

- `+` joins text only to text. Text joined to a null is null. `concat()` joins values of any type and leaves nulls
  out.
- The text functions, such as `upperCase()` and `substring()`, take a value of any type and use it as it is shown.
- A date, a datetime, a duration or a period is never used as text, by `+`, `concat()`, `toString()` or a text
  function, as its text depends on a pattern and a time zone. Write it with
  [`formatDate()`, `formatDatetime()`, `formatDuration()` or `formatPeriod()`](#text-of-dates-and-durations) first.
- The branches of `if()` and `case()`, the values of a list, and what is given to `max(a, b)`, `min(a, b)` and
  `coalesce()` are of one type, with the widening of arithmetic. `if(x, 1, 'none')` is refused. A date and a datetime
  are not of one type here: write `startOfDay(Day)`.
- The smallest and largest of dates, datetimes or durations within a row are `least(a, b, …)` and
  `greatest(a, b, …)`.
- A condition is a boolean. `if(Count, …)` is refused: write `if(Count != 0, …)`.


## Conditions

| Condition | True when | Case |
| --- | --- | --- |
| `a = b`, `a == b` | They are the same | Matters |
| `a != b` | They aren't the same | Matters |
| `a =~ b`, `a !~ b` | Text is the same, or not, ignoring case | Ignored |
| `a < b`, `a <= b`, `a > b`, `a >= b` | In order | Matters |
| `a between b and c` | `b <= a` and `a <= c`, both ends included | Matters |
| `a in (b, c)`, `a in~ (b, c)` | `a` is one of them | Matters, ignored with `~` |
| `a in Groups` | `a` is one of the values of the list `Groups` | Matters |
| `a in dictionary 'Name'` | `a` equals a line of the dictionary | Matters |
| `a like 'ab%'`, `a like~ 'ab%'` | The whole text matches the pattern: `%` is any characters and `_` is one | Matters, ignored with `~` |
| `a matches regex '^ab'`, `a matches regex~ '^ab'` | A match of the regular expression anywhere, unless it has `^` or `$` | Matters, ignored with `~` |
| `a contains b`, `a contains_cs b` | `a` has `b` in it | Ignored, matters with `_cs` |
| `a starts with b`, `a starts with_cs b` | `a` starts with `b` | Ignored, matters with `_cs` |
| `a ends with b`, `a ends with_cs b` | `a` ends with `b` | Ignored, matters with `_cs` |
| `a has 'words'`, `a has_cs 'words'` | `a` has all of the words, as [below](#has-finds-words) | Ignored, matters with `_cs` |
| `a is null`, `a is not null` | `a` has no value, or has one | |
| `a is distinct from b`, `a is not distinct from b` | As `!=` and `=`, but two nulls are the same and never null | Matters |

- `not` before `in`, `between`, `like`, `matches regex`, `contains`, `starts with`, `ends with` and `has` gives its
  opposite: `Name not like 'a%'`, `Feed not in ('A', 'B')`, `x not between 1 and 10`.
- In `like`, a backslash makes `%` or `_` an ordinary character: `"""50\%"""` or `'50\\%'`.
- To order text ignoring case, compare `lowerCase()` of it.
- `_cs` is written with no space before it.
- Kusto's spellings mean the same: `==`, `startswith`, `endswith`, their `_cs` forms, and `!` before `contains`,
  `startswith`, `endswith`, `has` and `in`, as in `!contains_cs` and `!in~`.
- Either side of a comparison can be an expression: `where toLong(Size) > Limit`.
- In a query, text in the values of `in` can't yet be empty or have a comma or a space in it, and text in a value of
  `between` can't yet have a comma.

### Comparing values

**Equality is exact.** There are no wildcards and no tolerance, and case matters. There are other conditions for
those.

**Values are compared only with values of their own kind.** Comparing text with a number, or a datetime with a
duration, is refused when the query is compiled, with what to write. Where a type isn't known until the query runs,
it is an error for the row.

| Kind | `=` | `<` |
| --- | --- | --- |
| Number | The same exact value, whatever their types: `5 = 5.0` is true, `0.1 + 0.2 = 0.3` is false | By value |
| Text | The same characters | By character code, so `'10' < '9'` and `'Z' < 'a'` |
| Date and datetime | The same day, or the same instant whatever its offset | By time |
| Duration | The same length | By length |
| Period | The same months and the same days, so `P1Y = P12M` | Refused: compare `daysBetween(Start, End)` |
| Boolean | The same | Refused |
| IP address | The same address | IPv4 before IPv6, then by number |
| List | The same values in the same order | Refused |
| JSON, XML | Refused: cast it | Refused |

- A date compared with a datetime is the start of its day in the [context zone](#time-zones), in `in` and `between`
  too. So `date(EventTime) = date('2024-07-01')` finds the whole day, while `EventTime = date('2024-07-01')` finds
  only its first instant, and `EventTime <= date('2024-07-31')` leaves out nearly all of the 31st. The checker notes
  both, and the same of text with only a date, as in `EventTime <= '2024-07-31'`.
- Constant text compared with a field of dates, datetimes, durations or periods is read as the field's type, and is
  refused if it doesn't read: `EventTime > '2024-07-01T00:00:00Z'`, `Elapsed > '1h30m'`. Text compared with a text
  field is compared as text, whatever it holds.
- A decimal that isn't a whole number is compared with a decimal: `toDecimal('0.1')`.
- Compare text with a number by casting it: `toLong(Port) = 80`.
- A period is never compared with a duration, as it has no fixed length: `P1D = 1d` is refused. `24h = 1d` is true,
  as both are durations.
- Periods have no order, as `P1M` against `P30D` has no answer. Compare a number of days:
  `daysBetween(Start, End) > 30`.

### Nulls

A comparison with null is null, as in SQL, and `where`, `filter` and `having` keep a row only if their condition is
true.

| | Result |
| --- | --- |
| Any comparison or arithmetic with null, including `x = y` when both are null, and `x != 5` | Null |
| A comparison with a written null, as `x = null` or `x in (1, null)` | Refused: use `x is null` |
| `x is null`, `x is not null` | True or false |
| `a is distinct from b` | True or false, with two nulls the same |
| `null and false`, `null or true` | `false`, `true` |
| Any other `and`, `or` or `not` with null | Null |
| `if(null, a, b)` | `b` |
| `concat('a', null)` | `a` |

So `UserId != 'bob'` leaves out rows with no `UserId`. To keep them, write:

```stroomql
where UserId is distinct from 'bob'
```

A field that a row doesn't have is null. A function given a null gives null, other than `concat()`, `coalesce()`,
`if()`, `case()`, `max(a, b)` and `min(a, b)`, which leave nulls out, and the tests of type, such as `isNull()`.
`least()` and `greatest()` give null if any of their values is null.

### Errors

What can be seen to be wrong is refused when the query is compiled: types that don't match, an unknown name, or a
constant that can't be read. A row gives an error value if a result is out of range, it divides by zero, or
`parseDatetime()` and the like are given text that they can't read.

- A condition that is an error keeps no row, under `not` too. The search reports how many there were.
- `and` and `or` work out every part, so an error in any part is the result. Guard with `if()`:
  `if(isNumber(x), toLong(x) > 5, false())`.
- Totals such as `sum()` leave out rows whose value is an error, and the search reports them.
- `isError()`, `isNull()`, `isValue()` and `typeOf()` test a value without passing an error on.

### Data sources

A source works out what it can of a `where`. What it can't work out exactly it narrows, and Stroom checks the rows it
finds. So a condition gives the same rows whatever the source.

- `=` on a field whose words an index splits with an analyser compares the whole value, so
  `where Description = 'fox'` finds only a description that is `fox`. Use `has` to find words, and `contains` to
  find part of the text.
- `=` on a keyword field, and on the feed, type and other names of Stroom's own stores, is exact, with case and no
  wildcards.
- A condition that Stroom has to check needs the field's value. If it can't be fetched, as for an indexed field that
  isn't stored and has no extraction pipeline, the query is refused, and the message suggests `has` in place of `=`.
- A condition that isn't a field compared with a value, such as `lowerCase(UserId) = 'bob'`, is worked out by Stroom
  for each row that the rest of the conditions find.

### Has finds words

`has` finds all of the words of its text, in any order and any case. A word is a run of letters and digits, so
`'login' has 'log'` is false. Words in double quotes are a phrase, which must be there in that order.

```stroomql
where Description has 'quick fox'
and Description has '"failed login"'
```

- `has_cs` matches case.
- `has` works on any text. On a field that an index or Elasticsearch splits with an analyser, it is the source's own
  search, with the analyser's words and case, and a word that the analyser leaves out, such as `the`, is left out.
- Options of Elasticsearch's search follow the text in `has()`, as names and values: `fuzziness`,
  `fuzzyPrefixLength`, `fuzzyMaxExpansions` and `phraseSlop`.

  ```stroomql
  where has(Description, 'quick fox', 'fuzziness', 'AUTO')
  ```

- As Stroom can't split words as Elasticsearch or Solr does, `has` of such a field can't be in an `or` or a `not`
  with a part that the source can't search itself.
- A field of vectors is searched with `similar()`: `where similar(Embedding, 'failed login')`. It finds the field's
  number of nearest matches. A field of vectors isn't compared with a value, so `Embedding = 'failed login'` and
  `Embedding != 'failed login'` are refused.
- `not similar()` removes the rows similar to the text. It needs a similarity threshold on the field, and another
  condition, such as a feed or a time range, that narrows the rows, as the similarity of each row is worked out:

  ```stroomql
  where Feed = 'APP_LOGS'
  and not similar(Embedding, 'health check')
  ```

- `similar(Embedding, '*')` finds the rows that have a vector, and `not similar(Embedding, '*')` those that haven't.
- The nearest matches are found among the rows that the rest of the `where` finds in the index. Where a condition
  beside `similar()` is one that Stroom checks afterwards, the nearest matches are found before it, so fewer than the
  field's number may be shown, and the search warns of this.


## Dates, durations and periods

| Type | What it is | Examples |
| --- | --- | --- |
| Date | A day of the calendar, with no time and no time zone | `date('2024-07-03')`, `today()`, `date(EventTime)` |
| Datetime | An instant, with no time zone of its own | `datetime('2024-07-03T09:00:00Z')`, `now()` |
| Duration | An exact length of time. A day is always 24 hours. | `90m`, `24h`, `1d`, `1h30m` |
| Period | An amount of calendar time: years, months, weeks and days | `P1D`, `P2W`, `P3M`, `P1Y` |

Datetimes and durations are held to the nanosecond. Dates and datetimes are from the year 1 to 9999, and a duration
can be far longer than the difference of any two. A result that is out of range is an error for the row.

A date becomes a datetime only by a function that says which instant is meant: `startOfDay(Day)`, or
`atTime(Day, 9h)` for 09:00 on the clock that day. A datetime becomes a date by `date(EventTime)`, which is its day
in the [context zone](#time-zones).

### The time now

| Function | Gives |
| --- | --- |
| `now()` | The datetime now |
| `today([zone])` | The date now |
| `startOfHour([x][, zone])`, `startOfDay([x][, zone])` | The datetime at the start of the hour or the day on the local clock |
| `startOfWeek([x][, zone])`, `startOfMonth([x][, zone])`, `startOfQuarter([x][, zone])`, `startOfYear([x][, zone])` | The start of the week, month, quarter or year. A week starts on a Monday, and quarters in January. |

```stroomql
where EventTime >= startOfDay() - 1w
and EventTime < startOfDay()
```

- With no value, each `startOf…()` is of `now()`. With one, it is of that value: `startOfMonth(EventTime)`.
- Given a date, `startOfDay()` gives a datetime. `startOfWeek()`, `startOfMonth()`, `startOfQuarter()` and
  `startOfYear()` give a date, and `startOfHour()` refuses one.
- A zone can be given with or without a value: `startOfDay('UTC')`, `startOfDay(EventTime, 'UTC')`.
- There are no functions for the minute and the second: write `floor(now(), 1m)` or `floor(now(), 1s)`.
- There is no `endOf…()`. The end of a unit is the start of the next, which a value is compared with by `<`:
  `EventTime < startOfMonth() + P1M`. The end of today is `startOfDay(today() + P1D)`, and the last day of a date's
  month is `startOfMonth(Day) + P1M - P1D`.
- `now()` is the same instant wherever it is used in one run of a query. A scheduled rule or report uses the time it
  was scheduled for, so that running it again for the same time gives the same result.
- `day()`, `month()`, `year()` and the like take a value and give a [part of it](#calendar-functions). With no value
  they are refused, with the `startOf…()` to use.

### Time zones

A datetime is an instant, and has no time zone. A zone is used wherever a datetime meets a calendar or a clock. That
zone is the **context zone** of the query, unless a function is given another. It is, in order:

1. the zone that the query sets for itself, which makes a shared query mean the same to everyone who runs it,
2. the user's preference, for a query that a user runs,
3. the zone set on the Settings tab of an analytic rule or a report,
4. UTC.

A query sets its own zone with the `timezone` clause:

```
from Events
timezone 'Europe/London'
where EventTime >= startOfDay()
select EventTime, UserId
```

- It is written after `from` and the join lines, and before `where`.
- Its value is one zone, as constant text in one of the [forms below](#time-zones), spelled exactly, or a parameter,
  as in `timezone param('tz')`. A field, a function, and text that is worked out, are refused.
- A parameter is read when the search starts. One with no value leaves the clause out, so the context zone is the
  next in the list above, and the search reports it.
- It is written at most once, and only in the outermost query: it holds for the whole query, its joins and its
  bracketed queries included.

A rule or a report never takes a user's preference, as it runs with no user. For now, its cron schedule is read in
its zone too. The context zone is the same for every row of a run, and is never the zone of the server.

The context zone is used for:

- dates and datetimes written with no offset, in the query, in text given to `parseDatetime()`, in a query
  parameter and in a time range,
- adding and subtracting periods,
- rounding by a period, `startOf…()` and `today()`,
- the day and the parts of a datetime, such as `date()`, `hour()` and `timeOfDay()`,
- comparing a date with a datetime,
- showing a datetime, which is written with its offset.

Every function that depends on a zone takes one as its last value, which can be a field:
`date(EventTime, 'America/New_York')`. An operator has no place for a zone, so `EventTime + P1D` uses the context
zone: for another, write `addPeriod(EventTime, P1D, 'Europe/Paris')`. A zone is refused where it could never be used,
as with a date, or beside text that has its own offset.

A zone is written in one of three ways:

| Zone | Written |
| --- | --- |
| UTC | `'UTC'` |
| A fixed offset | `'+01:00'`, `'-05:30'` |
| A place | `'Europe/London'`, `'America/Argentina/Buenos_Aires'`, spelled exactly |

Any other name is refused, with what to write. `'GMT'`, `'Z'` and `'Etc/UTC'` are `'UTC'`, and `'+0100'` and
`'GMT+1'` are `'+01:00'`. Short names such as `'BST'`, `'CET'` and `'EST'` aren't accepted, as they don't say which
place's clock changes they follow: name a place or an offset. A blank zone written in the query is refused, and a
null or blank zone from a field gives null. A zone that is part of data, as in
`2024-07-01T09:30+02:00[Europe/Paris]`, is read more widely, as data can't be corrected.

Where the clocks change, a time on the clock can happen twice or not at all. A time that happens twice is the
earlier of the two, and a time that the clocks skip moves forward by the length of the gap, so in `Europe/London`
`2024-03-31T01:30` is 02:30 BST. Such a time written in a query runs, and the checker notes it.

### Arithmetic of time

| Expression | Gives |
| --- | --- |
| datetime `+` or `-` duration | Datetime, exactly that much later or earlier |
| datetime `+` or `-` period | Datetime, by the calendar in the context zone |
| date `+` or `-` period | Date |
| datetime `-` datetime | Duration |
| date `-` date | Period of days: `date('2024-03-10') - date('2024-03-01')` is `P9D` |
| duration `+` or `-` duration, period `+` or `-` period | The same type |
| duration `*` number, duration `/` number | Duration, rounded to the nanosecond |
| period `*` whole number | Period |
| duration `/` duration | Double, e.g. `Elapsed / 1h` is hours |
| duration `%` duration | Duration, with the sign of the first: `100m % 1h` is `40m` |
| `abs(duration)` | Duration |

`+` takes its values in either order, so `1h + EventTime` is `EventTime + 1h`.

These are refused:

| Refused | Write |
| --- | --- |
| A datetime and a number, as `EventTime + 1000` or `EventTime / 1000` | `EventTime + 1s`, `sinceEpoch(EventTime) / 1s` |
| A duration and a number, as `1h + 1000` | `1h + 1s` |
| A duration and a period, as `P1D + 2h` | `EventTime + P1D + 2h`, each added to a datetime in turn |
| A date and a duration, as `Day + 9h` | `Day + P1D` for the next day, `atTime(Day, 9h)` for 09:00 that day, or `startOfDay(Day) + 9h` for 9 hours after it starts |
| A datetime and a date, as `EventTime - Day` | `EventTime - startOfDay(Day)`, a duration, or `date(EventTime) - Day`, a period of days |
| A duration or a period minus a datetime, as `1h - EventTime` | `EventTime - 1h` |
| A period divided, or `abs()` of one, as `P1M / 2` | A period has no fixed length. Use `abs(daysBetween(a, b))` for a number of days. |
| A difference of dates compared with a number, as `End - Start > 30` | `daysBetween(Start, End) > 30` |
| `toLong(EventTime)`, `toLong(Elapsed)` | `sinceEpoch(EventTime) / 1ms`, `Elapsed / 1ms` |
| `'Took ' + Elapsed`, `concat('At ', EventTime)`, `toString(EventTime)` | `'Took ' + formatDuration(Elapsed)`, `formatDatetime(EventTime)` |

A period follows the calendar in the context zone, and a duration doesn't. In a query whose context zone is
`Europe/London`, where the clocks go forward on 31 March 2024:

| Expression | Result |
| --- | --- |
| `datetime('2024-03-30T09:00') + P1D` | 09:00 in London on 31 March |
| `datetime('2024-03-30T09:00') + 1d` | 10:00 in London on 31 March |

Adding months to a day that the month doesn't have gives its last day: `date('2024-01-31') + P1M` is 29 February
2024. So adding a month twice is not always the same as adding two months.

Dividing a duration by zero is an error for the row, and is refused where it is written in the query.

### Rounding

`floor()`, `ceiling()` and `round()` move a date, a datetime or a duration onto a multiple of a size. The size is a
duration or a period, and is more than zero.

| Expression | Rounds down to |
| --- | --- |
| `floor(EventTime, 15m)` | A quarter of an hour |
| `floor(EventTime, 1d)` | 24 hours from midnight in UTC |
| `floor(EventTime, P1D)` | The start of the day in the context zone |
| `floor(EventTime, P1W)` | Monday |
| `floor(EventTime, P3M)` | A quarter of a year |
| `floor(EventTime, P1Y, date('2024-04-01'))` | A financial year that starts on 1 April |
| `floor(EventTime, P1D, 'America/New_York')` | Midnight in New York |
| `floor(Day, P1M)` | The 1st of the month, as a date |
| `floor(Elapsed, 1m)` | A whole minute |

- **The type of the size says how multiples are counted.** A duration is counted in exact time from Monday 5 January
  1970 in UTC, so `1h` is the hour in UTC, `1d` is 24 hours from midnight in UTC and `1w` is from Monday in UTC. A
  period is counted on the calendar of the context zone, or of the zone given: days, weeks from Monday, months from
  January and years.
- So for local days write `P1D`, and not `1d`. Where the context zone isn't UTC, the checker notes a datetime rounded
  by a whole number of `d` or `w`, and the query still runs.
- A datetime rounded by either gives a datetime. A date is rounded by a period and stays a date. A duration is
  rounded by a duration. A date rounded by a duration is refused: write `floor(startOfDay(Day), 6h)`.
- A period that is a size has one unit: `P1D`, `P2W`, `P3M`, `P18M`. `P1M1D` is refused.
- `ceiling()` leaves a value that is already on a multiple where it is. `round()` gives the nearer multiple, and goes
  up when it is half way.
- An origin is the value that multiples are counted from, and a zone is text, so each can be given without the other.
  `floor(EventTime, P1W, date('2024-01-07'))` gives weeks from Sunday. A zone is taken only for a datetime rounded by
  a period.
- Each multiple includes its start and not its end. A day on which the clocks go back is one multiple of 25 hours.
- A size given by a query parameter is read first: `floor(EventTime, parseDuration(param('by')))`.

`floor(EventTime, 8h)` counts real hours, so its multiples move on the clock when the clocks change.
`floorClock(x, size[, start][, zone])` and `ceilingClock()` count times on the local clock, the same every day:

```stroomql
eval Shift = floorClock(EventTime, 8h, 6h)
group by Shift
```

gives shifts that start at 06:00, 14:00 and 22:00, and the night shift is 9 hours long on the night the clocks go
back. The size must divide 24 hours, and the start is less than 24 hours. `startOfHour(x)` is `floorClock(x, 1h)`:
in a zone whose offset isn't a whole number of hours, such as India's, `floor(x, 1h)` falls at half past the local
hour, and `startOfHour(x)` gives the local hour.

A [`window`](#window) counts as `floor()` does.

### Calendar functions

Parts of a date or a datetime. Each takes a value, and a zone if wanted, and gives a whole number.

| Function | Gives |
| --- | --- |
| `year(x)`, `quarter(x)`, `month(x)`, `day(x)` | The year, the quarter from 1 to 4, the month from 1 to 12 and the day of the month |
| `dayOfWeek(x)`, `dayOfYear(x)` | 1 for Monday to 7 for Sunday, and 1 to 366 |
| `weekOfYear(x)`, `weekYear(x)` | The ISO 8601 week, and the year that week belongs to: 30 December 2024 is week 1 of 2025 |
| `hour(x)`, `minute(x)`, `second(x)` | Of a datetime: 0 to 23, 0 to 59 and 0 to 59 |
| `millisecond(x)`, `microsecond(x)`, `nanosecond(x)` | Of a datetime: the fraction of the second, in that unit |

- A weekend is `dayOfWeek(EventTime) >= 6`.
- `timeOfDay(x[, zone])` gives the time on the clock as a duration since midnight:
  `timeOfDay(EventTime) >= 9h and timeOfDay(EventTime) < 17h30m`.
- `atTime(date, timeOfDay[, zone])` is the datetime when the clock reads that time on that date. `atTime(Day, 9h)` is
  09:00 every day of the year, while `startOfDay(Day) + 9h` is 10:00 on the day the clocks go forward.
- `date(x[, zone])` is the day of a datetime, so events on a day are `date(EventTime) = date('2024-07-01')`.
- `daysBetween(a, b[, zone])` is a whole number of days, for comparing: `daysBetween(Start, End) > 30`. Given
  datetimes, it counts their dates. For days of 24 hours write `(End - Start) / 1d`.
- `periodBetween(a, b[, zone])` gives years, months and days: from 31 January 2024 to 10 March 2024 is `P1M10D`.
- `addPeriod(x, period[, zone])` is `x + period`, with a zone if wanted. To subtract, give a negative period:
  `addPeriod(now(), -P1M, 'UTC')`.
- `least(a, b, …)` and `greatest(a, b, …)` give the smallest and the largest of dates, datetimes or durations of one
  type, within a row. A null gives null. The time that two ranges overlap is
  `greatest(least(End, WinEnd) - greatest(Start, WinStart), 0s)`.
- `sinceEpoch(x)` and `fromEpoch(d)` are in [Casts](#casts), and `duration()`, `period()` and `date(y, m, d)` in
  [Values and types](#durations-and-periods). A datetime from numbers is
  `atTime(date(y, m, d), duration(h, m, s))`.
- `isDate()`, `isDatetime()`, `isDuration()` and `isPeriod()` test the type of a value.
- `hours(n)`, `days(n)` and the like are not functions: write `n * 1h`, and `n * P1D` for calendar days or `n * 1d`
  for days of 24 hours.

### Totals of time

| Function | Takes | Gives |
| --- | --- | --- |
| `min()`, `max()` | Dates, datetimes, durations | The same type |
| `sum()` | Durations, periods | The same type |
| `average()` | Dates, datetimes, durations | The same type |
| `median(x)`, `percentile(x, p)` | Dates, datetimes, durations | The same type, worked out between two values where it falls between them: the median of `1s` and `2s` is `1s500ms` |
| `stDev()`, `stDevP()` | Datetimes, durations | A duration, which for datetimes is how far apart they are spread |

- `stDev()` is the sample standard deviation, which divides by one less than the count, and `stDevP()` is that of
  the population, which divides by the count. `variance()` and `varianceP()` are the same pair. This is so for
  numbers too.
- `variance()` and `varianceP()` of dates, datetimes and durations are refused, as their unit would be a duration
  squared.
- A `sum()` of dates or datetimes is refused, and so is an `average()` of periods: use
  `average(daysBetween(Start, End))`.
- Periods have no order, so have no `min()`, `max()`, `median()` or `percentile()`.
- `stDev()` of dates is refused: use `stDev(startOfDay(Day))`.
- Results are rounded to the nanosecond, or to the day for dates.

```stroomql
having percentile(EndTime - StartTime, 95) > 2s
```

### Text of dates and durations

Each type has a function that writes it as text, and one that reads it.

| Writes | Reads | With no pattern |
| --- | --- | --- |
| `formatDatetime(x[, pattern[, zone]])` | `parseDatetime(text[, pattern[, reference][, zone]])` | `2024-07-01T09:30:00Z`, or with the offset of the zone |
| `formatDate(x[, pattern])` | `parseDate(text[, pattern[, reference]])` | `2024-07-01` |
| `formatDuration(d[, pattern])` | `parseDuration(text)` | `1d1h` |
| `formatPeriod(p[, pattern])` | `parsePeriod(text)` | `P1Y2M3D` |

- What is written with no pattern is always read back as the same value.
- `formatDate()` takes a date, and `formatDatetime()` a datetime. For the day of a datetime write
  `formatDate(date(EventTime))`, or give `formatDatetime()` a pattern with only the parts of the date.
- A datetime is written in the context zone, or in the zone given after the pattern. For the default form in another
  zone, name the style: `formatDatetime(EventTime, 'iso', 'Europe/London')`.
- A value is never joined to text, or given to a text function, as it is: format it first.

#### Patterns

A pattern is text with placeholders in braces. Everything outside the braces is written as it is.

```stroomql
eval Took = formatDuration(Elapsed, '{h} hours, {m} minutes')
eval Seen = formatDatetime(EventTime, '{day} {month:short} {year} {hour}:{minute}', 'Europe/London')
eval Day = parseDate(Text, '{day}/{month}/{year}')
```

| Type | Placeholders |
| --- | --- |
| Date | `{year}`, `{quarter}`, `{month}`, `{day}`, `{dayOfWeek}`, `{dayOfYear}`, `{weekOfYear}`, `{weekYear}` |
| Datetime | Those of a date, and `{hour}`, `{hour12}` with `{ampm}`, `{minute}`, `{second}`, `{millisecond}`, `{microsecond}`, `{nanosecond}`, `{offset}` and `{zone}` |
| Duration | `{weeks}` or `{w}`, `{days}` or `{d}`, `{hours}` or `{h}`, `{minutes}` or `{m}`, `{seconds}` or `{s}`, `{milliseconds}` or `{ms}`, `{microseconds}` or `{us}`, `{nanoseconds}` or `{ns}`, and `{sign}` |
| Period | `{years}`, `{months}`, `{weeks}`, `{days}` and `{sign}` |

A name in the singular is a part of a date or a datetime: `{hour}` is the hour of the day. A name in the plural is an
amount of a duration or a period: `{hours}` is a number of hours. `{{` and `}}` write a brace.

A form after a colon says how a placeholder is shown:

| Form | Meaning | Example |
| --- | --- | --- |
| `:N` | At least N digits, with zeros in front | `{m:2}` gives `05`, `{month:1}` gives `7` |
| `:space` | A part of a date or a datetime with spaces in front in place of zeros | `{month:short} {day:space}` gives `Mar  1` |
| `:.M` | M digits after the point, on the smallest unit named or on `{second}` | `{s:.3}` gives `15.250` |
| `:long` | An amount with its unit in English | `{h:long}` gives `1 hour` or `25 hours` |
| `:name`, `:short` | The English name of a month or a day of the week, in full or as three letters | `{month:name}` gives `July`, `{dayOfWeek:short}` gives `Mon` |
| `:basic`, `:numeric`, `:basicNumeric` | Forms of `{offset}`, which is `Z` or `+01:00`: `+0100` with `Z` for zero, `+01:00` with `+00:00` for zero, and `+0100` with `+0000` for zero | `{offset:basic}` gives `+0100` |
| `:+` | On `{sign}`, a `+` for zero or more | `{sign:+}` |

- Parts of a date and a datetime have a fixed width: 4 digits for a year, 2 for a month, a day, an hour, a minute
  and a second, and 3 for a day of the year. Amounts of a duration or a period have no zeros in front unless a form
  asks for them.
- In a duration, the largest unit named has the total and each smaller one the rest. 25 hours and 30 minutes is
  `25 hours, 30 minutes` with `'{h} hours, {m} minutes'`, and `1 days, 1 hours` with `'{d} days, {h} hours'`.
- Values are cut and never rounded, so 1 hour and 59 minutes is `1 hours` with `'{h} hours'`. To round, round the
  value first: `formatDuration(round(Elapsed, 1h), '{h} hours')`.
- A negative duration has one `-` in front, or where `{sign}` puts it.
- A period holds months and days apart. A pattern that would hide either, such as `'{days} days'` for `P1M3D`, gives
  an error for the row. Without `{years}`, `{months}` is all of the months.
- `{hour12}` and `{ampm}` are used together: `'{hour12:1}:{minute} {ampm}'` gives `2:05 PM`.
- Names of months and days, and the units of `:long`, are always in English.
- A pattern written in the query is checked when the query is checked. An unknown placeholder, one of another type,
  or a pattern with no braces that isn't a style, is refused, with the nearest name suggested. A pattern from a field
  that is wrong is an error for the row.
- The letter patterns of other tools, such as `'yyyy-MM-dd'`, are refused, and the message gives the pattern to write
  where there is one: `'{year}-{month}-{day}'`.

#### Styles

A style is a name given in place of a pattern.

| Style | For | Example |
| --- | --- | --- |
| `'short'` | A duration, which it is the default for | `1d1h` |
| `'iso'` | All four types, and the default for dates, datetimes and periods | `2024-07-01`, `P1Y2M`, `PT25H` |
| `'long'` | A duration or a period | `1 day, 1 hour`, `1 year, 2 months` |
| `'largest'` | A duration | `1 hour` for 1 hour and 59 minutes: its largest unit alone |
| `'clock'` | A duration | `25:00:00`, with hours as the total and never days |

- `'largest'` suits an age: `formatDuration(now() - EventTime, 'largest') + ' ago'`.
- `'short'` and `'iso'` are read back by the functions that read. `'long'`, `'largest'` and `'clock'` aren't.

#### Reading with a pattern

`parseDatetime()` and `parseDate()` take the same patterns, so text that a pattern writes is read back by it.
`parseDuration()` and `parsePeriod()` take no pattern.

- A number reads one or more digits, so `'{day}/{month}/{year}'` reads `1/3/2024` and `01/03/2024`. A year is always
  4 digits. Numbers with nothing between them each read their fixed width: `'{year}{month}{day}'` reads `20240301`.
- Names are read in any case. Other text outside the braces must match exactly.
- A pattern names a whole date: a year, a month and a day, or a year and a day of the year, or the year, week and day
  of an ISO week. `parseDatetime()` needs an hour too, and minutes and seconds that aren't named are 0. For text with
  only a date, write `startOfDay(parseDate(x, pattern))`.
- `'iso'` is a pattern too, so a zone can be given with no pattern of its own: `parseDatetime(x, 'iso', 'UTC')`.
- Text with no offset is read in the zone given, or else the context zone. A zone is refused beside a pattern with
  `{offset}` or `{zone}`.
- A day that doesn't exist, such as 30 February, is an error for the row.

Where the text has no year, as in syslog, a reference says which year is meant: a datetime for `parseDatetime()`, and
a date for `parseDate()`. The result is the latest time that matches the text and is no more than a day after the
reference.

```stroomql
eval Time = parseDatetime(Msg, '{month:short} {day:space} {hour}:{minute}:{second}', ReceivedTime, 'UTC')
```

Patterns for common logs:

| Source | Text | Pattern |
| --- | --- | --- |
| Syslog (RFC 3164) | `Mar  1 10:00:00` | `'{month:short} {day:space} {hour}:{minute}:{second}'`, with a reference |
| Syslog (RFC 5424) | `2024-03-01T10:00:00.250Z` | `'iso'` |
| Apache and NGINX access logs | `01/Mar/2024:10:00:00 +0000` | `'{day}/{month:short}/{year}:{hour}:{minute}:{second} {offset:basicNumeric}'` |
| log4j and Logback | `2024-03-01 10:00:00,250` | `'{year}-{month}-{day} {hour}:{minute}:{second},{millisecond}'` |
| HTTP dates | `Fri, 01 Mar 2024 10:00:00 GMT` | `'{dayOfWeek:short}, {day} {month:short} {year} {hour}:{minute}:{second} GMT'`, with the zone `'UTC'` |

### How they are shown

| Type | Shown as |
| --- | --- |
| Date | `2024-07-01` |
| Datetime | `2024-07-01T09:30:00Z`, in the context zone with its offset, which is `Z` when it is zero. A whole second has no fraction, and any other has 3, 6 or 9 digits, the fewest that lose nothing. |
| Duration | `1d2h30m`, exactly, from days down, with a fraction of a second as `ms`, `us` and `ns`. Zero is `0s`. |
| Period | `P1Y2M3D`, with weeks written as days. Zero is `P0D`. |

This is how a value is shown in a table, a download or a list where no function or column format says otherwise.

A column can have the **Date Time** format, which takes a [pattern](#patterns) and a zone, and the **Duration**
format, which shows a duration as:

| Style | Example |
| --- | --- |
| Short | `2d1h30m` |
| ISO 8601 | `PT49H30M` |
| Long | `2 days, 1 hour, 30 minutes` |
| Largest | `2 days` |
| Clock | `49:30:00`, `-00:00:01.500`: hours as the total, never days, and a fraction only if there is one |
| Pattern | As `formatDuration()` |

The filter box of a Duration column compares durations, and reads what is typed as a duration in the short or the
ISO 8601 form, such as `>90m`.


## Sorting

- A sort is ascending unless `desc` is given.
- Text is sorted by its character codes, so `Z` is before `a`. `ignoring case` ignores case, as sorting by
  `lowerCase(Name)` does.
- Nulls are first ascending and last descending. `nulls first` and `nulls last` change it.
- Errors are always last, whatever the direction.
- False is before true, and lists are sorted value by value.
- Durations sort by length, datetimes by instant and dates by day. Periods have no order of their own, so sort by
  their months and then their days.
- A column with a format, such as Number, Date Time or Duration, sorts by its values as the format reads them. A value
  it can't read sorts with the nulls.

```stroomql
sort by Name desc nulls first ignoring case
```

A sort of text in a dashboard's table that was saved before sorts could say how they treat case ignores case, as it
did. A StroomQL query is read again each time it runs, so its sorts match case unless they say `ignoring case`.


## Grouping and joining

Grouping and joining agree with `=`:

- Long `5`, double `5.0` and decimal `5.00` are one group, and match in a join. Text `'5'` and number `5` don't.
- A date and a datetime are never the same here.
- Nulls are one group, and so are errors with the same message.
- `countDistinct()` and `dcount()` count values that are equal as one, and leave out nulls and errors.
  `countUnique()` is deprecated.
- A join never matches a null. Blank text is a value, so matches blank text.
- A period never groups with, or matches, a duration. `P1Y` and `P12M` are one group, as they are equal.
- Join keys of different kinds, such as text and a number, or a date and a datetime, are
  refused where both types are known when the search starts. Where a type isn't known, a key never matches a key of
  another kind, and a warning says so. Cast one side, as in `toLong(x)`, or write `date(x)` or `startOfDay(x)` for a
  date and a datetime.

```stroomql
from "Windows events"
join "Assets" as a on toLong(HostId) = a.Id
select UserId, a.Name
```


## Upgrading saved queries

The rules above change how some saved queries, expressions and terms are written, and what some of them mean. When
Stroom is upgraded it rewrites what is saved, so that each query gives the result that it gave before, and lists what
it can't rewrite exactly for a person to look at.

Each saved use of the old language has one of three outcomes:

| Outcome | When | What is done |
| --- | --- | --- |
| Silent | The new form gives the old result | It is rewritten, and not listed |
| Warning | The query runs, but its result may differ, or the old use was probably a mistake | It is rewritten where there is a new form, so that the query runs, and is listed until someone dismisses it |
| Error | The query no longer passes the check, or would fail on every row | It is listed, to be changed by hand |

Nothing is left without an outcome. A saved use that no rule below covers is listed: as an error if it doesn't pass
the check, and otherwise as a warning.

Every document records the version of the language that it is written in. One with no version, or one imported from
an older Stroom, is in the old language. A document is upgraded once, and never when it is already in the new
language, so a new query that uses a name whose meaning has changed, such as `parseDate()` or `stDev()`, is left
alone.

### When the upgrade is made

- **Once after an upgrade**, by itself, when the first node starts. It runs as the processing user. If a part couldn't
  be read or saved, as when a data source was down, it tries again at the next start.
- **By the `stroomql` command**, which an administrator runs as `migrate` is run, without starting the application:

  ```bash
  java -jar stroom-app-all.jar stroomql config.yml --check
  java -jar stroom-app-all.jar stroomql config.yml --fix
  ```

  `--check` lists what it finds and each fix it would make, and changes nothing. It can be run before the upgrade,
  against the old database, of 7.13 or later. `--fix` makes the fixes and lists them, with what is still found. Use it for content that is imported after the upgrade.
- **System Info's `stroomql-checker`**, with `check=true`, lists what it finds and changes nothing.
- **Administration > Saved Query Problems**, for administrators, lists what the last check found: a row for each
  part that can be fixed, each that doesn't read or would fail on every row (an error) and each that may mean
  something else, or was rewritten and may give another result (a warning), with its document, where in it the part
  is, and what the problem or fix is. **Check** checks everything again, as a server task that can be stopped from
  Server Tasks; **Fix** makes the fixes of the selected rows' documents, and **Fix All** every fix, after asking;
  **Open** opens a row's document. A warning for a part that was rewritten says what it replaced, and stays listed
  after the fix, and after a later check, until someone dismisses it. Each document fixed gets an update event in
  the audit log. What is imported is checked again by itself, once a check has been made, so content brought in
  after the upgrade shows there too. The filter takes words, and `kind:`, `type:`, `document:`, `part:` or
  `problem:` before a word looks for it in that column only, e.g. `kind:error type:dashboard`.

Each fix is logged with the document, where in it the part is, and the old text and the new, so that it can be put
back by hand.

The checker reads the queries, time ranges, parameters and rules of query documents, analytic rules and reports, the
panes, columns, column formats, column filters and conditional formatting of dashboards, views, data retention and
receipt rules, and processor filters.

### What is rewritten

In the tables below a rewrite is silent unless it says that it is a warning.

| Before | After |
| --- | --- |
| `a and b or c` | Not rewritten. It is read as it always was, `(a and b) or c`, and is listed as a warning that advises the brackets |
| `x = null()`, `x == null()` | `x is null` |
| `x != null()` | `x is not null` |
| An old term of a number, ID, datetime, duration, boolean or IP address field, whose value reads as that type | A typed term of that value, where it finds the same rows |
| A field with a name like a period, in any case, as `P1D`, `PT1H` or `p1d` | `${P1D}`, `${PT1H}`, `${p1d}` |
| A word with no quotes that was read as text, and is the name of a field: `where UserId = user5`, where there is a field `user5` | `where UserId = 'user5'`, so that it is still text |

A column of a query that was named by its text, and whose text is rewritten, is given its old text as its name, so
that the settings saved with the query still find it.

#### Dates, steps and zones

| Before | After |
| --- | --- |
| A bare datetime, `2024-07-01T00:00:00.000Z` | `datetime('2024-07-01T00:00:00.000Z')` |
| Text of a datetime in quotes, `'2024-07-01T00:00:00Z'` | Left as it is: it is read by the field's type |
| Text with no offset in a `where`, or a time range, on a source that read it in UTC | `Z` is added: `'2024-07-01T00:00:00'` becomes `'2024-07-01T00:00:00Z'` |
| `day()`, `week()`, `month()`, `year()` with no value | `startOfDay()` and the like. In a `where`, a `filter` term and a column's filter box they were in UTC: `startOfDay('UTC')`. |
| `hour()`, `minute()`, `second()` with no value | `startOfHour('UTC')` in a `where`, a `filter` term, a simple `having` term and a column's filter box, and `now() - timeOfDay(now()) % 1h` elsewhere, `floor(now(), 1m)`, `floor(now(), 1s)` |
| `now() - 1d`, `day() - 1w` | The step is left as it is: `d` and `w` were 24 and 168 hours there, and still are |
| `now() - 1M`, `now() - 1y` in a `where` | `addPeriod(now(), -P1M, 'UTC')`, `addPeriod(now(), -P1Y, 'UTC')`, as the old step was by the calendar in UTC |
| A step after text, `'2024-03-30T12:00' + 1d` | `datetime('2024-03-30T12:00') + P1D`, as that step was by the calendar. After text with `Z` or an offset, `d` and `w` stay as they are. |
| A zone that is now refused but is a fixed offset: `'GMT'`, `'+0400'`, `'Etc/GMT+1'`, and a blank zone | `'UTC'`, `'+04:00'`, `'-01:00'`, `'UTC'` |
| Any other zone that is now refused, as `'CET'` or `'EST5EDT'` | The place it stood for, `'Europe/Brussels'` or `'America/New_York'`. A warning. |
| An hour of 24 in constant text, `'2024-03-01T24:00:00Z'`, in `eval`, or an expression in `having`, including constant text given to `parseDate()` | The next day's 00:00, `'2024-03-02T00:00:00Z'`. In a `where` or `filter` term, or a simple `having` term, it was never read, and is an error. |
| A day that the month doesn't have in constant text, `'2024-02-30T10:00:00Z'`, in `eval`, or an expression in `having`, including constant text given to `parseDate()` | The last day of the month, as it was read, `'2024-02-29T10:00:00Z'`. A warning. In a `where` or `filter` term, or a simple `having` term, it was never read, and is an error. |

- The sources that read text with no offset in UTC are meta, annotations, processor tasks, index shards, credentials,
  reference data and Task Manager. On any other source it was read in the user's zone, and still is.
- **Rules and reports.** Everything in an analytic rule or a report ran in UTC. An upgraded rule or report keeps UTC
  as its zone, so its results don't change, and it never takes the zone of the user it runs as. Set a zone on its
  Settings tab to change it.
- A zone in a column's Date Time format is rewritten in the same way. So is the zone of a user's preference, which is
  logged and not listed. The date pattern of a user's preference is converted as any old pattern is, and logged; one
  with no new form becomes the default, with a warning in the log.

#### Functions

| Before | After |
| --- | --- |
| `formatDate(x, 'yyyy-MM-dd HH:mm')` | `formatDatetime(x, '{year}-{month}-{day} {hour}:{minute}', 'UTC')` |
| `formatDate(x)`, `toString(EventTime)`, and a datetime joined to text or given to a text function | `formatDatetime(x, '{year}-{month}-{day}T{hour}:{minute}:{second:.3}{offset:basic}', 'UTC')`, which writes the old text |
| `parseDate(x, 'yyyy-MM-dd HH:mm')` | `parseDatetime(x, '{year}-{month}-{day} {hour}:{minute}', 'UTC')` |
| `parseDate(x, 'yyyy-MM-dd')`, a pattern with only a date | `startOfDay(parseDate(x, '{year}-{month}-{day}'), 'UTC')` |
| `parseDate(x)` | `parseDatetime(x, 'iso', 'UTC')` |
| `formatDuration(d)`, `toString(Elapsed)`, and a duration joined to text or given to a text function | `formatDuration(d)`, which now gives `1h30m` where it gave `1.5h`. A warning. |
| `parseISODuration(x)` | `parseDuration(x)` |
| `formatISODuration(d)` | `formatDuration(d, 'iso')`, which gives `-PT1H30M` where the old gave `PT-1H-30M`. A warning. |
| A duration as constant text, `Elapsed > '1.5h'`, `parseISODuration('P1D')` | A literal of the same length: `Elapsed > 1h30m`, `1d` |
| `isWeekend(EventTime)` | `dayOfWeek(EventTime) >= 6` |
| `typeOf(EventTime) = 'date'` | `typeOf(EventTime) = 'datetime'`. Any other use of `typeOf()` of a datetime is a warning. |
| `stDev(x)`, `variance(x)` | `stDevP(x)`, `varianceP(x)`, as the old functions gave the figure of the population |
| `max(a, b)`, `min(a, b)` of datetimes or durations | `greatest(a, b)`, `least(a, b)`, which give null where either is null. A warning. |

- `'UTC'` is written where no zone was given, as the old functions were in UTC, except inside a rule or report, where
  no rewrite adds `'UTC'` to stand for an old default. A zone that was given is kept.
- A text field that was compared with a datetime or a duration in `eval` is rewritten to read the text, as
  `parseDatetime(Text, 'iso', 'UTC')` or `parseDuration(Text)`, with a warning, as text that doesn't read is now an
  error for the row.
- After the upgrade `formatDate()` and `parseDate()` are of dates, and `formatDatetime()` and `parseDatetime()` of
  datetimes.

Each group of letters in an old pattern becomes the placeholder that writes and reads the same text:

| Old letters | Become |
| --- | --- |
| `yyyy`, `MM`, `dd`, `HH`, `mm`, `ss` | `{year}`, `{month}`, `{day}`, `{hour}`, `{minute}`, `{second}` |
| One letter, as `M`, `d` or `H` | `{month:1}`, `{day:1}`, `{hour:1}` |
| `MMM`, `EEE` | `{month:short}`, `{dayOfWeek:short}` |
| `hh` with `a` | `{hour12}` with `{ampm}` |
| `ss.SSS` | `{second:.3}` |
| `SSS` after anything else, as `ss,SSS` | `{second},{millisecond}` |
| `ppd` | `{day:space}` |
| `XXXXX`, `XXX` | `{offset}` |
| `XXXX`, `XX` | `{offset:basic}` |
| `xxxxx`, `xxx` | `{offset:numeric}` |
| `xxxx`, `xx`, `Z` | `{offset:basicNumeric}` |

A pattern with letters that have no placeholder is an error: the letters of a week, `w`, `Y` and `e`, an offset of
hours alone, `X` or `x`, and a pad wider than its part. So is a pattern that isn't a constant. The pattern of a
column's Date Time format is rewritten in the same way.

#### Rounding

| Before | After |
| --- | --- |
| `floorDay(x)`, `ceilingMonth(x)` and the like, for a day, week, month or year | `floor(x, P1D)`, `ceiling(x, P1M)` |
| `floorMinute(x)`, `ceilingSecond(x)` | `floor(x, 1m)`, `ceiling(x, 1s)` |
| `floorHour(x)` | `x - timeOfDay(x) % 1h`, the hour on the local clock |
| `roundDay(x)` and the other `round…()` | An `if()` that goes up exactly where the old function did, such as `if(x - floor(x, P1D) > 12h, ceiling(x, P1D), floor(x, P1D))` |
| `floorTime(x, 'PT5M')`, a size that divides 15 minutes | `floor(x, 5m)` |
| `floorTime(x, 'PT30M')`, another size that divides an hour | `x - timeOfDay(x) % 30m` |
| `floorTime(x, 'P1D')`, `floorTime(x, 'PT24H')` | `floor(x, P1D)` |
| `floorTime(x, 'P7D')`, a whole number of days | `floor(x, P7D, date('1970-01-01'))`. `roundTime()` of such a size is a warning. |
| `floorTime(x, 'PT6H')`, another size that divides a day | `floorClock(x, 6h)`. A warning, as results differ where the clocks change. |
| `floorTime(x, 'PT7M')`, any other size, or a size that isn't a constant | An error |

`ceilingTime()` and `roundTime()` are rewritten in the same way.

#### Datetimes and durations as numbers

A datetime was a number of milliseconds since 1970, and a duration a number of milliseconds, and each could be used
as a number. Each such use is rewritten so that the old arithmetic runs on the same numbers.

| Before | After |
| --- | --- |
| `toLong(EventTime)` | `floor(sinceEpoch(EventTime) / 1ms)` |
| `EventTime / 1000` | `sinceEpoch(EventTime) / 1ms / 1000` |
| `End - Start`, used as a number | `(End - Start) / 1ms` |
| `average(Elapsed)`, used as a number | `average(Elapsed / 1ms)` |
| `stDev(Elapsed)`, `stDev(EventTime)` | `stDevP(Elapsed / 1ms)`, `stDevP(sinceEpoch(EventTime) / 1ms)` |
| `EventTime > 1700000000000` in `eval`, `filter` or `having` | `EventTime > fromEpoch(1700000000000 * 1ms)` |
| `Count + Elapsed`, which was a duration | `Count * 1ms + Elapsed` |
| `formatDuration(Millis)` | `formatDuration(Millis * 1ms)`. A warning, as for `formatDuration(d)`. |
| A number in a term of a field that is now a duration, as `Duration > 1000` on meta | `Duration > 1s` |
| `toInteger(EventTime)` | As `toLong()`. A warning, as the old value was cut to 32 bits. |
| `EventTime > Elapsed`, a datetime compared with a duration | `sinceEpoch(EventTime) > Elapsed`. A warning, as it was probably a mistake. |
| `sum(EventTime)` | The sum of the numbers. A warning. |
| A cast of constant text, `toLong('2024-03-01T10:00:00Z')` | `sinceEpoch(datetime('2024-03-01T10:00:00Z')) / 1ms` |

A number in a `where` term or a time range of a datetime field, as `EventTime > 1700000000000`, never ran, and is an
error. Its message suggests `fromEpoch()`. So is a number in a `filter` or `having` term on a column that had the
Date Time format, as that term never ran either.

#### Windows and joins

Old windows of days, weeks, months and years followed the local calendar, so they become periods.

| Before | After |
| --- | --- |
| `window EventTime by 1d`, `by 1w`, `by 1M`, `by 1y` | `by P1D`, `by P1W`, `by P1M`, `by P1Y` |
| `by 7d`, a number of days | `by P7D offset P3D`. Days were counted from 1 January 1970 and are now counted from Monday 5 January 1970, and the offset keeps the old windows. `by 3d` becomes `by P3D offset P2D`. With an advance in days the offset goes by the advance, so `by 7d advance 1d` becomes `by P7D advance P1D`, with none. |
| `by 7d offset 1d`, an offset of days or weeks beside a size of days or weeks | `by P7D offset P4D`, the saved offset added to the one that keeps the old windows |
| `by 7d advance 1d offset 1h`, an offset of hours or less where no offset of days is needed | `by P7D advance P1D offset 1h`, left as it is |
| `by 7d offset 1h`, an offset of hours or less where an offset of days is needed | `by 168h offset 73h`, as a period size can't have an offset of both days and a time of day. A warning outside a rule or a report. |
| `by 1w offset 30h`, an offset of 24 hours or more beside a size of days or weeks | `by 168h offset 30h`, as a time of day is less than 24 hours. A warning outside a rule or a report. |
| `by 5m`, `by 1h` | Left as they are. `by 1h` is a warning outside a rule or a report, as hours are now those of UTC and not of the local clock. |
| `by 7h`, a size that doesn't divide 96 hours | `by 7h offset 2h`, which keeps the old starts. A warning outside a rule or a report. |
| `by 1d advance 1h` | `by 24h advance 1h`, as an advance is of the same kind as its size. A warning outside a rule or a report. |
| An offset that is negative, or not less than its size | The offset that gives the same windows, as `by 1d offset -6h` becomes `by P1D offset 18h`. An error where there isn't one, which is only beside a size of months or years, as for `by 1M offset -1d` and `by 1M offset 36h`. |
| `by 1M offset 14d`, an offset of days beside a size of months or years | `by P1M offset P14D`. Below 28 days where the windows start by months, and below 59 where they start by years, the windows are the same. Otherwise, as for `by 1M offset 30d`, it is a warning, as the start is now held to the end of a month that lacks the day. |
| A join `within 1M` or `within 1y` | `within P1M`, `within P1Y`. A warning outside a rule or a report, as the step was by the calendar in UTC. `d` and `w` stay as they are. |

#### Column filters and formats

- A value saved in a column's filter box, or in a rule of conditional formatting, is rewritten as a `filter` term is:
  `day() - 1w` becomes `startOfDay('UTC') - 1w`.
- A box that matched the text of a datetime or a duration column, as with a regular expression, is always listed,
  as that text has changed: as a warning where the box still reads it, and an error where it doesn't.
- A tick of a column filter holds the text that a value was shown as. Where that text changes, as for a duration
  that was `1.5h`, the tick is rewritten to the new text and listed as a warning.

### What is left

These keep their old meaning, or don't run, until they are changed by hand. The checker lists those that would find
other rows once edited, and those that don't read:

- **A term of `!=`, or under a `not`.** Some sources found the rows with no value of the field, which a typed term
  never finds. Add `or Field is null` to find them too.
- **A term of a text field.** An old `=` on text ignored case and had `*` and `?` as wildcards. A typed `=` is exact.
  A term whose case or wildcards would be read differently is listed. Use `=~` to ignore case, or `like` or
  `matches regex` for patterns.
- **An old `=` on an analysed field of an index.** Its value went through the index's query parser. Use `has` to find
  words.
- **A term on an index that would need its value fetched once typed**: a float or a decimal compared by order, an IP
  address, or a datetime with a part of a millisecond.
- **A term that is disabled, or has a parameter, a quote in its value, or options of a source's own search.** A term
  on a source that read in UTC whose date arrives in a parameter only when the query runs is a warning.
- **A constant that the old language couldn't read but the new one can**, such as text with only a date in a `where`,
  `EventTime > '2024-07-01'`. It never matched, and now compares with the start of that day, so it is left as it is
  with a warning. One that neither reads is an error.
- **A comparison with `null()` in `where`, `filter` or `having`**, a bare `null`, `null() = null()` and chains such as
  `x = y = null()`.
- **Anything that doesn't read** by the new rules.

A term edited in the expression editor is saved as a typed term of its field's type, and the editor notes where a `*`
or the case of the text will now be read differently.

### Differences that are accepted

These are not rewritten and not listed, as the upgrade can't see them or they are too rare to warn of:

- **A datetime shown with no format**, as in a General column, a download or a list, was text in UTC with 3 digits
  of a second, `2024-03-01T10:00:00.000Z`. It is now in the context zone with its offset. The instant is the same.
- **A duration shown with no format** was one unit, scaled and rounded, as `1.5h`. It is now the short form,
  `1h30m`.
- **Text of a field that the old language read loosely.** A row whose text has an hour of 24, a day that the month
  doesn't have, or a point with no digits after it, was read, and is now an error for the row.
- **Old duration text in a field.** A row whose text the old `parseDuration()` or `parseISODuration()` read and the
  new reader of durations doesn't is now an error for the row: a fraction, `1.5h`, a space before the unit, `5 m`,
  and ISO text with a date part, `P1D`, or with a sign inside, `PT-1H`. A constant of these in a query is rewritten.
- **Parts of a millisecond.** Datetimes and durations were whole milliseconds, and a finer part is now kept.
  Constants are cut to the millisecond at the upgrade, so they stay as they were.
- **A cast of text of a field that holds a date**, as `toLong(Text)`, no longer reads it as a date.
- **Two text fields compared**, as `TextA > TextB`, were compared as dates where both read as one, and are now
  compared as text.
- **A few time zones.** Rounding can differ by up to an hour at a midnight that the clocks skip or repeat, as in
  Beirut and Havana, and in the two zones whose clocks change by other than an hour, Lord Howe Island and the Chatham
  Islands.

### Other changes to review

These aren't fixed, but a query that no longer reads is listed by the checker.

| Was | Now |
| --- | --- |
| `where UserId = user5` compared with text | `user5` is a field: write `'user5'`. The upgrade adds the quotes where there is a field `user5`; where there is none, the query doesn't read |
| `select "Event Time"`, `where 'my.name' = 'x'` | Quotes make text: write `${Event Time}`, `${my.name}` |
| A field named as a keyword, or with a symbol, as `annotation:Status` | Write `${annotation:Status}` |
| `sort Name` | `sort by Name` |
| `'5' = 5` was true | Refused: `toLong(x) = 5` |
| `=` found a word in an analysed field | `=` is exact: use `has` or `contains` |
| `contains()` matched case | It ignores case: use `contains_cs` |
| `1 + 2` was a double | A long |
| `'5' * 2` | Cast the text: `toLong('5') * 2` |
| `5 + null()` was 5 | Null: use `if(isNull(x), 0, x)` |
| `if(x, Count, 'none')` | `if(x, toString(Count), 'none')` |


## Examples

Find the users with more than five failed logons in the last week, by day.

```stroomql
from "Logon events"
where EventTime >= startOfDay() - 1w
and Outcome =~ 'failure'
window EventTime by P1D
group by UserId
having count() > 5
sort by UserId ignoring case
select windowStart() as Day, UserId, count() as Failures
```

Find the jobs that ran for more than an hour, where `Elapsed` is a field of durations.

```stroomql
from "Job events"
where Elapsed > 1h
select JobName, Elapsed
```

Work out values with `eval`, and group by them.

```stroomql
from "index_view" // view
where EventTime > now() - 1227d
eval UserId = any(upperCase(UserId))
eval FirstName = lowerCase(substringBefore(UserId, '.'))
eval FirstName = any(FirstName)
eval Sl = stringLength(FirstName)
eval count = count()
group by StreamId
sort by Sl desc
select Sl, StreamId as "Stream Id", UserId as "User Id", FirstName, count
limit 10
```
