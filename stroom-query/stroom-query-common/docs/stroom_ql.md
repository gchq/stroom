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
[<KIND>] join <DATA_SOURCE> as <ALIAS> on <KEYS> [within <SIZE> [before|after] <TIME_FIELD>]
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

Clauses, keywords and the names of functions can be written in any case. Names of fields and columns, and the units
of durations and periods, can't.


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
  logon.EventTime`. A query with a time window can have only one join line.
- Joins can't be used in streaming or table builder analytic rules.

### Where

Chooses the events or rows of the data source. The data source works out as much of it as it can.

```stroomql
where Feed = 'MY-FEED'
and (UserId = 'bob' or UserId = 'alice')
and EventTime >= day() - 1w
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
eval Expires = EventTime + 1M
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
window EventTime by 1d
group by UserId
select windowStart() as Day, UserId, count() as Events
```

- `windowStart()` and `windowEnd()` give the times of a row's window. A window includes its start and not its end.
- `advance` makes windows that overlap: `window EventTime by 1h advance 10m` starts a window of an hour every 10
  minutes, and each row is counted in every window that covers it. The size must be a whole number of advances, and
  a row can be in at most 100 windows.
- `offset` moves where windows start: `window EventTime by 1d offset 6h` runs each day from 06:00 to 06:00. Use a
  minus sign, as in `offset -2h`, to move it earlier.
- Sizes are a [duration or a period](#durations-and-periods). Days, weeks, months and years follow the calendar in
  the time zone of the query, so `1d` is 23 or 25 hours long when the clocks change, weeks start on a Monday and
  months on the 1st. `24h` is always 24 hours. `7d` is every seven days counted from 1 January 1970, which is not the
  same as `1w`.
- `lag(count(), 1)` is the value of the window one size before for the same group, and `lead(count(), 1)` the one
  after. A third value, as in `lag(count(), 1, 0)`, is given when the other window has no value.
- Rows with no time in the window's field are left out.

A rule judges a window only when it has all of its events. A scheduled rule judges each window once, in the run whose
time range holds the end of the window. Give each run a time range that follows on from the last, such as
`day() - 1d` to `day()` for a rule run once a day.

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
keyword.

| Kind | Type | Written | Holds |
| --- | --- | --- | --- |
| Text | `string` | `'text'`, `"text"`, `"""text"""` | Characters |
| Boolean | `boolean` | `true`, `false` | True or false |
| Number | `long` | `5`, `0x1F`, `1_000` | A whole number, 64 bits |
| | `double` | `5.5`, `.5`, `1e3`, `1.5E-3` | A binary fraction, about 15 digits |
| | `decimal` | `toDecimal('0.10')` | An exact decimal of up to 38 digits |
| Date | `date` | `2024-07-01` | A day, years 1 to 9999 |
| | `datetime` | `2024-07-01T09:30:00Z` | An instant, to the nanosecond, years 1 to 9999 |
| Duration | `duration` | `90m`, `1h30m`, `1.5h`, `250us` | An exact length of time, to the nanosecond |
| Period | `period` | `1d`, `2w`, `3M`, `1y2M` | Calendar months and days |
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

ISO 8601, with a 4-digit year and no quotes. With no time it is a date, and with a time a datetime.

```stroomql
where EventTime >= 2024-07-01T09:30:00Z
and EventTime < 2024-07-02
```

- A fraction of a second has 1 to 9 digits. An offset is `Z`, `+01:00`, `+0100` or `+01`.
- With no offset, a date or datetime is in the [time zone of the query](#time-zones).
- `24:00` is the midnight that ends the day.
- A day or time that doesn't exist, such as `2024-02-30` or a leap second, is refused, as is `2024-7-1`.
- A literal that a letter or digit comes straight after is refused, so `2024-07-01T09:30-10h` needs a space
  before the `-`.
- A datetime in quotes is text, not a date. Take the quotes off.

### Durations and periods

A number and a unit, with no space between them. Units are case-sensitive.

| Units | Make a | Fraction |
| --- | --- | --- |
| `ns`, `us`, `ms`, `s`, `m` (minutes), `h` | Duration, an exact length of time | Allowed: `1.5h` |
| `d`, `w`, `M` or `mon` (months), `y` | Period, an amount of calendar time | Refused: `1.5d` |

- Several units of one kind can be written together: `1h30m`, `1y2M`, `1w2d`.
- A duration and a period can't be in one literal: `1d2h` is refused. See [arithmetic](#arithmetic-of-time) for how
  to add them.
- A year is 12 months and a week is 7 days, so `12M = 1y` and `7d = 1w` are true, and `1M = 30d` is false.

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
themselves.

| Cast | Gives |
| --- | --- |
| `toString(x)` | Text, as the value is shown |
| `toBoolean(x)` | `true`, `false`, `1` or `0` in any case for text, and `0` is false for a number |
| `toLong(x)`, `toDouble(x)`, `toDecimal(x)` | A number |
| `toDate(x[, zone])` | A date, a day with no time. A datetime is its day in the time zone. |
| `toDateTime(x[, zone])` | A datetime. A date is its midnight. |
| `toDuration(x)` | A duration. A period of days is 24 hours a day, and one with months is null. |
| `toPeriod(x)` | A period |
| `toIp(x)` | An IP address |
| `toList(x)` | A list |

- **A cast that can't be done is null.** `toLong(x)` of a field whose text isn't a number is null. A constant that
  can't be cast, such as `toLong('abc')`, is refused.
- Casting a number to a long drops its fraction, and casting text doesn't: `toLong(5.7)` is 5, but `toLong('5.7')`
  is null. Use `toLong(toDouble(x))` to drop the fraction of text.
- Text is trimmed first, and blank text is null.
- A cast of a datetime to a number, or of a number to a datetime or a duration, is refused. Numbers become datetimes
  and back by functions that say the unit, and durations by multiplying and dividing:

| Want | Write |
| --- | --- |
| A datetime from milliseconds since 1970 | `fromEpoch(Millis, 'ms')` |
| Seconds since 1970 from a datetime | `toEpoch(EventTime, 's')` |
| A duration from a number of seconds | `Seconds * 1s` |
| A number of hours from a duration | `Elapsed / 1h` |

The units of `fromEpoch()` and `toEpoch()` are `s`, `ms`, `us` and `ns`.

### Reading text

| Type | Text that is read |
| --- | --- |
| Long | `+5`, `005`, `5.0` and `1e3`, whose value is whole. `5.7` is null. |
| Double | `5.7`, `.5`, `1.5E-3` |
| Boolean | `true` or `false` in any case, or `1` or `0` |
| Date | `2024-07-01` |
| Datetime | ISO 8601, as it is written above. With no time it is midnight. |
| Duration | Units as above, and also `d` and `w` as 24 hours a day, so `'1.5d'` is 36 hours, with spaces between the parts: `'1d 2h'`. ISO 8601: `'PT1H30M'`. A clock: `'1.02:30:00'`, `'-00:00:01.5'`. |
| Period | Calendar units, with a sign: `'1y2M3d'`, or ISO 8601: `'P1Y2M3D'` |
| IP address | IPv4 or IPv6 |

A plain number is not a datetime or a duration, as it has no unit.

Text with no offset is read in UTC when it comes from data, such as a field, so that a value never depends on who
reads it. Text written in the query, such as `toDateTime('2024-07-01T09:00')`, is in the time zone of the query. A
time zone given to the function, as in `toDateTime(x, 'Europe/London')`, is used for both.

Text in another form is read by `parseDate(text, pattern[, zone])`, `parseDuration(text[, pattern])`,
`parsePeriod(text)` and `parseJson(text)`. Unlike the casts, which give null, they give an error, with the reason,
for text they can't read, and refuse a constant that they can't read when the query is compiled.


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

**Types don't mix.** In arithmetic a long widens to a decimal and either widens to a double, and a date widens to a
datetime. Anything else needs a cast, or is refused: `'a' + 5`, `1h + 5`, `1d + 2h`, `EventTime > 1719792000000`,
`Size > '5'` and `1 = true` are all refused.

- `+` joins text only to text. Text joined to a null is null. `concat()` joins values of any type and leaves nulls
  out.
- The text functions, such as `upperCase()` and `substring()`, take a value of any type and use it as it is shown.
- The branches of `if()` and `case()`, the values of a list, and what is given to `max(a, b)`, `min(a, b)` and
  `coalesce()` are of one type, with the widening of arithmetic. `if(x, 1, 'none')` is refused.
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
duration, is refused when the query is compiled, with the cast to use. Where a type isn't known until the query runs,
it is an error for the row.

| Kind | `=` | `<` |
| --- | --- | --- |
| Number | The same exact value, whatever their types: `5 = 5.0` is true, `0.1 + 0.2 = 0.3` is false | By value |
| Text | The same characters | By character code, so `'10' < '9'` and `'Z' < 'a'` |
| Date and datetime | The same day, or the same instant whatever its offset | By time |
| Duration | The same length | By length |
| Period | The same months and the same days | Refused |
| Duration and period of days | The same length, a day being 24 hours and a week 7 days | By length |
| Boolean | The same | Refused |
| IP address | The same address | IPv4 before IPv6, then by number |
| List | The same values in the same order | Refused |
| JSON, XML | Refused: cast it | Refused |

- A date compared with a datetime is its midnight in the time zone of the query. So `toDate(EventTime) = 2024-07-01`
  finds the whole day, and `EventTime = 2024-07-01` finds only midnight.
- A decimal that isn't a whole number is compared with a decimal: `toDecimal('0.1')`.
- Compare text with a number by casting it: `toLong(Port) = 80`.
- A period of only days and weeks is compared with a duration as 24 hours a day, so `Age > 1d` and `24h = 1d` work.
  A period of months or years has no fixed length, so can't be compared with a duration. They still don't add:
  write `toDuration(1d) + 2h` for 26 hours.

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

### Errors

What can be seen to be wrong is refused when the query is compiled: types that don't match, an unknown name, or a
constant that can't be read. A row gives an error value if a result is out of range or it divides by zero.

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
| Date | A day, with no time | `2024-07-03`, `toDate(EventTime)` |
| Datetime | An instant | `2024-07-03T09:00:00Z`, `now()` |
| Duration | An exact length of time | `90m`, `24h`, `toDuration('PT1H')` |
| Period | An amount of calendar time | `1d`, `2w`, `3M`, `1y` |

Datetimes and durations are held to the nanosecond. Datetimes are from the year 1 to 9999, and a duration can be up to
the difference of any two. `9999-12-31` and `0001-01-01` are in range.

`now()`, `second()`, `minute()`, `hour()`, `day()`, `week()`, `month()` and `year()` give the datetime now, or the
start of the current second, minute and so on. A week starts on a Monday.

```stroomql
where EventTime >= day() - 1w
and EventTime < day()
```

### Time zones

The time zone of the query is its own setting, or else the user's preference. An analytic rule or a report has a time
zone set on its Settings tab, or else that of the user it runs as, which is UTC where that is Local. Its cron schedule
is read in that zone too.

The time zone of the query is used for:

- dates and datetimes written with no offset, in the query, in text given to a function, in a query parameter, a term
  and a time range,
- adding and subtracting periods,
- rounding to multiples of a date,
- the parts of a date, such as `getHour()`, and `day()`, `week()` and the like,
- comparing a date with a datetime,
- showing a datetime in a column with no date pattern, which is written with its offset.

Data that doesn't say its time zone, such as the text of a field, is in UTC.

Functions that depend on the time zone can be given one, which can be a field. Zones are names such as
`Europe/London` or offsets such as `+01:00`. Short names such as `BST` aren't accepted, as they mean different things
to different people.

### Arithmetic of time

| Expression | Gives |
| --- | --- |
| datetime `+` or `-` duration | Datetime, exactly that much later or earlier |
| datetime `+` or `-` period | Datetime, by the calendar in the time zone of the query |
| date `+` or `-` period | Date |
| date `+` or `-` duration | Datetime |
| datetime `-` datetime | Duration |
| date `-` date | Period of days |
| duration `+` or `-` duration, period `+` or `-` period | The same type |
| duration `*` number, period `*` whole number | The same type |
| duration `/` number | Duration |
| duration `/` duration | Double, e.g. `Elapsed / 1h` is hours |
| duration `%` duration | Duration, with the sign of the first |
| `abs(duration)` | Duration |

These are refused:

| Refused | Write |
| --- | --- |
| A datetime and a number, as `EventTime + 1000` or `EventTime / 1000` | `EventTime + 1s`, `toEpoch(EventTime, 's')` |
| A duration and a number, as `1h + 1000` | `1h + 1s` |
| A duration and a period, as `1d + 2h` | `toDuration(1d) + 2h` for 26 hours |
| `1d2h`, a duration and a period in one literal | `now() - 1d - 2h` |
| `toLong(EventTime)` | `toEpoch(EventTime, 'ms')` |
| `toLong(1d)` | `toDuration(1d) / 1ms` |

`EventTime + 1d + 2h` is allowed, as each is added to a datetime in turn.

A period follows the calendar in the time zone of the query, and a duration doesn't. In a query whose time zone is
`Europe/London`, where the clocks go forward on 31 March 2024:

| Expression | Result |
| --- | --- |
| `2024-03-30T09:00:00 + 1d` | 09:00 in London on 31 March |
| `2024-03-30T09:00:00 + 24h` | 10:00 in London on 31 March |

Adding months to a day that the month doesn't have gives its last day: `2024-01-31 + 1M` is `2024-02-29`.

The `sum()` and `average()` of durations are durations. The `average()` of datetimes is a datetime.

### Rounding

`floor()`, `ceiling()` and `round()` round a date or a duration to a multiple of a duration or a period.

| Expression | Rounds down to |
| --- | --- |
| `floor(EventTime, 15m)` | A quarter of an hour |
| `floor(EventTime, 1w)` | Monday. `7d`, or any whole number of weeks, starts on a Monday too. |
| `floor(EventTime, 3M)` | A quarter of a year |
| `floor(EventTime, 1y, 2024-04-01)` | A financial year that starts on 1 April |
| `floor(EventTime, 1d, null(), 'America/New_York')` | Midnight in New York |

- Multiples are counted in the time zone of the query, or in the zone given.
- An origin is a date or a datetime, or `null()` for the default. A date is a local midnight in the time zone that
  multiples are counted in, so `2024-04-01` is the start of a financial year wherever it is.
- `floorTime()`, `ceilingTime()` and `roundTime()` take a duration or a period too. Cast text first, as in
  `floorTime(x, toDuration('PT1H'))`. A query parameter is text, so is cast as well:
  `floor(x, toDuration(param('by')))`.
- In `window EventTime by 7d`, unlike `floor()`, every seven days are counted from 1 January 1970.

### Calendar functions

- Parts of a date: `getYear()`, `getQuarter()`, `getMonth()`, `getDayOfMonth()`, `getDayOfWeek()`,
  `getDayOfYear()`, `getWeekOfYear()`, `getWeekBasedYear()`, `getHour()`, `getMinute()`, `getSecond()`,
  `getMillisecond()`, `datePart()`, `isWeekend()` and `timeOfDay()`.
- `timeOfDay()` gives the time on the clock as a duration since midnight: `timeOfDay(EventTime) > 18h`.
- `dateTimeDiff('day', a, b)`, or Kusto's `datetime_diff`, counts how many days begin after `b` and up to `a`, so
  `dateTimeDiff('month', 2024-02-01, 2024-01-31)` is 1. The parts are `year`, `quarter`, `month`, `week`, `day`,
  `hour`, `minute`, `second`, `millisecond`, `microsecond` and `nanosecond`.
- `dateDiff('month', start, end)` counts whole units instead: 31 January to 1 February is 0 whole months.
- `periodBetween()` gives years, months and days.
- Making dates: `makeDate(year, month, day)` gives a date. `makeDateTime()` takes a year, month and day, then an hour,
  minute, second and millisecond, then a time zone, each if given. `makePeriod()` makes a period, and `fromEpoch()` a
  datetime.
- `ago(1d)` is the same as `now() - 1d`, in the time zone of the query. Use `ago(24h)` for exactly 24 hours.

### Text of dates and durations

| Function | Does |
| --- | --- |
| `toDateTime(text)` | Reads ISO 8601 |
| `parseDate(text, pattern[, zone])` | Reads text in a pattern, such as `'yyyy MM dd'`. `[ ]` marks optional parts: `'yyyy-MM-dd[ HH:mm]'`. |
| `formatDate(time[, pattern[, zone]])` | Writes a datetime |
| `toDuration(text)` | Reads `'1d 2h'`, `'1.5h'`, `'PT1H30M'` or a clock such as `'1.02:30:00'` |
| `parseDuration(text, pattern)` | Reads text in a pattern, such as `'26:03:04'` in `'hh:mm:ss'` |
| `formatDuration(d[, pattern])` | Writes a duration in its largest unit, e.g. `1.5h`, or in a pattern |
| `toPeriod(text)`, `parsePeriod(text)` | Read `'P1Y2M3D'` or `'1y2M3d'` |

Units in text are case-sensitive too: `1M` is a month.

The patterns of `formatDuration()` and `parseDuration()` are made of these letters. Other letters must be in single
quotes.

| Letters | Meaning |
| --- | --- |
| `d` | Days of 24 hours |
| `h`, `hh` | Hours |
| `m`, `mm` | Minutes |
| `s`, `ss` | Seconds |
| `f`, `ff`, `fff` | Tenths, hundredths and thousandths of a second |

- Each unit has what the larger units in the pattern leave, so 2 days and 90 minutes is `2.01:30` with `'d.hh:mm'`
  and `49:30` with `'hh:mm'`.
- In `parseDuration()`, only the largest unit in the pattern can be more than a clock shows, so with `'hh:mm'`
  `49:30` is 49 hours and 30 minutes, but `1:90` is an error. The text can start with a sign. A fraction after seconds
  can have any number of digits, unless it is written together with them, as in `'ssfff'`.
- `formatDuration()`, `formatISODuration()` and `parseDuration()` with a pattern work in whole milliseconds, so a part
  of a millisecond is dropped. `toDuration()` and `parseDuration()` without a pattern keep it.

### How they are shown

| Type | Shown as |
| --- | --- |
| Date | `2024-07-01` |
| Datetime | `2024-07-01T09:30:00.000Z`, with 3 digits of a second, or 6 or 9 if it needs them, in the time zone of the query with its offset |
| Duration | `1d2h30m`, exactly, with a fraction of a second as `ms`, `us` and `ns` |
| Period | `P1Y2M3D` |

A column can have the **Duration** format, which shows a duration as:

| Style | Example |
| --- | --- |
| Exact | `2d1h30m` |
| ISO 8601 | `PT49H30M` |
| Clock | `2.01:30:00`, `02:30:00`, `-00:00:01.500`: days only if there are any, and a fraction only if there is one |
| Pattern | As `formatDuration()` |

The filter box of a Duration column compares durations, and reads what is typed as a duration or in the column's
style, such as `>90m`.


## Sorting

- A sort is ascending unless `desc` is given.
- Text is sorted by its character codes, so `Z` is before `a`. `ignoring case` ignores case, as sorting by
  `lowerCase(Name)` does.
- Nulls are first ascending and last descending. `nulls first` and `nulls last` change it.
- Errors are always last, whatever the direction.
- False is before true, and lists are sorted value by value.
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
- A period of only days groups with, and matches, the duration of its length, as `24h = 1d`.
- Join keys of different kinds, such as text and a number, or a date and a datetime, are
  refused where both types are known when the search starts. Where a type isn't known, a key never matches a key of
  another kind, and a warning says so. Cast one side, as in `toLong(x)`.

```stroomql
from "Windows events"
join "Assets" as a on toLong(HostId) = a.Id
select UserId, a.Name
```


## Upgrading saved queries

The rules above change what some saved queries, expressions and terms mean. Stroom fixes what it can be certain of,
and lists the rest.

### When the fixes are made

- **Once after an upgrade**, by itself, when the first node starts. It runs as the processing user. If a part couldn't
  be read or saved, as when a data source was down, it tries again at the next start.
- **By the `stroomql` command**, which an administrator runs as `migrate` is run, without starting the application:

  ```bash
  java -jar stroom-app-all.jar stroomql config.yml --check
  java -jar stroom-app-all.jar stroomql config.yml --fix
  ```

  `--check` lists what it finds and each fix it would make, and changes nothing. `--fix` makes the fixes and lists
  them, with what is still found. Use it for content that is imported after the upgrade.
- **System Info's `stroomql-checker`**, with `check=true`, lists what it finds and changes nothing.
- **Administration > Saved Query Problems**, for administrators, lists what the last check found: a row for each
  part that can be fixed, each that doesn't read (an error) and each that may mean something else (a warning), with
  its document, where in it the part is, and what the problem or fix is. **Check** checks everything again, as a
  server task that can be stopped from Server Tasks; **Fix** makes the fixes of the selected rows' documents, and
  **Fix All** every fix, after asking; **Open** opens a row's document. Each document fixed gets an update event in
  the audit log. What is imported is checked again by itself, once a check has been made, so content brought in
  after the upgrade shows there too. The filter takes words, and `kind:`, `type:`, `document:`, `part:` or
  `problem:` before a word looks for it in that column only, e.g. `kind:error type:dashboard`.

Each fix is logged with the document, where in it the part is, and the old text and the new, so that it can be put
back by hand.

The checker reads the queries, time ranges and rules of query documents, analytic rules and reports, the panes,
columns and filters of dashboards, views, data retention and receipt rules, and processor filters.

### What is fixed

| Before | After |
| --- | --- |
| A date term, or an end of a time range, in quotes: `'2024-07-01T00:00:00Z'` | `2024-07-01T00:00:00Z`, where it reads without them |
| `a and b or c` | `(a and b) or c`, which is how it was read |
| The multiple of `floorTime()`, `ceilingTime()` or `roundTime()` as text: `floorTime(t, 'PT1H')` | `floorTime(t, toDuration('PT1H'))` |
| `x = null()`, `x == null()` | `x is null` |
| `x != null()` | `x is not null` |
| An old term of a number, ID, datetime, duration, boolean or IP address field, whose value reads as that type | A typed term of that value, where it finds the same rows |

A column of a query that was named by its text, and whose text is fixed, is given its old text as its name, so that
the settings saved with the query still find it.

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
- **A term of a day field**, as an old one compared any datetime with the day's midnight.
- **A term on an index that would need its value fetched once typed**: a float or a decimal compared by order, an IP
  address, or a datetime with a part of a millisecond.
- **A term that is disabled, or has a parameter, a quote in its value, or options of a source's own search.**
- **A multiple of `floorTime()` and the like** that isn't a literal, or is too long for a duration.
- **A comparison with `null()` in `where`, `filter` or `having`**, a bare `null`, `null() = null()` and chains such as
  `x = y = null()`.
- **Anything that doesn't read** by the new rules.

A term edited in the expression editor is saved as a typed term of its field's type, and the editor notes where a `*`
or the case of the text will now be read differently.

### Other changes to review

These aren't fixed, but a query that no longer reads is listed by the checker.

| Was | Now |
| --- | --- |
| `where UserId = user5` compared with text | `user5` is a field: write `'user5'` |
| `select "Event Time"`, `where 'my.name' = 'x'` | Quotes make text: write `${Event Time}`, `${my.name}` |
| A field named as a keyword, or with a symbol, as `annotation:Status` | Write `${annotation:Status}` |
| `sort Name` | `sort by Name` |
| `'5' = 5` was true | Refused: `toLong(x) = 5` |
| `=` found a word in an analysed field | `=` is exact: use `has` or `contains` |
| `contains()` matched case | It ignores case: use `contains_cs` |
| `toDate(x)` gave a date and time | It gives a day: use `toDateTime(x)` for the time |
| `typeOf(now())` was `date` | `datetime` |
| `1 + 2` was a double | A long |
| `EventTime / 1000`, `toLong(EventTime)` | `toEpoch(EventTime, 's')`, `toEpoch(EventTime, 'ms')` |
| `getYear(Millis)`, `formatDuration(Millis)` | `getYear(fromEpoch(Millis, 'ms'))`, `formatDuration(Millis * 1ms)` |
| `getYear('2024-07-01')`, `'5' * 2` | Cast the text: `getYear(toDateTime('2024-07-01'))`, `toLong('5') * 2` |
| `now() - 1d2h` | `now() - 1d - 2h` |
| `1719820800000` as a date | `fromEpoch(1719820800000, 'ms')` |
| `5 + null()` was 5 | Null: use `if(isNull(x), 0, x)` |
| `if(x, Count, 'none')` | `if(x, toString(Count), 'none')` |
| Rules and reports ran in UTC | Set UTC on the rule if it must stay as it was |


## Examples

Find the users with more than five failed logons in the last week, by day.

```stroomql
from "Logon events"
where EventTime >= day() - 1w
and Outcome =~ 'failure'
window EventTime by 1d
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
