# StroomQL Date, Time and Duration Design (#4047)

Written 2026-11-23 and moved here on 2026-12-19 from the online design document, at its revision 66, which this file
replaces: changes to the design are made here. The questions were answered and stages 1 to 7 built and committed
between 2026-11-23 and 2026-11-25.

Some of what is decided here was changed later by the record of types and comparisons,
[`stroom-query-language/docs/types-and-comparisons.md`](stroom-query-language/docs/types-and-comparisons.md), which
governs where the two differ: for example, datetimes and durations are no longer numbers, so a date plus a number is
refused rather than a number, `toDate()` gives a date with no time and `toDateTime()` a datetime, rules and
reports have a time zone of their own, a period and a duration don't add, so `1d + 2h` is refused (stage 3's notes
below), though a period of days still compares with a duration as 24 hours a day, and `having` takes a duration
literal, as in `having max(Elapsed) > 1h`, rather than `parseDuration('1h')` (stage 7's notes below).

## Summary

Stroom should treat a **duration** (an exact length of machine time) and a **period** (an amount of calendar time) as two separate things, as `java.time` does with `Duration` and `Period`. Durations are added to instants. Periods, calendar rounding, part extraction, parsing and formatting always work in a time zone: the query's zone unless the call names one.

Issue [#4047](https://github.com/gchq/stroom/issues/4047) has only a title: *Add period parsing and formatting functions to StroomQL and dashboard tables. Include date arithmetic.* This doc covers every date, time and duration function in StroomQL and dashboard expressions:

- the current functions and their bugs
- a value type for periods
- arithmetic rules
- rounding
- calendar functions
- parsing and formatting

The questions at the end were all answered on 2026-11-23, and the work goes on master.

The main bug: the same text means different things in different places. In an expression, `1M` is one minute and `1d` is exactly 24 hours. In a `where` or `window` clause, `1M` is a calendar month and `1d` is a calendar day.

## Background

`java.time` and Kusto both keep machine time and calendar time apart. They differ only in where calendar time lives.

### java.time

| Concept | Class | Meaning | Added to |
| --- | --- | --- | --- |
| Point in time | `Instant` | Nanoseconds since 1970-01-01T00:00Z. No zone, no calendar. | `Duration` only. `Instant.plus(Period.ofMonths(1))` throws `UnsupportedTemporalTypeException`. |
| Point in a place | `ZonedDateTime` | An instant seen in a zone, with local date, time and offset | `Duration` on the instant line, `Period` on the local line |
| Calendar date and time | `LocalDate`, `LocalDateTime` | Wall-clock fields, no zone | `Period` and `Duration` (local) |
| Machine length | `Duration` | Seconds + nanoseconds. `ofDays(1)` is exactly 86,400 s. ISO `PT36H`. |  |
| Calendar amount | `Period` | Years, months, days, kept apart (`P1M` is not 30 days). ISO `P1Y2M3D`. |  |
| Unit | `ChronoUnit` | `NANOS` … `HALF_DAYS` are exact. `DAYS` … `MILLENNIA` are estimates (`isDurationEstimated()`). |  |

Two points matter for Stroom.

1. **A day is in both camps.** `Duration.ofDays(1)` is 24 h. `Period.ofDays(1)` added to a `ZonedDateTime` keeps the wall-clock time, so it is 23 h or 25 h across a clocks change.
2. **Differences follow the same split.** `Duration.between(a, b)` gives exact time. `Period.between(d1, d2)` and `ChronoUnit.MONTHS.between(a, b)` count *whole* calendar units elapsed, so 31 Jan to 1 Feb is 0 months.

Rounding also follows the split. `truncatedTo` accepts units up to `DAYS` only. Weeks, months and years are done with `TemporalAdjusters` such as `firstDayOfMonth()`.

### Kusto (KQL)

Kusto has a `datetime` (UTC, no zone) and a `timespan` (fixed length; literals `1d`, `2h`, `30m`, `10s`, `100ms`). There is no month or year timespan. Calendar work is done only by functions that take a unit name:

| Job | Kusto | Note |
| --- | --- | --- |
| Arithmetic | `datetime - datetime` → `timespan`; `datetime ± timespan`; `timespan * n`; `timespan / timespan` → real | `d / 1h` is the idiom for "how many hours" |
| Calendar add | `datetime_add('month', 1, d)` | Units: year, quarter, month, week, day, hour, minute, second, millisecond, microsecond, nanosecond |
| Calendar difference | `datetime_diff('month', d1, d2)` | Counts unit **boundaries crossed**: 31 Jan to 1 Feb is 1 month |
| Part | `datetime_part('quarter', d)`, `getyear`, `getmonth`, `dayofmonth`, `dayofweek`, `dayofyear`, `hourofday`, `week_of_year` | `dayofweek` returns a timespan since Sunday |
| Rounding | `bin(d, 1h)`, `bin_at(d, 7d, datetime(2024-01-01))`; `startofday/week/month/year(d, offset)`; `endof…` | `bin` counts from 1970-01-01, a Thursday, so `bin(d, 7d)` gives Thursday weeks; `bin_at` fixes that |
| Making | `make_datetime(y, m, d, h, mi, s)`; `make_timespan(d, h, m, s)`; `unixtime_seconds_todatetime` and friends; `ago(1h)` |  |
| Text | `todatetime`, `totimespan`, `format_datetime(d, 'yyyy-MM-dd')`, `format_timespan(t, 'd.hh:mm:ss')` |  |
| Zones | `datetime_utc_to_local(d, tz)`, `datetime_local_to_utc(d, tz)` | Needed because `datetime` has no zone |

### What Stroom takes from each

- From `java.time`: a **period** is a value in its own right, which matches the "period parsing and formatting" in the issue title. Differences in calendar units count whole units.
- From Kusto: the function set (add, diff, part, bin with an origin, make, format a timespan) and the `d / 1h` idiom.
- Not taken: Kusto's UTC-to-local functions. A Stroom date is already an instant, and a zone argument on each calendar function does that job.

## Principles

1. **Three value types.** *Date* is an instant (epoch milliseconds, as now). *Duration* is an exact length in milliseconds, as now. *Period* is new: years, months and days, as `java.time.Period`.

   Zoned and local date types are left out for now (Q10).
2. **Durations never hold calendar units.** A month or a year can't become a duration: no literal, no parse, no rounding by `P1M`. A duration day is exactly 24 h.
3. **Anything calendar works in a time zone.** Periods, calendar rounding, part extraction, parsing and formatting all use the query's time zone (the user's setting, as `floorDay` does since #5917). Each one takes an optional zone as its last argument. The zone may come from a field, so each row can use its own event's zone (Q11). A bad zone gives an error value for that row (Q13).
4. **The same text means the same thing everywhere.** A literal or unit letter reads the same in expressions, `where` terms and `window` clauses.
5. **Intervals are half-open.** A ceiling is the start of the next unit, not its last millisecond, so there are no `endOfMonth` functions.
6. **Bad input gives an error value, not a silent wrong answer.** Examples: a month in a duration, a duration of zero, an unknown unit name.
7. **Names are camelCase, in Stroom style.** Unit and field names follow `ChronoUnit`/`ChronoField` in lower camelCase (`month`, `dayOfWeek`). Week fields are ISO: Monday is day 1.

## Current functions

Stroom has 41 date, time and duration functions today, plus operators and literals. All are in `stroom-query-language` under `stroom.query.language.functions`. "Query zone" means the user's time zone from `DateTimeSettings`. "UTC" means the code ignores it.

| Group | Function | What it does now | Zone |
| --- | --- | --- | --- |
| Current time | `now()` | Reference time of the query | — |
| Current time | `second()`, `minute()`, `hour()` | Now, truncated to the unit (the help says "to the nearest") | Query |
| Current time | `day()`, `week()`, `month()`, `year()` | Now, truncated to the start of the unit; week starts Monday | Query |
| Rounding, calendar | `floorSecond` … `floorYear` (7) | Start of the unit containing the time | Query |
| Rounding, calendar | `ceilingSecond` … `ceilingYear` (7) | Start of the next unit, unless already on a boundary | Query |
| Rounding, calendar | `roundSecond` … `roundYear` (7) | Floor, plus one unit if *strictly after* a fixed midpoint: 500 ms, 30 s, 30 min, 12 h, 3.5 d, 15 d, 6 months | Query |
| Rounding, duration | `floorTime(t, iso)`, `ceilingTime(t, iso)`, `roundTime(t, iso)` | Multiples of an ISO duration counted from local 1970-01-01 midnight; refuses `P1M` and durations under 1 ms; ties round up (#5917) | Query |
| Test | `isWeekend(t)` | Saturday or Sunday | Query |
| Windows | `windowStart()`, `windowEnd()` | Bounds of the row's `window` clause | Query |
| Parse | `parseDate(s)`, `parseDate(s, pattern)`, `parseDate(s, pattern, zone)` | Java `DateTimeFormatter` pattern, `Locale.ENGLISH`; default is lenient ISO 8601; a date-only pattern gives midnight | **UTC** |
| Format | `formatDate(t)`, `formatDate(t, pattern)`, `formatDate(t, pattern, zone)` | Default `yyyy-MM-dd'T'HH:mm:ss.SSSXX` | **UTC** |
| Parse | `parseDuration(s)` | ISO if it starts with `P`, else Stroom short form (`1.5h`); numbers become ms | — |
| Parse | `parseISODuration(s)` | ISO 8601 `Duration.parse` | — |
| Format | `formatDuration(d)` | One unit, one decimal: `999ms`, `1.5s`, `1.5h`, `3d` | — |
| Format | `formatISODuration(d)` | `PT1H30M` | — |
| Literal | `2024-01-01T00:00:00.000Z` | Date; only this exact form with millis | — |
| Literal | `1d`, `2h`, `30m`, `10s`, `100ms` | Duration; read by `ModelStringUtil.parseDurationString` | — |
| Operator | `date + duration`, `date - duration` | Date | — |
| Operator | `duration ± duration`, `-duration` | Duration | — |
| Operator | `date - date`, `duration * n`, `duration / n`, `duration / duration` | A plain number (double) | — |
| Number functions | `round`, `floor`, `ceiling(x, places)` | On a date: a double of epoch ms, type lost | — |

Outside expressions there are two more readers of time text:

- **`where` terms and dashboard time ranges.** `DateExpressionParser` reads `now()`, `day()` … `year()` and `±Ns/m/h/d/w/M/y`. Here `d`, `w`, `M` and `y` are calendar (`plusDays`, `plusMonths`); `ms` is not accepted.
- **The `window` clause.** `TimeWindows` uses `SimpleDuration`. Here `ms`, `s`, `m` and `h` are fixed, `d` and `w` are local days, and `M` and `y` are months.

Dashboard columns have a *Date Time* format (pattern + zone) but no *Duration* format. XSLT date functions are out of scope.

## Bugs

The worst bug is B1: `1M` in an expression silently means one minute. All of these come from reading the code on 7.14 (`23bf2edd4f`). None has been run yet; each gets a failing test before its fix.

| ID | Bug | Evidence | Effect |
| --- | --- | --- | --- |
| B1 | `1M` in an expression is **1 minute**. `1w`, `1y` and `1ns` fail to parse. | `Tokeniser` tags `\d+(ns\|ms\|s\|m\|h\|d\|w\|M\|y)` as a duration. `ParamFactory` sends it to `ModelStringUtil.parseDurationString`, which upper-cases the text, matches units ignoring case, and knows only ms, s, m, h and d. | Silent wrong answers, e.g. `now() - 1M` |
| B2 | `1d` means three things. | Expression: exactly 24 h (`ValDuration`). `where` term: `plusDays`, a calendar day. `window` clause: a local day. | Different results on clock-change days |
| B3 | `parseDate` and `formatDate` ignore the query zone and use UTC. | Both default `zoneId` to `ZoneOffset.UTC` and do not take `ExpressionContext`. `floor*` and `round*` use the query zone. | `formatDate(EventTime)` disagrees with the same column shown with a *Date Time* format |
| B4 | `parseDate` of a constant returns a `ValLong`, not a `ValDate`. | `ParseDate.setParams` static path uses `ValLong.create`; the per-row path uses `ValDate.create`. | `parseDate('2024-01-01') + 1d` is a **duration**, because `Add.Calc` only keeps the date type when the left side is a `DATE` |
| B5 | `date - date` gives a double, not a duration. | `Subtract.Calc` handles only a `DURATION` right side; everything else goes to `Calculator`, which makes a `ValDouble`. | Can't format the result as a duration or add it back to a date with its type kept |
| B6 | `duration * n` and `duration / n` give a double. | `Multiply` and `Divide` have no duration case. | Same as B5 |
| B7 | `round`, `floor` and `ceiling` on a date give a double of epoch ms. | `Round.Calc` returns `ValDouble`. | Type lost; shown as a big number |
| B8 | `round…` calendar functions use fixed midpoints and round ties **down**. | `roundDay` adds 12 h (23 h or 25 h days have other midpoints). `roundMonth` adds 15 days whatever the month length. `roundYear` adds 6 months. All use `isAfter` (strictly after), while `roundTime` rounds ties up. | Off by up to a day near the middle of February; ties go the opposite way to `roundTime` |
| B9 | `floorTime(t, 'P7D')` gives Thursday weeks. | Multiples are counted from 1970-01-01, a Thursday. `floorWeek` uses Monday. There is no origin argument (Kusto's `bin_at`). | Surprising week buckets |
| B10 | No way to round to a multiple of a calendar unit (quarter, 3 months, 2 weeks from Monday). | `floorTime` refuses `P3M`; there is no `floorQuarter`. | Users fall back to string tricks |
| B11 | `formatDuration` is lossy. | One unit and one decimal: 1 d 1 h 1 min 1 s gives `1.0d`. | A duration column can't show exact values without ISO |
| B12 | Date literals must be exactly `yyyy-MM-ddTHH:mm:ss.SSS` with an optional `Z`. | Tokeniser regex needs the millis. Without `Z` the token reaches `parseNormalDateTimeString`, which needs an offset, so it fails. | `2024-01-01T00:00:00Z` is not a date literal |
| B13 | `where` terms accept no `ms` unit; expressions accept no fractional literal (`1.5h`). | `DateExpressionParser.DURATION_PATTERN`; `Tokeniser` `\d+` | Small mismatches between the three readers |
| B14 | Help text: `second()`, `minute()` and `hour()` say "to the nearest" but truncate. | `truncatedTo(ChronoUnit.SECONDS)` | Misleading help |
| B15 | In a where term, day(), week(), month() and year() start at UTC midnight. In an expression they use the query's zone. | DateExpressionParser.parseConstants and fromEpochMillis use ZoneOffset.UTC; AbstractCurrentDateTimeFunction uses the query's zone. | EventTime > day() differs from the expression day() |
| B16 | The reason a date term can't be read is lost. | DateExpressionParser.getMs replaces it with "Expected a standard date value for field" and logs the cause at debug. | Authors see that the value is wrong but not why |
| B17 | now()-1d2h works in a time range but not in a StroomQL where clause. | Tokeniser tags one number and unit, so the rest becomes a NUMBER and a STRING. | The same text is accepted in one place and refused in the other |
| B18 | A duration literal in a StroomQL expression is rounded or refused when its column is compiled again: t + 61s becomes t + 1m, and t + 90m fails. | ValDuration.appendString writes the text that is shown, with one decimal, e.g. 1.5h. | Silent wrong answers (fixed in stage 2) |
| B19 | parseDate of a field with no pattern needs exactly three millisecond digits and an offset; a constant does not. | ParseDate's generator used DEFAULT\_PATTERN where the constant used DEFAULT\_ISO\_PARSER. | An error for valid ISO dates (fixed in stage 2) |
| B20 | parseDate ignores an offset in text that has no time, e.g. '2024 07 01 +02' with 'yyyy MM dd X'. | DateUtil.parseInternal falls back to LocalDate and drops the offset. | Silent wrong answer (open, no stage yet) |

B1, B3 and B4 change results users may already rely on. See *Compatibility*.

## Types and arithmetic

A new `ValPeriod` sits beside `ValDate` and `ValDuration`. Each operator has one rule per pair of types; pairs that make no sense give an error value.

### Types

| Type | Holds | Default text | Literal |
| --- | --- | --- | --- |
| Date (`ValDate`, exists) | Epoch ms | `2024-01-31T09:00:00.000Z` | `2024-01-31T09:00:00.000Z`, and also without millis (fixes B12) |
| Duration (`ValDuration`, exists) | Exact ms | Unchanged; see *Parsing and formatting* | `ms s m h` (+ `ns`, rounded to ms); `d` depends on Q1 |
| Period (`ValPeriod`, new) | `java.time.Period`: years, months, days, not normalised (`P12M` stays `P12M`) | ISO, `P1Y2M3D` | `M y` and `w` (7 days); `d` depends on Q1 |

A period holds no hours, minutes or seconds, as in `java.time`. For "one month and two hours" write `t + 1M + 2h`. The period needs a new `Type.PERIOD` with a serialiser id, a comparator and a help category.

### Operators

| Left | Op | Right | Result | Rule |
| --- | --- | --- | --- | --- |
| date | `+` `-` | duration | date | On the instant line (as now) |
| date | `+` `-` | period | date | On the local line in the query zone, as `ZonedDateTime.plus(Period)`. 31 Jan + `1M` = 29 Feb 2024. A local time inside a clock gap moves forward by the gap. |
| date | `-` | date | duration | Exact (fixes B5) |
| duration | `+` `-` | duration | duration | As now |
| duration | `*` `/` | number | duration | Rounded to ms (fixes B6) |
| number | `*` | duration | duration |  |
| duration | `/` | duration | number | The idiom `d / 1h` gives hours, as in Kusto |
| period | `+` `-` | period | period | `Period.plus`, field by field |
| period | `*` | integer | period | `Period.multipliedBy`; a non-integer is an error |
| `-` |  | period / duration | same | Negated |
| duration | `+` `-` | period | **error** | "Can't mix a duration and a period; add each to a date" |
| date | `+` | date | **error** | Today a double |
| date | `*` `/` | anything | **error** | Except date / number, which stays a double of its milliseconds (Q17) |

Addition is left to right. So `t + 1M + 1d` adds the month first, which can matter at month ends, as in `java.time`. Number with date (`t + 1000`) keeps today's double result, so existing expressions that add milliseconds still work.

### Comparing and sorting

- A date compares with a date, and a duration with a duration, as now.
- Periods are equal only when every field matches (`P1Y` ≠ `P12M`), as `Period.equals`. A column of periods sorts by estimated length: 365.2425 days a year, 30.436875 days a month. Otherwise periods of months or years have no order (Q22).
- A period never compares with a duration. Q1 asks whether `d` and `w` periods may stand in for a duration.

## Rounding

The existing `floor`, `ceiling` and `round` round dates, durations and numbers. The type of the second argument decides how: decimal places, a duration or a period. So no new rounding names are needed, and the named functions stay as shorthand.

### `floor(x, by?, origin?, zone?)`, and `ceiling`, `round`

| `x` | `by` | Result | Rule |
| --- | --- | --- | --- |
| number | number (decimal places) or none | number | As today |
| date or duration | none | same type | Was a double (fixes B7) |
| date | duration: `15m`, `'PT15M'` | date | Multiples of the duration counted from `origin`. Default origin: local midnight on 1970-01-01, as `floorTime` since #5917. |
| duration | duration | duration | Multiples of the duration from zero. No zone: `round(elapsed, 1s)`. |
| date | period: `1d`, `2w`, `3M`, `1y` | date | Whole local units counted from `origin` in the query zone (fixes B10) |
| duration | period | **error** | "Can't round a duration by a period" |

Today `round(t, 1d)` reads `1d` as 86,400,000 decimal places, so nothing can rely on that meaning.

### Rounding by a period

- The period must have **one** non-zero field: `3M`, `2w`, `1y` or `P10D`. A mixed period such as `P1M2D` is an error.
- Default origins: months and years count from January 1970, so `floor(t, 3M)` gives calendar quarters. Weeks count from Monday 1969-12-29. Days count from 1970-01-01.
- `origin` moves the start. `floor(t, 1y, 2024-04-01T00:00:00.000Z)` gives a fiscal year from April. `floor(t, 1w, <any Sunday>)` gives Sunday weeks. `floor(t, 7d, <a Monday>)` gives Monday weeks (fixes B9).
- The result is the local start of the unit. If that local time falls in a clock gap, it moves to the end of the gap, as `floorTime` already does.
- `by` and `origin` must be constant, as `floorTime`'s duration is today.

### Named shorthand

The help lists `floor`, `ceiling` and `round` first, and each named function's help points to its general form.

| Function | Same as | Change |
| --- | --- | --- |
| `floorTime`, `ceilingTime`, `roundTime(t, d)` | `floor(t, d)` | Also accept a duration value and an `origin` |
| `floorSecond`, `floorMinute`, `floorHour` (+ ceiling, round) | `floor(t, 1s / 1m / 1h)` | `round…` ties go up (B8) |
| `floorDay`, `floorWeek`, `floorMonth`, `floorYear` (+ ceiling, round) | `floor(t, 1d / 1w / 1M / 1y)` | `round…` uses the true midpoint (B8) |

There are no quarter functions; `floor(t, 3M)` does it.

### How round picks

`round` works out the floor and the ceiling, then measures the exact time from each. A tie goes **up**, as `roundTime` does today. So rounding to a month gives 1 Mar for 15 Feb 2024 12:00. For 15 Jan 12:00 it gives 1 Jan, because January's midpoint is 16 Jan 12:00. On a 25-hour day the midpoint is 12.5 hours after midnight, which is 11:30 local. Today the named functions use fixed midpoints and ties go down (B8).

## Calendar functions

Operators cover adding. These functions cover differences, parts, making dates, epochs and casts. Every function here that reads a calendar takes an optional zone as its last argument, defaulting to the query zone.

### Adding

No function is needed. Kusto's `datetime_add('month', n, t)` is `t + n * 1M` in Stroom, with `period * integer`.

### Differences

| Function | Returns | Rule | Kusto |
| --- | --- | --- | --- |
| `t2 - t1` | duration | Exact | `t2 - t1` |
| `dateDiff(unit, start, end, zone?)` | integer | Whole units from `start` to `end`, as `ChronoUnit.between`; see Q3 | `datetime_diff` |
| `periodBetween(start, end, zone?)` | period | Largest years, months and days such that `start + period ≤ end` on the local line | none |

Units are `year`, `quarter`, `month`, `week`, `day`, `hour`, `minute`, `second` and `millisecond`. `hour` and smaller count exact time; `day` and larger count local calendar units.

### Parts

| Function | Returns | Kusto |
| --- | --- | --- |
| `getYear(t, zone?)` | e.g. 2024 | `getyear` |
| `getQuarter(t, zone?)` | 1–4 | `datetime_part('quarter')` |
| `getMonth(t, zone?)` | 1–12 | `getmonth` |
| `getDayOfMonth(t, zone?)` | 1–31 | `dayofmonth` |
| `getDayOfWeek(t, zone?)` | 1 Monday … 7 Sunday (ISO) | `dayofweek` (a timespan from Sunday) |
| `getDayOfYear(t, zone?)` | 1–366 | `dayofyear` |
| `getWeekOfYear(t, zone?)` | 1–53 (ISO) | `week_of_year` |
| `getWeekBasedYear(t, zone?)` | ISO year that the week belongs to | none |
| `getHour`, `getMinute`, `getSecond`, `getMillisecond(t, zone?)` | parts of the local time | `hourofday`, `datetime_part` |
| `timeOfDay(t, zone?)` | duration since local midnight, 0 to 24h (Q12) | `t - startofday(t)` |

`getYear` and friends are named to stay clear of `year()`, which already means "now, truncated". A generic `datePart(t, field, zone?)` is added as well (Q4). It takes the same field names, `year` to `millisecond`, `weekOfYear` and `weekBasedYear`. Day and month *names* come from `formatDate(t, 'EEEE')` and `formatDate(t, 'MMMM')`.

For a duration, `d / 1h` gives hours as a number, and `toLong(d)` gives milliseconds.

`timeOfDay` reads the local clock, so 09:00 gives `9h` even on a clock-change day. With the zone taken from a field, it finds events outside working hours wherever they happened:

```
timeOfDay(EventTime, ${DeviceZone}) < 9h
or timeOfDay(EventTime, ${DeviceZone}) >= 17h30m
or getDayOfWeek(EventTime, ${DeviceZone}) > 5
```

### Making dates, periods and epochs

| Function | Returns | Kusto |
| --- | --- | --- |
| `makeDate(year, month, day, hour?, minute?, second?, milli?, zone?)` | date, local fields in the zone; a gap time moves forward | `make_datetime` |
| `makePeriod(years, months, days)` | period | none |
| `fromEpoch(n, unit)`, unit `s`, `ms`, `us` or `ns` | date | `unixtime_*_todatetime` |
| `toEpoch(t, unit)` | integer | none |
| `ago(duration or period)` | `now() - x` | `ago` |

### Casts

These match the existing `toLong` and `toString`:

- `toDate(x)`: a number is epoch ms, text is lenient ISO 8601 (no offset means the query zone).
- `toDuration(x)`: a number is ms, text is as `parseDuration`.
- `toPeriod(x)`: text is ISO, as `parsePeriod`.

No new duration-making function: `2 * 1h + 30m` gives a duration once B6 is fixed.

## Parsing and formatting

Each of the three types gets a parse and a format function, and all three readers of time text share one literal reader. Date patterns stay Java `DateTimeFormatter` patterns, since users already know them from XSLT and dashboard columns.

### One literal reader

The expression `Tokeniser`, `DateExpressionParser` (`where` terms, time ranges) and `TimeWindows` (`window`) all read unit letters through one class that extends today's `SimpleDuration` and `TimeUnit`. Letters are case-sensitive: `m` is minute and `M` is month. This fixes B1, B2 and B13.

| Letters | Means | Kind |
| --- | --- | --- |
| `ns` `us` `ms` `s` `m` `h` | Exact time | Duration |
| `d` `w` | Calendar day and week | Period, or duration (Q1) |
| `M` `y` | Calendar month and year | Period |

Compound literals such as `1d2h` stay out of expressions; write `1d + 2h`. Fractions (`1.5h`) are accepted in text by `parseDuration`, not as literals.

### Dates

| Function | Change |
| --- | --- |
| `parseDate(s, pattern?, zone?)` | Zone defaults to the **query zone** (B3, Q5). It is used only when the text has no offset. A constant now gives a date (B4). Optional sections `[...]` in a pattern allow more than one layout. |
| `formatDate(t, pattern?, zone?)` | Zone defaults to the **query zone** (B3, Q5). The default pattern stays `yyyy-MM-dd'T'HH:mm:ss.SSSXX`, so the offset shows, e.g. `+0100`. |
| Date literal | Also accepted without millis and with an offset: `2024-01-01T00:00:00Z`, `2024-01-01T00:00:00+01:00` (B12) |

### Durations

| Function | Change |
| --- | --- |
| `parseDuration(s)` | Adds compound text (`1d 2h 30m`, `1h30m`) and `us` and `ns`. Case-sensitive. `1M` or `1y` gives an error naming `parsePeriod`. |
| `parseISODuration(s)` | Unchanged. `P2D` is 48 h, as in `java.time.Duration`. |
| `formatDuration(d, pattern?)` | New optional pattern, after Kusto's `format_timespan`. Without one, see Q6. |
| `formatISODuration(d)` | Unchanged |

`formatDuration` pattern letters:

- `d`: days
- `h` `hh`: hours
- `m` `mm`: minutes
- `s` `ss`: seconds
- `f` to `fff`: tenths to milliseconds
- `'text'`: literal text

The **largest unit in the pattern takes the whole of what is left over**, so 2 d 1 h 30 min formats as `49:30` with `hh:mm`, and as `2.01:30` with `d.hh:mm`. A negative duration gets a leading `-`.

### Periods

| Function | Does |
| --- | --- |
| `parsePeriod(s)` | ISO `P1Y2M3D` and `P2W`, plus the literal form `1y2M3d`. Time parts (`PT1H`) give an error naming `parseDuration`. |
| `formatPeriod(p)` | ISO, e.g. `P1Y2M` |

### Dashboard columns

A new *Duration* column format, using the same pattern as `formatDuration` (Q7). A period value shows as ISO under *General*. *Date Time* is unchanged.

## All functions after this work

This work adds 26 new functions and changes 20 existing ones (17 date functions plus `round`, `floor` and `ceiling`) as well as the operators and literals; 24 stay as they are. Nothing is removed or deprecated.

| Group | Function | Status | Notes |
| --- | --- | --- | --- |
| Current time | `now()`, `day()`, `week()`, `month()`, `year()` | Keep |  |
| Current time | `second()`, `minute()`, `hour()` | Change | Help text only (B14) |
| Relative | `ago(x)` | New | Duration or period |
| Rounding | `floorSecond` … `floorYear`, `ceilingSecond` … `ceilingYear` (14) | Keep |  |
| Rounding | `roundSecond`, `roundMinute`, `roundHour` | Change | Ties go up (B8) |
| Rounding | `roundDay`, `roundWeek`, `roundMonth`, `roundYear` | Change | True midpoint, ties go up (B8) |
| Rounding | `floorTime`, `ceilingTime`, `roundTime` | Change | Shorthand for `floor(t, d)`; also takes a duration value and `origin` (B9) |
| Rounding | `round`, `floor`, `ceiling` | Change | Also round dates and durations by a duration or period, with `origin`; keep the type (B7, B9, B10) |
| Operators | `+`, `-` | Change | Periods; `date - date` gives a duration (B5) |
| Operators | `*`, `/` | Change | Duration and period rules (B6) |
| Literals | `1M`, `1y`, `1w`, `1d`, date literal | Change | One reader (B1, B2, B12, B13) |
| Differences | `dateDiff`, `periodBetween` | New |  |
| Parts | `getYear`, `getQuarter`, `getMonth`, `getDayOfMonth`, `getDayOfWeek`, `getDayOfYear`, `getWeekOfYear`, `getWeekBasedYear`, `getHour`, `getMinute`, `getSecond`, `getMillisecond` | New | Plus timeOfDay (Q12) and generic `datePart` (Q4) |
| Making | `makeDate`, `makePeriod`, `fromEpoch`, `toEpoch` | New |  |
| Casts | `toDate`, `toDuration`, `toPeriod` | New |  |
| Dates | `parseDate`, `formatDate` | Change | Query zone (B3); constant gives a date (B4) |
| Durations | `parseDuration` | Change | Compound, case-sensitive (B1) |
| Durations | `formatDuration` | Change | Optional pattern (B11) |
| Durations | `parseISODuration`, `formatISODuration` | Keep |  |
| Periods | `parsePeriod`, `formatPeriod` | New | The issue's "period parsing and formatting" |
| Tests | `isWeekend` | Keep |  |
| Windows | `windowStart`, `windowEnd` | Keep |  |
| Columns | *Duration* format | New | Q7 |

## Compatibility

Nine changes affect saved dashboards and queries. Each one comes from a bug fix, so each gets a CHANGELOG entry that says what changes. None needs a migration.

| Change | Who sees it | Before → after |
| --- | --- | --- |
| `1M` in an expression (B1) | Anyone who wrote `1M` meaning a minute (unlikely) or a month (likely, and getting wrong answers) | 1 minute → 1 calendar month |
| `parseDate` and `formatDate` default zone (B3) | Users whose zone is not UTC and who call them without a zone | UTC → the query zone. An explicit `'UTC'` gives the old result. |
| `parseDate` of a constant (B4) | Rare | A number → a date |
| `date - date` (B5) and `duration * n` (B6) | Expressions that treat the result as a number | A double → a duration. Comparing it with a number still works, since a duration compares as ms. Shown with *General* it reads `1.5h`, not `5400000`. |
| `round…` midpoints and ties (B8) | Times within half a unit of a midpoint | Can move by one unit |
| day(), week(), month() and year() in a where term (B15) | Users whose zone is not UTC. Callers that pass no zone stay on UTC. | UTC → the query zone, and added periods such as day()+1M follow its clock changes |
| Upper-case unit letters (B13) | Anyone who wrote 1H, 1D or 1S in an expression, or 1D, 1W or 1Y in a window clause | Accepted → an error naming the unit |
| date \* n, n / date and date + date | Rare. EventTime / 1000, written to get seconds, still works (Q17). | A double → an error. toLong(EventTime) gives a number to work with. |
| 1d / n and 1d \* 1.5 | Expressions that scale a day or week literal | A double → an error. 24h / n and 24h \* 1.5 give a duration. |
| Short time zone names (Q30) | Anyone who passes CET, GB, EST5EDT or similar to parseDate or formatDate, or whose preference is EST, MST, HST or ROC | Accepted (the preferences: already an error, as Java doesn't know them) → an error suggesting a name such as Europe/London |
| Durations, periods, booleans and NaN in floorTime, floorDay, isWeekend and formatDate (Q33) | Rare | A date in 1970 (a period of months or years: blank or an error) → an error. Text with no offset: blank, or an error from formatDate → read in the query zone. |
| parseDate of a number or date with a pattern (Q34) | Constants, which is rare | Read as milliseconds, ignoring the pattern → its text is read with the pattern |
| floor, ceiling and round to decimal places (Q36) | Numbers that are not exact as doubles | ceiling(1.1, 2): 1.11 → 1.1. round(1.005, 2): 1 → 1.01. |
| Units in duration text (Q15, B1), read by parseDuration, formatDuration, formatISODuration and the rounding of text | Fields or text with upper-case units | 1M: 1 minute → an error naming parsePeriod. 1H, 1D, 1S and 1MS: accepted → an error naming the unit. Text used as a number, such as in toLong, is unchanged. |
| Dates, booleans and numbers that are too large or not finite in parseDuration, parseISODuration, formatDuration and formatISODuration | Rare | Milliseconds, or the largest there can be → an error |
| formatDuration of a negative duration | Anyone who formats one | -7200000ms → -2h |

If Q1 makes `1d` a period, `t + 1d` changes only across a clock change, where it becomes 23 h or 25 h. That matches `where` and `window` already. Stored `Val` data needs only the new `Type.PERIOD` id added; existing ids are unchanged.

All of it lands on master (Q8), including the wrong-answer fixes B1 and B4.

## Questions

All thirteen questions were decided on 2026-11-23:

- **Q1 A:** periods, with the day/week bridge
- **Q2 A:** `ValPeriod`
- **Q3 A:** whole units
- **Q4: add `datePart` too** (against the recommendation)
- **Q5:** query zone
- **Q6 A:** keep `1.5h`
- **Q7:** yes
- **Q8: all on master** (against the recommendation)
- **Q9:** ISO Monday, other starts via `origin`
- **Q10 A:** defer zoned and local date types
- **Q11:** zones may come from a field
- **Q12 A:** `timeOfDay` returns a duration
- **Q13 A:** a bad zone gives an error value
- **Q14:** `day()`, `week()`, `month()` and `year()` in a `where` term use the query zone (B15, stage 2)
- **Q15:** unit letters stay case-sensitive, with no upper-case exceptions
- **Q16:** a date term error gives its reason (B16, stage 2)
- **Q17:** a date divided by a number stays a number, as in `EventTime / 1000`; other multiplying and dividing of dates is an error
- **Q18:** `1d / 2` and `1d * 1.5` are errors
- **Q19:** B18 is fixed on master only (against the recommendation); 7.14 is affected
- **Q20:** a duration shows exactly by default, as `1m1s` or `-12h`, and `parseDuration` reads that back; `formatDuration` with no pattern keeps `1.5h` (changes Q6 for display)
- **Q21:** adding a duration or period to a blank gives a blank
- **Q22:** periods of months or years have no order, so `<`, `>`, `min`, `max` and `inRange` refuse them; `=` still works, and sorting a column still uses the estimated length. Days and weeks are compared as 24-hour days, and in `min` and `max` they become durations
- **Q23:** `floor(t, 7d)` starts on a Monday, unlike `window t by 7d`; the help says so. Longer weeks count from Monday 5 January 1970, as `window` does
- **Q24:** `floor`, `ceiling` and `round` read text as a date in the zone of the call, then as a duration, and otherwise give an error
- **Q25:** a day with two midnights starts at the first, in `floor(t, 1d)` and in `floorDay`, `floorWeek`, `floorMonth` and `floorYear`
- **Q26:** an unquoted origin with no offset is in the query zone even when the call names a zone; the help says to quote it
- **Q27:** `floorHour`, `ceilingHour` and `roundHour` use the new rounding, which fixes zones whose clocks change by half an hour (B22)
- **Q28:** `periodBetween` backwards takes whole months and then days, so 31 March to 29 February is `P-1M`; forwards is as `java.time` has it
- **Q29:** `parseDate` and `formatDate` accept the same zone names whether fixed or from a field; a blank fixed zone stays UTC and a blank from a field is an error
- **Q30:** Short time zone names (`BST`, `EST`, `CET` and the like) are refused by functions and no longer offered to choose, as they mean different things to different people. A name must have a region, such as `Europe/London`, or be an offset or UTC
- **Q31:** Saved short zone names that Java knows, such as `CET`, keep working in preferences and column formats
- **Q32:** An unquoted `2024-07-03` is still a subtraction; the help warns about it (stage 7)
- **Q33:** `floorTime`, `floorDay`, `isWeekend`, `formatDate` and similar read dates as the new functions do. Text that is not a date stays blank, or an error from `formatDate`, as before
- **Q34:** `parseDate` treats constants and fields the same: a blank is null, a duration is an error, and a number or date is read only if there is no pattern
- **Q35:** Plain numbers and ordinary text used as a number are as they were, pinned by recorded results. Fractions are read exactly only by `parseDuration`, `toDuration`, `ago` and the multiple to round to
- **Q36:** `floor`, `ceiling` and `round` to decimal places are exact, in a commit of their own
- **Q37:** upper-case units in duration text, such as `1H`, are errors, as they are in expressions (against the recommendation)
- **Q38:** duration text can have `us` and `ns`, and any part of a millisecond is dropped
- **Q39:** each unit in a duration pattern has what the larger units in the pattern leave
- **Q40:** filters, ticks and rules on a column that has the *Duration* format compare durations by length, and accept `1h` or milliseconds. Values that are not durations are compared as text. Other formats are unchanged
- **Q41:** a visualisation grouped by such a column is given a group as milliseconds only if that is exactly its value
- **Q42:** text of a duration is blank in the older date functions, as other text that is not a date is (extends Q33)
- **Q43:** a tick in the filter of a *Duration* column matches exactly the text ticked, as the list has `1h` and `60m` separately (changes Q40 for ticks)
- **Q44:** text typed in a filter is looked for in the value and not in what is shown, as in other formats. `=5s` finds a duration
- **Q45:** the groups a visualisation is given are labelled TEXT if any in a *Duration* column is text, and otherwise NUMBER
- **Q46:** a *Duration* column sorts as a *General* one does, as reading text as durations is too slow to do for each comparison (against the recommendation). Durations and numbers sort by length, and some text of durations, such as `-1.5h`, sorts as text
- **Q47:** `==` in a filter on a *Duration* column compares the text exactly, and StroomQL's `having` needs a duration in quotes, as in `having Elapsed > '1h'`. The help says so (stage 7)

The options are kept below for the record.

1. **Q1. What are `1d` and `1w`?**
   - A. Periods everywhere, as `where` and `window` already read them. Where the other side is a duration (`elapsed > 1d`, `elapsed + 1w`, `floorTime(t, 1d)`), a day-or-week-only period becomes 24 h or 168 h. Months and years never convert.
   - B. Durations everywhere (Kusto, `Duration.ofDays`). Changes `where` and `window` on clock-change days.
   - C. Durations in expressions, periods elsewhere (today's split, B2 stays).
   - D. Periods everywhere with no conversion. `elapsed > 1d` becomes an error; write `24h`.
   - **Recommend A.** It removes B2 and keeps existing expressions working.
2. **Q2. A period value type, or unit-name functions only?**
   - A. `ValPeriod`, as `java.time.Period`, with literals, operators, `parsePeriod` and `formatPeriod`.
   - B. Kusto style: no type, just `dateAdd(t, 'month', n)` and friends.
   - **Recommend A.** It matches `java.time` and the issue title, and makes `t + 3M` read naturally.
3. **Q3. What does `dateDiff('month', a, b)` count?**
   - A. Whole units elapsed, as `ChronoUnit.between` and `periodBetween`. 31 Jan to 1 Feb is 0.
   - B. Boundaries crossed, as Kusto and SQL Server. 31 Jan to 1 Feb is 1.
   - **Recommend A.** Document `dateDiff('month', floorMonth(a), floorMonth(b))` for B.
4. **Q4. Add a generic `datePart(t, field)` beside `getYear` and friends?**
   - **Recommend no.** Named functions appear in the function menu and can't be mistyped. Add it later if asked.
5. **Q5. Should `parseDate` and `formatDate` default to the query zone (B3)?**
   - **Recommend yes.** It matches `floor…`, `round…` and *Date Time* columns. The CHANGELOG says to pass `'UTC'` for the old result.
6. **Q6. `formatDuration` with no pattern, and the default display of a duration?**
   - A. Keep `1.5h`.
   - B. Exact compound text, `1d 1h 1m 1s`.
   - **Recommend A.** No visible change; exactness via a pattern or the new column format.
7. **Q7. Add a *Duration* column format to dashboard tables?**
   - **Recommend yes,** with the `formatDuration` pattern and a few presets (`d.hh:mm:ss`, `hh:mm:ss`, ISO).
8. **Q8. Which branch?**
   - A. All of it on this branch (from 7.14), in stages.
   - B. The wrong-answer fixes (B1, B4, B12, B14) on 7.14; the rest on master as a feature.
   - **Recommend B.** The feature changes results (Q5, B5, B8) and adds a value type, which suits a new minor version. Issue #4047's milestone is *Backlog*.
9. **Q9. Week start?**
   - **Recommend ISO Monday, fixed,** as `floorWeek` and `getDayOfWeek` use. Other starts via `origin` (`floor(t, 1w, <a Sunday>)`). No user setting.

10) **Q10. Add zoned or local date types beside `ValDate`?**
    - A. Defer both. `ValDate` stays an instant, and the event's own zone comes from a per-row zone argument (Q11). Each new type needs a serialiser id, comparators, sort rules, column formats, JSON, `where` terms and index fields. A mix-up between types only shows at run time.
    - B. `ValZonedDate` (instant plus zone). `parseDate` keeps the offset it read, and later functions use it with no zone argument.
    - C. `ValLocalDateTime` and `ValLocalDate` too, to group wall-clock times across zones. They don't sort in time order.
    - **Recommend A.** Kusto manages without them. If per-event zones become stored data, add `ValZonedDate` first.
11) **Q11. May a zone argument come from a field?**
    - **Recommend yes.** `getHour(t, ${DeviceZone})` then uses each event's zone. Zone ids and offsets such as `+05:30` both work. Zones are cached, so each row costs one lookup.
12) **Q12. How do you get the time of day?**
    - A. `timeOfDay(t, zone?)` returns a duration since local midnight, like Kusto's `t - startofday(t)`.
    - B. The same, as a number of milliseconds.
    - C. No function: write `t - floor(t, 1d, zone)`.
    - **Recommend A.** It compares with duration literals: `timeOfDay(t, ${Zone}) < 9h`.
13) **Q13. What does a bad per-row zone give (empty, `Mars/Base`, `+25:00`)?**
    - A. An error value naming the zone, for that row only.
    - B. The query zone instead.
    - C. Null.
    - **Recommend A.** As principle 6: the row shows why, and the rest of the table still works.

## Stages

Seven stages on master, each a commit with its tests and CHANGELOG entry.

1. **One literal reader.** Shared unit-letter reader for `Tokeniser`, `DateExpressionParser` and `TimeWindows`. Case-sensitive. Fixes B1, B2 and B13. Regression tests: `1M`, `1w`, `1y`, `1ns`, `1d` across a clock change, in all three readers.

   Stage 1 notes (2026-11-23): the reader is `TimeLiteral`. There is no `us`, as `TimeUnit` has no microseconds, and anything finer than a millisecond is refused. Until stage 3 adds periods, an expression refuses `1M` and `1y`, and reads `1d` and `1w` as 24 h and 168 h, so B2 is only finished in stage 3.

   Code review notes (2026-11-23): the `within` clause of a join was a fourth reader and now uses `TimeLiteral` too. B1 is fixed for literals only: `parseDuration('1M')` still gives one minute (stage 6).
2. **Small fixes.** B4 (constant `parseDate`), B12 (date literals), B14 (help text), B15 (query zone in where terms, Q14), B16 (the reason in term errors, Q16), and B3 (query zone, Q5).

   Also B17 (compound literals in a `where` clause), and naming the unit when a time range has an unknown one, as in `now()-1H`, which B16 needs.

   Stage 2 notes (2026-11-23): a date literal with no offset is in the query zone, as it is in a `where` term. Because `formatDate` now writes offsets such as `+0100`, date terms, date literals and dashboard date inputs also accept an offset with no colon. B18 and B19 were found and fixed here. B20 was found and left open.

   Review notes (2026-11-23): scheduled rules, table builder rules and reports have no zone, so they stay in UTC; a zone setting for them is later work. Searches of the Meta Store, processor tasks, annotations, index shards and reference data now follow the query zone, except for the words of a dictionary. A pattern that ends with a quoted `'Z'`, `'UTC'` or `'GMT'` still means UTC when no zone is given. The preference names EST, MST, HST and ROC, which Java refuses, are now accepted.
3. **Period type and arithmetic.** `ValPeriod`, `Type.PERIOD`, serialiser, comparators, `parsePeriod`, `formatPeriod`, `toPeriod` and the operator table. Fixes B5, B6 and B7.

   Stage 3 notes (2026-11-23): a period of only days or weeks stands in for a duration when the other value is a duration or a number, so `1d + 2h` is 26 hours and `elapsed > 1d` works. `duration + date` and `period + date` also give a date. `1d / 2` and `1d * 1.5` are errors. Comparing a date with a period, or a period of months or years with a duration or number, is an error. Totals and averages of dates are unchanged. B7 covers `round`, `floor` and `ceiling` with no second argument; rounding by a duration or period is stage 4.

   Review notes (2026-11-23): period columns sort by estimated length, among other durations and numbers. `min`, `max` and `inRange` refuse the values that `>` and `<` do. `inRange` now reads the fields it is given; before, it gave an error unless another column used the field. Duration literals are exact in `parseDuration`, `formatDuration` and their ISO forms.

   Second review notes (2026-11-24): `sum` and `average` add periods in the query zone, `1h + 1000` and `1000 + 1h` are both durations, and `max` no longer loses its value at a null (fixed on master only; 7.14 is affected). Stage 3 is committed.
4. **Rounding.** `floor`, `ceiling` and `round` take a duration or period as their second argument, plus an origin. The `floorTime` family also takes a duration value and an origin. No new rounding names. True midpoints. Fixes B7, B8, B9 and B10.

   Stage 4 notes (2026-11-24): a period of 7 days is the same value as one week, so a whole number of weeks, however written, starts on a Monday: `floor(t, 7d)` is `floor(t, 1w)`. `floorTime(t, 'P7D')` still gives Thursday weeks, as it reads ISO text as a duration; `floorTime(t, 1w)` gives Monday weeks. `by` can also be text, so that a query parameter can give it. Numbers and text are rounded as dates, as the named functions do. The zone can come from a field (Q11, Q13); leave the origin as `null()` to give only a zone. A month too short for the day of the origin uses its last day. Found and fixed as B21: `ceilingDay`, `ceilingWeek`, `ceilingMonth` and `ceilingYear`, and their `round` forms, were an hour late after a midnight that the clocks skip, as in Beirut.

   Review notes (2026-11-24): when clocks go back, a duration short enough to have a multiple in each pass of the repeated time has both, so `ceiling(t, 15m)` no longer skips the repeated hour; a longer one, such as 90 minutes, has only the first. When they go forward, a multiple in the skipped time is the moment of the change. A text origin with no offset is in the zone of the call. Date literals accept an offset such as `+10`.

   Stage 4 is committed (2026-11-24).
5. **Calendar functions.** `dateDiff`, `periodBetween`, the twelve `get…` functions and `datePart`, `makeDate`, `makePeriod`, `fromEpoch`, `toEpoch`, `ago`, `toDate` and `toDuration`.

   Also `timeOfDay`, and zone arguments taken from a field, with an error value for a bad zone (Q11 to Q13).

   B20 (an offset in text with no time) belongs with the calendar functions in stage 5.

   Stage 5 notes (2026-11-24): a null or blank value gives a null, but a blank zone is an error (Q13). In `makeDate` the zone can follow any of the parts if it is written in the expression, as in `makeDate(2024, 7, 1, 'UTC')`; a zone from a field needs all the parts first. `ago` also reads text, so that a query parameter can give it. `toDate` also reads a date with no time. `periodBetween` can be negative. Text is read as a date by all of these, in the zone of the call if it has no offset. Unit and part names must be exact, and a wrong one is reported when the query is parsed.
6. **Duration text.** `formatDuration` pattern, compound `parseDuration` (B11), and the *Duration* column format in the GWT UI with its workbench stories (Q7).

   Also finish B1 for text: `parseDuration('1M')` gives one minute and `parseDuration('1w')` is an error.

   Stage 6 notes (2026-11-24): one reader, `ValDurationUtil.parseMilliseconds`, reads duration text for every duration function and for the rounding of text. `1ns` and `1us` are accepted, and any part of a millisecond is dropped, as it is for `1.9`. In a `formatDuration` pattern each unit has what the larger units in the pattern leave, so nothing is lost if a unit is skipped: 25 h 30 min is `1 90` with `d mm`. `DurationPattern` is in `stroom-query-api` so that the Format dialog checks a pattern with the same code. The *Duration* column format has three styles: exact (the default), ISO 8601 and a pattern. A value that isn't a duration is shown as it is. Filters, sorting and visualisations use its milliseconds, and Excel is given the text that the table shows.

   Seventh review (2026-11-24): in the older date functions text of a number or date that is too large is blank, as other text that isn't a date is, and `round` gives 0 and not -0.

   Eighth review (2026-11-24): the *Duration* format's filters, sorting and groups read values as they are shown, and an error for text with months or years only suggests `parsePeriod` if that can read it.

   Ninth review (2026-11-24): lists and dictionaries match text in a *Duration* column exactly, as they do in a text column, and read each row once. Rounding no longer advises `parsePeriod`, as periods can't be rounded.

   Tenth review (2026-11-24): groups in a visualisation that are not durations or numbers are given as their text, and ISO 8601 text that is too long or has months says so.
7. **Help and docs.** `@FunctionDef` help for every new and changed function, and the Stroom docs pages for expressions and StroomQL.

   Stage 7 notes (2026-11-24): the function help, and the StroomQL help for `where`, `eval` and `having`, are done. `having Elapsed > '1h'` only compares by length if the column has the *Duration* format, and otherwise compares text, so the help says to use `having max(Elapsed) > parseDuration('1h')` (corrects Q47). The page for the Stroom docs site is a draft, as that is another repository.

   Whole-branch review (2026-11-25): `average` and `stDev` of durations, and `%` of a duration, are durations (Q48). Text amounts in `floor`, `ceiling`, `round`, `floorTime` and `ago` are read as `parseDuration` reads them, unless they are whole days, weeks, months or years, which are a period (Q49). `inRange` reads text as `>` and `<` do, `1M` is equal to `'1M'`, and `parseDate` without a pattern ignores spaces around its text (Q50).

Each function gets JUnit tests covering:

- null and error input
- a clock-change day in `Europe/London`
- a zone with a 30-minute offset (`Asia/Kolkata`)
- times before 1970
- the month-end cases: 31 Jan + `1M`, and 29 Feb + `1y`
