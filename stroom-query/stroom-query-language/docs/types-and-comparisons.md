# Types and comparisons

**Status:** agreed 2026-11-25. Stages 0 to 2 of the plan are built, as of 2026-11-28, and the rest is not, other than
where [Stroom today](#how-stroom-differs-today) already agrees. [Getting there](#getting-there) has the plan.

This record says what types of value there are, how each is written, read, cast, shown and stored, and when two values
are equal, in order or missing. It is for every place in Stroom that has values.

The rules follow what is established in other tools, mostly SQL (PostgreSQL above all) and Kusto, and not what Stroom
does today. [Why](#why) says which rule follows which.

- **Types:** [types](#types), [what establishes a type](#what-establishes-a-type), [writing values](#writing-values),
  [reading text](#reading-text), [casts](#casts), [showing values](#showing-values), [tests of type](#tests-of-type)
- **Using values:** [operators](#operators), [equality and order](#equality-and-order), [nulls](#nulls),
  [errors](#errors), [conditions](#conditions), [queries and filters](#queries-and-filters)
- **Rows:** [sorting](#sorting-rows), [grouping and joining](#grouping-and-joining),
  [precision and storage](#precision-and-storage)


## Ground rules

1. **How a value is written decides its type.** A value in quotes is always text, and a bare word is always a name or
   a keyword. The one exception is the name of a document after `from`, `join`, `as` and `dictionary`, which is in
   quotes as no value can be there.
2. **Types don't mix.** In arithmetic a long widens to a decimal and either widens to a double, and a date widens to a
   datetime. Anything else is cast by a function, or refused.
3. **A comparison with null is null**, as in SQL, and only what is true is kept.
4. **Equality is exact.** Case matters, and there are no wildcards and no tolerance. There are other operators for
   those, and as in Kusto, `contains`, `starts with`, `ends with` and `has` ignore case unless `_cs` is added.
5. **A cast that can't be done is null.** A value that doesn't fit is never wrapped or clamped. What is lost is only
   what this record says: the fraction of a number that is cast to a long, the digits of a decimal after its 38th,
   what a double can't hold, the time of a datetime that is cast to a date, and digits of a time that are finer than
   its type or its store.
6. **A mistake is reported.** It is refused when the query is compiled if it can be seen then, and is otherwise an
   error value for that row.
7. **The same expression means the same thing** in `eval`, `select`, `where`, `filter` and `having`, and for every
   data source. A search for words is an operator of its own, [`has`](#data-sources), and is the one exception: on an
   analysed field in a `where` it is the source's own search.
8. **There is one reader of text for each type**, used by casts and by data sources alike. Literals have a grammar of
   their own, and share only its checks of range and of the calendar.
9. **Grouping, joining and sorting agree with `=` and `<`**, other than that nulls are one group and have a place in a
   sort, that a column's format says how it is sorted, and that
   [dates are not grouped with datetimes](#grouping-and-joining).
10. **Boxes that people type into are not the language.** They need no quotes, and have
    [rules of their own](#queries-and-filters).


## Types

| Kind | Types | Holds | Range and precision |
| --- | --- | --- | --- |
| Text | `string` | Characters | |
| Boolean | `boolean` | True or false | |
| Number | `long` | A whole number | 64 bits |
| | `double` | A binary fraction | 64 bits: about 15 digits. There is no NaN or infinity. |
| | `decimal` | An exact decimal | 38 digits in all, of which up to 38 can be after the point |
| Date | `date` | A day, in no time zone | Years 1 to 9999 |
| | `datetime` | An instant, in no time zone | 1 nanosecond, years 1 to 9999 |
| Duration | `duration` | An exact length of time | 1 nanosecond, up to the difference of any two datetimes |
| Period | `period` | Calendar months and days, each of which can be negative | A day |
| IP address | `ip` | An IPv4 or IPv6 address | |
| List | `list` | Values of one type, in order, such as a list of `string` | |
| JSON | `json` | Parsed JSON | |
| XML | `xml` | XML | |
| Any | `any` | A value whose type isn't known until the query runs | |
| Null | `null` | No value. Blank text is a value, and is not null. | |
| Error | `error` | A message | |

- **Every column has one type**, which is known when the query is compiled, and may be `any`.
- `any` is for such as `getState()` from a Plan B map of any type, or a field of Elasticsearch with no mapping. It can
  be shown, joined by `concat()`, tested with `is null` or for its type, sorted and grouped, and can be the key of a
  join with another `any`. `if()` and the like can give it only if every branch is `any` or null. Anything else needs
  a cast.
- Narrower numbers are only a way to store them. A `byte`, `short`, `integer` or `float` of a source or of Plan B is
  read as a long or a double. A float is read as the double that is nearest to its shortest text, so one of 0.1 is
  `0.1`. A source that holds floats only narrows by them, with the nearest float and including it, and Stroom checks.
  If only the source has the value then the float by its shortest text is the value.
- A year is 12 months and a week is 7 days, and are held as those.
- There is no type for a time of day, which is the duration since midnight that `timeOfDay()` gives:
  `timeOfDay(Time) > 18h`. A source's column of a time of day, such as SQL's `TIME`, is read as that duration.
- There is none for a datetime that keeps its time zone, nor for one that has none.
- There is none for UUIDs, bytes or subnets, which are text.


## What establishes a type

| Where a value comes from | What establishes its type |
| --- | --- |
| Written in StroomQL or an expression | How it is written |
| A field | What the data source declares. It is read once, by the same reader as a cast, and is null if it can't be read. A field with no declared type is text, or `any` if the source gives values of different types. |
| A header of received data | Stroom, for those it knows, such as `EffectiveTime` (datetime), `Size` (long) and `RemoteAddress` (IP address). Others are text. |
| Events searched with no index | Text. A query casts them with `eval`. |
| A function or operator | Its definition |
| A parameter | What the dashboard or query declares, and refused if it can't be read. Text if nothing is declared. Its value is never put into the text of the query. In a term of an expression tree, a value of only `${x}` is the parameter, read as the field's type, and `${x}` in other text is joined to it as text, for a field of text only. |
| Typed in a quick filter, a column filter, or as the value of a term of an expression tree or rule | The field's type or the column's format, as there are no quotes: see [quick filters](#quick-filters) and [column filters](#column-filters) |

A type is never guessed from what a value looks like, and a column's format never changes the type of its values.


## Writing values

| Written | Type |
| --- | --- |
| `'text'`, `"text"`, `"""text"""` | Text, whatever it holds |
| `5`, `0x1F`, `1_000` | Long |
| `5.5`, `.5`, `1e3`, `1.5E-3` | Double |
| `true`, `false` | Boolean |
| `null` | Null, which can be used as a value of every type |
| `2024-07-01` | Date |
| `2024-07-01T09:30`, `2024-07-01T09:30:00.123456789+01:00` | Datetime |
| `90m`, `1h30m`, `1.5h`, `250us`, `1ns` | Duration |
| `1d`, `3M`, `1y2M`, `1w2d` | Period |
| `['a', 'b']` | List |
| `Name`, `${My field}` | The field or column with that name |
| `param('p')` | The parameter `p`, of the type that it is declared with |
| `name(…)` | A function |

**Text.** Single and double quotes mean the same, and each can hold the other. The escapes are `\\`, `\'`, `\"`, `\n`,
`\r`, `\t` and `\u0041`, and any other is refused, so `'C:\Users'` is caught. Triple quotes hold text exactly as
written, new lines and backslashes included, so suit paths, regular expressions and the backslashes of `like`:
`"""\%"""`.

**Numbers.** One that doesn't fit its type is refused, so a whole number over 9,223,372,036,854,775,807 needs a point
or an exponent. `5.`, `1,000`, `5L` and `5f` are refused, as is a number that starts with a zero and another digit,
such as `07`. A sign is an operator, other than that `-9223372036854775808` can be written. There is no literal for a
decimal: use `toDecimal('0.10')`.

**Dates and datetimes.** ISO 8601 with a 4 digit year, and no quotes. With no time it is a date. A fraction of a second
has 1 to 9 digits. An offset is `Z`, `+01:00`, `+0100` or `+01`. With no offset it is in the time zone of the query: its
own setting, or the user's preference, and for a rule or report the time zone that is set on it, or else that of the
user it runs as. A time that the clocks skip moves on by the length of the gap, and one that happens twice is the first.
`24:00` is the midnight that ends the day. An impossible day or time, such as 30 February or a leap second, is refused,
and so is anything of its shape that isn't a date: 4 digits and then one or two groups of `-` and 1 or 2 digits, with no
spaces, such as `2024-7-1` and `2024-10`. A literal that a letter or digit comes straight after is refused, so
`2024-07-01T09:30-10h` needs a space before its `-`.

**Durations and periods.** Units are case-sensitive, with no spaces. `ns`, `us`, `ms`, `s`, `m` and `h` are exact, so
make a duration, and can have a fraction: `1.5h`. `d`, `w`, `M` and `y` follow the calendar, so make a period, and
can't: `1.5d` is refused, as is a fraction of a nanosecond. The two can't be in one literal: `1d2h` is refused. `mon`
is the same as `M`, as in Splunk: `3mon`.

**Lists.** The values are of one type, with the widening of arithmetic, or null. `[]` and `[null]` are lists of
whatever type is wanted where they are used, and of `any` if none is, as a column of only `null` is. `Groups[0]` is
the first, `Groups[-1]` the last, and null past either end. `expand Groups` gives a row for each. `length(Groups)` counts them, and
`'admin' in Groups` and `hasValue(Groups, 'admin')` look for one. Where `x` isn't a list, `x in (Groups)` is refused,
as it is a list of one list, with advice to drop the brackets.

**JSON.** `doc['user']['name']` gives JSON, which has to be cast, or null if it isn't there or is JSON's null.
`jsonValue(doc, '$.user.name')` does the same with a path. A dot is only ever in a name: of a joined source's
field, `logon.UserId`, or of a field whose name has dots, as Elasticsearch's nested fields do, `source.geo.city`.

**Others.** There is no literal for an IP address, JSON or XML: use `toIp('10.0.0.1')`, `parseJson()` and
`parseXml()`.

**Names.** Case matters, and an unknown name that differs only by case is refused with the right one suggested. A name
with a space or a symbol is `${My field}`, as is one that is also a keyword, such as `${true}`. Only after `from`,
`join`, `as` and `dictionary`, where a value can't be, is a name in quotes. Keywords and functions' names ignore case.
The keywords of expressions are `true`, `false`, `null`, `and`, `or`, `not`, `between`, `is`, `distinct`, `from`,
`like`, `in`, `matches`, `regex`, `contains`, `starts`, `ends`, `with`, `startswith`, `endswith` and `has`, with their
`_cs` and `~` forms, and those of queries are the words of the clauses, `join`, `on`, `where`, `eval`, `filter`,
`window`, `group`, `by`, `having`, `sort`, `limit`, `select`, `show` and `as`. The other words of queries, such as the
kinds of join, `asc`, `desc`, `sql`, `within` and `dictionary`, are names where they can be. `and()`, `or()`, `not()`,
`true()`, `false()`, `null()`, `contains()` and `distinct()` are still functions. Comments are `// to the end of the
line` and `/* … */`.

**Unknown names.** If a source declares all its fields then a name that isn't one, nor a column, is refused, with the
closest suggested. If it doesn't, as for events with no index, the name is a field of text, or of `any` if the source
gives values of different types, that is null where a row doesn't have it. `fieldIfExists('X')` is for one that may
not be there.


## Reading text

By casts, and by data sources that have text. A value of type text is kept as it is. For every other type, text is
trimmed first and blank text is null.

| Type | Text that is read |
| --- | --- |
| Long | An optional sign and a decimal number, with an optional fraction and exponent, whose value is whole: `+5`, `005`, `5.0` and `1e3`. `5.7` is null. |
| Double | The same, whole or not, as the nearest value: `5.7`, `.5`, `1.5E-3` |
| Decimal | As a double, but exactly. Null if it doesn't fit. |
| Boolean | `true` or `false` in any case, or `1` or `0` |
| Date | `2024-07-01` |
| Datetime | ISO 8601, as it is written above, and also with a lower case `t` and `z` and with more than 9 digits of a second, which are cut off. With no time it is midnight. With no offset, what the query's author wrote is in the time zone of the query: a literal, text given to a function in the expression, a query parameter, a term and a time range. Data that doesn't say its time zone, such as a field, is in UTC, whether or not it has a time, as Kusto's `todatetime()` reads it, so that a value never depends on who reads it. A function or a source that names a zone, as in `toDateTime(X, 'Europe/London')`, reads in that zone. A rule or report is in the time zone that is set on it, or else that of the user it runs as. The origin of `floor()`, `ceiling()` and `round()` is a local time in the zone that multiples are counted in. Decided 2026-11-26. |
| Duration | Numbers and exact units as above, and also with `d` and `w` (24 hours a day), which can have a fraction as they are exact here, so `1.5d` is 36 hours, spaces between the parts and a sign, or ISO 8601: `PT1H30M`, or a clock, with a sign, days and a fraction if it has them, as Kusto's `totimespan()` reads it: `1.02:30:00`, `-00:00:01.5` |
| Period | Whole numbers and calendar units as above, with a sign, or ISO 8601: `P1Y2M3D` |
| IP address | IPv4 or IPv6, in any of its usual forms |

- Text that can't be read, or whose value is out of range, is null. `NaN` and infinity are not read.
- A source's own NaN or infinity, such as a database's, is null.
- Hexadecimal and `_` are only for literals, as data rarely means them as numbers.
- A plain number is not a datetime or a duration, as it has no unit.

Text in another form is read by a function that is told the form: `parseDate(text, pattern)`,
`parseDateTime(text[, pattern[, zone]])`, `parseDuration(text[, pattern])`, `parsePeriod(text)`, `parseJson(text)` and
`parseXml(text)`. Unlike the casts, they give an error, with the reason, for text that can't be read, as the author
has named the form that they expect (decided 2026-12-19). They read data with no offset as UTC, as casts do,
and text with no offset that is written in the expression in the time zone of the query, unless they are given a
zone.


## Casts

`toString()`, `toBoolean()`, `toLong()`, `toDouble()`, `toDecimal()`, `toDate()`, `toDateTime()`, `toDuration()`,
`toPeriod()`, `toIp()` and `toList()`.

| From | To | |
| --- | --- | --- |
| Anything | Its own type | The same value |
| Anything | Text | As it is [shown](#showing-values) |
| Text | Anything else | Read, and null if it can't be. |
| Boolean | Long, double, decimal | 1 or 0 |
| Long, double, decimal | Boolean | 0 is false, and any other number is true |
| Double, decimal | Long | Fraction dropped towards zero, and null if it doesn't fit |
| Long, double | Decimal | Exact for a long. A double as its shortest text, and null if it doesn't fit. |
| Long, decimal | Double | The nearest |
| Date | Datetime | Midnight in the time zone of the query |
| Datetime | Date | The day in the time zone of the query, or of `toDate(time, zone)` |
| Period | Duration | 24 hours a day, and null if it has months |
| JSON | Boolean, long, double, decimal, list | If it is one of those, and null if not. A number is as a decimal would be. A list is of JSON, or of another type if it is named: `toList(doc['groups'], 'string')`. Cast its text for other types. |
| Any | Anything | As from the type that it turns out to be. A list is of `any`, or of another type if it is named, as for JSON. |
| List | The type of its values, other than text | If it has one value, and null if not. `Groups[0]` is for text. |

Anything else is refused, such as a datetime or a duration with a number.

- Null gives null, and an error gives that error.
- *Null* is for a value that can't be cast. *Refused* is for a type that can't be, whatever the value. A constant
  other than `null` that would be null, such as `toLong('abc')`, is refused too.
- Casting a number to a long drops its fraction, and casting text doesn't: `toLong(5.7)` is 5 and `toLong(-5.7)` is
  -5, but a field of text that holds `5.7` gives null. `toLong(toDouble(X))` says that it is to be dropped, and
  `round()` rounds.
- Numbers become datetimes and back by functions that say the unit: `fromEpoch(Seconds, 's')` and
  `toEpoch(Time, 'ms')`. They become durations and back by multiplying and dividing: `Seconds * 1s` and
  `Elapsed / 1s`.
- `makeDate()`, `makeDateTime()` and `makePeriod()` make values from parts, and give null for parts that can't be.
  `makeDate(year, month, day)` gives a date, and is refused with time parts or a time zone, with `makeDateTime()`
  suggested. `makeDateTime()` takes a year, month and day, then an hour, minute, second and millisecond if they are
  given, then a time zone if it is given. Decided 2026-11-27.


## Showing values

`toString()`, `concat()` and a column with a General format show a value in the same way. Casting the text of any type
but a list, JSON, XML or an error gives the same value back.

| Type | Shown as |
| --- | --- |
| Long | Digits |
| Double | The shortest digits that are that value, with an exponent if it is below 0.000001 or from 1e21 up, as in JavaScript and JSON: `0.1`, `5`, `0.000001`, `1e-7`, `1e+300` |
| Decimal | Digits, with no zeros at the end: `0.1` |
| Boolean | `true`, `false` |
| Date | `2024-07-01` |
| Datetime | `2024-07-01T09:30:00.000Z`, in UTC, with 3 digits of a second, or 6 or 9 if it needs them |
| Duration | `1d2h30m`, exactly, with a fraction of a second as `ms`, `us` and `ns`. The reader reads it, and as a literal it is refused with `26h30m` suggested. |
| Period | `P1Y2M3D` |
| IP address | `10.0.0.1`, or the shortest form of IPv6 |
| List | `['a', 'b']` |
| JSON, XML | Its text. JSON that is text is shown without its quotes. |
| Null | Nothing. `toString()` of it is null. |
| Error | `ERR: ` and the message. `toString()` of it is the error. |

A float is shown by its own shortest digits, so the float 0.1 is `0.1`, and a double or float that is NaN or infinite,
which no value is, as nothing. Negative zero is shown as `0`, and is the value 0 from stage 4, where `-0.0 = 0` is
true, as until then it is a value of its own.

A column's format changes how its values are shown, sorted and filtered, and not the values. The Clock style of a
Duration format shows a duration as a clock, in the way of Kusto: days and a point only if there are any, two digits
each of hours, minutes and seconds, and a fraction of a second only if there is one, with 3, 6 or 9 digits as a
datetime has, as in `1.02:30:00`, `02:30:00` and `-00:00:01.500`. The reader reads it. Decided 2026-11-28.


## Tests of type

`typeOf()` gives the name of a value's type. `isString()`, `isBoolean()`, `isLong()`, `isDouble()`, `isDecimal()`,
`isDate()`, `isDateTime()`, `isDuration()`, `isPeriod()`, `isIp()`, `isList()`, `isJson()` and `isXml()` test for one,
and `isNumber()` for a long, double or decimal. They test the type a value has and not what it could be read as, so
are mostly for `any`. `isNull()`, `isError()` and `isValue()`, which is true if it is neither, are for every value.

A narrower number is only a way to store one, so `typeOf()` of a `byte`, `short` or `integer` is `long` and of a
`float` `double`, and `isLong()` and `isDouble()` are true for them. `isInteger()`, `toInteger()` and `toFloat()`,
which keep the narrower type, are deprecated. Decided 2026-11-27.


## Operators

| | Types | Result |
| --- | --- | --- |
| `+` `-` `*` `%` | Longs | Long, exactly |
| `+` `-` `*` `/` `%` | Decimals, or decimal and long | Decimal, rounded to 38 digits if it needs more |
| `+` `-` `*` `/` `%` | A double, and a long, double or decimal | Double |
| `/` | Longs | Double, so `5 / 2` is 2.5. `div(a, b)` is whole division, exactly, towards zero. |
| `^` | Numbers | Double |
| `+` | Text | Joined text |
| `+` | Lists of one type | Joined list |
| `+` `-` | Date and period | Date |
| `+` `-` | Datetime and duration or period, or date and duration | Datetime. A period follows the calendar in the time zone of the query. |
| `-` | Dates | Period of days |
| `-` | Datetimes, or date and datetime | Duration |
| `+` `-` | Durations, or periods | The same |
| `*` | Duration and number, or period and long | The same |
| `/` | Duration and number | Duration |
| `/` | Durations | Double |
| `%` | Durations | Duration, with the sign of the first |
| `-` with nothing before it | Number, duration or period | The same |
| `=` `!=` | The same kind, other than JSON, XML and `any` | Boolean |
| `<` `<=` `>` `>=` `between` | Numbers, text, dates and datetimes, durations or IP addresses, both of one kind | Boolean |
| `in` | A value, and values or a list of its kind, or `dictionary` and a name in quotes | Boolean |
| `and` `or` `not` | Booleans | Boolean |
| [Text operators](#text-operators) | Text | Boolean |

- Anything else is refused: `'a' + 5`, `1h + 5`, `1d + 2h`, `Time > 1719792000000`, `1 = true`, `Size > '5'`,
  `1h = 3600000`.
- A result that is out of range, or isn't a number, is an [error](#errors), as is dividing by zero. Arithmetic never
  gives NaN or infinity.
- `%` has the sign of the number before it, so `a = div(a, b) * b + a % b`.
- `round()`, `floor()` and `ceiling()` of a number give the same type, as Kusto's and SQL's do: a long stays a long,
  a double a double and a decimal a decimal, so `round(5.5)` is the double 6. Decided 2026-11-27.
- `abs()` of a number or a duration is of the same type, as in `abs(EndTime - StartTime) > 1h`. `sign()` of one is the
  long -1, 0 or 1. Both refuse a period, which can have months and days of different signs. `abs()` of the smallest
  long is out of range, so is an error.
- `dateTimeDiff('day', a, b)` is the long number of days that `a` is after `b`, counted as the days that begin between
  them in the time zone of the query, as Kusto's `datetime_diff` is, which is accepted too. The parts are `year`,
  `quarter`, `month`, `week`, `day`, `hour`, `minute`, `second`, `millisecond`, `microsecond` and `nanosecond`, and
  `a` and `b` are dates or datetimes. A time zone can be given after them, as for the other calendar functions, and
  hours and shorter parts are counted on its clock too, so an hour in India begins at half past in UTC.
  `dateDiff(unit, start, end)` is kept, and counts whole units instead: there is no whole month from 31 January to
  1 February. The part can be in any case, and a week begins on a Monday for `datetime_diff` too, unlike Kusto's.
  Decided 2026-11-27.
- Adding months to a day that the month doesn't have gives its last day: `2024-01-31 + 1M` is `2024-02-29`.
- A period and a duration don't add: `toDuration(1d) + 2h` says that a day is 24 hours. `Time + 1d + 2h` is
  allowed, as each is added to a datetime. A period of only days is compared with a duration as 24 hours a day, so
  `Age > 1d` and `24h = 1d` are true where they would be with `toDuration(1d)`, and is grouped, sorted and matched
  as a join key with the duration of its length; a period of months or years has no fixed length, so is refused
  against a duration. Decided 2026-12-19, as a term of a duration field always read a period of days so.

**Functions** are the same. Each says what types it takes, and text is only read by `to…()` and `parse…()`. Those that
take any type include `toString()`, `concat()` and `count()`. Decided 2026-11-28:

- What a function's help says it takes is what is checked: the types of its arguments are declared once, and a
  constant of another type is refused, with the cast that would make it one, as in `getYear('2024-07-01')`, which
  says to cast it with `toDateTime(x)`, and `getYear(5)`, which says to use `fromEpoch(x, 'ms')`. A boolean argument
  takes a number, of which 0 is false.
- The text functions, such as `upperCase()`, `substring()` and `stringLength()`, take a value of any type and use it
  as it is shown, as `concat()` does. The [text operators](#text-operators) take text, and `contains(a, b)` is the
  same as `a contains b`, so it ignores case, as Kusto's does. Decided 2026-11-28.
- `parse…()` reads only text. A number is made a duration by its unit, as in `x * 1s`, rather than
  `parseDuration(x, 's')`.
- `+` joins text only to text, and text joined to a null is null, as `concat()` is for leaving nulls out.
- A total, an average or a standard deviation of a column leaves text out, as it leaves out other values that aren't
  numbers.
- A multiple to round to, as in `floorTime(x, 'PT1H')`, is a duration or a period, so text is cast:
  `floorTime(x, toDuration('PT1H'))`. The checker of stage 9 fixes what is saved. An origin is a date or a datetime,
  and a date is a local midnight in the time zone that multiples are counted in, as `toDate('2024-04-01')` is the
  start of a fiscal year wherever it is.
- A query parameter is text, so it is cast too: `floor(x, toDuration(param('by')))`. A cast of a constant is a
  constant, so it can be given where a constant must be.
- Blank text is text, and not null, other than to a cast.
- Until stage 4, a value of a row of another type is an error for the row.

**Order.** Signs come first, then `^`, then `*` `/` `%`, then `+` `-`, then comparisons and the text operators, then
`not`, then `and`, then `or`. So `-2 ^ 2` is 4, and `not a = b` is `not (a = b)`. Those at one level go from left to
right. A comparison of a comparison, `a < b < c`, is refused. The ends of `x between a and b` are worked out before
any `and` after it. `not` is also a function, as in Kusto: `not(a = b)`, and `and(a, b)` and `or(a, b)` are kept. A
condition with `and` and `or` and no brackets between them, such as `a and b or c`, runs, and the checker warns of it
and offers the brackets that say what it means: `(a and b) or c`.

**One type.** The branches of `if()` and `case()`, the values of a list (`['a', 'b']`), and what is given to
`max(a, b)`, `min(a, b)` and `coalesce()` are of one type, with the widening of arithmetic. Null can be one of them.
`if(x, 1, 'none')` is refused. A date widens to a datetime at midnight in the time zone of the query, as PostgreSQL
widens a date to a timestamp, and a duration and a period aren't one type. Until stage 4, the type is that of the
constants, a mix of which is refused, and a value of a row that doesn't fit it is an error for the row. The tests of
`case()` compare numbers by their exact value whatever their types, as `=` will in stage 4, so that
`case(Price, 1, …)` matches the double 1. Decided 2026-11-28.

### Totals

| Function | Takes | Gives |
| --- | --- | --- |
| `count()` | Anything | Long, and 0 for no rows |
| `sum()` | Long, double, decimal or duration | The same type |
| `avg()` | Long, double, decimal, duration or datetime | Double for long, and otherwise the same type |
| `min()`, `max()` | A type that has an order | The same type |

Nulls are left out, other than by `count()` with nothing in its brackets. All but `count()` are null for no values. A
`sum()` of longs that goes out of range is an error, as arithmetic is, and the query reports it.


## Equality and order

| Kind | `=` | `<` |
| --- | --- | --- |
| Number | The same exact value, whatever their types, with no widening or tolerance. `5 = 5.0` is true, `0.1 + 0.2 = 0.3` and `toDecimal('0.1') = 0.1` are false, and `-0 = 0`. | By value |
| Text | The same characters | By character, so `'10' < '9'` and `'Z' < 'a'` |
| Date | The same day, or the same instant whatever its offset. A date with a datetime is midnight in the time zone of the query, so `toDate(Time) = 2024-07-01` finds the whole day and `Time = 2024-07-01` only midnight. | By time |
| Duration | The same length | By length |
| Period | The same months and the same days: `12M = 1y` and `7d = 1w` are true, and `1M = 30d` is false | Refused |
| Boolean | The same | Refused |
| IP address | The same address, however it was written. `::ffff:10.0.0.1` is `10.0.0.1`. | IPv4 before IPv6, and then by number |
| List | The same values in the same order, with nulls in the same places the same | Refused |
| JSON, XML, any | Refused: cast it | Refused |

- Text is compared as it is written, by its code points, with no normalising and whatever the language of the server.
  That is the order of the bytes of UTF-8. Ignoring case is by Unicode's simple folding, where Kusto's is for ASCII
  only. `normalise()` is for text that needs it. Lengths and positions count code points, from 0.
- A fraction with a point is a double, so a decimal that isn't a whole number is compared with `toDecimal('0.1')`.
  Comparing it with a double literal is allowed, but is warned about if they can't be equal.
- `between` and `inRange()` include both ends. `in (…)`, `in […]` and the tests of `case()` are `=` with each value,
  so the values aren't made one type first and each compares exactly. `in dictionary` is `=` with each line of the
  dictionary, read as the type of what is before it. Blank lines are not values, and a line that can't be read is left
  out and reported.
- `inSubnet(Source, '10.0.0.0/8')` tests an IP address.
- Two lists are of one kind if their values are, and compare value by value as `=` does.
- Comparing a date with a datetime isn't limited by the range of a datetime, so the midnight of `0001-01-01` in any
  time zone has its place.

### Text operators

| Operator | Does | Case | The other way |
| --- | --- | --- | --- |
| `=`, `!=` | Exactly the same, or not | Matters | `=~`, `!~` |
| `in` | One of a list | Matters | `in~` |
| `like` | The whole text matches the pattern, where `%` is any characters and `_` is one. A backslash makes either an ordinary character. | Matters | `like~` |
| `matches regex` | A match of a regular expression anywhere in the text, unless it has `^` or `$` | Matters | `matches regex~` |
| `contains`, `starts with`, `ends with` | As named | Ignored | `contains_cs`, `starts with_cs`, `ends with_cs` |
| `has` | All of the words, as [below](#data-sources) | Ignored | `has_cs` |

`not` before any of them but the first is its opposite: `Name not like 'a%'`. To order text ignoring case, use
`lowerCase()`.

`_cs` is written with no space before it. Kusto's spellings mean the same, so its users can type what they know: `==`,
`startswith`, `endswith`, their `_cs` forms, and `!` before `contains`, `startswith`, `endswith`, `has` and `in`, as
in `!contains_cs` and `!in~`. The help and the checker's suggestions use StroomQL's own. Either side being null gives
null. `x between a and b` includes both ends, and `x in (a, b)` is null if `x` is, or if it is none of them and one of
them is null, as in SQL. Until stage 7, `in` takes values in brackets only.


## Nulls

| | Result |
| --- | --- |
| Any comparison or arithmetic with null, including `x = y` when both are null, `x != 5` and `'a' + null` | Null |
| A comparison with a written null, as `x = null`, `x in (1, null)` or `case(x, null, …)` | Refused, as it is always null: use `x is null` |
| `x is null`, `x is not null` | True or false |
| `a is distinct from b`, `a is not distinct from b` | True or false: as `!=` and `=`, with two nulls the same |
| `null in (…)`, and `x in (…)` with no match and a null in the list | Null, and so is `not in` |
| `null and false`, `null or true` | `false`, `true` |
| Any other `and` or `or` with null, and `not null` | Null |
| `if(null, a, b)` | `b` |
| `concat('a', null)` | `a` |

- `where`, `filter` and `having` keep a row only if their condition is true, so `x != 5` leaves out rows with no `x`.
  Use `x is distinct from 5` to keep them.
- A field that a row or event doesn't have is null.
- A function that is given a null gives null. The exceptions are `concat()`, `coalesce()`, `if()`, `case()`,
  `max(a, b)` and `min(a, b)`, which leave nulls out, and the tests of type. `concat(null, null)` is blank, and
  `max(null, null)` is null.


## Errors

- What can be seen to be wrong is refused when the query is compiled: types that don't match, an unknown name, or a
  constant that can't be read.
- A row gives an error value if a result is out of range, it divides by zero, an `any` turns out to be of a type that
  its cast refuses, or a pattern that isn't a constant can't be used.
- `isError()`, `isNull()`, `isValue()`, `typeOf()` and `is null` see an error and don't pass it on: `is null` is false
  for one. Anything else that is worked out from an error is that error, and so is `and`, `or`, `not` or `if()` of
  one, even `false and` an error, so that a mistake is always reported. An error comes before a null: an error with a
  null is the error. What `if()`, `case()` and `coalesce()` don't need isn't worked out, so can't be an error.
- A condition that is an error keeps no row, under `not` too. The query reports how many there were, with an example.
  Rows that a data source left out, because of the rest of the condition, aren't looked at so aren't counted.
- Aggregates leave errors out and report them, so one bad row doesn't spoil a total.


## Conditions

- A condition is a boolean. `if(Count, …)` is refused: write `Count != 0`.
- `where`, `filter` and `having` take any boolean expression, with an expression on either side of an operator:
  `where toLong(Size) > Limit`. The values of `in (…)` are expressions too, so can hold commas and spaces in quotes.
- `now()`, `second()`, `minute()`, `hour()`, `day()`, `week()`, `month()` and `year()` are functions that give a
  datetime: `Time > day() - 1w`. A week starts on a Monday, as in ISO 8601 and Stroom today, for these, for rounding
  and for `dateTimeDiff()`.

### Expression trees and rules

These, with receipt rules, processor filters and conditional formatting rules, are conditions that are made of terms
and not written, so have no quotes.

- A value is read as its field's type, by the one reader, and one that can't be read is refused. A datetime can be
  written as a constant expression, such as `day() - 1w`, as can the ends of a time range. It has no fields or
  aggregates, and gives a datetime, or a date, which is its midnight in the time zone of the query. A number is not a
  datetime, so milliseconds, as in `1719820800000`, are refused with `fromEpoch(x, 'ms')` suggested. Decided
  2026-11-29.
- Everything else is as StroomQL: `=` matches case and *contains* doesn't, `!=` never matches null, and there is an
  operator to choose for anything else.
- **A conditional formatting rule** is the exception. It is on a column and not a field, and colours what a person
  sees, so it matches as a [column filter](#column-filters) does: by the column's format, ignoring case, with `!=`
  finding no value, and with `=` comparing a value that can't be read with the text shown.
- A term with no value is refused, and can't be saved or run. One that is already saved, or whose value can't be read,
  is an error, so the whole condition matches nothing, even under *not* or *or*, and is reported. *Is blank* is for
  blank text.
- The values of `in` are kept apart, so can hold commas and spaces.

### Data sources

A source works out what it can of a `where`. What it can't work out exactly it narrows, finding at least the right
rows, and Stroom checks those. So a condition gives the same rows whatever the source, other than
[`has`](#data-sources) on an analysed field, and only the work differs.

| Source | `=` on text | How |
| --- | --- | --- |
| Plan B, Data Connection, rule results, tasks, `filter`, `having` | Exact | Stroom compares |
| SQL: the Meta Store, processor tasks, annotations, index shards | Exact | The database, with a test that has case and accents beside the one that uses the column's index, as its collation ignores both |
| SQL Statistics | Exact | The database narrows, and Stroom checks the tags |
| Elasticsearch `keyword`, and a Lucene or Solr Keyword field with case | Exact | The index |
| A Lucene or Solr Keyword field that ignores case | Exact, if the value can be fetched | The index narrows, and Stroom checks |
| An analysed field: Lucene, Solr or Elasticsearch `text` | Exact, if the value can be fetched | The index narrows by the words, and Stroom checks |

The other conditions on text work in the same way. Numbers, datetimes and IP addresses are exact in every source that
has them.

- **`has` finds words**: `Message has 'failed login'`. All of the words must be there, and quotes inside it mean a
  phrase. It works on any text, anywhere, as in Kusto: a word is a run of letters and digits, and case is ignored, or
  matters with `has_cs`. On an analysed field in a `where` it is the source's own search, and the text is split by the
  field's analyser, which can find other rows than the same `has` in a `filter`. Its case is then the analyser's, and
  `has_cs` on a field whose analyser lowers case is narrowed by the index and checked by Stroom, so needs the value to
  be fetched. The help for a field says how it is analysed.
- **A condition that has to be checked is refused if the value can't be fetched**, as for an indexed field that isn't
  stored and has no extraction pipeline. This is found when the query is compiled, and the message suggests `has` in
  place of `=`.
- **A condition that the index can't narrow is allowed**, and every row that the rest of the query leaves is checked.
  `!=` on an analysed field is one, as is `=` with text that the field's analyser drops, such as `10` for an Alpha
  field. It is warned about only if nothing else narrows the rows.
- **The value that is checked is the one the query shows**, so a row never contradicts its condition. That is so for
  precision too: an index of milliseconds narrows to the millisecond, and Stroom checks the nanoseconds that are
  extracted. If only the index has the value then its milliseconds are the value. But if a pipeline has been changed
  since the data was indexed then a row whose value only matches since isn't found, as the index doesn't have it. The
  help says to rebuild an index if its pipeline changes.
- **A streamed rule** has no index, so uses the field's analyser on the event in memory. `has` then finds the same
  events as it does in a scheduled rule.
- **A source's other searches are functions** that only it has, in a `where`:
  `has(Message, 'login', 'fuzziness', 'AUTO')` for Elasticsearch's options, as names and values in turn, and
  `similar(Vector, 'text')` for vectors. They are refused anywhere else. The options of saved terms become these.
  `has()` takes only the options that keep its meaning: `fuzziness`, `fuzzyPrefixLength`, `fuzzyMaxExpansions`
  and `phraseSlop`, as its quotes say what is a phrase and it finds every word.


## Queries and filters

Rows are chosen in three ways, for different purposes, and each has rules of its own. They share the [types](#types),
the [reader](#reading-text) of each type and the [formats](#formats), and are otherwise as said here.

| | [StroomQL](#stroomql-queries) | [Quick filter](#quick-filters) | [Column filter](#column-filters) |
| --- | --- | --- | --- |
| Where | Queries and rules, and the expression trees of dashboards, processors and receipt rules | The box above a list or tree of things that Stroom holds | The box, ticks and settings of a column of results |
| Chooses | Events and rows of data sources | Things in the list | Rows of the results that have been found |
| Is for | Being saved and run again | Finding something now | Looking through results now |
| Fields | Any, by name | The list's own: those it looks in by default, or one that is named, `type:Feed` | Its column |
| Text | In quotes | Bare. Quotes keep a space in a value. | Bare. Quotes keep a space in a value. |
| With no operator | Refused | Contains | Contains, for text. Equals, for anything else. |
| Case | Matters for `=`, `in`, `like` and regular expressions, and not for `contains` and the like | Ignored, unless the match type says | Ignored, unless the match type says |
| No value, with `!=` | Not found | Found | Found |
| Functions and expressions | Yes | No | No |
| A mistake | Refused when compiled, or an error value for the row | Said at the box, and nothing is found | Said at the box, and nothing is found |
| Worked out by | The source, which narrows, and Stroom, which checks | The database or Stroom, with the same result | Stroom, from the results that are stored |

### StroomQL queries

Everything else in this record is about StroomQL. In short:

- A value's type is how it is written, `=` is exact and case matters, there is an operator for anything else, and a
  comparison with null is null, so `!=` doesn't find a field with no value.
- `where` chooses events before they are grouped, and is worked out by the [source](#data-sources) as far as it can
  be, and checked by Stroom. `filter` chooses rows after `eval`, and `having` after grouping. A condition means the
  same in all three.
- Names, types and operators are checked when the query is compiled, and what is wrong is refused with the reason. A
  saved query that no longer fits, as when a field's type has changed, is refused when it is run.
- The [expression trees and rules](#expression-trees-and-rules) of dashboards, processor filters and receipt rules are
  StroomQL that is made of terms, so have no quotes. Conditional formatting rules are made of terms too, but match as
  column filters do.
- A parameter is a value, and is never put into the text of a query.

### Quick filters

The box above a list or tree of things that Stroom holds, such as the explorer, users and groups, processors, tasks,
dependencies, annotations, properties, and the values of a column's ticks. It is for finding something by what a
person remembers of it, so is forgiving, as a search box is.

- **Fields.** Each list says which fields it has, and which of them a bare term looks in. A thing is found if any of
  those matches. `name:abc` looks only in that field. A name that isn't one of the list's fields is part of the value,
  so `12:30` and `http://host` need nothing more. Names ignore case, and the help of the box lists them.
- **Terms.** Spaces separate terms, and every term must match. `and`, `or`, `not` and brackets combine them, with
  `not` first, then `or`, then `and`, as in Splunk's search bar, and a space is the same as `and`. So `a b or c` and
  `a and b or c` are both `a and (b or c)`. StroomQL is the other way about, as its expressions are. Quotes, single or
  double, keep a space in one value, as in `"failed login"`, and do nothing else, so `"5"` is `5`.
- **Match types** are the first characters of a term.

| Typed | Finds |
| --- | --- |
| `abc` | Contains `abc` |
| `=abc` | Equals `abc`, with `*` and `?` as wildcards |
| `^abc` | Starts with `abc` |
| `$abc` | Ends with `abc` |
| `/a.c` | Has a match of the regular expression anywhere |
| `~abc` | Has the characters in order, with anything between: `xaxbxc` |
| `?ABC` | Has words that start with them: `AlphaBravoCharlie` |
| `>5`, `>=5`, `<5` and `<=5` | Is after or before the value in order |
| `!` before any of these | Doesn't match it. `!=abc` is not equal. |
| `==abc`, `=+abc`, `=^abc`, `=$abc` and `=/a.c` | Equals, contains, starts with, ends with and the regular expression, with case |
| `\=abc` | Contains `=abc`, as `\` makes the next character part of the value |

- **Case** is ignored unless the match type says, and accents are not. A list gives the same result whether the
  database or Stroom filters it, so where the database's collation ignores accents it is given an exact test as well,
  as a [data source](#data-sources) is.
- **Types.** A field of a list has a type, such as text, long, datetime, duration, user or document. Equals and order
  compare values, so what is typed is read as the field's type by its [reader](#reading-text): `created:>2024-07-01`.
  The other match types look at the text that the list shows. A user or a document is its name.
- **What can't be read** as the type of a named field is said at the box. In a bare term, a field whose type can't
  read the value doesn't match, so `=abc` looks in the text fields and not in a number.
- **No value.** A field with no value matches nothing, and so `!` before anything finds it, as it reads "doesn't
  contain".
- **Not the language.** There are no functions, expressions, casts or parameters, and no `in`, `between` or
  dictionaries.
- **A mistake**, such as a match type that a field can't do, is said at the box with what it can do, and the list
  shows nothing until it is put right.

### Column filters

The filters of a column of a table of results, on a dashboard or in a query: the box below its heading, the ticks of
its values, and the include and exclude of its settings. A row is shown only if every filter of the table matches it.
Conditional formatting rules read a column's values as these do, as [above](#expression-trees-and-rules).

The box and the ticks choose from the results that are stored, after grouping. So totals are filtered and not changed,
and changing them doesn't run the search again. [Include and exclude](#include-and-exclude) are different.

**The box** has the terms and match types of a [quick filter](#quick-filters), on its one column and with no names of
fields. It differs from StroomQL in these ways and no others.

| | |
| --- | --- |
| Quotes | None are needed, other than to keep a space in a value, as spaces separate terms. What is typed after the match type is the value. |
| Operators | The [match types of a quick filter](#quick-filters). With none, text contains what is typed and anything else is equal to it. |
| Type | The column's format, if it is Number, Date Time, Duration or Text. It says how to read what is typed and the values too, [below](#formats): by the format's own pattern first, so a person can type what they see, as `>01/07/2024` on a column shown as `dd/MM/yyyy`, and then as a literal is written. With a General format it is the type of each value, so `5` is text against text and a number against a number. Either way, a number that is typed is read as a double when it is compared with a double, and otherwise as a decimal, so `0.1` finds either and `>2.5` works on whole numbers. |
| What can't be read | `=` and `!=` compare it with the text of the value, so `N/A` finds `N/A`. `>` and the like are a mistake, said at the box. |
| Order | `>` on a text column is in the order of text, ignoring case, so it needn't be a run of the column when it is sorted, which is exact. Give it a Number format, or cast it, to compare numbers. |
| Case | Ignored, unless the match type says |
| Wildcards | `*` and `?` in the value of `=` and `!=`, against the text of the value. A value with one is compared as text, and `\*` and `\?` are the characters. |
| Not equal | Shows rows with no value too, as `is distinct from` does |
| Lists, JSON, XML and errors | Compared as the text of the value, whatever the column's format |
| Blank | No filter |

The text of a value is what is shown in the column, with its format.

**The ticks** list the values that the column has, as it shows them, with no value as one of them, and a
[quick filter](#quick-filters) of their own over that text. A row is shown if its value is ticked, compared exactly as
text.

#### Include and exclude

Lines of regular expressions, and dictionaries, in a column's settings. A value is kept if an include line has a match
anywhere in it, or there are none, and no exclude line does. Case matters, and `${param}` is replaced in the text
first, as these are patterns and not values. A dictionary's lines are whole values, with `*` as a wildcard, as today.

They act on values as they are found, before grouping, so they change totals and need the search to run again. They
look at the text of a value with no format, and no value is empty text. In StroomQL they are a `where` with
`matches regex`, or a `filter` for a column of `eval`, and the help says so. They can't be set on a column that
totals, such as `count()`, which has no value before grouping, and the help points to the box, or to `having`, as
Kusto and Splunk filter after `summarize` and `stats`.

### Formats

How a column's format reads a value, for column filters, conditional formatting rules and sorting. What it can't read
is as a null.

| Format | Reads |
| --- | --- |
| General | Every value as it is |
| Text | Every value as the text it is shown as |
| Number | Numbers as they are, and text as a decimal, or a double if it doesn't fit one. |
| Date Time | Dates and datetimes as they are, and text by the format's pattern, or else as a datetime |
| Duration | Durations and periods of days, and text by the format's form, such as a clock, or else as a duration |


## Sorting rows

As `<`, and then:

- A sort is ascending unless `desc` is given, as in SQL and Splunk, where Kusto's is descending.
- Nulls are first ascending and last descending, as if they were the smallest value. `nulls first` and `nulls last`
  change it.
- Values that have no `<` are put in order so that they have a place: false is before true, periods are by months and
  then days, lists are by their values, and JSON and XML are by their text.
- A column of `any` is in order of type first: boolean, number, date, duration, period, IP address, text, list, JSON
  and XML. Errors are always last, whatever the direction, after the nulls if they are last too, in order of their
  messages, so that they never push the values a sort is for down the table.
- A column's [format](#formats) says how to read its values, if it has one. What can't be read is with the nulls.
- Text is by its code points, so `Z` is before `a`. `sort by Name ignoring case` ignores case, as
  `sort by lowerCase(Name)` does, and so does a dashboard's sort saved before a sort could say.


## Grouping and joining

- Values are the same if they are `=`, or are JSON or XML with the same text. Where types meet, in `any` or in the
  keys of a join, long `5` and double `5.0` are the same, and text `'5'` and number `5` are not.
- A date and a datetime are never the same here, as which instant a date is depends on the time zone of the query.
- Nulls are one group, and so are errors with the same message. `countUnique()`, `countDistinct()` and `dcount()`
  leave both out.
- A join never matches nulls or errors. Blank text is a value, so does match. Keys of different kinds are refused, as
  is a date with a datetime, where both types are known when the search starts; a key whose type isn't known, as a
  field of a source that declares no types, never matches a key of another kind, and a warning says so once for
  each join line.
  Decided 2026-12-17, in place of refusing `any` with anything but `any`, which would refuse every join on a source
  whose fields have no declared types.
- Lists are the same if each of their values is.


## Precision and storage

- **Precision is not part of a type.** Every datetime and duration is compared, grouped and worked out to the
  nanosecond, whatever it came from. One from milliseconds has zeros.
- **Digits that don't fit are cut off**, and never rounded: those of a datetime towards the earlier time, so that a
  value doesn't move into the next second, day or window, and those of a duration towards zero. That is so for text
  with more than 9 digits, and for a store that holds fewer.
- **A value that is out of range** is null from a cast, refused as a literal and an error from arithmetic.
  `9999-12-31` and `0001-01-01`, which data often uses for never or no date, are in range.
- **A store can declare a lower precision**, and can have a narrower range. What is read from it is what it stored, so
  a value with finer digits is never equal. A value that is outside its range isn't stored, and is reported.

| Where a precision is declared | |
| --- | --- |
| Plan B time keys | Day (2 bytes), hour (3), minute and second (4), millisecond (6) or nanosecond (8), as now |
| Lucene date fields | Milliseconds as now, or nanoseconds from 1677 to 2262, in 8 bytes either way |
| Elasticsearch | Its `date` is milliseconds and its `date_nanos` is nanoseconds |
| SQL | As the column |
| Times that Stroom keeps of its own, such as `now()`, and times picked in the user interface | Milliseconds |

### Stored values

In results, Plan B values and messages between nodes. Each has a byte for its type before it.

| Value | Bytes |
| --- | --- |
| Null, boolean | 0, 1 |
| Long, double | 8 |
| Decimal | 1 of scale, 1 of length, and the digits as a whole number in as few as it needs, up to 16 |
| Date | 4 |
| Datetime | 8 of milliseconds as before, or with a part of a millisecond 8 for microseconds and 9 for nanoseconds |
| Duration | 8 of milliseconds as before, or with a part of a millisecond 8 for microseconds and 10 for nanoseconds |
| Period | 8: months and days |
| IP address | 1 of length, and 4 or 16 |
| Text, JSON, XML, error | Its own |
| List | The type and number of its values, and then the values |

- The numbers of types that are stored now are kept, so old data is still read: type 6, a date of milliseconds, is
  read as a datetime, type 10 as a duration, type 14 as a period, and a byte, short, integer or float as a long or a
  double. New values have new numbers.
- **Each value has one form**, so that rows are grouped by their bytes. A decimal has no zeros at its end, `-0` is
  `0`, and an IPv4 address is never in its IPv6 form. Where number types meet, in `any` or in the keys of a join, a
  double or a decimal that is a whole number and fits a long is keyed as a long, and one of any other value is keyed
  as a decimal if it fits that exactly.
- **A value that could be stored before keeps its bytes**, so a datetime or duration of whole milliseconds, a
  number and text are stored as they always were. Their bytes are also who they are: the keys of Plan B's hash and
  UID lookups, the keys of the groups that table builder rules store, and what the hashes of distinct counts are
  made from. New bytes for the same value would give Plan B a second key, split a group in two and count a value
  twice. Decided 2026-11-26.
- Stored values don't have to sort by their bytes. [Sort tables](#sort-tables) will do that, in an issue of their
  own; until then a result held in LMDB is sorted in memory.
- A datetime or duration with a part of a millisecond has a byte before it that is not the number of a type, and is
  compact: a datetime is 39 bits of the seconds since the start of year 1, a bit that says whether there is more, 10
  bits of milliseconds, another such bit, 10 of microseconds, another, and 10 of nanoseconds, filled with zeros to a
  whole byte. It ends as soon as the rest is zero. A duration is the same with 40 bits of seconds, offset so that it
  can be negative. A prototype of this was tested on 300,000 of each: every value has one form, which marks its own
  end.
- In LMDB, which packs entries into pages with no compression and rounds each to an even length, 2 bytes fewer for a
  datetime was measured to save 0% to 7% of a row, which is too little to give up the keys that are stored.

### Sort tables

Not built with this record: decided 2026-12-17 to be an issue of its own, as it needs testing and profiling. What was
decided for it is kept here.

The results table holds rows in no order, with values in their stored form. A sort is a table of its own, written
when the sort is asked for, so the sort can be changed after the results are collected and the results are never
written again. A page of sorted rows is a range of the sort table.

- Its key is the sort columns, each in a form whose bytes sort as its values do, and then the key of the row in the
  results.
- **Each sort column has its full width**, by its type: 9 bytes for a datetime, 10 for a duration, 8 for a long or a
  double, and so on. In a column of `any`, numbers need a form in common.
- Text has no greatest length, so can't have a full width. It is followed by a mark that sorts before any character.
  An LMDB key is limited to 511 bytes by default, so long text is cut short. The columns after text that is cut are
  left out of the key, and rows whose keys are then the same are put in order from their values in the results.
- A column's first byte is the place of nulls, and of the type in a column of `any`. The bytes of a descending column
  are inverted.
- A column's format is applied when the key is made.
- Each sorted column has a table of its own, keyed by group, then time where rows are keyed by time, then the
  column, then the row. A sort on several columns reads its first column's table and puts runs of equal values in
  order by the others in memory.
- It is written when a request needs it, while results arrive as well as after, and written again at a request if
  rows have been written since. A read of a time range merges the table's runs for the times in it.
- A column whose value comes from other rows, as a group's `first()` of its children, is sorted in memory, as
  are the sorts of a table that asks for annotation fields, whose values are filled in as rows are read and can
  change at any time.
- The tables are in an LMDB environment of their own beside the results, as the results' only write transaction is
  held while results arrive. A fetch makes and reads its tables in one read of the results.
- A read of a time range with more than 1,000 runs, as an ungrouped analytic table can have, is sorted in memory.
- A JMH benchmark compares tables with sorting in memory, by time to the first and a later page, time to make a
  table and heap allocated, for 10k, 100k and 1M rows, grouped and not.
- The latest few are kept for a set of results, by a setting, and the one that was used longest ago is dropped. A
  table is never read backwards, as errors are always last and nulls can be put first or last.


## Why

Each rule with what it follows. Facts with no source are general knowledge that has not been checked.

| Rule | Follows | Differs from |
| --- | --- | --- |
| Types don't mix | PostgreSQL, which took out its automatic casts to text as they "too often caused surprising behavior" [1]. Trino: "will not convert between character and numeric types" [2]. Kusto refuses, with "Cannot compare values of types string and real" [3]. | MySQL, where `0 = 'x6'` is true [4]. Splunk, which chooses for each pair of values [5]. |
| Quotes are text | Kusto, which has brackets for names [6]. ES\|QL, which has backticks [7]. | BigQuery [8] and ES\|QL [9], which read quoted text as a date next to a date |
| Null | PostgreSQL [10], MySQL [11] and SQL Server [12] | Kusto: `null != 5` is true [13] |
| Exact equality of text | Kusto: `==`, and `=~` to ignore case [14] | Splunk's `search`, and MySQL, which ignore case [11] |
| Exact equality of numbers | Python, which compares `Decimal` with `float` exactly | PostgreSQL and BigQuery, which widen to a double |
| Casts give null | Kusto [15], Trino's `try_cast` [2] | PostgreSQL's cast fails the query |
| Longs | Kusto [16] [17]. Out of range is an error in PostgreSQL [18]. | SPL and JavaScript have one number type. SPL2 has `int` and `long`, and `5` is an `int`. |
| `5 / 2` is 2.5 | MySQL, to lose nothing without being asked | Kusto: `1/2` is 0 [17], PostgreSQL |
| A fraction is dropped by a cast of a number, and not of text | Kusto, for numbers [19]. PostgreSQL refuses text with a fraction as an integer. | PostgreSQL, which rounds a number |
| A float is read by its shortest text | None | PostgreSQL, which widens it exactly |
| `2024-01-31 + 1M` is `2024-02-29` | PostgreSQL and Java | PHP, which runs over |
| A list equals value by value | PostgreSQL | Kusto, where it has to be cast |
| No NaN or infinity | MySQL. Out of range is an error in PostgreSQL [18]. | PostgreSQL, which has both [18], and Kusto |
| Escapes | Kusto [20] and ES\|QL [7], both with a raw form | PostgreSQL has none in plain quotes [21] |
| Number forms | PostgreSQL, other than `5.` [21] | Kusto, which has no separators on its page [16] |
| Dates have no quotes | None: Kusto has `datetime(2024-07-01)` [22] | |
| Datetimes are 1 ns, years 1 to 9999 | The range of Kusto [22] and BigQuery [8]. Java's `Instant` [41] and Grafana's server [42] have 1 ns, as do OpenTelemetry's timestamps [30]. | 64 bits of nanoseconds, as ClickHouse at its finest [28] and Elasticsearch's `date_nanos` [29], only reach 1677 to 2262. Kusto: 100 ns. PostgreSQL [23] and BigQuery: 1 µs. |
| One precision | Kusto, Java | Trino: `TIMESTAMP(p)` [31]. ClickHouse: `DateTime64(p)` [28]. |
| Digits are cut off | ClickHouse, for whole seconds [32] | Trino, which rounds [31] |
| A date type | PostgreSQL [23], Trino [31], Parquet [33] and Iceberg [34] | Kusto, where `date` is `datetime` [35] |
| A date widens | BigQuery: `DATE` to `DATETIME` [8] | |
| No time of day | Kusto, where `time` is `timespan` [35] | PostgreSQL, BigQuery and Trino |
| Long and double | BigQuery, where the smaller names are all `INT64` [36] | Kusto: int, long and real [35] |
| Decimal | Kusto: 128 bits [37]. BigQuery and Trino: 38 digits [36] [31]. It widens to double in BigQuery and PostgreSQL. | |
| Bytes that sort, in sort tables | FoundationDB's tuples [43] and CockroachDB's keys [44] | |
| Names: case matters, and an unknown one is refused | Kusto [6] | SQL ignores case unless a name is quoted |
| `any` has to be cast | Kusto's `dynamic` [40] | |
| One type for `if()` | PostgreSQL and Kusto | |
| Totals keep their type | BigQuery | PostgreSQL, where the sum of longs is numeric |
| Row errors are values | None of them: it is so that one bad event doesn't stop a search | PostgreSQL, which fails the query |
| Text by code points | PostgreSQL in its C collation and Java. Kusto's docs don't say. | Language-aware collations. Splunk, which sorts text that looks like a number as a number. |
| IPv4 in IPv6 is IPv4 | Trino, which holds both in one form | PostgreSQL keeps the two apart |
| `date - date` is a period | BigQuery: an interval | PostgreSQL: a whole number |
| JSON by brackets, then cast | Kusto's `dynamic` [40], PostgreSQL's subscripts | Kusto also has dots |
| Lists count from 0 | Kusto, JSON | SQL counts from 1 |
| IP address | PostgreSQL [38], Trino [31], Elasticsearch [39] | Kusto and BigQuery list none |
| List and JSON | PostgreSQL and BigQuery have both [36] | Kusto has `dynamic` for either [40] |
| No UUID or bytes | | PostgreSQL and Trino have both |
| Time zone of the query | PostgreSQL's session [23] | Kusto: always UTC [22] |
| Dates and numbers don't mix | PostgreSQL: "Comparing a date to an integer should be (and now is) rejected" [1] | |
| Duration literals | Kusto: `1.5h` [24] | It has no weeks, months or compounds [24] |
| Periods have no order | Java's `Period` | PostgreSQL's `interval`, with a month as 30 days |
| Conditions are booleans | PostgreSQL and Kusto | MySQL |
| `like` has `%` and `_` | SQL and Splunk's `like()`. Kusto has no `like`. | Elasticsearch, and Splunk's `search`: `*` and `?` |
| `contains`, `starts with`, `ends with` and `has` ignore case, with `_cs` to match it | Kusto. Splunk's `search` ignores case. | PostgreSQL, and Splunk's `like()` |
| `has` works on any text | Kusto | Elasticsearch's `match`, which is for analysed fields |
| Any number but 0 is true | Kusto, Splunk and PostgreSQL | |
| A sort is ascending | SQL and Splunk | Kusto, which is descending |
| `mon` is a month | Splunk | Kusto, which has no month |
| Kusto's spellings of text operators are accepted | Kusto | |
| `abs()` and `sign()` | Kusto and SQL, and Splunk for `abs()` | |
| `dateTimeDiff()` counts the boundaries between | Kusto's `datetime_diff` | |
| A double has an exponent outside 0.000001 to 1e21 | JavaScript and JSON | Java, from 0.001 to 10,000,000 |
| A week starts on a Monday | ISO 8601 | Kusto's `startofweek` and `datetime_diff`, and Splunk's `@w0`, which start on a Sunday |
| A clock is read as a duration | Kusto's `totimespan()` | |
| `has` with words needs all of them, anywhere | Splunk's words, and Kusto's `has_all` | Elasticsearch's `match_phrase` |
| Grammars in ANTLR 4 | Trino, Spark SQL and ES\|QL | Stroom today, whose parser is written by hand. PostgreSQL uses Bison. |
| `=` is exact for every source, and `has` is the index's own search | ES\|QL, where text fields without a full-text function "are case-sensitive and need to match the full string" [45] and `:` is for full text [46]. Kusto: `==`, and `has` for its term index [14]. Trino doesn't send conditions on text to MySQL, which may ignore case [47]. | Elasticsearch's own queries, where `match` is usual for a text field |
| What the index can't narrow is checked row by row | Kusto, which scans the column [14] | |
| Nulls in order | Kusto [25] | PostgreSQL, the opposite [26] |
| Data with no offset is UTC, in casts and in `parseDateTime()`, unless a zone is given, and what the author wrote is in the time zone of the query | Kusto's `todatetime()` for data, and Splunk's `strptime()`, which uses the zone of the user, for what is written | Kusto, which is UTC for both, and Splunk, which is the user's for both |
| Quick filters and column filters find no value for `!=` | Spreadsheets | SQL, and Splunk's `search`: `!=` leaves them out but `NOT` doesn't [27] |
| A box with a mistake shows nothing | Kusto and SQL, where a query with a mistake gives no rows | Grids that keep the last good result while typing |
| Boxes ignore case and not accents | Kusto's `=~` and `contains`, which ignore case only for ASCII, and Elasticsearch's standard analyser | MySQL's default collation and Windows search, which ignore accents |
| Spaces in a box separate terms that must all match | GitHub's and Google's search, and Splunk's `search` | Spreadsheets' column filters, where what is typed is one value |
| `not`, then `and`, then `or` in StroomQL | Kusto, SQL, Splunk's `eval` and `where`, and XPath | Splunk's `search`, where `OR` comes before `AND` |
| `not`, then `or`, then `and` in boxes, with a space as `and` | Splunk's `search` and Google's search | StroomQL, Kusto and SQL |
| A warning for `and` and `or` with no brackets | Linters, such as ESLint's `no-mixed-operators` | Kusto and SQL, which say nothing |
| Include and exclude are kept, before grouping | Stroom's saved dashboards | |


## How Stroom differs today

Measured on this branch by evaluating about 100 literals, 9 casts of about 75 values, every pair of 27 values with
four comparisons and of 16 with four operators, and about 60 conditions, and by reading the code of the data sources.

| Today | By these rules |
| --- | --- |
| **Writing** | |
| `2024-07-01` is `2016` | A date |
| `5` is a double, and `9007199254740993` is rounded | A long |
| `true`, `null`, `.5` and `PT1H` are fields' names | `true`, `null` and `.5` are values. `PT1H` is an unknown name. |
| `1h30m` and `1.5h` are refused in expressions | Durations |
| `now() - 1d2h` is allowed in conditions and time ranges | `now() - 1d - 2h` |
| `'a\nb'` is `anb` | A new line |
| `where X = apple` is text, `where 'X' = 5` is the field and `having Y > Nothing` adds a column | A name, refused, refused |
| `having Elapsed > 1h` is refused, and `'1h'` is a duration if the column's format is Duration: issue 6115 | A duration, and text that is refused |
| `where X is null` is refused, and `= null` is the text | Works, and is null |
| `in (-1)` is refused, and `in ('a b', 'c,d')` is split at the comma and the space | Works, and is two values |
| A condition's value has no type, so `5` and `'5'` are the same | It has the type it is written with |
| **Casts** | |
| `toLong(X)` of text is 3600000 for `1h` and 60000, a minute, for `1M`. `toLong()` of a datetime is milliseconds. | Null, null and refused |
| `toLong(X)` of `1e3` is an error, though `toDouble(X)` is 1000 | 1000 |
| `toInteger(1e10)` is 2147483647, and `toInteger('9223372036854775808')` is -1 | There is no `toInteger()`. `toLong(1e10)` is 10000000000, and text that doesn't fit is null. |
| For text, `toBoolean(X)` of `a` is false, `toLong(X)` of blank is an error and `toDate(X)` of blank is null | Null |
| `toDate(5)` and `toDuration(5)` are milliseconds | Refused |
| **Operators** | |
| `'5' + 5` is `55` | Refused |
| Whole numbers become doubles, so adding one to the largest long gives 9223372036854776000 | An error, and refused if it is seen when compiled |
| `1h + 5`, `1d + 5`, a datetime and a number, and `1 / 1h` work | Refused |
| `null() + true()` is null and `true() + null()` is an error | Refused |
| **Types and precision** | |
| Datetimes and durations are milliseconds. Plan B's time keys can be nanoseconds, but come back as milliseconds. `1ns` is refused. | Nanoseconds |
| Datetimes go to the year 292 million | 1 to 9999 |
| There are six number types, and `5.0` of a float is not a double | Long, double and decimal |
| A database's `DECIMAL` with a fraction is a double | A decimal |
| A field with many values is text with commas in | A list |
| Addresses are text, other than in Elasticsearch, where the field type is IPv4 | IP addresses |
| A database's `TIME` is text | A duration since midnight |
| **Comparing** | |
| `'apple' > 5` and `'apple' < true()` are true, and `'5' = 5` and `1 = true()` are true | Refused |
| `'10' < '9'` is false and `'10' < '9a'` is true | Both true |
| `2024-07-01T00:00:00Z > 1h` and `1h = 3600000` are true | Refused |
| A float and a double are equal within a millionth, and `-0.0 = 0` is false | Exact, true |
| A float of 0.1 is shown as `0.10000000149011612` | `0.1`, as it is read as the double that is nearest to its shortest text |
| `null() = null()` and `null() != 5` are true | Refused, and null for values that are null |
| `1d = 24h` is true | Refused |
| Text compares with case in expressions, and without in conditions, where `=` has wildcards. `in` has case. | Exact in both |
| `if('a', 1, 2)` is 2, and `if(null(), 1, 2)` and `not(null())` are null | Refused, 2, null |
| `case('5', 5, …)` is not a match, and `inRange(null(), 1, 2)` is an error | Refused, refused |
| **Rows** | |
| Nulls are last ascending, text ignores case, and text that can be read as a number is in its order | First, exact, text order |
| Long `5` and double `5` are two groups, and joins compare text and don't match blanks | One group, by value, match |
| **Data sources** | |
| `=` on an analysed field finds its words in any order and case, on a Keyword field has wildcards, and in SQL ignores case and accents | Exact. `has` is for the words. |
| `!=` matches a row with no value in memory and in Lucene, Solr and Elasticsearch, fails in `ExpressionMatcher` and doesn't match in SQL | Doesn't match |
| `is null` is dropped by Lucene, Solr and Elasticsearch: issue 5914 | Works |
| `not (x != 5)` matches nothing in Lucene: issue 5915 | As `x = 5` where there is a value |
| `<` in a Lucene float field never matches a negative number or zero | Matches |
| A term with no value is dropped, so a receipt rule of only that term matches everything | Matches nothing, and is reported |
| Extraction reads `5d` and `0x1p3` as doubles, CSV refuses them, and neither trims in the same way | One reader |
| **Filters** | |
| Column and dashboard filters compare datetimes and durations in milliseconds, so a term with a part of one is refused, and a value with a part of one is compared by its millisecond | To the nanosecond, in stage 6 |
| In a quick filter, a space comes after `or` and `and` before it, so `a b or c` is `a and (b or c)` and `a and b or c` is `(a and b) or c` | Both are `a and (b or c)` |
| `and`, `or` and `not` in `eval` and `select` are only functions: `and(a, b)` | They are operators in every clause, and the functions are kept |
| The boxes of the Elasticsearch index's fields, the picker of a query's columns, key bindings and the floor map match a lower-case `contains` in the browser, so have none of a quick filter's syntax | As every other quick filter, read by the server |


## Getting there

Decided 2026-11-25, and the stages revised 2026-11-26.

- **One language.** There is only the new one, in the next major version, with a checker. It lists every document that
  doesn't compile or may mean something else, and offers the fix where it is certain, such as taking the quotes off a
  date, or making `=` on an analysed field `has`. A rule that doesn't compile is stopped and reported, and is never
  run differently without anyone knowing.
- **Issue 4047.** This is part of it, and it isn't merged until this is built.
- **The filter rules on this branch**, which are not committed, are set aside as a patch, for what column filters
  need. The fixes with them that hold under any rules are to be committed first.
- **All the types** are part of this, including decimal, IP address, list and JSON.
- **Grammars in ANTLR 4.** StroomQL, quick filters and column filters each have a grammar, which is what they are. The
  two filters share the rules of a term and its match types, and a column filter has no names of fields. Today's query
  model can't hold what this record decides, as its terms are a field, a condition and text, and it has no `like`,
  `has`, `=~` or `is distinct from`. So the model changes, to typed values, expressions on either side and the new
  conditions, and what is saved in dashboards, processor filters and rules is moved to it. Mistakes are reported in
  words of this record, with where they are, by an error strategy of Stroom's own and not ANTLR's. The grammars are in
  `stroom-query-language`, and are only run by the server.

Each stage is reviewed and committed on its own, with the build and its tests passing after each. From stage 3, saved
content can change its meaning, so the branch isn't run against real content until stage 9. The help and
`BREAKING_CHANGES.md` are written in each stage, for what it changes.

0. ANTLR 4, with its Gradle plugin, and the test that runs the table of cases.
1. Every type, decimal and IP address included, with its precision, its storage and its one reader. `TimeLiteral`
   becomes the reader of durations and periods, with `mon`. Data with no offset is read as UTC, and what the author
   wrote, literals and text given to functions in the expression and as query parameters, in the time zone of the
   query, with the help and the changelog.
2. Casts, functions and arithmetic. It starts by making datetimes and durations not numbers, as they have had
   milliseconds as their numeric value since milliseconds were all they held: they have no numeric value, code that
   stores milliseconds, such as an index of them, asks for them by a name that says it cuts off any part of one, and
   `toEpoch()`, `fromEpoch()` and multiplying or dividing by a unit are how a query makes them numbers and back. Decided
   2026-11-26. Then the rest of the casts, functions and arithmetic, with `abs()` and `sign()`, and how values are
   shown, with the clock form of the Duration format. Until stage 4 a mix of types is an error for the row, as it can't
   yet be refused.
3. The grammar of StroomQL, with entry rules for a query, an expression and a date term. It replaces the tokeniser and
   the code that groups its tokens in `SearchRequestFactory` and `JoinLineParser`, and `ExpressionParser` for `eval`,
   `select`, `having` and the columns of dashboards, `DateExpressionParser` for time ranges and date terms, and the
   completion of `QueryServiceImpl`, which reads a query that is only part written. It has the literals, the names,
   Kusto's spellings and `like` with `%`. The query model changes, and what is saved is moved to it. A checker lists
   what no longer compiles, without changing it. The old tokeniser stays for the filters. The editor's colouring,
   `mode-stroom_query.js`, is its own copy of the rules of tokens, in the browser, so is brought up to date by hand.
   It is in the Ace folder, which needs approval to change. Built in six tasks: 3a the grammar of expressions, built
   2026-11-28, 3b date terms, built 2026-11-29, 3c queries on today's model, built 2026-12-07, 3d the new model and the
   move of what is saved, in tasks 3d1 the model, built 2026-12-07, 3d2 StroomQL writing literals and condition
   items, with their working out for each row, built 2026-12-07, 3d3 receipt rules, built 2026-12-08, 3d4 the browser, built 2026-12-08, 3d5 any Flyway migration, none needed (2026-12-08), 3e completion and the editor's colouring, built 2026-12-08, and 3f the checker, built 2026-12-08. Until 3d a condition that
   today's model of terms can't hold, which isn't a field compared with a value, is a hidden column in `filter` and
   `having` that a term tests for `true`, and is refused in `where`, as is a name on the right, until 3d2 makes it
   a condition item; and a value of `in`
   with a comma or a space, or none, is refused, as the model can't tell it from two.

   The model of 3d, decided 2026-12-07:

   - **A condition item.** A condition that isn't a field compared with a value, as `lowerCase(UserId) = 'a'`,
     `x is distinct from y` or `Name like 'a%'`, is a third kind of item, beside the operator and the term, that
     holds the condition as StroomQL text and is read by the grammar on the server. Terms stay a field, a condition
     and a value, so what reads terms, and the editor of terms, carry on. A source that can't search by a condition
     item works it out for each row, or refuses it until stages 4 and 5.
   - **Typed values.** A term's value is saved as a StroomQL literal, as `'text'`, `10`, `2024-01-01T00:00:00Z`,
     `1h`, and `('a', 'b')` for `in`, under a new property, so that its type is part of it and a value of `in` can
     have a comma or a space. The old getter of the value gives the plain text that readers read today, so they
     change only in stages 4 and 5.
   - **Old values stay untyped.** A saved value is plain text, as `10`, and what is saved doesn't say the type of
     the field, so neither a reader of the JSON nor a migration can tell `10` from `'10'`. An old value is kept as it
     is, as untyped, and read by the type of the field when it runs, as today. A term becomes typed when it is saved
     by the editor of stage 5, or by the checker of stage 9, which know the source.
   - **Moving what is saved.** The readers of the JSON take the old form, as `QueryField` and
     `ConditionalFormattingRule` do, and the new form is written when it is next saved; imports and clients of the
     API that send the old form keep working. A Flyway migration rewrites what is saved where it can be moved with
     certainty; as old values stay untyped, that is only a change of the shape of an item, if any.
     Stage 3 changed no shape: a term with plain text is saved as it was, with `value`, and `literal` and the
     `condition` item are new and optional, so nothing saved needs moving and 3d5 has no migration (2026-12-08). A
     date term's datetime in quotes isn't moved either, as the quotes may be text the author meant; it is a breaking
     change to review.
   - **Receipt rules** are sent to proxies in the old form, as an older proxy can't read the new one, and a receipt
     rule that needs the new form is refused when it is saved or imported, until stage 5 moves receipt rules. A
     disabled item changes nothing, so isn't refused, and a disabled condition item is left out of what proxies get.
     A rule that was imported with a condition item before imports were refused is left out of what proxies get,
     with the reason logged, as sending a part of it would match what the rule doesn't; Stroom's own receipt keeps
     it, as it can work out condition items, and leaving out a rule that rejects would let what it rejects through
     to the rule after it. Most of this was built with 3d1, and the rest with 3d3. The editor of 3d4 writes plain
     values for the terms of receipt rules, so that they can still be saved.
   - **The checker, 3f**, built 2026-12-08: an administrator runs it from System Info, as `stroomql-checker` with
     the parameter `check=true`, so that asking for all system info doesn't run it, and it changes nothing. It reads, as the processing user, the query, time range, conditional formatting rules and
     selection filter of each query document, analytic rule and report (not a rule written in Sigma); each dashboard's
     time range, the expression and selection handlers of each query pane, each table's column expressions,
     formatting rules and selection filter, each table filter's rules, and each embedded query; the filter of each
     view; each data retention and receipt rule; and the expression and time range of each processor filter that
     isn't deleted. Queries are read as a search reads them, but one that uses `param()` only by the grammar, as
     its parameters have values only when it is run; column expressions are read as a table reads them, and each
     date term and end of a time range by `DateExpressionParser`, in UTC. A term is a date term if its field is a
     date: of the data source, as its fields are looked up once each, failed or not, or of the columns, where a Date
     Time column is a date, or of the receipt rules' own fields; and if its condition reads its value as dates, as
     `=`, `>`, between and in do, and contains and matches regex don't. A literal, a condition item, a term that is
     disabled or under a disabled operator, or in a disabled selection handler or formatting rule, and a value with
     a parameter, as `${from}`, aren't read, as each is read when it is used or saved. As a search refuses them, a
     between term needs two dates, the first before the second, and a date term of a tree can't have a part of a
     millisecond, as it is compared in milliseconds; an end of a time range can. The query selection handlers of an
     embedded query are of the data source of its query, or of the query document it refers to, and a table filter
     can filter the table of an embedded query. A document that can't be read, or whose parts can't be given, is an
     error of its own, and the rest are still read.
     Each finding has the document's type, name and UUID, where in it the part is, as `Pane 'Events', column
     'Count'`, and the reader's message. It is an error if it doesn't read, and a warning if it has `and` and `or`
     with no brackets between them, which says the brackets that it reads with. A quoted date term is refused by
     the reader, and the checker says to take the quotes off if it reads without them. Content templates have only
     text fields, so have no date terms to read. Each module gives what it saves through a
     `SavedQueryContentProvider`, so stage 9 can fix what is found in the same places.
   - **Completion and colouring, 3e**, built 2026-12-08: the help that the editor offers reads the query as far as
     it is typed with the lexer of StroomQL, in `QueryHelpTokens`, so that a word is read as the grammar reads it,
     and keeps its rules of which clause can come next. `sql` is a keyword only after the data source of `from` or a
     join, `dictionary` only after `in`, and a text operator, as `!contains`, is a condition. The colouring,
     `mode-stroom_query.js`, has its words and literals in tables that `TestStroomQueryMode` checks against the
     lexer: each word of the lexer is coloured as a keyword, an operator or a value, unless it is the name of a
     function, as `contains(` is, the words that mean something in one place, as `within` and `desc`, are names to
     the lexer and coloured as keywords only in their places, and each literal is coloured as far as the lexer reads
     it, as the type it reads it as. Keywords ignore case and units don't, as in the lexer. A literal that is refused
     for what comes straight after it, as `07` or `1D`, is coloured as wrong. The help reads `is distinct from` as a
     condition, `dictionary` after each spelling of `in`, offers nothing while text in quotes is typed, and doesn't
     take an alias named `sql` as a sql clause. Changing the colouring was approved for that one file in the Ace
     folder.
   - **The browser, 3d4**, decided 2026-12-08: a term whose value is a literal shows it as it is written, as
     `Feed in ('a, b', 'c')`, until its value is edited, when it is plain text. A condition item shows its text, and
     can be selected, moved, copied, disabled and deleted, but not edited or added, and its name says so ("…,
     condition, can't be edited here yet"), as most screens that show an expression tree can't search by one;
     stage 5 brings its editor, with the editor of terms. A parameter in a dashboard table's column is written as
     StroomQL would read it: a number, boolean, date or duration as it is, else text in quotes, so that `${env}`
     isn't read as the name of a field (column filters and include and exclude, which aren't StroomQL, are as they
     were).
   - **A matcher that lives long follows the clock.** One built with no reference time, as the matchers of retention
     and receipt are, works out `now()` in a date term or a condition item again each second, and one given a
     reference time, as a search is, keeps it. Before 3d3 a long-lived matcher kept the time it was built at.
   - **`not` of several children** is that none of them is true, in a streaming rule that has a condition item as in
     its Lucene query.

   What StroomQL writes, decided 2026-12-07 for 3d2:

   - **A value from a parameter has no type.** A term whose value, or one of whose values of `in` or `between`, is
     `param()` or a function of the current user is written as plain text, as an old saved value is, and read by
     the type of its field, as a parameter's text says nothing of its type.
   - **`filter` and `having` keep their hidden columns** for a condition that a term can't hold, as `having` needs
     them for aggregates and the names of `select`, and the tree of a StroomQL query is never saved. Condition items
     are written only in `where`.
   - **A condition item is worked out for each row** by `ExpressionPredicateFactory` and `ExpressionMatcher`, from
     each field's value as the expressions of StroomQL have it, so by every source that tests rows itself: Plan B,
     Data Connections, the searchables, analytic rules and the `where` of joined rows. A row matches only if the
     condition is true, not null or an error. Lucene, Elasticsearch, Solr, SQL statistics and the stores of Stroom's
     own data refuse it with the reason, and Lucene's refusal now ends the search with it, where an expression that
     Lucene couldn't search by was only logged.
   - **The parameters of the search are given to conditions where every search starts.** Each `param()` and
     function of the current user in a condition item is written as its value, in quotes, when the search starts, from
     the search's parameters, which carry the current user, so that no source needs them. A source that isn't a
     search, as a processor filter, has none, so they are null there.
   - **Text in a value of `in` still can't have a comma or a space**, nor in one of `between` a comma, until stage 4
     moves the readers of terms to the list of values, as each source splits the text that the old getter gives.
   - **`between` is a list**, in brackets, as `in` is, as `(1, 5)`, so that its two values are read apart.
   - **`not` stays an operator** over the terms and condition items in it, so that each term keeps what it means,
     such as a wildcard or text in any case. So a row whose condition item is null is found by `not` of it, as the
     opposite of a condition that isn't true. Until stage 4 sets the rules of null, a comparison with null is false,
     so `not` of it is true, in `filter` as in `where`; stage 4 sets them for both. (Writing `not` into the item was
     tried and undone, 2026-12-07, as the terms in it lost what they mean.)
   - **Streaming analytic rules** work out condition items from each event's values, beside the Lucene query in
     memory of the rest of the rule, and the logic between them.
   - **The tables of a search are given its parameters too**, as the conditions of `where` that run on joined rows are
     in a table's filter.
   - **`param()` in a condition item is written in as its value when the query is read**, as a term's is, as not
     every source that works out conditions, such as a streaming rule, is given the parameters. Only the functions of
     the current user are given their values when the search starts.
   - **A streaming rule** works out a condition item that uses no field, as `isWeekend(now())`, gives a condition the
     first value of a field that an event has more than once, and null for a value that couldn't be read as the
     type of its field, and logs a condition that can't be read once, matching no event. A part with no condition
     item is matched against an empty index when nothing of the event is indexed, so `not Feed = 'X'` is true. The
     fields given to a condition are those its text uses.
   - **Data that can't be read as the type of its field is null** for a condition, in each source: a boolean is
     `true`, `false`, `1` or `0` in any case, and a number is read by the text reader.
   - **A whole decimal keeps its point**, as `toDecimal(1.5) * 2` is written `3.0`, so that it is still a decimal.
     A whole double is written as a whole number, as `1.5 * 2` is `3`, as before.
   - **`not not` cancels out**: simplifying an expression tree turned `NOT(NOT(x))` into `NOT(x)`, an older bug,
     fixed here.
   - **Quoted text on a date field is one value**, and not split at its commas, as a literal lists its values
     apart.
   - **A source that can only search by terms** refuses a condition item of a field compared with a name, as
     `Feed = TEST_FEED`, with the hint that text is written in quotes.
4. Comparing, nulls, errors, the checking of types and the case of the text operators, with each data source narrowing
   and Stroom checking, so that `=` is exact everywhere at once. The types of fields gain duration, decimal, IP address
   and date, so that a source declares them: SQL's `TIME` is a duration since midnight, its `DATE` a date and its
   `DECIMAL` with a fraction a decimal. Moved from stage 1 on 2026-11-26, as a field's type can't yet be one of them. It
   starts with a test that each source finds at least the right rows, for every Lucene analyser, as the rules for
   sources rest on that. A result of an analytic rule whose time can't be read, which `not (Time > x)` and `Time != x`
   find today, as receipt rules' `!=` does, is then found by neither.

   Decided 2026-12-08:

   - **Typed values only.** The rules of this stage hold for a term whose value is a literal, as StroomQL writes, and
     for condition items. A term with an untyped value, as all that is saved today is, keeps today's meaning, with
     its wildcards and its `=` that ignores case, until stage 5's editor or stage 9's checker makes it typed, so
     nothing saved changes its meaning in this stage.
   - **Stroom checks only what a source narrowed.** Each source's builder of its search says which conditions it
     could only narrow, as `=` on an analysed field or in SQL whose collation ignores case, and Stroom checks only
     those, on each row once its values are extracted. Only their fields need to be fetched, and only they are
     refused if a value can't be.
   - **Built in nine tasks:** 4a a test that each source finds at least the right rows, for every Lucene analyser, in
     SQL and in memory; 4b the field types duration, decimal, IP address and date; 4c the types of an expression
     checked when it is compiled; 4d nulls, errors and exact `=` in expressions; 4e expression trees in memory and
     Stroom's check of the rows of a `where`; 4f Lucene and streaming rules; 4g Solr and Elasticsearch; 4h SQL and
     SQL Statistics; 4i the help, `BREAKING_CHANGES.md` and the case tables.
   - **The field types of 4b**, decided 2026-12-08: the field type `DATE` stays the name of a datetime, so that
     nothing saved, sent to a proxy or read by an older Stroom changes, as the browser reads and writes a type only
     by its name, but is shown as "Datetime", and is still found by the name "Date" in configuration and pipelines. A
     new `DAY` is a date. `IPV4_ADDRESS` keeps its name and is widened to any IP address, shown as "IP address". New
     `DURATION` and `DECIMAL` are as named. Every reader of the values of fields reads the new types, Data
     Connections declare SQL's `DECIMAL` with a fraction as a decimal, `TIME` as a duration and `DATE` as a date,
     Elasticsearch's `ip` is an IP address, and Stroom's own fields of durations, as the Meta Store's `Duration`,
     are durations. A Lucene index can have fields of all four, reconsidered the same day: a duration is held as a
     long of nanoseconds, a day as an int of days since 1970, and an IP address by Lucene's own `InetAddressPoint`,
     IPv4 or IPv6, each exactly; a decimal is indexed as the nearest double, which narrows, and its exact text is
     stored for Stroom's check, as for floats. Lucene had no fields of IP addresses before.
   - **How 4b was built**, 2026-12-08:
     - **One reader of each type.** `FieldValueReader` reads the text of a value of each new type by `TextReader`,
       as a cast reads it, and text that can't be read is null. Search extraction, the indexing filter and
       `ExpressionMatcher` use it, so a value is read the same wherever it comes from. The indexing filter reports
       text that can't be read as an error, as it does for the other types.
     - **Keys.** `TypedFieldKeys`, in `stroom-query-common`, gives each new type an ordered key and each condition of a
       term the ranges of keys it finds: `=` and `in` one key each, `>` the keys after one, `between` one range, `!=`
       every key but one. A decimal's key, the nearest double, can only narrow, so its `>` takes in the key itself and
       its `!=` finds every row; Stroom's check of those rows comes in 4f. Both Lucene modules that write shards use
       it, as Lucene 5.5.3 shards are written until they are full: there a duration is a long, a day an int, a
       decimal a double with its text stored on its own, and an IP address one term of 32 hexadecimal digits, which
       sort as the addresses do, searched by ranges of terms, as 5.5.3 has no `InetAddressPoint`. In memory, a field
       of durations, days or IP addresses is matched by the same keys, so a duration is compared exactly, a day is the
       same day whatever the zone of the query, and each finds the rows Lucene finds. `ExpressionMatcher` matches IP
       addresses by the same keys too. A network in CIDR notation, as `192.168.1.0/24`, is the range of its addresses
       for `=`, `!=` and `in`, and refused for the others. A term's values are split the
       same way everywhere: a day's `between` and `in` as date terms are, keeping an expression such as
       `day() - 1d` together, a duration's only at commas, as `1h 30m` is one duration, and the others' at commas and,
       for `in`, spaces. A condition of text, as `contains`, matches the text of a value in memory, as it did before
       the field had its type, and is refused by Lucene, whose fields of these types hold no text.
     - **Untyped values keep their meaning.** A whole number in a term of a field of durations is milliseconds, as it
       was when the Meta Store's `Duration` was a long, in the Meta Store's SQL, `ExpressionMatcher`, memory and
       Lucene alike, in any form `TextReader` reads a whole number, as `1e3`; a duration, as `1h`, is read as one,
       and only for a field of durations, so `10m` on a field of sizes is refused and not ten minutes. Where a
       duration is held to the millisecond, in the Meta Store's SQL and `ExpressionMatcher`, a duration in a term
       with part of a millisecond, as `1500us`, is refused, as it can't be compared exactly there. A term's value of
       a field of days that isn't a date is a date term, as `day()` or `now()`, whose instant is compared with each
       day's midnight in UTC, as a column of datetimes held a day before it had days, so a time range that ends at
       `now()` takes in today: a day's key for a term is the milliseconds of its midnight, and Lucene's ranges of
       days are the days whose midnights are in the range.
     - **Sources.** Data Connections read `DECIMAL` and `NUMERIC` exactly, as a double only if they have more than 38
       digits, `DATE` as a day, which is an error for that value outside the years 1 to 9999, and `TIME` as a
       duration, read from its text, as MySQL's is an elapsed time from `-838:59:59` to `838:59:59`; a whole
       `DECIMAL` that fits a long is still a long. Athena's `time with time zone` stays text, as a time with an
       offset isn't a duration. Elasticsearch's `ip` values are read as IP addresses, and text that isn't one is no
       value, as search extraction gives it. The Meta Store gives its `Duration` as a duration. A day in a column of
       datetimes is its midnight in UTC to a term of a datetime. A dashboard column added from a field of durations
       has the Duration format, from decimals the Number format, and from days the Date Time format, which shows a
       day as its date.
     - **What waits.** Solr's editor of fields offers none of the new types (decided in 4g2 to leave them out, as
       there is no Solr in the tests to try them against, until someone needs them). The term editor gives a field of
       days a text box, which reads a date as typed. The memory index of streaming rules, as before, matches nothing
       for an event with no value of a term's field, so `!=` on a decimal finds only the rows with a value there.
   - **The types of an expression, 4c**, decided 2026-12-08: every caller that knows the source gives the
     expression the types its data source declares for its fields, a field with none being of any type and not
     checked; a value used as a type it isn't, as a text field as a number in `${Bytes} * 2`, is refused when the
     expression is compiled, with the reason and the cast; a function whose result type follows its arguments has a
     rule for it, and the rest give any type.
   - **How 4c was built**, 2026-12-08:
     - **Types when compiled.** Each function gives the type of what it returns when it is compiled, or none for any
       type: a constant its own, a field the type its data source declares, a function the one return type its
       signatures declare for its arguments, and those whose type follows their arguments by a rule, as `if()`,
       `coalesce()`, `max()`, `first()` and `round()` the type of their values, `average()` a double for longs, and
       `count()` a long. The checks of arguments, of one type, and of comparisons, which looked only at constants,
       look at every argument whose type is known.
     - **Arithmetic** is checked by running the operator on a sample value of each known type, as `2` for a long and
       `1h` for a duration, so that a refusal has the message the row would have, and the type of the result is that
       of the sample's: `1 / 2` is a double, so `coalesce(${a}, 1 / 0)` is too. A constant is run as a value of its
       type, not as itself, and a number is whole and not zero, so only what no value of a type can be used for is
       refused; what only some values can't, as `1 / 0`, an overflow or `1d * 2.5`, is an error for the row. `sum()`
       is worked out the same way, so `sum(1d, ${EventTime})` is a datetime. Text added to other values with `+` is
       refused even when the type of another value isn't known. `getState()` gives any type, as a store holds
       values of any type.
     - **Comparisons** refuse values of two kinds, as a string and a long, or a datetime and a period, with the cast
       that makes one the other, and `<` and the like on booleans, which have no order.
     - **What is refused that wasn't.** A boolean in arithmetic, as `true() + 1`, and a boolean compared with a
       number or text, as `true() = 1`, are refused rather than an error for each row or a match. A query parameter,
       `param('x')`, is text, so is refused where another type is needed, and is cast, as in `toDuration(param('x'))`.
       Text compared with a period, as `'1M' = 1M`, is refused when the text is typed, as a constant or a text field.
     - **Callers.** `DataSourceFieldTypes` looks up the fields of a data source and keeps them for a minute, so that
       a dashboard that refreshes often doesn't ask a source such as Elasticsearch each time. `CoprocessorsFactory`
       uses it for the query's data source, and the search of every source gives it the query, so dashboard tables,
       StroomQL and Views have the types; so do the stores of table builder rules, streaming rules, and the
       dashboard's check of a column's expression, which now sends the table's data source. A data source whose
       fields can't be found, as one whose fields depend on its query, gives none, so isn't checked.
     - **What sources declare.** The types are only as good as what each source declares, so each was checked
       against what its search gives. A new field type `ANY` is for values whose type differs from row to row; an
       expression that uses one isn't checked, and a term matches its text. Plan B declares the key and the value of
       each store from its schema, and `ANY` for a variable schema, a lookup table or tags; its metric and histogram
       values are longs, and its resolution is text. The task manager's `Age` is a duration, the SQL Statistics
       `Value` a double and `Precision ms` a duration, and the Annotation `UUID` text and `StreamId` and `EventId`
       longs, each with the conditions it had. A stored Solr field has the type of Solr's own type, as `plong` or
       `pdate`, which is what Solr gives for it, and a new field is searched as that type.
     - **The checker** compiles the columns of a dashboard table with the types of the data source of the table's
       query, and the columns of a StroomQL query with those of its `from`, listing every column that is refused, and
       still giving a query's warnings. A column of a query that is refused without the types too is left to the
       search, which gives it what it needs.
     - **What waits.** `inRange()` and `case()` don't yet check that their values are of one kind (4d does), and a
       function parameter's type isn't known when a named expression is compiled.
   - **How 4d was built**, 2026-12-09:
     - **One comparison.** `=`, `!=`, `<`, `<=`, `>`, `>=`, `in`, `between`, `inRange()`, `case()` and `is
       distinct from` compare by one set of rules, apart from the comparators that sort and filter, which wait for
       stage 8. A number is its exact value, a float the double of its shortest text, text its code points, a date
       with a datetime its midnight in the time zone of the query, a period equal by its months and days and with no
       order, a boolean with no order, and an IP address by its bytes with IPv4 first. The same reason refuses two
       kinds when the expression is compiled and, for values whose types weren't known then, is the error for the
       row, so `'5' = 5` is refused if `'5'` is typed and an error if it comes from an untyped field. A period and a
       duration don't compare, so `Age > 1d` is refused, with the advice to cast, as in `toDuration(1d)`.
     - **Nulls and errors** are as the table of nulls says. Every argument of a comparison, `and`, `or` and `in` is
       worked out, so an error is reported even where it doesn't decide the result, and an error comes before a
       null. `if()`, `case()`, `decode()` and `coalesce()` only work out what they give.
     - **Every function** is given a null, then an error, then both, in each argument, by a test that tries sample
       values of each argument's types until the call works. It found `hostName(null)` giving the name of the
       server, a written `null` that made `upperCase()`, the URI functions, `match()` and others throw or be
       refused, nulls that were the error "Unknown", errors lost after a null, an error in a link made part of its
       text, and a null time zone that was an error. A null time zone gives null now. Calls that need a store, AI,
       XML or a query parameter, and the operators that have no function form, can't be tried, and there are 18.
     - **The exceptions found**, beyond those that the table names: the links leave a null part out, as `concat()`
       does, and give the first error of their parts; `sum()`, `average()`, `stDev()` and `variance()` of several
       values leave nulls out, as `max(a, b)` does and as they do of a group; `decode()` is as `case()` is; and
       `include()` and `exclude()` are null when a pattern is null and none other matches, as `not in` is.
     - **Aggregates** leave out an error in a row's value, so that one bad row doesn't spoil a total; an error of
       the total itself, as a sum out of range, is kept. Reporting what was left out is 4e's.
     - **Decided in review**, 2026-12-09: a comparison with a written null, as `if(x = null(), …)`, is refused with
       the advice to use `x is null`, as it would otherwise quietly never be true where it was once true, and the
       checker lists the saved expressions that have one; `and` and `or` work out every condition, and their help
       says to guard with `if()`; a time zone of the query that can't be used is an error for the row when a date
       is compared with a datetime; the advice to cast a period with `toDuration()` is given only when the other
       value is a duration; `hash()` makes a digest for each row, as one was shared between threads; and the old
       comparisons, `Evaluator` and those of `DateArithmetic`, are removed.
   - **Nulls, errors and exact `=` in expressions, 4d**, decided 2026-12-09: values whose type wasn't known when
     the expression was compiled, as an untyped field's, that turn out to be of two kinds give an error for the row,
     with the message and cast of the refusal when compiled, so `'5' = 5` is no longer true; every function is
     tested with a null, and then an error, in each of its arguments, and gives null or that error, but for the
     record's exceptions; aggregates leave errors out now, and report them in 4e, which reports the errors of
     conditions the same way; text is compared by its code points in expressions now, and in sorting in stage 8.
   - **Expression trees in memory and Stroom's check, 4e**, decided 2026-12-09: a term with a literal is worked out
     in memory as the condition that StroomQL writes, by the expressions of 4d, in `ExpressionPredicateFactory` and
     `ExpressionMatcher` alike, so there is one set of rules; a term without one keeps its meaning. A tree is worked
     out with nulls and errors, as the table of nulls says, and keeps a row only if it is true. Where a source could
     only narrow a term, Stroom checks each part of the `where` at its top-level `and` that has such a term, whole,
     so the fields of that part are fetched, and not the parts that the source worked out exactly. A search reports
     what it left out when each node finishes, one warning for each reason, with the count and the first example,
     for rows whose `where` or `filter` was an error and values that an aggregate left out, and `having` reports
     its own with each result. A matcher that isn't a search, as of retention, receipt or processor filters, has
     nowhere to report one, so the row doesn't match and the first error of each condition is logged as a warning,
     then once every ten minutes with a count.
   - **How 4e was built**, 2026-12-09:
     - **Typed terms in memory.** `TypedTerms` writes a term with a literal as the condition that StroomQL wrote it
       from, as `Name = 'apple'`, `Count between 1 and 5` or `Feed in ('a, b', 'c')`, and `ExpressionPredicateFactory`
       and `ExpressionMatcher` work it out as they work out a condition item, so by the comparisons of 4d. `and`,
       `or` and `not` are worked out with nulls and errors, every part of them, so an error is reported even where
       another part decides the result, and a tree keeps a row only if it is true. A typed term of a value that a
       row hasn't got is null, where `ExpressionMatcher` refused an untyped one. Every case of the sources table
       now passes in both.
     - **What is reported.** The context of a search's expressions has a `LeftOut`, which counts each reason with
       its first error, and the coprocessors of each node report it as warnings once no more rows will come, as
       `Rows left out as the where condition was an error: 12, the first: …` and `Values left out of sum(${Size})
       as errors: 3, the first: …`. `sum()`, `min()`, `max()`, `average()`, `stDev()`, `variance()`, `joining()`,
       `distinct()`, `countUnique()`, `countDistinct()` and `dcount()` count the errors they leave out. `filter`
       counts into it, `having` reports with each result it makes, of a table, a flat result or a scheduled rule,
       and Data Connections and Plan B count what their `where` leaves out, as a source is given the search's
       counts by what it gives rows to. A tree that isn't part of a search, as of retention, receipt, processor
       filters, the task list or a streaming rule's `filter`, logs by `LeftOutLog`: the first error of a condition
       as a warning, and then a count once every ten minutes.
     - **Stroom's check.** `WhereCheck` is given a `where` and which of its items the source could only narrow, and
       checks each part at its top-level `and` with one, whole, saying which fields must be fetched and counting
       the rows it leaves out as errors. The sources use it from 4f. `RowValueFunctionFactory`, which reads a field
       from a row, moved from Data Connections to `stroom-query-common`, to be shared.
     - **After review.** Once an `and` or an `or` is decided, only a later part that can be null or an error, a
       typed term or a condition item, is worked out, so an untyped tree stops early as before, and an untyped term
       of a missing attribute after the decision doesn't throw. `ExpressionMatcher` writes each typed term's
       condition once. An aggregate counts a row once, however many depths of groups a store gives it to, by the
       row's array, so a source that reused one array for its rows would count fewer. The store of a streaming rule
       never finishes, so logs what is left out as it happens. A table's `having` count is of the rows read for
       the page shown, and says so. A warning doesn't make a scheduled rule's run fail. A typed term with no field
       is refused with `Field not set`.
   - **Lucene and streaming rules, 4f**, decided 2026-12-09: a condition item in a Lucene `where` is checked by
     Stroom on the rows that the rest finds, and no longer refused; a `not` with several children is none of them,
     as Lucene read it, everywhere, so `ExpressionMatcher` and the expressions in memory read it so now, and SQL in
     4h; a field that Stroom checks has the value that extraction gives, or the one the index stores if extraction
     gives none, and a row that has neither is kept as the index found it, unchecked, and counted in a warning; a
     StroomQL query that looks for a word in an analysed field uses `contains` until stage 5 brings `has`, as a
     typed `=` compares the whole value now.
   - **How 4f was built**, 2026-12-09:
     - **The plan of an index.** `IndexSearchPlan` says, for each part of a `where`, whether the index searches it
       exactly, narrows it, finding at least the right rows, or leaves it to Stroom, finding every row for it. Only a
       typed term, a condition item and `is null` are narrowed or left; a term without a literal is searched as it
       always was. Text in a Keyword field with case is exact for `=` and `in`, unless it has a wildcard, a space or
       a comma, which the index reads its own way; text that ignores case, and plain words that an analysed field's
       analyser keeps, narrow `=` and `in`; any other condition on text, and text with other characters, as `crème`,
       is left to Stroom. Numbers, datetimes to the millisecond, durations, days and IP addresses are exact, but
       `!=` finds the rows with no value too, so narrows; a float or a decimal narrows `=` and `in` and leaves the
       rest. A `not` of anything narrowed is left to Stroom, and of a typed part narrows; an `or` with a part left
       to Stroom is left whole. Both Lucene builders take out of the query what is left to Stroom, so the parts
       left are found for every row.
     - **Lucene bugs found by the cases.** A query of only negated clauses inside another found nothing, so
       `not (Count = 5 or Count = 10)` found no rows; each such query is given every row now. `<` and `<=` on a
       float or a double found no negative values, as the lowest bound was `Double.MIN_VALUE`, the smallest positive
       double, and `>` didn't leave out the value itself; both are fixed in both builders, for untyped terms too.
       `is null` found the rows with a value, and is left to Stroom.
     - **The check of a search.** The node's search makes the plan, and `ExtractionDecorator` checks each row as it
       is given to the coprocessors, whether its values were only read from the index or extracted. The fields of
       the check are read or extracted for each row. A search whose checked fields the index doesn't store, and
       whose tables don't extract, is refused before it starts, with the fields. The test index's extraction
       pipeline now gives `UserId` and `Description`, so its searches are checked.
     - **Streaming rules.** The memory index searches what the plan leaves to Lucene and checks the rest from the
       event's values, so a rule finds just the right events for every analyser, and condition items are worked out
       by the same check. Every case of the sources table passes in it, for each analyser.
     - **What waits.** A table that doesn't extract, in a search where another does, reads only stored values for
       the check. The time of a datetime field is checked to the millisecond, the precision of the index. A part
       that Stroom checks and that holds a term without a literal reads that term as expressions in memory do,
       which can differ from the index for an analysed field. A node's search checks the value a row shows of a field
       that a document has more than once, the first stored, as rows hold one value of each field until stage 7.
     - **After review**, 2026-12-09, decided: a `not` with several children is none of them in receipt rules,
       retention rules, content auto-creation and explorer filters too, where it matched nothing before, said in a
       change entry and to be in BREAKING_CHANGES in 4i; a streaming rule's check passes if it passes for any value
       of a field that the event has more than once, as the index finds it if any matches. Fixed: the builders
       unwrapped the not of a not into every row negated, and spread a `not` into the parts of an `and`, which is
       now negated whole; a typed `!=` on a field that no event or index has is narrowed, not exact, as the index
       finds every row for it; an extracted row whose pipeline gives no `EventId` keeps a field it has no value of
       missing, so is kept unchecked and counted, not left out; the refusal reads the fields of a condition from its
       text, as the check does; and a term of `is null` without a literal never refuses a search, as a dashboard's
       was searched by the index before.
   - **Solr and Elasticsearch, 4g**, decided 2026-12-09: a field of either can have more than one value, as an
     Elasticsearch array or nested object, or a Solr multi-valued field, and the index finds a row if any matches, so
     Stroom checks each hit at the source, where it has every value, and keeps it if the check passes for any of
     them, as a streaming rule does; a value that an extraction pipeline gives is checked as the row shows it. Solr
     is read by its own type: `string` is exact with case, numbers and dates are exact, and any other text type is
     narrowed by its words; and its old faults are fixed, tested by the text of its query, as there is no Solr in the
     tests. Built in two tasks: 4g1 the shared check and Elasticsearch, 4g2 Solr.
   - **How 4g1 was built**, 2026-12-09:
     - **The check of every value.** `WhereCheck.testAny` keeps a row if its checked parts are true for any choice of
       one value of each field, trying at most a thousand choices, and the memory index of streaming rules uses it.
     - **Elasticsearch's plan.** `IndexSearchPlan` takes what a source searches its own way. A typed term on a
       `keyword` or `wildcard` field is searched for its exact values, so a `*` or a quote is itself and not a
       pattern, and is exact, but for `!=`, which is narrowed, and an option that ignores case or is fuzzy, which
       narrows `=` and `in`. A typed `=` or `in` on a `text` field is a `match` of its values, read as text and not
       as query syntax, with the term's phrase and fuzziness options, and narrows; its other conditions are left
       to Stroom. `is null` and `is not null` are searched exactly by whether the
       field exists, typed or not, so are no longer dropped (issue 5914), and Elasticsearch's fields offer them. A
       virtual field and a dense vector are searched as Elasticsearch means them. A condition item is checked, and
       no longer refused.
     - **The check of a hit.** The handler makes the check once for the search, asks Elasticsearch for its fields,
       and tests each hit with every value of each field, read as its type as the row's are, before the hit is
       given to the tables; a hit left out is still counted as found. A search whose check needs a field that is
       disabled or virtual, so has no values, is refused with the fields.
     - **What waits.** The statistics of a field's values use the plan's search with no check, so count the rows the
       index narrowed to. A field's mapping parameters are read from the cluster with the index; if they can't be,
       a keyword is taken to have no normalizer and no `ignore_above`.
     - **After review**, 2026-12-09, decided: on a field with more than one value, `!=`, `is null` and `not` hold only
       if no value makes their part true, as an index and SQL's `not in` read them, and a term otherwise holds if it
       does for any value; a term of a field with no value is null, as a row's is; a row whose values would take
       more than a thousand tests is kept and counted, as `TOO_MANY_VALUES`, in the search's warnings or a streaming
       rule's log. A row whose fields each have at most one value is checked as before, with its errors reported;
       an error in a row with more values is false and not reported. Fixed: a typed keyword value is searched
       before an empty one is dropped, so `= ''` finds the empty values; a keyword with a `normalizer` narrows, and
       one with `ignore_above` leaves a longer value and `is not null` to the check, and narrows `is null`; a typed
       `match` with no words finds every row; `constant_keyword` and `version` fields are searched by term queries,
       a version narrowed, as Elasticsearch compares versions by precedence; a long typed `in` is `terms` queries; a
       nearest neighbour search that Stroom would have to check refuses the search; `is null` on a virtual field
       is refused with the reason; and the value picker leaves out of its scope a time term that Elasticsearch
       didn't search.
   - **How 4g2 was built**, 2026-12-09:
     - **Solr's plan.** `is null` and `is not null` are searched by whether a field has a term, and Solr's fields
       offer them (issue 5914). A typed `=` or `in` on a field of Solr's `string` type is its exact values,
       and `!=` narrows; on any other text field, `=` and `in` are a phrase of the text, which narrows if the text
       has a letter or a digit; the other typed conditions on text, and a condition item, are checked. Untyped terms
       and numbers and dates are searched as before.
     - **Solr's query text.** Only the text of the Lucene query is sent, so the builder writes it as Solr reads it:
       a typed value is a phrase, in which only quotes and backslashes are syntax; a float or double field is
       searched as a double, not refused as a long; a date is written as Solr's date, `2024-01-01T00:00:00Z`, if
       Solr's type of the field is a date, and otherwise as milliseconds (`SolrFieldStorage`); and not is fixed as
       Lucene's was in 4f. The indexing
       filter writes a float or double as a double, which it parsed as a long, and a date as a date or
       milliseconds by the same rule.
     - **The check of a hit.** Solr gives every stored field of a hit, so if every field of the check is stored,
       each hit is checked as it arrives against all its values, as Elasticsearch's are, and counted as found
       first. If one isn't, the rows are checked after extraction, as Lucene's are, against the value the row
       shows, and a search whose check needs a field that is neither stored nor extracted is refused.
     - **Retention.** Solr's retention deletes by the query, so an expression with a part Solr can't search
       exactly, which would delete too much, deletes nothing and logs an error.
     - **What waits.** A phrase of only stop words may find no row, as Stroom can't ask Solr which words its
       analyser keeps. The new types of 4b aren't offered in Solr's editor of fields.
     - **After review**, 2026-12-09, decided and fixed: a typed value on a `string` field is a quoted phrase, exact
       there, so an empty value or the word `AND`, `OR` or `NOT` is a value and not an error; `is null` and `is not
       null` are exact only on an indexed field of whole values (a string, number, date or boolean), and on another
       `is null` narrows and `is not null` is checked, as an analysed value may have no word; a field indexed
       without the positions of its words is searched for each word, as `(+a +b)`, still narrowed; a Solr float is
       read as a float, so a typed `=` finds it; a Stroom date that Solr holds as milliseconds is read as a
       datetime, in the check and the row; the table settings are given the index's default extraction pipeline,
       as Lucene's are; Solr's types are read by the shared `SolrNativeTypes.fieldType`, and a type it doesn't know
       is searched and indexed as before. An untyped term has only its whitespace escaped, so is one value, and
       any other syntax of Solr in it is read as it was; but a range with spaces in it, as `[1 TO 5]`, is no longer
       read as a range.
   - **SQL and SQL Statistics, 4h**, decided 2026-12-10: a typed term is exact in SQL itself, as processor filters and
     data retention select streams by SQL alone, with no rows to check: text is compared by its bytes beside the
     comparison the column's index is used for, whose collation ignores case and accents, and a name that is turned
     into an id before the query, as a feed's, is looked up exactly. What SQL can't search, a condition item or a
     condition a field doesn't offer, is checked by Stroom on the rows of a StroomQL search of a store, and refused,
     as before, where there are no rows. Built in two tasks: 4h1 SQL, 4h2 SQL Statistics.
   - **How 4h1 was built**, 2026-12-10:
     - **The term handler.** A term with a literal is worked out by its own path: `=` and `in` are the column equal
       to any value, and for text also `cast(column as binary)` equal to it, so the index is still used; `!=` is a
       value that is none of them, so a row with no value isn't found; `<`, `<=`, `>`, `>=` and `between` compare
       text by its bytes, in the order of its code points; a `*` is itself and an empty text is a value. Other
       conditions, and untyped terms, are read as before.
     - **Exact converters.** A converter gives the values of a typed term by `applyExactly`, which is its usual
       values by default, as for a number or text the database compares exactly. `MultiConverter.byName` looks
       names up as before, wildcards and all, and keeps for a typed term only the names that are exactly its
       values; `wrapConverter` takes an exact converter beside the usual one. Meta's feed, parent feed, type and
       pipeline name, processor tasks' pipeline name, index shards' index name, and annotations' feed, status, label
       and collection use `byName`; the statuses of streams, tasks and shards, and the types of annotation tags and
       index fields, are exactly their shown names. A feed's or a type's cache holds the names it was asked for,
       whose case may not be the stored name's, so `byName` takes a second lookup for a typed term, which reads the
       stored names, and the cache still serves an untyped one, as an annotation's feed's does.
     - **`not` of several children** is that none of them is true in SQL, as everywhere else since 4f.
     - **The check of a store.** `IndexSearchPlan.exactTerms` is the plan of a store that searches each term
       exactly, and leaves to Stroom a condition item, a condition its field doesn't offer, and a typed term whose
       values aren't of its field's type, a name, as a feed's, being text. A typed term that compares whole values
       is exact; one whose text contains, starts or ends with a value is narrowed, as the collation may ignore case
       and accents; and a regular expression, whose syntax MySQL's may not share, is checked. The provider of every
       store that StroomQL searches gives the store only what it searches, and checks each row it finds for the
       rest, inside the search, so a condition it can't work out is an error of the search.
     - **What waits.** The name lookups of analytic execution schedules aren't exact, as StroomQL doesn't search
       them. On annotations, a typed `!=` on a status, label, collection, comment or history also finds an
       annotation that has none.
   - **How 4h2 was built**, 2026-12-10:
     - **The plan of a statistic.** SQL Statistics finds the tags of a row in the name of its key by a regular
       expression, under a collation that ignores case and accents, so a typed `=` or `in` of a tag is narrowed and
       Stroom checks it, and a typed `!=`, which a regular expression that ignores case can't narrow, is left to
       Stroom's check. A typed term of the time is exact where every row must pass it, under `and`s from the top,
       as it bounds the search; elsewhere, as under `or`, Stroom checks it. A typed term of the count, value or
       precision, which the key doesn't hold, and a condition item are checked by Stroom, rather than refused or
       searched as a tag. An untyped term is read as it always was: the terms of the time that are the top level's
       own, whatever its operator, or under its `and`s bound the search, others are ignored, and a condition that
       can't bound it is refused, as a term of the value is.
     - **One check for every source that is given a `where`.** `IndexSearchPlan.searchedOrEvery` gives what a
       source searches, and `IndexSearchPlan.checking` what checks each row it finds; the searchable stores and SQL
       Statistics both use them. `exactTerms` takes a source's own kinds, which come before the exact ones.
     - **The time bounds are exact.** `=`, `<` and `<=` of the time bound the search to exactly the times they are
       true for, as the end of the range is exclusive: `=` found nothing, `<` left out the millisecond before its
       time and `<=` its own.
     - **A typed `in` of tags** splits its values as StroomQL wrote them, so a value may hold a comma.
     - **The limit counts kept rows.** When Stroom checks the rows, the database gives every row it finds and the
       search stops once the maximum number of rows have passed the check, so a check that leaves rows out doesn't
       leave the search short. The search's configuration is read for each search.
     - **What waits.** An untyped term of the time under a top-level `or` or `not` still bounds the search as if it
       were under `and`. A rolled up tag is found only by `= '*'` alone, as the statistic of the
       roll-up is chosen by it; a `*` in an `in` finds none.
   - **How 4i was built**, 2026-12-11: `CaseTable.CURRENT_STAGE` is 4, so every case of stage 4 is run by every
     source that runs the tables, and all pass; only `has`, of stage 5, waits. The table of expressions gains a
     period compared with a duration, refused with the advice to cast, its cast, and text compared with a number.
     `BREAKING_CHANGES.md` says what stage 4 changes: exact comparisons of one kind, as `Age > 1d`; nulls, the
     refusal of a written null and the logic of `and` and `or`; a `not` of several conditions as none of them, in
     receipt and retention rules, content auto-creation, explorer filters and SQL; typed conditions in each data
     source; Solr's untyped ranges and retention; and the Meta Store's `Duration`. The help of `where` and `filter`
     says how a condition compares, with case and whole values, how a null is found, and what Stroom checks.
     - **After review**, 2026-12-11, decided and fixed: a typed datetime with part of a millisecond, which Stroom's
       stores read to the millisecond, is checked by Stroom in a StroomQL search of one, as it is in an index and a
       statistic; it is still cut to the millisecond in a processor filter or retention rule, which have no rows to
       check. The search of a rule's results leaves a typed term of the time to the matcher, so a result with no
       time is found by neither `=` nor `!=`. SQL Statistics stops at the maximum number of rows that passed the
       check, counted by the check, where it counted rows after any join. Solr compares the bounds of a `between`
       of longs exactly. A part of an `and` or `or` worked out after it is decided, only for its error, that can't
       be worked out at all, as of a field `ExpressionMatcher` doesn't know, is that error, where it was thrown.
   - **The test of the sources, 4a**, built 2026-12-08: the table `sources.md` has nine rows of a text, a long, a
     double and a datetime field, with case, accents, a blank, a `*`, words in another order and nulls, and 43
     conditions as StroomQL writes them, each with the rows it finds. `SourceCases`, in the test fixtures of
     `stroom-query-common`, reads it and makes the tree of each condition. It is run in memory by
     `ExpressionPredicateFactory`, which must find just the rows, by `ExpressionMatcher`, which must too, by Lucene in
     memory, as streaming rules are, with the text field indexed by each analyser, with case and without where the
     analyser has the choice, and by the SQL of Stroom's own stores, in a table whose text has MySQL's collation,
     which must each find at least them. Every case is of stage 4, as none passes in every source today. Run with
     `testAllCases`, it finds these, beside what the record already lists:
     - **In memory**, `<` and `<=` on a number or a datetime find rows with no value, and `<` on text throws for one.
     - **`ExpressionMatcher`** throws for a row that hasn't the field, refuses a double attribute and `<` on text.
     - **SQL** finds rows with no value for `= ''`, and a text field refuses `is null` and `<`, a long field `in`.
     - **Lucene** finds nothing for `not (Count = 5 or Count = 10)`, nor for `< 'B'` on text, and no analyser but
       Keyword finds `= 'crème'`, as the builder of its search makes each character that isn't an ASCII letter or
       digit a space, so `crème` is the words `cr` and `me`.
     - **Narrowing that loses rows**: `!=` and `not =` in SQL whose collation ignores case, and in Lucene with any
       analyser, leave out rows that differ only in case or that share a word, as `Apple` and `apple pie` for
       `!= 'apple'`, so a narrowed `!=` can't be searched by the source and is checked by Stroom alone.
5. `has` and the sources' own searches, receipt rules, processor filters, analytic rules, conditional formatting rules
   and `${x}` in their values, and the editor of terms in the browser, by `stroom-gwt/UI-GUIDE.md`, with its stories.
   Analytic rules and reports have a time zone that their author can set, and run in that of the user they run as if
   none is set, where today they are in UTC.

   Decided 2026-12-14:

   - **Receipt rules for proxies.** A proxy of this version asks for the new form of the rules, by a parameter of its
     request, and gets every rule, literals and condition items included. Any other request gets the old form, as
     today, with a rule that needs the new form left out and the reason logged. A rule that needs the new form is no
     longer refused when it is saved or imported.
   - **Old terms become typed when their value is edited.** The editor of terms keeps a term untyped, with its
     wildcards and its `=` that ignores case, until its value is edited; then the term is saved as a literal of its
     field's type, and the editor says where a `*` or the case of the text would now be read otherwise. Stage 9's
     checker moves the rest.
   - **Built in six tasks:** 5a `has` in expressions and in memory; 5b `has` in each source's own search, with the
     functions `has()` and `similar()` of a source's options; 5c receipt rules, processor filters and analytic rules
     typed, with the proxy's form; 5d conditional formatting rules and `${x}` in the values of terms; 5e the editor of
     terms in the browser, with its stories; 5f the time zones of analytic rules and reports.
   - **How 5a was built**, 2026-12-14: `has` and `has_cs`, with `!has` and `not has`, are the function `Has`,
     which can also be called as `has(a, b)`, so `has` is a name of a function as `contains` is. A word is a run of
     letters and digits, by `Character.isLetterOrDigit`, and every word of the pattern must be a whole word of the
     text, in any order, so `'login' has 'log'` is false; the words in a pair of double quotes are a phrase, which
     must be there in that order, one after another. Case is ignored, by lowering both, unless `has_cs`. A pattern
     with no word, or a double quote with no other to end its phrase, is refused when it is written and an error
     for the row when it isn't. In a `where`, `has` is a condition item, so every source has Stroom check it on
     the rows the rest finds, and it is exact everywhere; 5b makes it the source's own search of an analysed field,
     with a condition of terms of its own. The tables of expressions and of sources have its cases, of stage 5. The
     help of `where` says to use `has` to find words.
     - **After review**, 2026-12-14, decided and fixed: a mark that combines with a letter, as an accent written
       after it or a vowel sign of Devanagari, is part of its word, the text is composed (NFC) before it is split, and
       case is lowered one character at a time, so `İstanbul` has `istanbul` and a decomposed `crème` is one word;
       `TestHas` tests it in every build, as the cases of stage 5 run only with `testAllCases`; `has_cs()` and
       `contains_cs()` can be called as functions, as the help lists them; and the help of the editor reads
       `contains`, `has` and their `_cs` forms as the name of a function where a bracket follows and no value comes
       before. A condition item of `has` in a search of Lucene 5.5.3 shards was thought to be refused, but the plan
       takes it out of what the index searches, as for the current Lucene, which a test now shows.
   - **Decided for 5b**, 2026-12-14: `has` and `has_cs` are conditions of a term, `HAS` and
     `HAS_CASE_SENSITIVE`, so that a source can search them and the editor of terms can offer them, rather than
     condition items that each index would have to read as StroomQL; the API only gains the two values. A word of the
     pattern that a field's analyser drops is left out, and a pattern of which it keeps none is refused, as it would
     mean nothing. `similar(Vector, 'text')` is the untyped `=` of a field of vectors that saved searches already have,
     so no condition is added for it. `has()` takes the options of Elasticsearch's text fields that keep its meaning,
     and the options of a keyword field, its case and the fuzziness of whole values, stay with the `=` of the
     editor's terms for now.
   - **How 5b was built**, 2026-12-14: StroomQL reads `x has 'text'` and its forms with `_cs`, `not` and `!` as a
     term, typed as text, in every clause, and `has(x, 'text', ...)` and `similar(x, 'text')` as terms in a `where`;
     a pattern with no word or an unclosed quote is refused when it is read. Anything else, as
     `lowerCase(x) has 'a'` or a pattern that isn't text, is still a condition item, and `has()` with options or
     `similar()` outside a `where` is refused by the function. `HasPattern` holds a pattern, its parts between and
     inside quotes, and the words of text, for `Has` and every source. Stroom works out a typed `has` term as its
     condition, by `TypedTerms`, and an untyped one, as a parameter gives, by `has`'s words in
     `ExpressionPredicateFactory`; either refuses options, which only a source's own search can use.
     `IndexSearchPlan` searches `has` of an analysed text field exactly, by the analyser's words and case, narrows
     `has_cs` where the analyser lowers case, as Lucene's standard and English ones do whatever the field says, and
     any phrase where the field has no positions of words, as the analyser may make several words of one of has's,
     and leaves it to Stroom's check on any other field. Where Stroom checks a part of a `where` that holds a `has`
     that is the index's own search, it keeps the index's meaning: a `not` of just that `has`, as a part by itself,
     is searched by the index, and Stroom only checks that the row has a value of the field, which, as for
     `is null`, doesn't refuse a search whose values can't be had; Lucene gives Stroom the test of its analyser, by
     its words and their positions, for any other part; Solr and Elasticsearch, whose analysers Stroom can't run,
     refuse `has` in an `or` or a `not` with a part that Stroom checks, and in a `not` of more than it. `has()` with
     options is refused in any part that Stroom checks, as only the index can use them. Lucene, of both versions, searches each word that the analyser makes of
     the text between phrases, and each phrase at the positions of its words, all of which a row must have, and
     refuses a pattern of which the analyser keeps no word; streamed rules, which use Lucene in memory, find the
     same. Solr searches each word, as `has` splits it, and each phrase, through its own analyser, and has `has_cs`
     checked by Stroom, as its analyser's case isn't known. Elasticsearch searches a text field with a match of all
     the words between phrases and a phrase match of each, leaving out a part with no word and, by `zero_terms_query`
     of `all`, one of which the analyser keeps none, with the options of `has()`, whose phrase slop applies to
     the quoted phrases, and refuses any other option or a value that the option hasn't. A typed term of a field of
     vectors, as `Vector = 'text'`, is refused, with `similar()` suggested. The term of `similar()` is marked by its
     option `similar`, so that every source refuses it of a field that isn't of vectors rather than comparing the
     field with the text. The cases of `has` in `sources.md` hold
     in memory, in SQL by Stroom's check, and in Lucene for each analyser that lowers case and splits at what isn't
     a letter; with another analyser `has` finds its words, as `TestLuceneMemoryIndex` shows. The help of `where`
     says that `has` is a source's own search of an analysed field, and lists the options and `similar()`.
     - **Left as they are**: Solr and Elasticsearch analyse the pattern themselves, so a pattern of which their
       analyser keeps no word isn't refused: Elasticsearch finds every row for it, and Solr what its parser makes of
       none. An index can't tell a value of no words, as `''`, from none, so a `not` of `has` leaves out a row
       whose value its analyser makes no word of. The condition sets of fields don't offer `has` yet, which 5e's
       editor of terms does.
   - **Decided for 5c**, 2026-12-15: a typed `=`, `!=`, `in`, `==` or `!==` of an obfuscated field of receipt rules
     compares whole text with its case, so its values are hashed for proxies, and any other typed term or condition item of one is
     sent in clear, as a condition that can't be hashed always was. A proxy gives a proxy after it the form that it
     asks for, as Stroom does. Processor filters and analytic rules already work out typed terms, so 5c proves them
     end to end, and a processor filter with a condition item, which the database that chooses its streams can't work
     out, is refused when it is saved, rather than failing each time its tasks are made.
   - **How 5c was built**, 2026-12-15: the hashed rules that proxies fetch take the parameter `form`; a proxy of this
     version asks for `typed` and gets the rules as they are saved, literals and condition items included, with the
     values of obfuscated fields hashed, and any other request gets the old form, made from the typed one by
     `ReceiveDataRuleForms` in `stroom-receive-common`, which a proxy uses too for a proxy after it: the values of
     terms as plain text, so a hashed typed `=` becomes the untyped `=` of the hash, which matches as it did, and no
     condition item. So that an older proxy refuses more rather than less, a rule that drops or rejects has each
     enabled condition item read as whichever of true or false makes it match more, true unless under a `not`, with
     the logic worked out over them, so it may match everything, or nothing and be left out; a rule that receives
     with one is left out, and what it would receive falls to the rules after it. Each is logged once for each
     version of the rules, and a proxy's health check asks for the typed form too, so that polling doesn't log them.
     A disabled condition item is never sent, and a rule with no expression is sent as one that matches everything.
     A proxy works out a typed term of a hashed field, as `Feed = 'hash'`, as a condition of the hashed attribute
     that it adds, and a condition item in clear from the attributes. Receipt rules with literals or condition items
     are no longer refused when saved or imported. `ProcessorFilterServiceImpl` refuses an enabled condition item
     when a filter is created or imported, or updated with a new expression, so that one saved with a condition
     item before can still be disabled or re-prioritised. Tests show a typed processor filter making tasks only for the
     streams it chooses, and a streaming rule finding the same events by `has` and by a condition item.
   - **Decided for 5d**, 2026-12-15: a dashboard's parameter alone in a typed term is read where the types of
     fields are known, on the server, by the type of the term's field, and refused with the reason if it can't be
     read; conditional formatting rules get one matcher of a term on a column, by the rules of column filters, now,
     which stage 6 points the box of column filters at.
   - **How 5d was built**, 2026-12-15: `ResultStoreManager` writes the parameters of every search into its typed
     terms, for each source of a join too, after the current user and the reference time are added, by
     `ExpressionUtil.replaceExpressionParameters` with `FieldParamLiterals`, from the fields that
     `DataSourceFieldTypes` keeps of the data source. A value is written as StroomQL's `where` writes one of the
     type: a number in full, a boolean, a datetime read as a date term is, in the time zone of the search, so
     `day() - 1w` can be given, as an instant in UTC, a date, a duration in its units, and an IP address as text,
     as it has no literal. A field the source doesn't declare is text, as for a Data Connection, whose fields depend
     on its SQL. The pattern of `has` is text. The browser, which builds parameters from the selections of other
     panes, leaves a parameter alone in a typed term of a query pane's search as it is, and sends its value with
     the search's parameters (`replaceExpressionForSearch` and `getSearchParams`); elsewhere, as in the rules of a
     table, it writes it as text, which the column's format reads. A parameter in the text of a typed term is
     joined to it, and refused for a field that isn't of text; so that a dashboard's parameters never change a
     query, a term of StroomQL whose text has `${` in it is marked as one that takes no parameters
     (`ExpressionTerm.takesParams`, false only), which the server and the browser leave as it is.
     `ColumnConditions` works out the condition of a
     conditional formatting rule: a term compares the values of a column as its format reads them, and what is
     typed by the format too, a datetime by its pattern first; a column with no format compares each value as its
     own type; case is ignored unless the condition says; `*` and `?` are wildcards of `=`, with `\*` and `\?`
     the characters; `!=` finds a row with no value; `=` compares a value that can't be read with the text the
     column shows, or its own text where the format shows none, as text in a column of numbers; and an order with
     a value that can't be read as a format of numbers, datetimes or durations is refused. A typed and an untyped
     term match alike. A condition item, and a term of `in dictionary`, `has` or the starts of words, are worked out
     by `ExpressionPredicateFactory`. A rule that can't be worked out matches nothing and is reported, where it
     failed the table, other than one that hides rows, which still fails it.
   - **5d review fixes**, 2026-12-15: plain text in a rule is one value, commas and all, other than for `in` and
     `between`; an error and XML compare as the text the column shows whatever the format; `\` escapes only `*` and
     `?`, in finding wildcards and in removing escapes alike. A parameter with a default, as `${x:-5}`, is sent
     with its value under `x`. The value picker's scope and a query pane's selection query keep a parameter alone
     in a typed term for the server, as a search does: `FetchFieldValuesRequest` carries the parameters, and
     `SuggestionsServiceImpl` writes them in by `FieldParamLiterals.replaceParameters`, leaving the scope's
     expression out if one can't be read. `ParamLiterals.split` splits a value of `in`, a datetime's by
     `DateExpressionParser.splitValues`. The providers of data no longer write the parameters in again after
     `ResultStoreManager` (event searches, which don't pass through it, still do). The audit log records the
     expression as it was searched, by the types of the source's fields, or as text if one can't be read.
   - **Decided for 5e**, 2026-12-15: the browser writes the literal of an edited term itself, by its field's type,
     with the readers of literals it already has, so saving stays as it is and nothing waits for the server; text
     that can't be read as the type is refused in its box, and an item left so is marked and refuses OK and Save.
     A typed `=` stays exact: where an old term's edited value has a `*` or `?`, or letters whose case now matters,
     a note says so and points to `contains`, `starts with` and `ends with`, which ignore case, and `matches
     regex`, with no new conditions. A condition item is edited, and can be added, as one line of StroomQL, which
     the server reads when its editing ends, giving its fields or the reason; adding one is offered only where
     the screen's sources can search by one, as editing is wherever one is shown. `has` and `has_cs` are offered
     for every text field, the source searching them where it can and Stroom checking each row elsewhere.
   - **How 5e was built**, 2026-12-15: `TermLiterals` (in `stroom-query-api`, so the browser has it) writes the
     literal of what is typed in a term's boxes, by its field's type and its condition, with the shape checks of
     `StroomQLLiterals`: a whole number in range for an ID, integer or long, a number for a float, double or
     decimal, `true` or `false`, a real date and time or an expression with brackets for a date, a date or an
     expression for a day, and a duration with no calendar units, in range, for a duration; text of every other
     type, and of `contains`, `has` and the like whatever the type, is quoted. A field of no known type is read by
     the shape of the value. A parameter alone is kept for the server to read as the type, and one in the text of a
     value that isn't text is refused. The values of `in` are split at the commas outside quotes, and shown in one
     box, quoted only where they would be read otherwise. The client's `Term` keeps what it was saved with until
     its field, condition or boxes change, and once they do it is typed; an untyped term so edited carries a note
     for `=`, `!=` and `in` on text where the value has `*`, `?` or letters, and text that can't be read is kept
     as typed with its reason, marking its box, its item (whose name says why), and refusing the query's Run, the
     dialog's OK and the document's Save, through `HasInvalidInput` on `ExpressionTree`. A condition item is
     edited by `ConditionEditor`, one box of StroomQL, which is read by `POST /expression/v1/readCondition`
     (`ExpressionResource.readCondition`) when typing stops and when editing ends: the server gives the fields by
     `ConditionFields.fieldsOf` and checks them against the source's from `DataSourceFieldTypes`, any being taken
     where those aren't known. Until it has been read, a condition can't be kept, as its fields aren't yet known.
     Add Condition is offered by `ExpressionEditorController.setConditionsAllowed`, set by the receipt rules'
     editor, and always on a dashboard's query pane. `has` and `has_cs` are in the condition sets of text and
     keywords of Lucene indexes (`LUCENE_TEXT` and `LUCENE_KEYWORD`, by `ConditionSet.getLucene`), Elasticsearch
     and Solr, and in the browser's own sets. They aren't in `DEFAULT_TEXT` and `DEFAULT_KEYWORD`, which fields
     that SQL searches declare too, as of annotations and users, as `TermHandler` can't find words, nor in those of
     SQL, row matchers, reference data, statistics or receipt rules, whose evaluators don't work it out. So "every
     text field" of the decision is every text field whose source can search it. A box of a term or
     condition, which has no room for a line under it in a row, is marked (`aria-invalid`) with the reason as its
     tooltip as it is typed, and the note shows as it is typed. Fixed on the way: since 3d the browser sent every
     untyped term without its value, as its encoder (RestyGWT) leaves out a field whose getter is `@JsonIgnore`,
     as `ExpressionTerm.getValue()` is, so that a dashboard's query and its value picker's scope lost the values
     of untyped terms; the getter is no longer ignored, and Jackson, which sees only annotated getters there
     (`@JsonAutoDetect`), still saves the field, so a literal isn't saved again as plain text.
     After review, 2026-12-16: a read in flight is noted in `PendingInputs` (in the widget library), and the
     query's Run, Enter in a condition, a dialog's OK and a document's Save and Save As write what is typed in a
     condition being edited and wait for its read, then go on, rather than refusing it as still being read; an
     action that waited doesn't write again when it is run, so a read that fails doesn't have it wait for ever. A
     read that fails, as when the server can't be reached, gives the condition a reason that it can't be kept, and
     it is read again when Enter is pressed in it, or Run, OK or Save is asked for while it is edited. A copy of a
     condition still to be read is read itself, as the answer goes to the condition. A receipt rule has no data
     source, so the editor sends the names of the rule's fields with the condition (`fieldNames`), and the server
     takes only those. A term whose `${x}` is text, as StroomQL writes it, keeps it as text while its value isn't
     edited, though its field or condition is. An old `between` shows its values trimmed, as the boxes are, so it
     isn't taken to be edited when it isn't. A value picked for a term is written by its field's type. The values
     of `in` that the value picker ticks and adds are split as the box shows them, a value with a comma being in
     quotes. A value of an IP address field must be an IPv4 or IPv6 address, or a network in CIDR notation, as
     the server reads one.
   - **Decided for 5f**, 2026-12-16: an analytic rule and a report have a time zone, on their Settings tab. Their
     query's dates, `day()` and periods are read in it, their cron schedule is read in it, and the dates they
     write, in detections, report files, the names of those files and emails, are written in it. A rule or report
     with none runs in the time zone of the preferences of the user it runs as, and where that is Local, which is
     a browser's and means nothing on a server, in UTC. The box of a time zone there offers "User it runs as"
     first, then UTC, Id and Offset, with no Local. The server setting `stroom.analytics.timezone`, which only the
     dates of detections were written in, is removed.
   - **How 5f was built**, 2026-12-16: `AbstractAnalyticRuleDoc` has `timeZone`, null being the user's.
     `RuleTimeZones` gives the zone of a rule or report: its own, else the preference of the user it runs as,
     read by `UserPreferencesService.fetch()`, as a scheduled rule or report runs as the user of its schedule and
     a streaming rule as that of its processor filter; a table builder rule's is read as the user of its
     processing (`TableBuilderAnalyticProcessConfig.getRunAsUser()`), as its store is opened by whoever looks
     at it. Local, a zone that can't be used, and preferences that can't be read are UTC. The search requests of
     rules (`AnalyticRuleSearchRequestHelper`, which streaming and table builder rules use) and of scheduled
     rules and reports carry it in their `DateTimeSettings`. `ScheduledExecutable.getZoneId` gives the zone
     that `TriggerFactory.create(schedule, zoneId)` reads a cron schedule in, by `CronTrigger`'s new zone, so
     `0 9 *` is at nine there through a change of the clocks; the frequency and instant schedules have no zone.
     `DetectionConsumerProxy` writes the values of detections by the settings of the rule's search. A report's
     file name, its Excel information sheet and its email's times are written by
     `DateUtil.createFileDateTimeString` and `createNormalDateTimeString` in the zone, with its offset, as
     `+0100`, or `Z` for UTC; the times in a stream's meta stay UTC. A datetime with no format, which was always
     written in UTC, is written in the zone of its settings with its offset (`ValDateTime.toString(ZoneId)`),
     unchanged where that is UTC. `TimeZoneBox.offerRunAsUser` gives the box the choice that means null.
     After review, 2026-12-16: a streaming rule's request is cached as made by the processing user, so
     `StreamingAnalyticProcessorTaskDecorator` works its zone out again for each task, as the user of its processor
     filter. A table builder rule whose user has been deleted or disabled, so can't be run as, is in UTC, rather
     than failing. `RuleTimeZones` keeps a user's zone for a minute, so the zones of many rules, as when their
     stores are listed, don't each read the user's preferences. A stored zone of `Local`, or of no use, which the
     server runs in UTC, is shown as UTC in the box, not as "User it runs as", which is no zone, so saving doesn't
     change it. The schedule picker of a rule's or report's execution schedule shows the next time in its zone:
     `GetScheduledTimesRequest` carries the schedule's document and user, and `ScheduleService` reads the zone by
     `ScheduleTimeZones` (in `stroom-job-api`), which `AnalyticScheduleTimeZones` gives from the rule or report as
     last saved, as the schedule's user. Dates in a zone that `DateUtil` writes have the offset as ISO 8601 writes
     it, `+01:00`, as table cells do, other than in file names, `+0100`. The time of a detection (`DetectTime`)
     stays UTC. The schedule's user is run as only where the current user may run a schedule as them, as saving
     checks, so asking for a schedule's times can't run as another user or show their zone. Left as it was: a
     rule's or report's query run in its editor is in the viewer's zone, not the rule's, so its `day()` can group
     rows otherwise than the rule does; and the schedule picker reads the zone the rule was last saved with, not one
     chosen since.
6. The grammars of quick filters and column filters, `RowValueFilter`, `ValPredicateFactory`, include and exclude, and
   the quick filters that match in the browser, moved to the server. Those whose rows are only in the browser send
   them or are given them. The old tokeniser and `SimpleStringExpressionParser` go.

   - **Decided for 6**, 2026-12-16: built in five tasks. 6a the grammar of quick filters and column filters, in
     `stroom-query-language`, the rules of a term and its match types shared and the column filter's entry rule
     having no names of fields, with mistakes said in the words of this record and where they are; 6b the quick
     filters of the server, those that the database works out and those that Stroom does, with typed fields, the
     precedence of this record, the same result from either, the advanced quick filter's reading and writing, and
     the help; 6c column filters, the box, the ticks, the formats, include and exclude, and conditional formatting
     rules; 6d the lists that filter in the browser; 6e the old tokeniser, `SimpleStringExpressionParser`,
     `StringPredicateFactory` and `FilterFieldMapper` go, with `ValPredicateFactory`, which 6c left unused
     (agreed 2026-12-16). The quick filter of 6d is for lists of things that Stroom
     holds, such as the fields of an Elasticsearch index, the lists of names of fields, the dynamic columns, the tags
     of nodes and the members of a floor map's cluster, which send their rows to the server where only the browser
     has them. Pickers, such as the popup of a selection box, key bindings, keyboard shortcuts and the words of a
     list input, aren't quick filters: they keep a plain contains that ignores case, in the browser, as a typeahead
     does. `+abc`, which isn't a match type of this record, is no longer one, so it contains `+abc`. The filter rules
     set aside on 2026-11-25 are read for what they had, as the code they changed has moved on since.
   - **Decided for 6d**, 2026-12-16: the lists that filter in the browser send the text, their fields and their
     rows to one endpoint, `quickFilter/v1/filter`, which reads the text as any quick filter is read and gives back
     which rows match, or the mistake, said at the box. They are the fields of an Elasticsearch index, by name and
     type; the dashboard table's column chooser, whose counts, custom and annotation columns the server adds to those
     of the data source, so the two parts agree; the members of a floor map's cluster and of a group, by name, id,
     type, area and group; the known tags of the tags dialog, whose box still types a new tag as it is; and the names
     of text fields of Elasticsearch's rerank. The other pickers keep a plain contains. The workbench's stories fake
     the server's filters with a plain contains, as no story types the grammar, which is tested in the JVM.
   - **How 6a was built**, 2026-12-16: `FilterLexer.g4` and `FilterParser.g4`, in `stroom-query-language`, with the
     entry rules `quickFilter` and `columnFilter`. A term is everything up to a space or a bracket, so `12:30`,
     `http://host` and `O'Brien` are one term each, other than a quoted value, which the lexer takes with the name,
     `!` and match type before it, so `type:"a b"` and `!="a b"` are one term. `and`, `or` and `not` ignore case and
     are only words alone, so `android` is a term. `FilterReader` reads the text of each term: a name that is one of
     the list's, ignoring case, else part of the value; `!`, where something follows it; the longest match type; and
     the value, whose quotes are kept where they don't start it, so `O'Brien's` and `say"hi"` are as typed. A value
     that starts with a quote and doesn't end with it is refused, as is a term, word or bracket straight after a
     closing quote. A regular expression of `/` or `=/` keeps its groups, `/(a|b)`, where its brackets close as many
     as they open. A match type other than `=` and `==` needs a value. `\` makes the next character part of the
     value, other than in a regular expression, which keeps its own escapes, and before `*`, `?` and `\` in a value
     that is matched by `=` or `==`, typed or because the field can't contain, which keeps it for the wildcards. A
     term with no name where the list has no default fields is left out, as before. It reads to the expression
     of terms that `SimpleStringExpressionParser` gives, with the same conditions, a term with no name being of each
     default field, under `or`; so 6b can move each list to it, where it changes only the precedence, `+`, quotes and
     what is said of a mistake. Mistakes are said where they are: a word with no term after or before it, a bracket
     that isn't closed or closes nothing, brackets with nothing between them, and a match type that a named field
     can't do. Nothing uses it yet. The cases are in `filters.md`, and `CaseTable.CURRENT_STAGE` is 6.
   - **How 6b was built**, 2026-12-16: every quick filter of the server is read by `FilterReader`: those that the
     database works out, by way of `QuickFilter` or directly, those that Stroom does, by way of
     `ExpressionPredicateFactory`, and the advanced quick filter's reading and writing, whose `QuickFilterPrinter`
     writes the match types of the reader, `~abc` for the regular expression that it is read as, and no `+`. Equals and
     order compare values, so a field that is a number or a boolean reads what is typed as its type, `enabled:1` being
     `true` and `id:1e3` being `1000`; a named field that can't read it is a mistake, a default field that can't isn't
     looked in, and a value that no default field can read is a mistake rather than a term that matches nothing
     without saying why. Fields of other types, such as dates, keep the value as it is typed, for the evaluators to
     read as before, as no list has one yet. A list's database and Stroom give the same result, as was decided on
     2026-12-16 for quick filters only, saved terms keeping their meaning: the database compares a quick filter's
     text that contains, starts, ends or equals in a collation that has accents as well as by the column's index, and
     equals has `*` and `?` as wildcards, `\` before one making it itself, and `%` and `_` as themselves, as Stroom
     has them; Stroom reads `*` and `?` in contains as themselves, and a regular expression ignores the case of any
     letter, as the database does, and equals reads `\` as the database does, by a regular expression of the whole
     value where it has wildcards. The screen's own terms, as the users list's, aren't a quick filter, so keep their
     meaning. A regular expression that can't be read is said at the box. The document permission screens filter by
     the same matcher as the explorer tree, apart from the screen's own expression, and a tag is matched by each of a
     document's tags, in both, rather than by them all joined, so `tag:=foo` finds a document with two tags. The annotation tag's UUID was a number field, so is now text, found by
     the conditions of an id. Brackets straight after a term's first character are part of the term where they close
     as many as they open, so that `=week()`, `~(xml)` and `/(a|b)` read as they did, other than after `and`, `or`
     and `not`, so `not(a)` is `not (a)`. The help of the box says the precedence, the match types of order and case
     and `\`.
   - **How 6c was built**, 2026-12-16: the box below a column's heading is read by `FilterReader` and worked out by
     `ColumnConditions`, as conditional formatting rules are, naming the column by its id. A term with no match type
     is contains of text, and of text that the format can't read, and equal of a number, a date or a duration, `*`
     and `?` being themselves; a whole number typed in a column of durations is milliseconds, as a number in it is.
     A mistake, as `>abc` in a column of numbers or a quote that isn't closed, comes back with the table's result by
     the id of its column (`TableResult.columnFilterErrors`), the box is marked invalid with it as its title, and
     the table shows no rows until it is put right. The ticks list the text that the column shows, with no value as
     an entry of its own (`ColumnValueSelection.noValue`), after the others, and match that text exactly, or the
     text of the value with no format, as ticks saved before 8.0 are; the list's own filter is a quick filter of
     that text, whose mistake is said at its box. A quick filter, and a field of several texts, compare a field of
     text as text, so `>2024` is in the order of text there and a value that isn't a date isn't a mistake. The
     formatting rule of each value in the list is worked out on its row as the table's are. Include and exclude of a
     column that totals are ignored, with a warning that points to the box and `having`, as the browser can't yet
     tell such a column in the settings.
   - **How 6d was built**, 2026-12-16: `QuickFilterResource` (`POST /quickFilter/v1/filter`) takes the text, the
     default fields, every field that a term may name and the rows, each the texts of its fields by name, and gives
     back the indexes of the rows that match, in order, or the mistake. It reads the text by `FilterReader` and
     `ExpressionPredicateFactory`, every field being text that may have several values, so `area:=lobby` finds a
     member in two areas; with nothing typed every row matches, and the browser asks nothing. `QuickFilterRows`, in
     the browser, sends a list's rows and passes on the reply to the last text only; `TextFilter` filters a list of
     texts, for a component, which makes no requests of its own. The fields of an Elasticsearch index are filtered by
     `name` and `type` and keep their tree: a multi-field that matches shows its parent, open. The rerank's text
     field names are filtered by `name`; the dashboard table's column chooser sends the names of the counts, custom
     and annotation columns that it adds, so they are read as the data source's fields are; the known tags by `tag`,
     where nothing typed lists them all, and Enter still adds what is typed as a tag; a floor map's cluster by
     `name`, `id`, `type`, `area` and `group`, after its Area and Group lists; and a group's members by `name`,
     `type` and `id`, hiding rows but keeping their ticks. Each box is marked invalid with its mistake as its title,
     and the column chooser's with the mistake that its own columns' filter finds, as the data source's fields are
     read by the same grammar but say none. The two boxes that aren't quick filter widgets, the tags and the
     members, wait 300 ms after typing stops and ask nothing for a key that doesn't change the text. A reply to
     text that has since changed or been cleared is dropped, and a request that fails shows every row with why at
     the box rather than an alert. The fields of an Elasticsearch index are filtered again when they change, by
     their kind and name, as a mapped field and the virtual field of its name are two rows.
     As before, words that a space parts must all match, each in any of the default fields; `or`, `not`, brackets,
     names and match types are now read as in every other quick filter.
   - **How 6e was built**, 2026-12-16: `SimpleStringExpressionParser`, with its own tokenising of a quick filter on
     StroomQL's `Tokeniser`, which StroomQL keeps, `StringPredicateFactory`, `ValPredicateFactory`, `FilterFieldMapper`
     and `FilterFieldMappers` are gone, with their tests and the cases of the old parser, as `FilterReader` and
     `filters.md` cover what they did. `FieldProvider` is a class of its own in `stroom.query.language.filter`. The
     word boundary match type, `?`, which was the one part of `StringPredicateFactory` still used, is
     `WordBoundaryPredicateFactory`, with its cases. The fuzzy matcher and the match comparator, which nothing used,
     went with it. `?` now finds each word typed at the first word of the text where it fits, reading the text once,
     where its regular expression tried every way of skipping words before failing, which took minutes for a few
     hundred characters; otherwise nothing that a user sees changes.
7. Lists and JSON, with the fields of sources that have more than one value. Elasticsearch joins the values of a
   field with more than one into one text, even of a field of numbers, which is an error for the row where an
   expression uses it as a number; such a field should give a list.
   - **Decided for 7**, 2026-12-16: built in five tasks. 7a the types, a list and JSON, how they are stored,
     compared, hashed and written as text, and the casts; 7b the expressions, `['a', 'b']`, `x[0]` and
     `doc['user']`, `in` a list, `+` of two lists, `length()`, `hasValue()`, `toList()`, `isList()`, `isJson()`,
     `parseJson()` and `jsonValue()`; 7c `expand` in StroomQL; 7d the sources; 7e the results of dashboards and
     queries, in the browser. A field of Elasticsearch or of the index is a list where its settings say that it has
     many values, a new setting of each, so its type is known when a query is compiled; a field that isn't gives its
     first value, of its type, where a row has more than one, and the search warns that the field has more and
     should be set as having many, as the index gives its first value today. JSON comes from `parseJson()` and from
     Elasticsearch's object and flattened fields.
   - **How 7a was built**, 2026-12-16: `ValList`, type 18, holds values, any of which may be null and none of which
     is an error, a byte, short or integer being held as a long and a float as a double; the type of its values is
     the one kind of those that aren't null, or `any` where they are of more than one kind or there are none, so two
     lists of the same values are stored, hashed and grouped the same however they were made. It is shown as
     `['a', null, 'it\'s']`, with text as a literal, JSON as its JSON text and other values as they are shown, and
     written in an expression as its literal. `ValJson`, type 19, holds parsed JSON as its text with no spaces, its numbers read
     exactly, JSON's null being null; it is shown as that text, other than JSON text, which is shown without its
     quotes, and written as `parseJson('…')`; text with more after the JSON isn't JSON. A list is stored as the type of its values, or -1 for `any`, their
     number and then each value, and JSON as its text, in results and between nodes; Plan B stores the same bytes
     after the type, and `countUnique()` and its kin hash them. Two lists are `=` where they have the same values in
     the same order and nulls in the same places, values of two kinds in lists of `any` not being the same, and
     JSON or XML in a list being the same where its text or bytes are, as grouping takes them; a list has no `<`,
     and JSON has neither, which is refused as for XML. Rows are sorted by a list's values, one by one,
     a list that starts another first, and by JSON's text, until stage 8. A list of one value is cast to the type of
     its values, and is null with more or none, as a list of `any` always has; one of text, or of
     another type, is refused with `x[0]` suggested, by `toInteger()` and `toFloat()` too. JSON that is a boolean or a number is cast to a boolean or a
     number, the number read as a decimal would be, is null where it holds anything else, and is refused for other
     types with a cast of its text suggested. `sum()` and `average()` give an error for a list or JSON, as for an IP address, and `stDev()` and
     `variance()` leave them out, as they do IP addresses and datetimes. Nothing
     makes a list or JSON yet; 7b does.
   - **How 7b was built**, 2026-12-16: `['a', 'b']` is a list whose values are of one type, with the widening of
     arithmetic, as the branches of `if()` are; a list of constants is a constant, and a value of a row that doesn't
     fit is an error for the row. `x[i]` picks from a list by number, from 0, or from -1 for the last, and from
     JSON by number or by a name in quotes, `doc['user']['name']`, giving JSON; a number past either end, a name
     that isn't there, a pick from JSON of the wrong shape and JSON's null are null, and a pick from anything
     else, or of a
     list by a name, is refused. `x in Groups`, with no brackets, looks in a list as `=` compares, a value of
     another kind in a list of `any` not being equal, and `x in (Groups)` is refused where `x` isn't a list.
     `+` joins lists into one of one type. `length()` counts a list or JSON that is one, `hasValue(list, x)` is
     `x in list`, `isList()` and `isJson()` test the type, `parseJson()` reads text, written text that isn't JSON
     being refused and `parseJson('null')` null, and `jsonValue(doc, '$.user.name')` picks by a path of `$` and
     `.name`, `['name']` or `[0]` steps, reading text as JSON first. `toList()` makes a list of a list, of JSON that
     is one, as JSON, and of any other value, a list of one, and is null for other JSON; `toList(x, 'string')` casts each value as the cast to the type does, a JSON boolean being cast to a
     number as a boolean is. Lists and JSON have categories of their own in the help.
   - **Decided for 7c**, 2026-12-16: `expand Groups` gives a row for each value of a field or an eval's name, and
     `expand g = parseJson(Doc)['groups']` names an expression as eval does. It comes among the evals, after
     `where` and before `filter`; clauses after it read the name as the one value of the row, and evals before it
     still read the whole list. A list that is empty or null gives one row with null, so no event is lost from
     the counts; a value that isn't a list gives one row of itself; JSON that is a list gives a row for each of
     its values, as JSON. `expand Groups with index i` also names the value's position, from 0, null where the
     list was empty and 0 for a value that isn't a list, which is as a list of one. An event gives at most
     `maxExpandedRowsPerEvent` rows, 1,000 by default, of searches and of rules alike, and the search warns once
     where an event had more. With a window clause the copies of each row in its windows count against it too,
     so an event gives at most that many rows divided by the copies of each, and at least one.
   - **How 7c was built**, 2026-12-16: `expand` is a keyword, so a field of that name is written `${expand}`. Each
     clause adds an expansion to the table settings, of the list's expression and the hidden fields
     `__expand_1__` and `__expand_1_index__` that hold the value and position of each row; the name then stands for
     the hidden field in the clauses after it. The result stores, held in memory or in LMDB, copy each row of the
     source into a row of fields of their own before expanding it, so the source is never asked for the hidden
     fields, which a database source would warn of; a table builder rule lays out its rows by the source's fields
     for the same reason. Two clauses give every pair, and the most rows counts them all. An expand of a
     function of the window is refused, as the rows are made before they are put into windows. A streaming rule judges each event
     alone, so one with `expand` is refused, as one with `window` is; scheduled and table builder rules use the
     result stores.
   - **Decided for 7d**, 2026-12-17: found today, the index keeps the first of a field's stored values, the
     extraction pipeline the last of a repeated `<data>`, and Elasticsearch joins an array with `, `. A field of
     the index has a 'Many values' tickbox in its dialog and a column in the list, held in `index_field`, and
     dynamic indexing ticks it when a document repeats a field, never unticking it. Such a field gives a list,
     whether its values are stored or come from extraction; any other field with more than one gives its first,
     and the search warns once that it should be set as having many. Elasticsearch fields have the same setting
     among their own, and its `object` and `flattened` fields come in as a new JSON field type, which can be
     selected and picked from but not used in `where`, which says to use `filter`. Built in three commits: 7d-1
     the setting, the index, extraction and dynamic indexing; 7d-2 Elasticsearch's many values; 7d-3 its JSON.
   - **How 7d-1 was built**, 2026-12-17: an index field's `manyValues` is held in `index_field.many_values`
     (`V08_00_00_015`, after master's index migrations) and in its JSON only when true, so exported content is as
     it was; the query field carries it, and a field with it is compiled as a list. The index reads all of a
     document's stored values of such a field, in both Lucene versions, and extraction gathers every value of it,
     whether the field's own definition or the index's says so, which covers dynamic extraction; such a field is
     a list even of one value, so its type is the same in every row. Any other field gives its first value, from
     the index or extraction alike, and the search warns once of each. After extraction a row with a list among
     the fields Stroom checks is checked as the index finds it, true if any value passes, with `!=` true only if
     none is. Dynamic indexing marks a field it finds repeated in a document, and adding it again unmarked never
     unmarks it. A rule has no search to warn, so it gives the first value and warns in the server log, once for
     each rule and field until Stroom restarts, naming the rule; before, a rule read the last value, so its owner may
     need to set the field as having many (decided 2026-12-17).
     Review fixes: whether a field gives a list is decided by the query's own field types, from the database within
     a minute, which its expressions were checked against, and not by the field cache, which can be hours older;
     the field's own setting decides only where the query has no type for it. Dynamic indexing that finds a new
     field both once and repeated in one batch inserts it marked. A search warns of a field once in all its
     streams, not once in each, so the warnings don't use up its count of errors. A row kept unchecked for too
     many values is counted with its stream and event as the example.
   - **How 7d-2 was built**, 2026-12-17: an Elasticsearch field's settings have `manyValues`, held only when true,
     so exported content is as it was, with a Many Values tickbox in the field's Settings panel and a column in
     the list. A field with it is a list, even of one value, including the values gathered from nested objects;
     before, a field's values were joined as text with `, `. Any other field gives its first value and the search
     warns once of each, across all its slices. A `dense_vector` field, whose value is an array of numbers, is
     always a list and has no box. A virtual field has no values, and a mapped field whose name a virtual field
     holds has no settings of its own, so neither can be set. As with the index, the query's field types decide,
     where they have the field, and the field's settings only where they don't.
     Review fixes: a multi-field, as `tags.keyword`, has the values of the field it belongs to, so has its setting
     and no box of its own. The field the search and extraction read carries the setting, so the two agree where
     the query has no types. A field with a type conflict shows no many values, whatever is stored. Where the
     field is set but the query's types, read before, say not, the warning says to run the query again rather than
     to set it. A value no type can hold, as an `unsigned_long` above the largest long, is an error in its cell,
     where before it lost the rest of the batch. An error among a list's values is still given in place of the
     list, as for the index.
   - **How 7d-3 was built**, 2026-12-17: the new field type `JSON` (`Json`), whose values are of the type JSON, has
     no conditions, so no index can be searched by it; Lucene and Solr don't offer it. An Elasticsearch `object` or
     `flattened` field is JSON; before, an object was left out and only its leaves listed, and a `flattened` field
     was left out as unsupported. Elasticsearch's `fields` hold only an object's leaves, so a search asks for its
     JSON fields from the hit's `_source`, cut to just those fields, and gives each whole; a name with dots is found
     whether the source holds its parts as objects or as one name, and a field within an array of objects gives an
     array of each one's value. A JSON field never has many values, since its JSON is whole. A `where` on a JSON
     field is refused, saying to pick a value out of it in a `filter`, as `filter user['name'] = 'bob'`. Extraction
     reads a JSON field's text as JSON, and text that isn't JSON is an error in its cell.
     Review fixes: objects were once not fields, so a virtual field may have been given an object's name; it keeps
     it, and the object's JSON is left out of the index's fields (decided 2026-12-17). A new virtual field still
     can't take a mapped field's name. Once a JSON field's path crosses an array, its value is always an array,
     with a null for each element without one, so it has the same shape in every hit and its positions are the
     array's (decided 2026-12-17). Parts that the source holds as names with dots, as `{"host.name": "a"}`, are
     gathered into the object, with any part it holds whole, and every split of a name with dots is tried. The
     source is read as the client gives it, with no second parse, so one hit can't lose the rest of its batch. The
     refusal names a filter or a column, as it is shown for dashboards too, and gives an example only for a name
     StroomQL can write as it is.
   - **Decided for 7e**, 2026-12-17: found today, a list in a column formatted as a number, datetime or duration
     is an empty cell, as the formatter casts the whole list to one value, and it reaches a visualisation as its
     text, as JSON does. A column's format applies to each value of a list, and the cell keeps the list's own form,
     as `[2026-01-01T00:00:00.000Z, null]` or `['a', 'b']`, in the table, downloads and rule output alike. A column
     filter or conditional formatting rule on a list is true where any of its values passes, and `!=` only where
     none is equal, as a `where` on a field with many values is. The tick filter of a column of lists lists each
     of their values, and shows a row where any of its values is ticked, an empty or null list being the empty
     tick. A visualisation is given a list as an array of its values, each converted as the column's format says,
     and JSON as the object or array it holds, other than with a format of text, which gives their text as now.
   - **How 7e was built**, 2026-12-17: a column formatted as a number, datetime or duration formats with a
     `ListFormatter`, which formats each value of a list and keeps its form; a value the format can't show, as
     text in a column of numbers, is as the list shows it. A column with no format, or of text, shows a list as it
     always has. Column filters and conditional formatting rules, which are read alike, work out each condition
     for one value, `between` included, so one value must be in the range, and a list passes where any of its
     values does; `!=` is that none is equal. A list has no value, for `is null`, where none of its values has
     one, as an empty list. The tick filter lists each value of a list, an empty list being the empty tick, and a
     row shows where any of its values is ticked, so unticking one value hides only the rows that have nothing
     else ticked. Every visualisation, and a flat result, is given a list as an array of its values, each
     converted as the column's format says, and JSON as plain values, an object being one in the order of its
     names and a number as it was read; a format of text gives their text. A column with no format takes that of
     a list's values, other than text, so a list of text is an array rather than one text.
     Review fixes: a column's filters keep reading a day or a datetime without a zone in the zone of the column's
     format, which wrapping its formatter had lost for the table's. A visualisation's minimum, maximum and sum
     count each number of a list. Text in a formatted list is always quoted, as a datetime or duration format
     shows text as it is, which would be lost among the list's commas. A column with no format takes one from its
     first value once, so a later row can't change it. A list in a column of durations that is grouped by is an
     array of each value's group, as it is where it isn't grouped. A value in the tick list of a column of lists is
     styled by the rule that it alone matches, not by one that another value of its list set off.
8. Sorting and grouping by these rules.
   - **Decided for 8**, 2026-12-17: found today, a sort of text ignores case, numbers sort as doubles, a column with
     no format puts numbers before words, a column of durations sorts as one with no format, nothing has `nulls
     first` or `nulls last`, and a result held in LMDB is sorted by reading every row of a group on each fetch and
     keeping at most `maxSortedItems` of them. Built in three tasks, each reviewed and committed on its own: 8a
     sorting and grouping by the rules of this record; 8b `nulls first`, `nulls last` and ignoring case; 8c sort
     tables. Text sorts by its code points, as the record says, and a sort can ignore case: a tick in the sort menu
     of a dashboard's column and `sort by Name ignoring case` in StroomQL, beside `lowerCase()`. A sort saved before
     this has no `caseSensitive` property, which is read as ignoring case, so it sorts as it did; a sort made after
     it says whether case matters. The sort menu of a dashboard's column has nulls first and nulls last, and the
     sort keeps them, as StroomQL does. Sort tables are made only for results held in LMDB, a few for each, by a
     setting of the result store; results held in memory are sorted in memory.
   - **How 8a was built**, 2026-12-17: `SortOrder` puts values in the order of this record, nulls first and errors
     last by their messages, with kinds in the order of an `any` column, false before true, periods by months and
     then days, lists value by value and JSON and XML by their text; text ignores case by Unicode's simple folding
     until 8b lets a sort say otherwise. A date among datetimes is at its midnight in the time zone of the table, or
     of UTC where that zone can't be used, so a sort always has an order. A column's sort reads each value as its
     filters do (`ColumnConditions.sortValue`), so a column of numbers, datetimes or durations reads text as one and
     a column of text sorts by what it shows, and what the format can't read sorts with the nulls. A column whose
     expression has no static type is marked as `any`, and its group values are keyed by `GroupValues.keyForm`: a
     whole number that fits a long is a long and any other a decimal where its exact value fits one, so long `5`,
     double `5.0` and decimal `5.00` are one group in memory and in LMDB. Left as they are, for the user to decide:
     the unique counts still count `5` and `5.0` apart, as their hashes are stored and sent between nodes and would
     change; and join keys are still text, so number `42` matches text `'42'` and a blank key matches nothing, which
     differ from "Grouping and joining". Review fixes: a table whose time zone can't be used sorts in UTC rather
     than failing; a column of datetimes reads whole-number text as milliseconds and a column of numbers reads a
     period of days as milliseconds and a boolean as 1 or 0, as they show them; a sort reads each row's values once
     (`CompiledSorter.sort` and `apply`) rather than at each comparison, and folds case without making new text; and
     the changelog says that numbers held as text in a column with no format now sort as text.
   - **Decided after 8a**, 2026-12-17: `countUnique()`, `countDistinct()` and `dcount()` count numbers that are
     equal as one value, as grouping does, so their hashes of whole doubles, floats, ints and decimals change, and
     a sketch kept from before the upgrade may count such a value twice; this is done with 8b. Join keys follow
     "Grouping and joining" in a task of their own, 8d, after 8c. Each result keeps 4 sort tables by default, a
     setting of the result store.
   - **How 8b was built**, 2026-12-17: `Sort` has `caseSensitive` and `nulls` (`FIRST` or `LAST`), both optional
     and left out of JSON when absent, so a sort saved before reads as it did: ignoring case, with nulls first
     ascending and last descending. The sorter puts nulls, missing values and values the format can't read where
     the sort says whatever its direction, and turns only the order of the other values round when descending.
     StroomQL reads `sort by Name desc nulls first ignoring case`, the words being names rather than keywords, so
     fields called `Nulls`, `First` or `Case` still sort, and a sort made in a query says that case matters unless
     it says `ignoring case`. The sort menu of a column, in a dashboard's table and a query's, has ticks for Ignore
     Case, Nulls First and Nulls Last, dead until the column is sorted; a sort made in the menu says that case
     matters, a change of direction or of place keeps how it treats case and nulls, and the column's tooltip says
     both. The help for `sort by` and the API's description of a sort say what they mean. Review fixes: errors are
     always last, whatever the direction or where the nulls go (the user's choice); the changelog warns that saved
     StroomQL, which is read again each time it runs, now sorts text with case unless it says `ignoring case` (the
     user's choice); the direction can come after the options, and is refused if given twice; choosing Nulls First
     or Nulls Last where the sort already puts them clears it; `countUnique()` merges a list kept before key forms by
     key forms; and the comparator of values as they are, which nothing used, is gone.
   - **Decided for 8c**, 2026-12-17: sort tables are an issue of their own, to be tested and profiled, rather than
     part of this record's work; what was decided for them is in [Sort tables](#sort-tables). 8c is instead a fix
     found while designing them: a result held in LMDB sorted the rows made for a fetch, reading each sorted column
     where it was in the results, so a fetch whose columns had been moved sorted by another column.
   - **How 8c was built**, 2026-12-17: a result held in LMDB puts each row made for a fetch in order by the values
     of the stored row it was made from, as a result held in memory already did for moved columns, so a sort follows
     its column wherever the fetch puts it. Review fixes: a stored row keeps each value once worked out, as the sort
     and the row made for the fetch both read it; and a row made for a fetch matches its columns to the stored ones
     as a sort does, by an equal column, then the same id and expression, then the same expression, so a copied
     column shows the values that its sort reads rather than nulls, and a column whose expression has changed shows
     nulls until the search is run again rather than the stored values of the old expression (the user's choice).
     Found and left for an issue of its own (the user's choice): a result held in memory keeps, for each group, the
     sort it was made with and the rows that sort kept, so a sort changed after the search doesn't change the order,
     and couldn't give the true first rows if it did without keeping every row or searching again.
   - **How 8d was built**, 2026-12-17: the key of a join is each value's kind and key form
     (`GroupValues.joinKey`), so long `5`, double `5.0` and decimal `5.00` match, text `'5'` doesn't match number `5`,
     a date doesn't match a datetime, a boolean doesn't match its text, lists match value by value, and blank text
     matches blank text; a null or an error gives no key. When a search with joins starts, the joined source's
     declared field types are given to its keys, and a join line whose sides are known to be of different kinds is
     refused, naming the key and saying to cast one side (`JoinKeys.checkKinds`). A join is pushed down to a data
     source only with keys of the field's kind, numbers for a number field and text for any other, so an anti join
     on an ID field no longer drops rows for text keys that don't match. The help for joins and `not in` says this. Review
     fixes: keys named by the first source's alias, or by an earlier join's, know their sources' declared types too,
     as do those of a join with a time window, and a bracketed joined query's fields are left with no type, as its
     select makes them; a join table notes the kinds of its keys, and a row whose key is of kinds that none of them
     is gives a warning once for each join line (the user's choice), as keys whose types weren't known when the search
     started would otherwise match nothing silently; a refusal names its fields as the query writes them, not as
     `${Name}`; and the help says keys match as rows are grouped, so a duration never matches a period.
9. The checker that fixes what is saved, where the fix is certain.

   Decided 2026-12-18:

   - **When it runs.** Once after an upgrade to a version whose rules change what is saved, by itself at start-up,
     and whenever an administrator runs the `stroomql` command, as `migrate` and `manage_users` are run, without
     starting the application: `stroomql <config> --check` lists what it finds and each fix it would make, and
     `--fix` makes them. A migration of the database notes that the fixes are due, and the first node to start
     makes them, as the processing user, under a lock of the cluster, and then notes that they are made; content
     imported later is fixed by the command. System Info's `stroomql-checker` still only lists.
   - **Certain fixes only.** A fix is made only where what is saved means the same after it:
     - an old term of a number, ID, date, duration, boolean or IP address field, whose value reads as that type,
       becomes a typed term of that value, and an old `=` on an analysed field becomes `has`; a text term whose
       case or wildcards would be read otherwise is left untyped, keeping its old meaning, and is listed;
     - `a and b or c` is written `(a and b) or c`, in queries and expressions;
     - a date term or an end of a time range in quotes has its quotes taken off, where it reads without them;
     - the multiple of `floorTime()` and the like given as text, as `'PT1H'`, is cast, as `toDuration('PT1H')`,
       or `toPeriod()` for one with calendar units;
     - a comparison with a written null, as `x = null()`, becomes `x is null`, and `!=` becomes `is not null`,
       as that is what they were true for.
   - **What it replaced** is logged, and listed by the command, for each part: the document, where in it, the old
     text and the new, so that a fix can be put back by hand. Nothing else is kept.
   - **Built in four tasks:** 9a each module writing back the parts it gives, the command, and the run at start-up,
     with the quotes of date terms as the first fix; 9b the fixes of text; 9c the typing of old terms; 9d the help
     and `BREAKING_CHANGES.md`.
   - **How 9a was built**, 2026-12-18: `SavedQueryContentProvider.rewrite` gives each part that a module saves to a
     rewriter, which gives it back as it is to be saved, and the module saves again each document, rule set or
     processor filter whose parts changed; `forEach` is a rewrite that changes nothing. Documents are saved through
     their stores, data retention rules through their service, and processor filters through their DAO, with their
     audit stamped and their dependencies kept, as the service would make a filter with no run-as user run as the
     processing user; one that can't be saved, as it was changed while it was fixed, is given back as `UNSAVED`,
     its fixes aren't listed as made, what is found in it is of it as it is saved, and the rest are still saved. A dashboard is rebuilt pane by pane, so a pane none of whose parts changed is kept as it was.
     `StroomQLChecker.fix` works out the fixes of each part (`StroomQLFixes`), checks the part as fixed, so that
     what a fix mends isn't found as well, and gives back the fixed part only when the fixes are to be saved; each
     fix made is logged with its document, part, old text and new. The first fix takes the quotes off a date term
     of a tree, each value of `between` and `in` on its own, and off an end of a time range, where it reads without
     them; a term that is disabled, or has a parameter, is left as it is, as the checker doesn't read it. The
     command is `StroomQLCommand` (`stroomql <config> --check` or `--fix`, one of them being needed). The run at
     start-up is `StroomQLFixStartup`, a start-up task that every node runs and the node with the cluster lock
     `stroomql-fix` does, if the row `stroomql-fix` of the new table `upgrade_task`, which the docstore's migration
     `V08_00_00_020` adds, is there, deleting it when it has run, so that a later version that needs the fixes
     again adds the row again; where no database keeps the table, as in tests that keep documents in memory,
     `UpgradeTasks` isn't bound and nothing is run. Decided in review, 2026-12-18: the row is kept, and the fixes
     tried again at the next start, if a provider failed, a part couldn't be read or saved, or the fields of a
     tree's data source couldn't be read (`Report.complete`), so that a source that was down at the upgrade is
     fixed later, though one that is gone for good has everything read again at each start until its content is
     mended or deleted; the nodes that don't get the lock wait for it, so that none runs its scheduled jobs on
     what is still to be fixed; and the task's priority is 4, after the entity event bus and the cluster are
     started, so that other nodes hear of what is saved, and before the scheduled jobs. As the table is only a name, `UpgradeTasksImpl` names it rather
     than its jOOQ classes being generated, which would have rewritten the other generated tables of the module
     in a newer style.
   - **How 9b was built**, 2026-12-18: `StroomQLTextFixes` fixes the text of a query or an expression by its parse
     tree, replacing only the text that a fix changes, so that the rest, its spaces and comments, is kept, and fixes
     inside one another are all made; text that doesn't read is left, as its check says why. `a and b or c` is given
     the brackets that say how it is read, at each level. The text multiple of `floorTime()`, `ceilingTime()` or
     `roundTime()` was read by `Duration.parse`, had to be at least a whole millisecond, and was counted in the time
     zone from 1970, as a duration's multiples are now, whether it is less than a day or more, so each is cast with
     `toDuration()`, keeping the author's text where the cast reads it as the same duration; `toPeriod()` isn't
     used, as the text could only give days, and a period of whole weeks is counted from a Monday. Where the clocks
     change, the function rounds as it now does a duration, which can differ from the old rounding on those days,
     as `roundTime()` now goes to the nearer multiple by the real time between them. A multiple that wasn't a
     literal, was given with a third argument, which the function didn't take, or is now too long for a duration is
     left, and listed by the check. `x = null()` and `x == null()` become `x is null`, and `x != null()`
     `x is not null`, with `null()` on either side, the operator and `null()` being all that is replaced when
     `null()` is second; a bare `null`, which a `where` read as text, a chain such as `x = y = null()`, and
     `null() = null()` are left. The fixes are made to the queries and expressions that
     `SavedQueryContentProvider` gives, so to those of query documents, rules, reports, dashboards and views.
     Decided in review, 2026-12-18: a select item with no name, which is named by its text, with its column's ID
     made from the name, is given its old text as its name, as `floorTime(t, toDuration('PT1H')) as
     'floorTime(t, \'PT1H\')'`, when it is fixed, so that the table settings, rules, selection filter and
     duplicate check columns saved with the query still find its column; and a comparison with `null()` in `where`,
     `having` or `filter` is left, as the old reader refused a function there, so it never ran and has no meaning to
     keep.
   - **How 9c was built**, 2026-12-18: `StroomQLTermTyping` types the old terms of a tree, after 9a's quotes are
     taken off, where the typed term finds the rows that the old one did, and says why each that is left would find
     others once typed (`notes`), as a warning of the check. A term of a number, ID, datetime, duration, boolean or
     IP address field (`TYPED_FIELD_TYPES`), of `=`, `<`, `<=`, `>`, `>=`, `between` or `in`, whose value the old
     reader took (`Long.parseLong`, `Integer.parseInt`, `Double.parseDouble`, and a `between` whose ends are in
     order) and that `TermLiterals` writes as the field's type, becomes a typed term of that literal, the values of
     `between` and `in` split as the old term split them, those of dates by `DateExpressionParser`. On an index, one
     is typed only where `IndexSearchPlan` would search the typed term exactly, as one that the index narrows, or
     leaves to Stroom, needs the field's value to be fetched, so a search that runs could be refused: a float or a
     decimal compared by order, an IP address, written as text, and a datetime with a part of a millisecond are so
     left on an index. The plan is the general one, not each source's own, which only changes its own conditions.
     A term that is disabled, or has a parameter, a document, options of a source's own search or a quote in its
     value, which was read as part of it, is left, as is a term of a day field, as an old one compared any datetime
     with the day's midnight. Decided 2026-12-18: a term of `!=`, or under a `not` at any depth, is left and
     listed, as some sources found the rows with no value of the field that a typed one never finds, and the note
     says to add `is null` to find them too; text terms are left too, rather than typed where they would mean the
     same, as digits only would, since a typed `=` on text can need the value to be fetched, and those whose case
     or wildcards would be read otherwise once typed are listed with the editor's note
     (`TermLiterals.noteForOldTerm`). Decided in review, 2026-12-18: an old `=` on an analysed field of an index,
     text or a keyword whose analyser isn't the keyword analyser, as `IndexSearchPlan` tells one by
     `IndexFieldCache`, is left and listed with a note to use `has`, rather than made `has` as stage 9's decision
     said, as its value went through Lucene's query parser, so `AND`, `OR`, `field:value` and the like were query
     syntax, and a hyphenated word became an `or` of its parts, and the field's analyser can drop every word of it,
     when a `has` is refused where the old `=` was dropped, which the checker can't tell without running the
     analyser. A datetime typed is compared to the nanosecond where the old term was compared in milliseconds,
     which differs only for a value with a part of a millisecond at the edge of a term, as stage 6 decided. Each fix
     is logged with its old value and its new, marked `(typed)`, as a typed value can be written as the old one
     was.
   - **How 9d was built**, 2026-12-19: decided then, the docs are written in this repository and not yet in the
     Stroom docs site. The user's guide is `stroom-query-common/docs/stroom_ql.md`, rewritten from the rules here
     and `BREAKING_CHANGES.md`, with the draft of the dates page of 2026-11-26 corrected where later stages changed
     it: its clauses, values and types, casts, operators, conditions, dates, durations and periods, sorting,
     grouping and joining, and the upgrade of saved queries, with what is fixed, what is left and what to review.
     The design of dates and durations, which was online, is `stroom-query/DATE_TIME_DESIGN.md`, beside the
     designs of joins and windows, and is changed there from now on; where it and this record differ, this record
     holds. `BREAKING_CHANGES.md` says what the fixes of saved queries make, when, by the `stroomql` command too,
     and what they leave. The help that was out of date is corrected: `having` takes a duration as `eval` does,
     and a word on its right is the column of that name or else the field; the units of `where` and `eval`
     include `mon`, and those of `eval` `ns` and `us`, which a date term would cut to milliseconds; `parseDate()`
     takes a date as its midnight and refuses a number; `parseDuration()` keeps nanoseconds without a pattern;
     and the help of a date or duration argument says to cast text, which is refused, rather than that it is
     cast. Decided in review, 2026-12-19: a period of only days compares with a duration as 24 hours a day in
     expressions too, as terms of duration fields always read one (`ConditionReader.period`), rather than being
     refused there and accepted in terms; `Compare` orders the two by length, `SortOrder` puts such a period
     among the durations, and `GroupValues` keys it as the duration of its length, so grouping, distinct counts
     and joins agree with `=`, as stage 8 decided they should; a period of months or years against a duration is
     refused, with the reason, when the expression is compiled or for the row; arithmetic of the two is still
     refused. And the parse functions give an error, with the reason, for text that they can't read, as they
     did, rather than null as this record said, as the author has named the form that they expect.
   - **How master was merged**, 2026-12-21: master brought searches of vectors that can be negated with a
     similarity threshold, stream attributes held in columns of `meta` rather than `meta_val`, and searches that
     can be stopped while their query is built. These rules were kept in it. The index's query is built from what
     the plan searches, then master's vector and `not` code builds it. A typed term of a field of vectors is still
     refused, `Vector != 'text'` too; a field's rows similar to a text are removed by `not similar(Vector,
     'text')`, which needs a threshold and a condition that narrows the rows, and `similar(Vector, '*')` finds the
     rows that have a vector; the refusal says so. Decided then: where `similar()` is beside a part of the `where`
     that Stroom checks, the search warns that the nearest matches are found before the check, so fewer may be
     shown (`IndexSearchPlan.nearestMatchesWarnings`), rather than refusing such a search or saying nothing; a
     query of an index that can't be built is reported once and the shards of its Lucene version are left out, as
     master does, rather than ending the whole search; and Lucene 5.5.3's `not` keeps unwrapping a `not` of a
     `not`. A term of the `Duration` attribute still reads a duration, as `1h`, and refuses part of a millisecond
     (`MetaTermValues`), its rows are durations, and the times of `meta` are still datetimes. A selection's
     parameter in a literal is renamed without quotes, as master's fix of a value does (gh-6256). `is null` of a
     field of vectors, which Lucene leaves to Stroom's check, is left for later.

Left for later, in no stage yet:

- **Plan B and its time resolutions.** Plan B keys time by day, hour, minute, second, millisecond or nanosecond, but a
  datetime or duration goes into it, and its state is looked up, as milliseconds with any part of one cut off
  (`Millis.cutOff()` in `ValSerdeUtil`, `GetState` and `CurrentDbStateFactory`), and its time keys come back as
  milliseconds. Plan B should take the value at the resolution of its key, nanoseconds included, and give it back as it
  was stored, rather than going through milliseconds. Noted 2026-11-27.


## How this is kept true

1. One reader for each type, and one class that compares, in `stroom-query-language`. Casts, operators, filters, rules
   and data sources use them, and literals use the same checks of range and of the calendar.
2. One table of cases is the test, with a row for each pair of types, each literal and each cast, run against every
   data source. Each gives the same result, or refuses the condition where this record says that it can. `has` is
   tested for each analyser on its own.
3. A change to a rule changes this record, the table of cases, the help and `BREAKING_CHANGES.md` together, and a
   change to what can be written changes a grammar.
4. Each grammar has a table of what it reads and of what it refuses, with the message. A test checks that the keywords
   of the editor's colouring are those of the grammar of StroomQL.

The tables are Markdown, in `stroom-query-language/src/testFixtures/resources/stroom/query/language/cases`, so that
the tests of the data sources can run them too. Each case has the stage of the plan from which it holds.
`CaseTable.CURRENT_STAGE` is the stage that is built, which each stage raises, and only the cases up to it are run,
unless the system property `testAllCases` is `true`, which shows what is still to do. The grammars are in
`stroom-query-language/src/main/antlr`.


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
43. <https://github.com/apple/foundationdb/blob/main/design/tuple.md>
44. <https://github.com/cockroachdb/cockroach/blob/master/docs/tech-notes/encoding.md>
45. <https://www.elastic.co/docs/reference/query-languages/esql/limitations>
46. <https://www.elastic.co/docs/reference/query-languages/esql/functions-operators/operators>
47. <https://trinodb.github.io/docs.trino.io/367/connector/mysql.html>, an older version, from a search's account of
    it
