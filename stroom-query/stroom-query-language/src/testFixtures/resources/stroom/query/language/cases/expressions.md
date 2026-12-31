# Expressions

The table of cases of what an expression gives, from `stroom-query-language/docs/types-and-comparisons.md`. Each is
worked out with no rows, in UTC, on 2024-07-01 at 12:00.

- **Gives** is the value as it is shown. For an error or a refused expression it is a part of the message, or empty
  for any message.
- **Type** is the type of the value in the record's words, or `error`, or `refused` for an expression that is not run.
- **Stage** is the stage of the record's plan from which the case holds.

A case of a later stage than the one that is built isn't run, unless the system property `testAllCases` is
`true`.

## Literals

| Expression | Gives | Type | Stage |
| --- | --- | --- | --- |
| `5` | `5` | long | 3 |
| `0x1F` | `31` | long | 3 |
| `1_000` | `1000` | long | 3 |
| `-9223372036854775808` | `-9223372036854775808` | long | 3 |
| `9223372036854775808` | | refused | 3 |
| `5.` | | refused | 0 |
| `07` | | refused | 3 |
| `5L` | | refused | 0 |
| `5.5` | `5.5` | double | 0 |
| `.5` | `0.5` | double | 3 |
| `1e3` | `1000` | double | 0 |
| `1.5E-3` | `0.0015` | double | 0 |
| `true` | `true` | boolean | 3 |
| `null` | | null | 0 |
| `'it\'s'` | `it's` | text | 0 |
| `"a 'b'"` | `a 'b'` | text | 0 |
| `"""C:\Users"""` | `C:\Users` | text | 0 |
| `'C:\Users'` | | refused | 3 |
| `date('2024-07-01')` | `2024-07-01` | date | 12 |
| `date(2024, 7, 1)` | `2024-07-01` | date | 12 |
| `2024-07-01` | `Write date('2024-07-01')` | refused | 12 |
| `datetime('2024-07-01T09:30')` | `2024-07-01T09:30:00.000Z` | datetime | 12 |
| `datetime('2024-07-01 09:30', 'Europe/London')` | `2024-07-01T08:30:00.000Z` | datetime | 12 |
| `2024-07-01T09:30` | `Write datetime('2024-07-01T09:30')` | refused | 12 |
| `datetime('2024-07-01T09:30:00.123456789+01:00')` | `2024-07-01T08:30:00.123456789Z` | datetime | 12 |
| `date('2024-02-30')` | | refused | 12 |
| `2024-7-1` | `Write date('2024-07-01')` | refused | 12 |
| `1h30x` | | refused | 3 |
| `90m` | `1h30m` | duration | 0 |
| `1.5h` | `Write 1h30m` | refused | 12 |
| `250us` | `250us` | duration | 3 |
| `1d` | `1d` | duration | 12 |
| `24h = 1d` | `true` | boolean | 12 |
| `1w` | `7d` | duration | 12 |
| `duration(1, 30)` | `1h30m` | duration | 12 |
| `P1D` | `P1D` | period | 12 |
| `P3M` | `P3M` | period | 12 |
| `P1Y2M` | `P1Y2M` | period | 12 |
| `P2W` | `P14D` | period | 12 |
| `period(0, 1, -3)` | `P1M-3D` | period | 12 |
| `period(1, count())` | `lag(` | refused | 12 |
| `period(1)` | `lag(` | refused | 12 |
| `3mon` | `which is written P3M` | refused | 12 |
| `1M` | `which is written P1M` | refused | 12 |
| `1y` | `and is written P1Y` | refused | 12 |
| `1H` | `Write 1h` | refused | 12 |
| `PT1H` | `Write 1h` | refused | 12 |
| `P1DT2H` | `Time + P1D + 2h` | refused | 12 |
| `p1d` | `Write P1D` | refused | 12 |
| `P1M-3D` | `Write P1M - P3D` | refused | 12 |
| `datetime('2024-07-01T00:00Z') + P3D+1h` | `2024-07-04T01:00:00.000Z` | datetime | 12 |
| `makeDate(2024, 7, 1)` | `date(y, m, d)` | refused | 12 |
| `makeDateTime(2024, 7, 1)` | `is not a function` | refused | 12 |
| `makePeriod(0, 1, 0)` | `is not a function` | refused | 12 |
| `1y2M` | `P1Y2M` | refused | 12 |
| `1d2h` | `1d2h` | duration | 12 |
| `0s` | `0s` | duration | 13 |
| `3652059d` | `3652059d` | duration | 13 |
| `9223372036854775807s` | `106751991167300d15h30m7s` | duration | 13 |
| `9223372036854775807s999ms999us999ns` | `106751991167300d15h30m7s999ms999us999ns` | duration | 13 |
| `-9223372036854775807s` | `-106751991167300d15h30m7s` | duration | 13 |
| `9223372036854775808s` | `is out of range, as a duration is at most about 292 billion years either way` | refused | 13 |
| `106751991167301d` | `is out of range` | refused | 13 |
| `-P1M` | `-P1M` | period | 13 |
| `P14M` | `P1Y2M` | period | 13 |
| `1.5d` | `Write 1d12h` | refused | 12 |

## Arithmetic

| Expression | Gives | Type | Stage |
| --- | --- | --- | --- |
| `1 + 2` | `3` | long | 3 |
| `5 / 2` | `2.5` | double | 0 |
| `div(5, 2)` | `2` | long | 3 |
| `10 - 3 + 2` | `9` | long | 3 |
| `2 + 3 * 4` | `14` | long | 3 |
| `-2 ^ 2` | `4` | double | 0 |
| `2 ^ 10` | `1024` | double | 0 |
| `-7 % 3` | `-1` | long | 3 |
| `7 % -3` | `1` | long | 3 |
| `1.5 + 1.25` | `2.75` | double | 0 |
| `1.5 / 0.0` | | error | 0 |
| `9223372036854775807 + 1` | | refused | 17 |
| `'a' + 'b'` | `ab` | text | 0 |
| `'a' + 5` | | refused | 2 |
| `1h + 5` | | refused | 4 |
| `P1D + 2h` | | refused | 4 |
| `1d + 2h` | `1d2h` | duration | 12 |
| `1h = 3600000` | | refused | 4 |
| `1 = true` | | refused | 4 |
| `date('2024-01-31') + P1M` | `2024-02-29` | date | 3 |
| `date('2024-07-02') - date('2024-07-01')` | `P1D` | period | 3 |
| `datetime('2024-07-01T12:00Z') - datetime('2024-07-01T09:30Z')` | `2h30m` | duration | 3 |
| `1h / 1m` | `60` | double | 0 |
| `1h * 2` | `2h` | duration | 0 |
| `toDuration(P1D) + 2h` | `A period has no fixed length` | refused | 13 |
| `9223372036854775807s + 1s` | `The duration is out of range` | error | 13 |
| `-9223372036854775807s - 1s` | `The duration is out of range` | error | 13 |
| `datetime('2024-07-01T00:00Z') + 9223372036854775807s` | `out of range` | error | 15 |
| `100000000000d * 1000` | `100000000000000d` | duration | 13 |
| `0s * 5` | `0s` | duration | 13 |
| `abs(-5)` | `5` | long | 3 |
| `abs(-1h)` | `1h` | duration | 2 |
| `abs(P1D)` | | refused | 2 |
| `abs(-9223372036854775808)` | | error | 3 |
| `sign(-2.5)` | `-1` | long | 2 |
| `dateTimeDiff('day', date('2024-07-03'), date('2024-07-01'))` | `2` | long | 3 |

## Arithmetic of dates and times

The rules of `+`, `-`, `*`, `/` and `%` for a date, a datetime, a duration and a period. A duration is exact time, with
no time zone, and a period is a step of the calendar of the time zone. What is refused says what to write.

| Expression | Gives | Type | Zone | Stage |
| --- | --- | --- | --- | --- |
| `datetime('2024-07-01T09:00Z') + 1h` | `2024-07-01T10:00:00.000Z` | datetime |  | 15 |
| `1h + datetime('2024-07-01T09:00Z')` | `2024-07-01T10:00:00.000Z` | datetime |  | 15 |
| `datetime('2024-07-01T09:00Z') - 90m` | `2024-07-01T07:30:00.000Z` | datetime |  | 15 |
| `datetime('2024-07-01T09:00Z') + 1d + 2h` | `2024-07-02T11:00:00.000Z` | datetime |  | 15 |
| `datetime('2024-07-01T09:00Z') + (1d + 2h)` | `2024-07-02T11:00:00.000Z` | datetime |  | 15 |
| `datetime('2024-07-01T09:00Z') + 26h` | `2024-07-02T11:00:00.000Z` | datetime |  | 15 |
| `datetime('2024-03-30T09:00Z') + 1d` | `2024-03-31T09:00:00.000Z` | datetime | Europe/London | 15 |
| `datetime('2024-03-30T09:00Z') + P1D` | `2024-03-31T08:00:00.000Z` | datetime | Europe/London | 15 |
| `datetime('2024-03-30T09:00Z') + P1D` | `2024-03-31T09:00:00.000Z` | datetime |  | 15 |
| `datetime('2024-03-31T09:00+01:00') - P1D` | `2024-03-30T09:00:00.000Z` | datetime | Europe/London | 15 |
| `datetime('2024-01-31T09:00Z') + P1M` | `2024-02-29T09:00:00.000Z` | datetime |  | 15 |
| `P1M + datetime('2024-01-31T09:00Z')` | `2024-02-29T09:00:00.000Z` | datetime |  | 15 |
| `datetime('2024-03-31T09:00Z') - P1M` | `2024-02-29T09:00:00.000Z` | datetime |  | 15 |
| `datetime('2024-01-31T09:00Z') + P1M + P1M` | `2024-03-29T09:00:00.000Z` | datetime |  | 15 |
| `datetime('2024-01-31T09:00Z') + P2M` | `2024-03-31T09:00:00.000Z` | datetime |  | 15 |
| `datetime('2024-03-30T09:00Z') + P1D + 2h` | `2024-03-31T10:00:00.000Z` | datetime | Europe/London | 15 |
| `datetime('2024-03-30T09:00Z') + 2h + P1D` | `2024-03-31T10:00:00.000Z` | datetime | Europe/London | 15 |
| `datetime('2024-03-30T01:30Z') + P1D` | `2024-03-31T01:30:00.000Z` | datetime | Europe/London | 15 |
| `datetime('2024-10-27T00:30Z') + P0D` | `2024-10-27T00:30:00.000Z` | datetime | Europe/London | 15 |
| `datetime('2024-10-27T01:30Z') + P0D` | `2024-10-27T01:30:00.000Z` | datetime | Europe/London | 15 |
| `datetime('2024-10-26T01:30+01:00') + P1D` | `2024-10-27T00:30:00.000Z` | datetime | Europe/London | 15 |
| `datetime('2024-10-28T01:30Z') - P1D` | `2024-10-27T01:30:00.000Z` | datetime | Europe/London | 15 |
| `date('2024-03-30') + P1D` | `2024-03-31` | date |  | 15 |
| `P1D + date('2024-03-30')` | `2024-03-31` | date |  | 15 |
| `date('2024-03-31') - P1M` | `2024-02-29` | date |  | 15 |
| `date('2024-07-01') + P1Y2M3D` | `2025-09-04` | date |  | 15 |
| `date('9999-12-31') + P1D` | `The date +10000-01-01 is not in the years 1 to 9999` | refused |  | 17 |
| `datetime('9999-12-31T23:00Z') + 2h` | `The datetime +10000-01-01T01:00:00Z is not in the years 1 to 9999` | refused |  | 17 |
| `datetime('9999-12-31T23:00Z') + P1D` | `The datetime +10000-01-01T23:00:00Z is not in the years 1 to 9999` | refused |  | 17 |
| `date('2024-03-10') - date('2024-03-01')` | `P9D` | period |  | 15 |
| `date('2024-01-01') - date('2024-07-01')` | `-P182D` | period |  | 15 |
| `date('2024-01-01') + (date('2024-07-01') - date('2024-01-01'))` | `2024-07-01` | date |  | 15 |
| `datetime('2024-07-01T12:00Z') - datetime('2024-07-01T12:00:00.000000001Z')` | `-1ns` | duration |  | 15 |
| `date('2024-07-01') + 1d` | `Can't add a date and a duration, as a date has no time of day. The next day is Day + P1D, a time on that day is atTime(Day, 9h),` | refused |  | 15 |
| `date('2024-07-01') + 9h` | `Can't add a date and a duration, as a date has no time of day. The next day is Day + P1D, a time on that day is atTime(Day, 9h),` | refused |  | 15 |
| `9h + date('2024-07-01')` | `Can't add a date and a duration, as a date has no time of day. The next day is Day + P1D, a time on that day is atTime(Day, 9h),` | refused |  | 15 |
| `date('2024-07-01') - 9h` | `Can't subtract a duration from a date, as a date has no time of day. The next day is Day + P1D, a time on that day is atTime(Day,` | refused |  | 15 |
| `datetime('2024-07-01T09:00Z') - date('2024-07-01')` | `Can't subtract a date from a datetime. The time since the start of the day is Time - startOfDay(Day), which is a duration, and` | refused |  | 15 |
| `date('2024-07-01') - datetime('2024-07-01T09:00Z')` | `Can't subtract a datetime from a date. The time since the start of the day is Time - startOfDay(Day), which is a duration, and` | refused |  | 15 |
| `datetime('2024-07-01T09:00Z') + date('2024-07-01')` | `Can't add a datetime to a date. The time between two of them is one less the other, as in End - Start` | refused |  | 15 |
| `datetime('2024-07-01T09:00Z') + datetime('2024-07-01T09:00Z')` | `Can't add a datetime to a datetime. The time between two of them is one less the other, as in End - Start` | refused |  | 15 |
| `date('2024-07-01') + date('2024-07-01')` | `Can't add a date to a date. The time between two of them is one less the other, as in End - Start` | refused |  | 15 |
| `1h - datetime('2024-07-01T09:00Z')` | `Can't subtract a datetime from a duration. Turn it round, as in Time - 1h` | refused |  | 15 |
| `P1D - datetime('2024-07-01T09:00Z')` | `Can't subtract a datetime from a period. Turn it round, as in Time - P1D` | refused |  | 15 |
| `P1D - date('2024-07-01')` | `Can't subtract a date from a period. Turn it round, as in Day - P1D` | refused |  | 15 |
| `1h - date('2024-07-01')` | `Can't subtract a date from a duration, as a date has no time of day. The next day is Day + P1D, a time on that day is atTime(Day,` | refused |  | 15 |
| `datetime('2024-07-01T09:00Z') + 1000` | `Can't add a datetime and a long, as a number has no unit. Add a duration, as in 5s or 5000ms, or a period, as in P5D` | refused |  | 15 |
| `datetime('2024-07-01T09:00Z') - 1000` | `Can't subtract a long from a datetime, as a number has no unit. Subtract a duration, as in 5s or 5000ms, or a period, as in P5D` | refused |  | 15 |
| `1000 + datetime('2024-07-01T09:00Z')` | `Can't add a datetime and a long, as a number has no unit. Add a duration, as in 5s or 5000ms, or a period, as in P5D` | refused |  | 15 |
| `datetime('2024-07-01T09:00Z') / 1000` | `'/' takes a number or a duration as its 1st argument, but is given a datetime` | refused |  | 15 |
| `datetime('2024-07-01T09:00Z') * 2` | `'*' takes a number, a duration or a period as its 1st argument, but is given a datetime` | refused |  | 15 |
| `date('2024-07-01') + 1` | `Can't add a date and a long, as a number has no unit. Add a period, as in P5D` | refused |  | 15 |
| `date('2024-07-01') * 2` | `'*' takes a number, a duration or a period as its 1st argument, but is given a date` | refused |  | 15 |
| `P1D + 5` | `Can't add a period and a long, as a number has no unit. Write a period, as in P5D` | refused |  | 15 |
| `1h - 5` | `Can't subtract a long from a duration, as a number has no unit. Give it one, as in 5s or 5000ms` | refused |  | 15 |
| `5 - 1h` | `Can't subtract a duration from a long, as a number has no unit` | refused |  | 15 |
| `1000 / 1s` | `Can't divide a long by a duration. A duration is divided by a number, as in 1h / 2, or by a duration, as in Elapsed / 1h` | refused |  | 15 |
| `1h * 1h` | `Can't multiply a duration by a duration. A duration or a period is multiplied by a number, as in 2 * 1h` | refused |  | 15 |
| `1h * P1D` | `Can't multiply a duration by a period. A duration or a period is multiplied by a number, as in 2 * 1h` | refused |  | 15 |
| `P1M + 2h` | `Can't mix a duration and a period, as a period follows the calendar and has no fixed length. Add each to a date or a datetime in` | refused |  | 15 |
| `2h - P1D` | `Can't mix a duration and a period, as a period follows the calendar and has no fixed length. Add each to a date or a datetime in` | refused |  | 15 |
| `datetime('2024-07-01T09:00Z') + P1M + 2h` | `2024-08-01T11:00:00.000Z` | datetime |  | 15 |
| `P1D + P1M` | `P1M1D` | period |  | 15 |
| `P1Y - P1M` | `P11M` | period |  | 15 |
| `P1M - P1M` | `P0D` | period |  | 15 |
| `1h - 90m` | `-30m` | duration |  | 15 |
| `1w + 1d` | `8d` | duration |  | 15 |
| `3 * P1M3D` | `P3M9D` | period |  | 15 |
| `P1M3D * 3` | `P3M9D` | period |  | 15 |
| `2.0 * P1M` | `P2M` | period |  | 15 |
| `P1M * 2.5` | `A period is multiplied by a whole number only, which 2.5 is not` | refused |  | 17 |
| `P1M * -1` | `-P1M` | period |  | 15 |
| `P1M * 3000000000` | `The period is out of range, as a period holds at most 2147483647 months and as many days` | refused |  | 17 |
| `P1M / 2` | `'/' takes a number or a duration as its 1st argument, but is given a period` | refused |  | 15 |
| `P1M % 2` | `'%' takes a number or a duration as its 1st argument, but is given a period` | refused |  | 15 |
| `1h / P1M` | `'/' takes a number or a duration as its 2nd argument, but is given a period` | refused |  | 15 |
| `1h % P1M` | `'%' takes a number or a duration as its 2nd argument, but is given a period` | refused |  | 15 |
| `P1Y / P1M` | `'/' takes a number or a duration as its 1st argument, but is given a period` | refused |  | 15 |
| `10ms / 3` | `3ms333us333ns` | duration |  | 15 |
| `10ms * 0.5` | `5ms` | duration |  | 15 |
| `1ns * 0.5` | `1ns` | duration |  | 15 |
| `-1ns * 0.5` | `0s` | duration |  | 15 |
| `1ns / 2` | `1ns` | duration |  | 15 |
| `-1ns / 2` | `0s` | duration |  | 15 |
| `3ns * 1.5` | `5ns` | duration |  | 15 |
| `1h * 1.5` | `1h30m` | duration |  | 15 |
| `2 * 1h` | `2h` | duration |  | 15 |
| `1h / 4` | `15m` | duration |  | 15 |
| `36h / 1d` | `1.5` | double |  | 15 |
| `3d % 2d` | `1d` | duration |  | 15 |
| `100m % 1h` | `40m` | duration |  | 15 |
| `-100m % 1h` | `-40m` | duration |  | 15 |
| `100m % -1h` | `40m` | duration |  | 15 |
| `1h % 5` | `Can't take the remainder of a duration divided by a long, as a number has no unit. Give it one, as in Elapsed % (n * 1ms)` | refused |  | 15 |
| `5 % 1h` | `Can't take the remainder of a long divided by a duration. Both must be durations` | refused |  | 15 |
| `1h / 0` | `Can't divide by zero` | refused |  | 17 |
| `1h % 0s` | `Can't divide by zero` | refused |  | 17 |
| `1h / 0s` | `Can't divide by zero` | refused |  | 17 |
| `1h / 0.0` | `Can't divide by zero` | refused |  | 17 |
| `-1h` | `-1h` | duration |  | 15 |
| `+1h` | `1h` | duration |  | 15 |
| `-(1h + 30m)` | `-1h30m` | duration |  | 15 |
| `-P1Y2M` | `-P1Y2M` | period |  | 15 |
| `-date('2024-07-01')` | `A date can't be negated` | refused |  | 15 |
| `-datetime('2024-07-01T09:00Z')` | `A datetime can't be negated` | refused |  | 15 |
| `abs(-P1D)` | `abs() of a period is refused, as a period of mixed signs has no size. The days between two dates without their sign are` | refused |  | 15 |
| `datetime('2024-07-01T00:00Z') - 9223372036854775807s` | `The datetime is out of range, as it is not in the years 1 to 9999` | refused |  | 17 |
| `1h * 10000000000000000` | `The duration is out of range, as a duration is at most about 292 billion years either way` | refused |  | 17 |
| `P2000000000M + P2000000000M` | `The period is out of range, as a period holds at most 2147483647 months and as many days` | refused |  | 17 |
| `null + 1h` |  | null |  | 15 |
| `datetime('2024-07-01T09:00Z') + null` |  | null |  | 15 |
| `date('2024-07-01') - null` |  | null |  | 15 |
| `P1D * null` |  | null |  | 15 |
| `(date('2024-07-02') - date('2024-07-01')) > 30` | `A period has no order, as it has no fixed length, so can't be compared with '<', '>' or the like. To compare a count of days, use` | refused |  | 15 |

## The time now

`now()`, `today()` and the starts of the hour, day, week, month, quarter and year. A week starts on a Monday. An argument
of text is always a time zone.

| Expression | Gives | Type | Zone | Stage |
| --- | --- | --- | --- | --- |
| `now()` | `2024-07-01T12:00:00.000Z` | datetime |  | 15 |
| `today()` | `2024-07-01` | date |  | 15 |
| `today('Asia/Tokyo')` | `2024-07-01` | date |  | 15 |
| `today() - P1D` | `2024-06-30` | date |  | 15 |
| `today('GMT')` | `The time zone 'GMT' is written 'UTC'` | refused |  | 15 |
| `today(5)` | `today() takes a string, but is given a long. Cast it, as in toString(x)` | refused |  | 15 |
| `today(now())` | `today() takes a string, but is given a datetime. Cast it, as in toString(x)` | refused |  | 15 |
| `startOfHour()` | `2024-07-01T12:00:00.000Z` | datetime |  | 15 |
| `startOfDay()` | `2024-07-01T00:00:00.000Z` | datetime |  | 15 |
| `startOfWeek()` | `2024-07-01T00:00:00.000Z` | datetime |  | 15 |
| `startOfMonth()` | `2024-07-01T00:00:00.000Z` | datetime |  | 15 |
| `startOfQuarter()` | `2024-07-01T00:00:00.000Z` | datetime |  | 15 |
| `startOfYear()` | `2024-01-01T00:00:00.000Z` | datetime |  | 15 |
| `startOfDay()` | `2024-06-30T23:00:00.000Z` | datetime | Europe/London | 15 |
| `startOfDay('UTC')` | `2024-07-01T00:00:00.000Z` | datetime | Europe/London | 15 |
| `startOfDay('Asia/Tokyo')` | `2024-06-30T15:00:00.000Z` | datetime |  | 15 |
| `startOfWeek()` | `2024-07-01T04:00:00.000Z` | datetime | America/New_York | 15 |
| `startOfMonth()` | `2024-06-30T23:00:00.000Z` | datetime | Europe/London | 15 |
| `startOfYear()` | `2024-01-01T00:00:00.000Z` | datetime | Europe/London | 15 |
| `startOfQuarter()` | `2024-06-30T15:00:00.000Z` | datetime | Asia/Tokyo | 15 |
| `startOfHour()` | `2024-07-01T11:30:00.000Z` | datetime | Asia/Kolkata | 15 |
| `startOfHour('Asia/Kolkata')` | `2024-07-01T11:30:00.000Z` | datetime |  | 15 |
| `startOfHour(datetime('2024-07-01T09:45Z'))` | `2024-07-01T09:30:00.000Z` | datetime | Asia/Kolkata | 15 |
| `floor(datetime('2024-07-01T09:45Z'), 1h)` | `2024-07-01T09:00:00.000Z` | datetime | Asia/Kolkata | 15 |
| `floorClock(datetime('2024-07-01T09:45Z'), 1h)` | `2024-07-01T09:30:00.000Z` | datetime | Asia/Kolkata | 15 |
| `startOfHour(datetime('2024-07-01T09:45Z'), 'Asia/Kolkata')` | `2024-07-01T09:30:00.000Z` | datetime |  | 15 |
| `startOfHour(date('2024-07-01'))` | `A date has no time of day, so 'startOfHour' takes a datetime. The start of its day is startOfDay(Day)` | refused |  | 15 |
| `startOfDay(datetime('2024-07-01T09:30Z'))` | `2024-07-01T00:00:00.000Z` | datetime |  | 15 |
| `startOfDay(datetime('2024-06-30T23:30Z'))` | `2024-06-30T23:00:00.000Z` | datetime | Europe/London | 15 |
| `startOfDay(datetime('2024-06-30T23:30Z'), 'UTC')` | `2024-06-30T00:00:00.000Z` | datetime | Europe/London | 15 |
| `startOfDay(date('2024-07-01'))` | `2024-07-01T00:00:00.000Z` | datetime |  | 15 |
| `startOfDay(date('2024-07-01'))` | `2024-06-30T23:00:00.000Z` | datetime | Europe/London | 15 |
| `startOfDay(date('2024-07-01'), 'America/New_York')` | `2024-07-01T04:00:00.000Z` | datetime |  | 15 |
| `startOfDay(date('2024-03-31'), 'Asia/Beirut')` | `2024-03-30T22:00:00.000Z` | datetime |  | 15 |
| `startOfDay(date('2024-11-03'), 'America/Havana')` | `2024-11-03T04:00:00.000Z` | datetime |  | 15 |
| `startOfDay(date('2011-12-30'), 'Pacific/Apia')` | `2011-12-30T10:00:00.000Z` | datetime |  | 15 |
| `startOfDay(today() - P1D)` | `2024-06-29T23:00:00.000Z` | datetime | Europe/London | 15 |
| `startOfDay() - 1d` | `2024-06-29T23:00:00.000Z` | datetime | Europe/London | 15 |
| `startOfDay() - 1w` | `2024-06-24T00:00:00.000Z` | datetime |  | 15 |
| `startOfDay(today() + P1D)` | `2024-07-02T00:00:00.000Z` | datetime |  | 15 |
| `startOfDay(date(datetime('2024-07-01T09:30Z')) + P1D)` | `2024-07-02T00:00:00.000Z` | datetime |  | 15 |
| `startOfWeek(datetime('2024-07-04T09:30Z'))` | `2024-07-01T00:00:00.000Z` | datetime |  | 15 |
| `startOfWeek(date('2024-07-04'))` | `2024-07-01` | date |  | 15 |
| `startOfMonth(datetime('2024-07-15T09:30Z'))` | `2024-07-01T00:00:00.000Z` | datetime |  | 15 |
| `startOfMonth(date('2024-07-15'))` | `2024-07-01` | date |  | 15 |
| `startOfMonth(date('2024-07-15')) + P1M - P1D` | `2024-07-31` | date |  | 15 |
| `startOfDay(startOfMonth(date(datetime('2024-07-15T09:30Z'))) + P1M)` | `2024-07-31T23:00:00.000Z` | datetime | Europe/London | 15 |
| `startOfQuarter(datetime('2024-08-15T09:30Z'))` | `2024-07-01T00:00:00.000Z` | datetime |  | 15 |
| `startOfQuarter(date('2024-08-15'))` | `2024-07-01` | date |  | 15 |
| `startOfYear(datetime('2024-08-15T09:30Z'))` | `2024-01-01T00:00:00.000Z` | datetime |  | 15 |
| `startOfYear(date('2024-08-15'))` | `2024-01-01` | date |  | 15 |
| `startOfMonth(datetime('2024-06-30T23:30Z'), 'Europe/London')` | `2024-06-30T23:00:00.000Z` | datetime |  | 15 |
| `startOfMonth(date('2024-07-15'), 'UTC')` | `A date has no time zone, so 'startOfMonth' takes none with one. Leave the time zone out` | refused |  | 15 |
| `startOfWeek(date('2024-07-15'), 'UTC')` | `A date has no time zone, so 'startOfWeek' takes none with one. Leave the time zone out` | refused |  | 15 |
| `startOfYear(date('2024-07-15'), 'Europe/London')` | `A date has no time zone, so 'startOfYear' takes none with one. Leave the time zone out` | refused |  | 15 |
| `startOfDay('2024-07-01')` | `'2024-07-01' is not a time zone that is known. Write 'UTC', an offset such as '+01:00', or a place such as 'Europe/London'` | refused |  | 15 |
| `startOfDay('GMT')` | `The time zone 'GMT' is written 'UTC'` | refused |  | 15 |
| `startOfDay(5)` | `startOfDay() takes a date or a datetime, but is given a long` | refused |  | 15 |
| `startOfDay(1h)` | `startOfDay() takes a date or a datetime, but is given a duration` | refused |  | 15 |
| `startOfDay(P1D)` | `startOfDay() takes a date or a datetime, but is given a period` | refused |  | 15 |
| `startOfMonth(now(), 'UTC', 'UTC')` | `Invalid number of parameters supplied for 'startOfMonth' function: expected 0 to 2, got 3` | refused |  | 15 |
| `startOfMinute()` | `'startOfMinute' is not a function. The start of a minute is floor(x, 1m)` | refused |  | 15 |
| `startOfSecond(now())` | `'startOfSecond' is not a function. The start of a second is floor(x, 1s)` | refused |  | 15 |
| `endOfDay()` | `'endOfDay' is not a function. The end of a unit is the start of the next, which leaves no doubt over its last instant: the end of` | refused |  | 15 |
| `endOfMonth(now())` | `'endOfMonth' is not a function. The end of a unit is the start of the next, which leaves no doubt over its last instant: the end` | refused |  | 15 |
| `day()` | `'day' is not a function. The start of today is startOfDay(), and the date now is today()` | refused |  | 15 |
| `week()` | `'week' is not a function. The start of this week is startOfWeek()` | refused |  | 15 |
| `month()` | `'month' is not a function. The start of this month is startOfMonth()` | refused |  | 15 |
| `year()` | `'year' is not a function. The start of this year is startOfYear()` | refused |  | 15 |
| `hour()` | `'hour' is not a function. The start of this hour is startOfHour()` | refused |  | 15 |
| `minute()` | `'minute' is not a function. The start of this minute is floor(now(), 1m)` | refused |  | 15 |
| `second()` | `'second' is not a function. The start of this second is floor(now(), 1s)` | refused |  | 15 |
| `ago(1h)` | `'ago' is not a function. The time that was a duration or a period before now is now() - x, as in now() - 1h or now() - P1D` | refused |  | 15 |

## Calendar steps

`addPeriod(x, period[, zone])`, which `+` and `-` with a period are. A time that the clocks skip moves forward by the
length of the gap, and a time that happens twice keeps the datetime's own offset.

| Expression | Gives | Type | Zone | Stage |
| --- | --- | --- | --- | --- |
| `addPeriod(datetime('2024-01-31T09:00Z'), P1M)` | `2024-02-29T09:00:00.000Z` | datetime |  | 15 |
| `addPeriod(datetime('2024-03-30T09:00Z'), P1D)` | `2024-03-31T08:00:00.000Z` | datetime | Europe/London | 15 |
| `addPeriod(datetime('2024-03-30T09:00Z'), P1D, 'UTC')` | `2024-03-31T09:00:00.000Z` | datetime | Europe/London | 15 |
| `addPeriod(datetime('2024-03-30T09:00Z'), P1D, 'Europe/London')` | `2024-03-31T08:00:00.000Z` | datetime |  | 15 |
| `addPeriod(datetime('2024-03-30T01:30Z'), P1D, 'Europe/London')` | `2024-03-31T01:30:00.000Z` | datetime |  | 15 |
| `addPeriod(datetime('2024-10-27T00:30Z'), P0D, 'Europe/London')` | `2024-10-27T00:30:00.000Z` | datetime |  | 15 |
| `addPeriod(datetime('2024-10-27T01:30Z'), P0D, 'Europe/London')` | `2024-10-27T01:30:00.000Z` | datetime |  | 15 |
| `addPeriod(datetime('2024-10-26T00:30Z'), P1D, 'Europe/London')` | `2024-10-27T00:30:00.000Z` | datetime |  | 15 |
| `addPeriod(now(), -P1M, 'UTC')` | `2024-06-01T12:00:00.000Z` | datetime |  | 15 |
| `addPeriod(datetime('2024-03-31T12:00Z'), -P1M, 'UTC')` | `2024-02-29T12:00:00.000Z` | datetime |  | 15 |
| `addPeriod(datetime('2024-01-31T12:00Z'), P1M1D, 'UTC')` | `2024-03-01T12:00:00.000Z` | datetime |  | 15 |
| `addPeriod(datetime('2024-01-30T12:00Z'), period(0, 1, -1), 'UTC')` | `2024-02-28T12:00:00.000Z` | datetime |  | 15 |
| `addPeriod(date('2024-01-31'), P1M)` | `2024-02-29` | date |  | 15 |
| `addPeriod(date('2024-03-31'), -P1M)` | `2024-02-29` | date |  | 15 |
| `addPeriod(date('2024-01-31'), P1M, 'UTC')` | `A date has no time zone, so 'addPeriod' takes none with one. Leave the time zone out` | refused |  | 15 |
| `addPeriod(datetime('2024-01-31T09:00Z'), 1h)` | `'addPeriod' takes a period, as P1D or P1M, and not a duration. A duration is exact time, and is added with '+', as in Time + 1h` | refused |  | 15 |
| `addPeriod(datetime('2024-01-31T09:00Z'), 1)` | `addPeriod() takes a period as its 2nd argument, but is given a long` | refused |  | 15 |
| `addPeriod('2024-01-31', P1M)` | `addPeriod() takes a datetime or a date as its 1st argument, but is given a string. Cast it, as in toDateTime(x)` | refused |  | 15 |
| `addPeriod(1h, P1M)` | `addPeriod() takes a datetime or a date as its 1st argument, but is given a duration` | refused |  | 15 |
| `addPeriod(datetime('2024-01-31T09:00Z'), P1M, 'GMT')` | `The time zone 'GMT' is written 'UTC'` | refused |  | 15 |
| `addPeriod(datetime('2024-01-31T09:00Z'), null)` |  | null |  | 15 |
| `addPeriod(null, P1M)` |  | null |  | 15 |
| `addPeriod(datetime('9999-12-31T09:00Z'), P1D)` | `The datetime +10000-01-01T09:00:00Z is not in the years 1 to 9999` | error |  | 15 |
| `subtractPeriod(now(), P1M)` | `'subtractPeriod' is not a function. A period is taken away by adding a negative one, as in addPeriod(now(), -P1M, 'UTC'), or by` | refused |  | 15 |
| `datetime_add('month', 1, now())` | `'datetime_add' is not a function. A step of the calendar is addPeriod(x, period[, zone]), or '+' with a period, as in Time + n *` | refused |  | 15 |
| `dateAdd('month', 1, now())` | `'dateAdd' is not a function. A step of the calendar is addPeriod(x, period[, zone]), or '+' with a period, as in Time + n * P1M,` | refused |  | 15 |

## Rounding

`floor()`, `ceiling()` and `round()` by a size. A duration is counted on the timeline from Monday 1970-01-05T00:00Z,
whatever the time zone, and a period on the calendar of the time zone. A multiple that the clocks skip is the moment of
the change, and one that happens twice is the earlier.

| Expression | Gives | Type | Zone | Stage |
| --- | --- | --- | --- | --- |
| `floor(datetime('2024-07-01T09:30Z'), 1h)` | `2024-07-01T09:00:00.000Z` | datetime |  | 15 |
| `ceiling(datetime('2024-07-01T09:30Z'), 1h)` | `2024-07-01T10:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2024-07-01T09:30Z'), 1h)` | `2024-07-01T10:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2024-07-01T09:29:59.999999999Z'), 1h)` | `2024-07-01T09:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), 15m)` | `2024-07-01T09:30:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), 7h)` | `2024-07-01T07:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), 50m)` | `2024-07-01T09:20:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-07-03T09:30Z'), 1d)` | `2024-07-03T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-07-03T09:30Z'), 1d)` | `2024-07-03T00:00:00.000Z` | datetime | Europe/London | 15 |
| `floor(datetime('2024-07-03T09:30Z'), P1D)` | `2024-07-02T23:00:00.000Z` | datetime | Europe/London | 15 |
| `floor(datetime('2024-07-03T09:30Z'), 1w)` | `2024-07-01T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-07-03T09:30Z'), 1w)` | `2024-07-01T00:00:00.000Z` | datetime | America/New_York | 15 |
| `floor(datetime('2024-07-03T09:30Z'), P1W)` | `2024-07-01T04:00:00.000Z` | datetime | America/New_York | 15 |
| `floor(datetime('2024-07-03T09:30Z'), 2d)` | `2024-07-02T00:00:00.000Z` | datetime | Europe/London | 15 |
| `floor(datetime('2024-07-03T09:30Z'), 36h)` | `2024-07-02T00:00:00.000Z` | datetime | Europe/London | 15 |
| `floor(datetime('2024-07-01T09:45Z'), 1h)` | `2024-07-01T09:00:00.000Z` | datetime | Asia/Kolkata | 15 |
| `floor(datetime('2024-07-01T09:45Z'), 1d)` | `2024-07-01T00:00:00.000Z` | datetime | Asia/Kolkata | 15 |
| `floor(datetime('2024-07-01T09:45Z'), P1D)` | `2024-06-30T18:30:00.000Z` | datetime | Asia/Kolkata | 15 |
| `ceiling(datetime('2024-07-01T09:45Z'), P1D)` | `2024-07-01T18:30:00.000Z` | datetime | Asia/Kolkata | 15 |
| `floor(datetime('2024-07-01T09:45Z'), P1M)` | `2024-06-30T18:30:00.000Z` | datetime | Asia/Kolkata | 15 |
| `floor(datetime('1969-12-31T23:30Z'), 1h)` | `1969-12-31T23:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-07-01T09:30:00.000000007Z'), 5ns)` | `2024-07-01T09:30:00.000000005Z` | datetime |  | 15 |
| `ceiling(datetime('2024-07-01T09:00Z'), 1h)` | `2024-07-01T09:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-07-03T09:30Z'), P1D)` | `2024-07-03T00:00:00.000Z` | datetime |  | 15 |
| `ceiling(datetime('2024-07-03T09:30Z'), P1D)` | `2024-07-04T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2024-07-03T12:00Z'), P1D)` | `2024-07-04T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2024-07-03T11:59Z'), P1D)` | `2024-07-03T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-07-03T09:30Z'), P1W)` | `2024-07-01T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-07-03T09:30Z'), P2W)` | `2024-06-24T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-08-15T09:30Z'), P1M)` | `2024-08-01T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-08-15T09:30Z'), P3M)` | `2024-07-01T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-08-15T09:30Z'), P5M)` | `2024-08-01T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-08-15T09:30Z'), P18M)` | `2024-01-01T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-08-15T09:30Z'), P1Y)` | `2024-01-01T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-08-15T09:30Z'), P10Y)` | `2020-01-01T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2024-02-15T12:00Z'), P1M)` | `2024-03-01T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2024-01-15T12:00Z'), P1M)` | `2024-01-01T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2024-10-27T11:29:59Z'), P1D)` | `2024-10-26T23:00:00.000Z` | datetime | Europe/London | 15 |
| `round(datetime('2024-10-27T11:30:00Z'), P1D)` | `2024-10-28T00:00:00.000Z` | datetime | Europe/London | 15 |
| `floor(datetime('2024-10-27T12:00Z'), P1D)` | `2024-10-26T23:00:00.000Z` | datetime | Europe/London | 15 |
| `ceiling(datetime('2024-10-27T12:00Z'), P1D)` | `2024-10-28T00:00:00.000Z` | datetime | Europe/London | 15 |
| `ceiling(datetime('2024-10-27T12:00Z'), P1D) - floor(datetime('2024-10-27T12:00Z'), P1D)` | `1d1h` | duration | Europe/London | 15 |
| `ceiling(datetime('2024-03-31T12:00Z'), P1D) - floor(datetime('2024-03-31T12:00Z'), P1D)` | `23h` | duration | Europe/London | 15 |
| `ceiling(datetime('2024-03-31T12:00Z'), 1d) - floor(datetime('2024-03-31T12:00Z'), 1d)` | `1d` | duration | Europe/London | 15 |
| `floor(datetime('2024-03-31T10:00Z'), P1D, 'Asia/Beirut')` | `2024-03-30T22:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-03-31T10:00Z'), P1D, 'Asia/Beirut') + P1D` | `2024-03-31T22:00:00.000Z` | datetime | Asia/Beirut | 15 |
| `startOfDay(date(datetime('2024-03-31T10:00Z')) + P1D)` | `2024-03-31T21:00:00.000Z` | datetime | Asia/Beirut | 15 |
| `floor(datetime('2024-11-03T15:00Z'), P1D, 'America/Havana')` | `2024-11-03T04:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2011-12-31T00:00Z'), P1D, 'Pacific/Apia')` | `2011-12-30T10:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-03-31T10:00Z'), P1D, datetime('2024-01-01T01:30'), 'Europe/London')` | `2024-03-31T01:00:00.000Z` | datetime |  | 15 |
| `ceiling(datetime('2024-03-31T00:45Z'), P1D, datetime('2024-01-01T01:30Z'), 'Europe/London')` | `2024-03-31T01:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-07-03T09:30Z'), P1W, date('2024-01-07'))` | `2024-06-30T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-07-03T09:30Z'), P1W, date('2024-01-07'), 'Europe/Paris')` | `2024-06-29T22:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-03-15T10:00Z'), P1Y, date('2024-04-01'))` | `2023-04-01T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-03-15T10:00Z'), P1Y, date('2024-04-01'))` | `2023-03-31T23:00:00.000Z` | datetime | Europe/London | 15 |
| `floor(datetime('2024-02-29T12:00Z'), P1M, date('2024-01-31'))` | `2024-02-29T00:00:00.000Z` | datetime |  | 15 |
| `ceiling(datetime('2024-02-29T12:00Z'), P1M, date('2024-01-31'))` | `2024-03-31T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-04-30T12:00Z'), P1M, date('2024-01-31'))` | `2024-04-30T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), 1h, datetime('2024-01-01T00:15Z'))` | `2024-07-01T09:15:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), 1h, date('2024-01-01'))` | `The origin of a datetime that is rounded by a duration is a datetime, and not a date, as a duration is counted with no time zone.` | refused |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), 1h, 15m)` | `The origin of 'floor' is a datetime here, and not a duration` | refused |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), P1D, 6h)` | `The origin of 'floor' is a date or a datetime here, and not a duration` | refused |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), P1D, 5)` | `floor() takes a date, a datetime, a duration or a string as its 3rd argument, but is given a long. Make a number a datetime with` | refused |  | 15 |
| `floor(date('2024-03-15'), P1M)` | `2024-03-01` | date |  | 15 |
| `ceiling(date('2024-03-15'), P1M)` | `2024-04-01` | date |  | 15 |
| `round(date('2024-03-15'), P1M)` | `2024-03-01` | date |  | 15 |
| `round(date('2024-03-17'), P1M)` | `2024-04-01` | date |  | 15 |
| `round(date('2024-04-16'), P1M)` | `2024-05-01` | date |  | 15 |
| `floor(date('2024-07-03'), P1W)` | `2024-07-01` | date |  | 15 |
| `floor(date('2024-07-03'), P1D)` | `2024-07-03` | date |  | 15 |
| `floor(date('2024-08-15'), P3M)` | `2024-07-01` | date |  | 15 |
| `floor(date('2024-03-15'), P1Y, date('2024-04-01'))` | `2023-04-01` | date |  | 15 |
| `floor(date('2024-07-03'), P1W, date('2024-01-07'))` | `2024-06-30` | date |  | 15 |
| `floor(date('2024-03-15'), P1Y, datetime('2024-04-01T00:00Z'))` | `The origin of a date that is rounded is a date, and not a datetime, so that no time zone is used. Write its date, as in` | refused |  | 15 |
| `floor(date('2024-03-15'), 6h)` | `A date is rounded by a period, and not by a duration, as it has no time of day. Round the start of its day, as in` | refused |  | 15 |
| `floor(date('2024-03-15'), 1d)` | `A date is rounded by a period, and not by a duration, as it has no time of day. Round the start of its day, as in` | refused |  | 15 |
| `floor(date('2024-03-15'), P1M, 'UTC')` | `A date has no time zone, so 'floor' takes none with one. Leave the time zone out` | refused |  | 15 |
| `floor(date('2024-03-15'), P1M, date('2024-01-15'), 'UTC')` | `A date has no time zone, so 'floor' takes none with one. Leave the time zone out` | refused |  | 15 |
| `floor(100m, 1h)` | `1h` | duration |  | 15 |
| `ceiling(100m, 1h)` | `2h` | duration |  | 15 |
| `round(90m, 1h)` | `2h` | duration |  | 15 |
| `round(89m, 1h)` | `1h` | duration |  | 15 |
| `floor(-100m, 1h)` | `-2h` | duration |  | 15 |
| `ceiling(-100m, 1h)` | `-1h` | duration |  | 15 |
| `round(-90m, 1h)` | `-1h` | duration |  | 15 |
| `floor(30h, 1d)` | `1d` | duration |  | 15 |
| `floor(65m, 1h, 10m)` | `10m` | duration |  | 15 |
| `floor(1500us, 1ms)` | `1ms` | duration |  | 15 |
| `floor(100m, P1D)` | `A duration is rounded by a duration, and not by a period, as a period has no fixed length. Write the size as a duration, as in` | refused |  | 15 |
| `floor(100m, P1M)` | `A duration is rounded by a duration, and not by a period, as a period has no fixed length. Write the size as a duration, as in` | refused |  | 15 |
| `floor(100m, 1h, 'UTC')` | `'floor' reads no clock when it rounds by a duration, so a time zone could never apply. Leave the time zone out, or round by a` | refused |  | 15 |
| `floor(100m, 1h, datetime('2024-01-01T00:00Z'))` | `The origin of 'floor' is a duration here, and not a datetime` | refused |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), 0s)` | `Can't round to 0s - a size must be more than zero` | refused |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), -1h)` | `Can't round to -1h - a size must be more than zero` | refused |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), P0D)` | `Can't round to P0D - a size must be more than zero` | refused |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), -P1M)` | `Can't round to -P1M - a size must be more than zero` | refused |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), P1M1D)` | `Can't round to P1M1D - a size that is a period has months or days, and not both, as P1M or P1D` | refused |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), toDuration(null))` |  | null |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), null)` |  | null |  | 15 |
| `floor(toDateTime(null), 1h)` |  | null |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), '1h')` | `The second argument of 'floor' is text, which is not a number of decimal places, a duration or a period. Read it, as in floor(x,` | refused |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), parseDuration('15m'))` | `2024-07-01T09:30:00.000Z` | datetime |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'))` | `'floor' of a datetime takes a size, as in floor(x, 1h)` | refused |  | 15 |
| `ceiling(date('2024-07-01'))` | `'ceiling' of a date takes a size, as in ceiling(x, P1M)` | refused |  | 15 |
| `round(90m)` | `'round' of a duration takes a size, as in round(x, 1h)` | refused |  | 15 |
| `floor(P1D, 1h)` | `A period is not rounded, as it has no fixed length` | refused |  | 15 |
| `round(P1M)` | `A period is not rounded, as it has no fixed length` | refused |  | 15 |
| `floor(5, 1h)` | `A number is not rounded by a duration or a period, as it has no unit. Give it one, as in floor(x * 1ms, 1s), or make a datetime,` | refused |  | 15 |
| `floor(1719820800000, P1D)` | `A number is not rounded by a duration or a period, as it has no unit. Give it one, as in floor(x * 1ms, 1s), or make a datetime,` | refused |  | 15 |
| `floor('2024-07-01', P1D)` | `'floor' doesn't read text. Read it first, as in floor(parseDatetime(x), 1h)` | refused |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), P1D, null(), 'UTC')` | `There is no null to hold the place of an origin of 'floor'. Leave it out: a time zone is told from an origin by its type, as in` | refused |  | 15 |
| `floor(datetime('2024-07-01T09:30Z'), P1D, null())` | `There is no null to hold the place of an origin of 'floor'. Leave it out: a time zone is told from an origin by its type, as in` | refused |  | 15 |
| `round(1.25, 1)` | `1.3` | double |  | 15 |
| `floor(-1.5)` | `-2` | double |  | 15 |
| `ceiling(5)` | `5` | long |  | 15 |

## Buckets on the local clock

`floorClock(x, size[, start][, zone])` and `ceilingClock(x, size[, start][, zone])`, which count readings of the local
clock.

| Expression | Gives | Type | Zone | Stage |
| --- | --- | --- | --- | --- |
| `floorClock(datetime('2024-07-01T12:30Z'), 8h, 6h)` | `2024-07-01T06:00:00.000Z` | datetime |  | 15 |
| `ceilingClock(datetime('2024-07-01T12:30Z'), 8h, 6h)` | `2024-07-01T14:00:00.000Z` | datetime |  | 15 |
| `floorClock(datetime('2024-04-06T15:15Z'), 1h)` | `2024-04-06T14:00:00.000Z` | datetime | Australia/Lord_Howe | 15 |
| `ceilingClock(datetime('2024-04-06T15:15Z'), 1h)` | `2024-04-06T15:30:00.000Z` | datetime | Australia/Lord_Howe | 15 |
| `floorClock(datetime('2024-07-01T12:30Z'), 8h, 6h)` | `2024-07-01T05:00:00.000Z` | datetime | Europe/London | 15 |
| `floorClock(datetime('2024-07-01T12:30Z'), 8h, 6h, 'Europe/London')` | `2024-07-01T05:00:00.000Z` | datetime |  | 15 |
| `floorClock(datetime('2024-07-01T12:30Z'), 8h, 'Europe/London')` | `2024-07-01T07:00:00.000Z` | datetime |  | 15 |
| `floorClock(datetime('2024-07-01T12:30Z'), 15m)` | `2024-07-01T12:30:00.000Z` | datetime |  | 15 |
| `floorClock(datetime('2024-07-01T03:00Z'), 12h, 6h)` | `2024-06-30T18:00:00.000Z` | datetime |  | 15 |
| `ceilingClock(datetime('2024-07-01T06:00Z'), 8h, 6h)` | `2024-07-01T06:00:00.000Z` | datetime |  | 15 |
| `floorClock(datetime('2024-10-27T03:00Z'), 8h, 6h)` | `2024-10-26T21:00:00.000Z` | datetime | Europe/London | 15 |
| `ceilingClock(datetime('2024-10-27T03:00Z'), 8h, 6h)` | `2024-10-27T06:00:00.000Z` | datetime | Europe/London | 15 |
| `ceilingClock(datetime('2024-10-27T03:00Z'), 8h, 6h) - floorClock(datetime('2024-10-27T03:00Z'), 8h, 6h)` | `9h` | duration | Europe/London | 15 |
| `ceilingClock(datetime('2024-03-31T03:00Z'), 8h, 6h) - floorClock(datetime('2024-03-31T03:00Z'), 8h, 6h)` | `7h` | duration | Europe/London | 15 |
| `ceiling(datetime('2024-03-31T03:00Z'), 8h) - floor(datetime('2024-03-31T03:00Z'), 8h)` | `8h` | duration | Europe/London | 15 |
| `floorClock(datetime('2024-10-27T00:30Z'), 1h)` | `2024-10-27T00:00:00.000Z` | datetime | Europe/London | 15 |
| `floorClock(datetime('2024-10-27T01:30Z'), 1h)` | `2024-10-27T00:00:00.000Z` | datetime | Europe/London | 15 |
| `ceilingClock(datetime('2024-10-27T00:30Z'), 1h)` | `2024-10-27T02:00:00.000Z` | datetime | Europe/London | 15 |
| `startOfHour(datetime('2024-10-27T01:30Z'))` | `2024-10-27T00:00:00.000Z` | datetime | Europe/London | 15 |
| `floor(datetime('2024-10-27T01:30Z'), 1h)` | `2024-10-27T01:00:00.000Z` | datetime | Europe/London | 15 |
| `floorClock(datetime('2024-03-31T01:10Z'), 90m)` | `2024-03-31T01:00:00.000Z` | datetime | Europe/London | 15 |
| `ceilingClock(datetime('2024-03-31T00:50Z'), 90m)` | `2024-03-31T01:00:00.000Z` | datetime | Europe/London | 15 |
| `floorClock(datetime('2024-07-01T12:30Z'), 7h)` | `The size of 'floorClock' is a positive duration that divides 24 hours, as 15m, 90m or 8h, which 7h is not. Real time is counted` | refused |  | 15 |
| `floorClock(datetime('2024-07-01T12:30Z'), 0s)` | `The size of 'floorClock' is a positive duration that divides 24 hours, as 15m, 90m or 8h, which 0s is not. Real time is counted` | refused |  | 15 |
| `floorClock(datetime('2024-07-01T12:30Z'), -1h)` | `The size of 'floorClock' is a positive duration that divides 24 hours, as 15m, 90m or 8h, which -1h is not. Real time is counted` | refused |  | 15 |
| `floorClock(datetime('2024-07-01T12:30Z'), 48h)` | `The size of 'floorClock' is a positive duration that divides 24 hours, as 15m, 90m or 8h, which 2d is not. Real time is counted` | refused |  | 15 |
| `floorClock(datetime('2024-07-01T12:30Z'), 24h)` | `2024-07-01T00:00:00.000Z` | datetime |  | 15 |
| `floorClock(datetime('2024-07-01T12:30Z'), 8h, 24h)` | `The start of 'floorClock' is a duration from 0s up to, and not including, 24h, which 1d is not` | refused |  | 15 |
| `floorClock(datetime('2024-07-01T12:30Z'), 8h, -1h)` | `The start of 'floorClock' is a duration from 0s up to, and not including, 24h, which -1h is not` | refused |  | 15 |
| `floorClock(datetime('2024-07-01T12:30Z'), 8h, 23h59m)` | `2024-07-01T07:59:00.000Z` | datetime |  | 15 |
| `floorClock(datetime('2024-07-01T12:30Z'), P1D)` | `floorClock() takes a duration as its 2nd argument, but is given a period. A period has no fixed length, so is never a duration` | refused |  | 15 |
| `floorClock(datetime('2024-07-01T12:30Z'), '8h')` | `floorClock() takes a duration as its 2nd argument, but is given a string. Cast it, as in toDuration(x)` | refused |  | 15 |
| `floorClock(datetime('2024-07-01T12:30Z'), 8)` | `floorClock() takes a duration as its 2nd argument, but is given a long. Make a number a duration with its unit, as in x * 1ms` | refused |  | 15 |
| `floorClock(date('2024-07-01'), 8h)` | `A date has no time of day, so 'floorClock' takes a datetime. The start of its day is startOfDay(Day)` | refused |  | 15 |
| `floorClock(100m, 1h)` | `floorClock() takes a datetime as its 1st argument, but is given a duration` | refused |  | 15 |
| `floorClock(datetime('2024-07-01T12:30Z'), 8h, 6h, 'GMT')` | `The time zone 'GMT' is written 'UTC'` | refused |  | 15 |
| `floorClock(datetime('2024-07-01T12:30Z'), null)` |  | null |  | 15 |
| `floorClock(datetime('2024-07-01T12:30Z'), 8h, toDuration(null))` |  | null |  | 15 |
| `floorClock(now())` | `Invalid number of parameters supplied for 'floorClock' function: expected 2 to 4, got 1` | refused |  | 15 |
| `roundClock(now(), 1h)` | `'roundClock' is not a function. The boundaries of the local clock are floorClock(x, size) and ceilingClock(x, size), and the` | refused |  | 15 |

## Names that are not functions

The functions that rounded to a unit, or by a size that was text, each say what to write.

| Expression | Gives | Type | Zone | Stage |
| --- | --- | --- | --- | --- |
| `bin(now(), 1h)` | `'bin' is not a function. A date, a datetime or a duration is put in buckets by floor(x, size)` | refused |  | 15 |
| `floorDay(now())` | `'floorDay' is not a function. Write floor(x, P1D), which is counted on the local calendar` | refused |  | 15 |
| `ceilingHour(now())` | `'ceilingHour' is not a function. The next local hour is ceilingClock(x, 1h), and real hours are ceiling(x, 1h)` | refused |  | 15 |
| `roundMonth(now())` | `'roundMonth' is not a function. Write round(x, P1M), which is counted on the local calendar and goes up at a tie` | refused |  | 15 |
| `floorHour(now())` | `'floorHour' is not a function. The start of the local hour is startOfHour(x), which is floorClock(x, 1h), and real hours are` | refused |  | 15 |
| `roundHour(now())` | `'roundHour' is not a function. The nearest real hour is round(x, 1h), which goes up at a tie. The local hour is floorClock(x, 1h)` | refused |  | 15 |
| `floorMinute(now())` | `'floorMinute' is not a function. Write floor(x, 1m)` | refused |  | 15 |
| `roundSecond(now())` | `'roundSecond' is not a function. Write round(x, 1s), which goes up at a tie` | refused |  | 15 |
| `floorWeek(now())` | `'floorWeek' is not a function. Write floor(x, P1W), which is counted on the local calendar` | refused |  | 15 |
| `ceilingYear(now())` | `'ceilingYear' is not a function. Write ceiling(x, P1Y), which is counted on the local calendar` | refused |  | 15 |
| `floorTime(now(), 1h)` | `'floorTime' is not a function. Write floor(x, size), where the size is a duration, as 15m, for exact time, or a period, as P1D,` | refused |  | 15 |
| `ceilingTime(now(), P1D)` | `'ceilingTime' is not a function. Write ceiling(x, size), where the size is a duration, as 15m, for exact time, or a period, as` | refused |  | 15 |
| `roundTime(now(), 15m)` | `'roundTime' is not a function. Write round(x, size), where the size is a duration, as 15m, for exact time, or a period, as P1D,` | refused |  | 15 |
| `FLOORDAY(now())` | `'floorDay' is not a function. Write floor(x, P1D), which is counted on the local calendar` | refused |  | 15 |

## The cases of the old rounding functions

The cases of the tests of the functions that rounded to a unit, as `floorDay()` and `roundMonth()`, and by a size that
was text, as `floorTime()`, written as they are now. Each gives what the old function gave, but for a value that is
exactly halfway, which `round()` moves up and the old functions moved down, and for the old `roundYear()`, `roundMonth()`
and `roundWeek()`, which went up after a fixed point of the calendar and not after the real middle.

| Expression | Gives | Type | Zone | Stage |
| --- | --- | --- | --- | --- |
| `floor(datetime('2014-02-22T12:12:12.888Z'), 1s)` | `2014-02-22T12:12:12.000Z` | datetime |  | 15 |
| `floor(datetime('2014-02-22T12:12:12.888Z'), 1m)` | `2014-02-22T12:12:00.000Z` | datetime |  | 15 |
| `startOfHour(datetime('2014-02-22T12:12:12.888Z'))` | `2014-02-22T12:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2014-02-22T12:12:12.888Z'), P1D)` | `2014-02-22T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2014-02-22T12:12:12.888Z'), P1M)` | `2014-02-01T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2014-02-22T12:12:12.888Z'), P1Y)` | `2014-01-01T00:00:00.000Z` | datetime |  | 15 |
| `ceiling(datetime('2014-02-22T12:12:12.888Z'), 1s)` | `2014-02-22T12:12:13.000Z` | datetime |  | 15 |
| `ceiling(datetime('2014-02-22T12:12:12.888Z'), 1m)` | `2014-02-22T12:13:00.000Z` | datetime |  | 15 |
| `ceilingClock(datetime('2014-02-22T12:12:12.888Z'), 1h)` | `2014-02-22T13:00:00.000Z` | datetime |  | 15 |
| `ceiling(datetime('2014-02-22T12:12:12.888Z'), P1D)` | `2014-02-23T00:00:00.000Z` | datetime |  | 15 |
| `ceiling(datetime('2014-02-22T12:12:12.888Z'), P1M)` | `2014-03-01T00:00:00.000Z` | datetime |  | 15 |
| `ceiling(datetime('2014-02-22T12:12:12.888Z'), P1Y)` | `2015-01-01T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2014-02-22T12:12:12.888Z'), 1s)` | `2014-02-22T12:12:13.000Z` | datetime |  | 15 |
| `round(datetime('2014-02-22T12:12:12.888Z'), 1m)` | `2014-02-22T12:12:00.000Z` | datetime |  | 15 |
| `round(datetime('2014-02-22T12:12:12.888Z'), 1h)` | `2014-02-22T12:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2014-02-22T12:12:12.888Z'), P1D)` | `2014-02-23T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2014-02-22T12:12:12.888Z'), P1M)` | `2014-03-01T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2014-02-22T12:12:12.888Z'), P1Y)` | `2014-01-01T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2025-04-10T10:30:30Z'), P1W)` | `2025-04-07T00:00:00.000Z` | datetime |  | 15 |
| `ceiling(datetime('2025-04-10T10:30:30Z'), P1W)` | `2025-04-14T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2025-04-10T12:31:00Z'), P1W)` | `2025-04-14T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2025-04-10T00:00:00Z'), P1W)` | `2025-04-07T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2025-04-10T12:00:00Z'), P1W)` | `2025-04-14T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2025-04-07T10:30:30.501Z'), 1s)` | `2025-04-07T10:30:31.000Z` | datetime |  | 15 |
| `round(datetime('2025-04-07T10:30:30.500Z'), 1s)` | `2025-04-07T10:30:31.000Z` | datetime |  | 15 |
| `round(datetime('2025-04-07T12:30:01Z'), 1h)` | `2025-04-07T13:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2025-04-07T12:30:00Z'), 1h)` | `2025-04-07T13:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2025-04-07T12:00:01Z'), P1D)` | `2025-04-08T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2025-04-07T12:00:00Z'), P1D)` | `2025-04-08T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2025-04-16T12:31:00Z'), P1M)` | `2025-05-01T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2025-04-14T00:00:00Z'), P1M)` | `2025-04-01T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2025-04-16T00:00:00Z'), P1M)` | `2025-05-01T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2025-07-01T00:00:01Z'), P1Y)` | `2025-01-01T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2025-07-02T12:00:00Z'), P1Y)` | `2026-01-01T00:00:00.000Z` | datetime |  | 15 |
| `round(datetime('2025-07-02T11:59:59Z'), P1Y)` | `2025-01-01T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2025-04-07T10:30:30Z'), P1D)` | `2025-04-07T00:00:00.000Z` | datetime |  | 15 |
| `ceiling(datetime('2021-01-20T06:30:55Z'), P1D)` | `2021-01-21T00:00:00.000Z` | datetime |  | 15 |
| `ceiling(datetime('2025-04-07T00:00:00Z'), P1D)` | `2025-04-07T00:00:00.000Z` | datetime |  | 15 |
| `ceiling(datetime('2025-04-01T00:00:00Z'), P1M)` | `2025-04-01T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2025-06-30T23:30:00Z'), P1D)` | `2025-06-30T23:00:00.000Z` | datetime | Europe/London | 15 |
| `floor(datetime('2025-06-30T23:30:00Z'), P1M)` | `2025-06-30T23:00:00.000Z` | datetime | Europe/London | 15 |
| `ceiling(datetime('2025-06-30T23:30:00Z'), P1D)` | `2025-07-01T23:00:00.000Z` | datetime | Europe/London | 15 |
| `ceiling(datetime('2025-06-30T22:30:00Z'), P1D)` | `2025-06-30T23:00:00.000Z` | datetime | Europe/London | 15 |
| `startOfHour(datetime('2025-04-07T05:14:00Z'))` | `2025-04-07T04:30:00.000Z` | datetime | Asia/Kolkata | 15 |
| `floorClock(datetime('2025-04-07T05:14:00Z'), 1h)` | `2025-04-07T04:30:00.000Z` | datetime | Asia/Kolkata | 15 |
| `floor(datetime('2025-04-07T05:14:00Z'), 1h)` | `2025-04-07T05:00:00.000Z` | datetime | Asia/Kolkata | 15 |
| `round(datetime('2025-04-07T05:14:00Z'), 1h)` | `2025-04-07T05:00:00.000Z` | datetime | Asia/Kolkata | 15 |
| `floor(datetime('1965-03-10T06:50:00Z'), P1D)` | `1965-03-09T18:30:00.000Z` | datetime | Asia/Kolkata | 15 |
| `floor(datetime('2025-04-07T10:44:30.550Z'), 15m)` | `2025-04-07T10:30:00.000Z` | datetime |  | 15 |
| `ceiling(datetime('2025-04-07T10:44:30.550Z'), 15m)` | `2025-04-07T10:45:00.000Z` | datetime |  | 15 |
| `floor(datetime('2025-04-07T10:29:30Z'), 1h)` | `2025-04-07T10:00:00.000Z` | datetime |  | 15 |
| `ceiling(datetime('2025-04-07T10:29:30Z'), 1h)` | `2025-04-07T11:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2025-04-07T11:44:30Z'), P1D)` | `2025-04-07T00:00:00.000Z` | datetime |  | 15 |
| `ceiling(datetime('2025-04-07T11:44:30Z'), P1D)` | `2025-04-08T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2025-04-07T10:00:14.750Z'), 15s)` | `2025-04-07T10:00:00.000Z` | datetime |  | 15 |
| `ceiling(datetime('2025-04-07T10:00:14.750Z'), 15s)` | `2025-04-07T10:00:15.000Z` | datetime |  | 15 |
| `floor(datetime('2025-04-07T10:30:00Z'), 30m)` | `2025-04-07T10:30:00.000Z` | datetime |  | 15 |
| `ceiling(datetime('2025-04-07T10:30:00Z'), 30m)` | `2025-04-07T10:30:00.000Z` | datetime |  | 15 |
| `floor(datetime('2025-04-07T10:29:59.999Z'), 30m)` | `2025-04-07T10:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2025-04-07T23:55:00Z'), 15m)` | `2025-04-07T23:45:00.000Z` | datetime |  | 15 |
| `ceiling(datetime('2025-04-07T23:55:00Z'), 15m)` | `2025-04-08T00:00:00.000Z` | datetime |  | 15 |
| `floor(datetime('2025-04-07T10:44:30.550+02:00'), 15m)` | `2025-04-07T08:30:00.000Z` | datetime |  | 15 |
| `floor(datetime('2026-01-01T10:44:30Z'), 10m)` | `2026-01-01T10:40:00.000Z` | datetime |  | 15 |
| `round(datetime('1970-01-01T00:16:40.002Z'), 5ms)` | `1970-01-01T00:16:40.000Z` | datetime |  | 15 |
| `round(datetime('1970-01-01T00:16:40.003Z'), 5ms)` | `1970-01-01T00:16:40.005Z` | datetime |  | 15 |
| `round(datetime('1970-01-01T00:16:40.002Z'), 4ms)` | `1970-01-01T00:16:40.004Z` | datetime |  | 15 |
| `floorClock(datetime('2025-03-30T01:10:00Z'), 90m)` | `2025-03-30T01:00:00.000Z` | datetime | Europe/London | 15 |

## Casts

| Expression | Gives | Type | Stage |
| --- | --- | --- | --- |
| `toLong(5.7)` | `5` | long | 0 |
| `toLong(-5.7)` | `-5` | long | 0 |
| `toLong('5.7')` | | refused | 2 |
| `toLong('abc')` | | refused | 2 |
| `toLong(null)` | | null | 0 |
| `toBoolean(2.5)` | `true` | boolean | 0 |
| `toBoolean(0.0)` | `false` | boolean | 0 |
| `toString(true)` | `true` | text | 3 |
| `toString(0.1)` | `0.1` | text | 0 |
| `toString(5.0)` | `5` | text | 0 |
| `toString(1e-7)` | `1e-7` | text | 3 |
| `toString(1e21)` | `1e+21` | text | 3 |
| `toDecimal('0.10')` | `0.1` | decimal | 2 |
| `toDuration(P1D)` | `A period has no fixed length` | refused | 13 |
| `toDuration(P1M)` | `A period has no fixed length` | refused | 13 |
| `toDateTime(date('2024-07-01'))` | `2024-07-01T00:00:00.000Z` | datetime | 3 |
| `toDate(datetime('2024-07-01T23:30Z'))` | `2024-07-01` | date | 3 |

## Conditions

| Expression | Gives | Type | Stage |
| --- | --- | --- | --- |
| `1.5 = 1.5` | `true` | boolean | 0 |
| `true or false and false` | `true` | boolean | 3 |
| `not 1 = 2` | `true` | boolean | 3 |
| `not(1.5 = 2.5)` | `true` | boolean | 0 |
| `1 < 2 < 3` | | refused | 3 |
| `(1 < 2) = true` | `true` | boolean | 3 |
| `5 between 1 and 10` | `true` | boolean | 3 |
| `5 not between 1 and 3` | `true` | boolean | 3 |
| `2 in (1, 2)` | `true` | boolean | 3 |
| `3 not in (1, 2)` | `true` | boolean | 3 |
| `1 in (2, toLong(null))` | | null | 3 |
| `null is null` | `true` | boolean | 3 |
| `1 is not null` | `true` | boolean | 3 |
| `1 == 1` | `true` | boolean | 3 |
| `null + 1` | | null | 0 |
| `toLong(null) = toLong(null)` | | null | 4 |

## Equality and order

| Expression | Gives | Type | Stage |
| --- | --- | --- | --- |
| `5 = 5.0` | `true` | boolean | 4 |
| `0.1 + 0.2 = 0.3` | `false` | boolean | 4 |
| `toDecimal('0.1') = 0.1` | `false` | boolean | 4 |
| `toDecimal('0.5') = 0.5` | `true` | boolean | 4 |
| `-0.0 = 0` | `true` | boolean | 4 |
| `9007199254740993 = 9007199254740992.0` | `false` | boolean | 4 |
| `P12M = P1Y` | `true` | boolean | 4 |
| `P7D = P1W` | `true` | boolean | 4 |
| `P1M = P30D` | `false` | boolean | 4 |
| `P2W = P14D` | `true` | boolean | 13 |
| `P1D = P1D` | `true` | boolean | 13 |
| `P1M != P30D` | `true` | boolean | 13 |
| `25h > P1D` | `A period has no fixed length` | refused | 13 |
| `24h = P1D` | `A period has no fixed length` | refused | 13 |
| `P1D = 24h` | `A period has no fixed length` | refused | 13 |
| `P1M = 30d` | `A period has no fixed length` | refused | 13 |
| `P1D != 1d` | `A period has no fixed length` | refused | 13 |
| `1h < P1M` | `A period has no fixed length` | refused | 13 |
| `1d between P1D and P2D` | `A period has no fixed length` | refused | 13 |
| `1d in (P1D, 24h)` | `A period has no fixed length` | refused | 13 |
| `24h = 1d` | `true` | boolean | 13 |
| `7d = 1w` | `true` | boolean | 13 |
| `25h > 1d` | `true` | boolean | 13 |
| `1d < 1w` | `true` | boolean | 13 |
| `1d12h = 36h` | `true` | boolean | 13 |
| `P1D < P2D` | `daysBetween()` | refused | 13 |
| `P1D >= P1D` | `daysBetween()` | refused | 13 |
| `date('2024-07-31') - date('2024-07-01') > 30` | `daysBetween()` | refused | 13 |
| `'5' = 5` | `Cast the text, as in toLong(x)` | refused | 4 |
| `P1M < P2M` | `daysBetween()` | refused | 13 |
| `true < false` | | refused | 4 |
| `date('2024-07-01') = datetime('2024-07-01T00:00Z')` | `true` | boolean | 4 |
| `datetime('2024-07-01T01:00+01:00') = datetime('2024-07-01T00:00Z')` | `true` | boolean | 4 |
| `date('2024-07-01') < datetime('2024-07-01T00:00:00.001Z')` | `true` | boolean | 4 |
| `toIp('::ffff:10.0.0.1') = toIp('10.0.0.1')` | `true` | boolean | 4 |
| `toIp('10.0.0.1') < toIp('::1')` | `true` | boolean | 4 |
| `'10' < '9'` | `true` | boolean | 4 |
| `'Z' < 'a'` | `true` | boolean | 4 |

## One type

| Expression | Gives | Type | Stage |
| --- | --- | --- | --- |
| `if(true, date('2024-07-01'), datetime('2024-07-01T00:00Z'))` | `startOfDay(Day)` | refused | 13 |
| `coalesce(date('2024-07-01'), datetime('2024-07-01T00:00Z'))` | `startOfDay(Day)` | refused | 13 |
| `[date('2024-07-01'), datetime('2024-07-01T00:00Z')]` | `startOfDay(Day)` | refused | 13 |
| `if(true, date('2024-07-01'), date('2024-07-02'))` | `2024-07-01` | date | 13 |
| `if(true, 1h, P1M)` | `A period has no fixed length` | refused | 13 |
| `coalesce(1h, P1D)` | `A period has no fixed length` | refused | 13 |
| `[1d, P1D]` | `A period has no fixed length` | refused | 13 |
| `if(true, P1M, P1Y)` | `P1M` | period | 13 |
| `if(false, 90m, 1d)` | `1d` | duration | 13 |
| `coalesce(toDuration(null), 1d)` | `1d` | duration | 13 |
| `max(P1M, P1Y)` | `A period has no order` | refused | 13 |
| `min(P1D, P2D)` | `A period has no order` | refused | 13 |
| `max(1h, P1D)` | `daysBetween()` | refused | 13 |

## Nulls

| Expression | Gives | Type | Stage |
| --- | --- | --- | --- |
| `toLong(null) != 5` | | null | 4 |
| `toLong(null) < 5` | | null | 4 |
| `null = null` | `A comparison with null is null` | refused | 4 |
| `5 != null` | `Ask whether a value is null with x is null` | refused | 4 |
| `5 in (1, null)` | `A comparison with null is null` | refused | 4 |
| `5 between null and 10` | `A comparison with null is null` | refused | 4 |
| `case(null, 1, 'a', 'b')` | `A comparison with null is null` | refused | 4 |
| `inRange(5, null, 10)` | `A comparison with null is null` | refused | 4 |
| `'a' + null` | | null | 4 |
| `toLong(null) in (1, 2)` | | null | 4 |
| `toLong(null) not in (1, 2)` | | null | 4 |
| `3 not in (1, toLong(null))` | | null | 4 |
| `1 not in (1, toLong(null))` | `false` | boolean | 4 |
| `5 between toLong(null) and 10` | | null | 4 |
| `null and false` | `false` | boolean | 4 |
| `false and null` | `false` | boolean | 4 |
| `null or true` | `true` | boolean | 4 |
| `null and true` | | null | 4 |
| `null or false` | | null | 4 |
| `not null` | | null | 4 |
| `if(null, 1, 2)` | `2` | long | 4 |
| `concat('a', null)` | `a` | text | 4 |
| `concat(null, null)` | | text | 4 |
| `max(1, null)` | `1` | long | 4 |
| `max(null, null)` | | null | 4 |
| `coalesce(null, 1)` | `1` | long | 4 |
| `inRange(toLong(null), 1, 2)` | | null | 4 |
| `upperCase(null)` | | null | 4 |
| `null is distinct from null` | `false` | boolean | 4 |
| `1 is distinct from null` | `true` | boolean | 4 |
| `1 is not distinct from 1` | `true` | boolean | 4 |
| `1 is distinct from 2` | `true` | boolean | 4 |

## Errors

| Expression | Gives | Type | Stage |
| --- | --- | --- | --- |
| `1 / 0 = 1` | `divide by zero` | error | 4 |
| `(1 / 0) is null` | `false` | boolean | 4 |
| `isError(1 / 0)` | `true` | boolean | 4 |
| `isNull(1 / 0)` | `false` | boolean | 4 |
| `isValue(1 / 0)` | `false` | boolean | 4 |
| `false and 1 / 0 = 1` | `divide by zero` | error | 4 |
| `true or 1 / 0 = 1` | `divide by zero` | error | 4 |
| `not (1 / 0 = 1)` | `divide by zero` | error | 4 |
| `if(1 / 0 = 1, 1, 2)` | `divide by zero` | error | 4 |
| `if(true, 1.5, 1 / 0)` | `1.5` | double | 4 |
| `coalesce(1.5, 1 / 0)` | `1.5` | double | 4 |
| `1 / 0 + null` | `divide by zero` | error | 4 |
| `null + 1 / 0` | `divide by zero` | error | 4 |
| `1 / 0 in (1, 2)` | `divide by zero` | error | 4 |
| `1 in (1 / 0, 1)` | `divide by zero` | error | 4 |
| `1 / 0 is distinct from 1` | `divide by zero` | error | 4 |
| `toLong(null) = 1 / 0` | `divide by zero` | error | 4 |
| `concat('a', toString(1 / 0))` | `divide by zero` | error | 4 |

## Text operators

| Expression | Gives | Type | Stage |
| --- | --- | --- | --- |
| `'abc' like 'a%'` | `true` | boolean | 3 |
| `'ABC' like 'a%'` | `false` | boolean | 3 |
| `'ABC' like~ 'a%'` | `true` | boolean | 3 |
| `'a_c' like 'a\\_c'` | `true` | boolean | 3 |
| `'abc' like 'a\\_c'` | `false` | boolean | 3 |
| `'abc' not like 'b%'` | `true` | boolean | 3 |
| `'abc' matches regex 'b'` | `true` | boolean | 3 |
| `'abc' matches regex '^b'` | `false` | boolean | 3 |
| `'ABC' matches regex~ 'b'` | `true` | boolean | 3 |
| `'ABC' contains 'b'` | `true` | boolean | 3 |
| `'ABC' contains_cs 'b'` | `false` | boolean | 3 |
| `'ABC' !contains 'b'` | `false` | boolean | 3 |
| `contains('ABC', 'b')` | `true` | boolean | 3 |
| `'Abc' starts with 'a'` | `true` | boolean | 3 |
| `'Abc' starts with_cs 'a'` | `false` | boolean | 3 |
| `'Abc' startswith 'a'` | `true` | boolean | 3 |
| `'abC' ends with 'c'` | `true` | boolean | 3 |
| `'abC' !endswith_cs 'c'` | `true` | boolean | 3 |
| `'ABC' =~ 'abc'` | `true` | boolean | 3 |
| `'ABC' !~ 'abc'` | `false` | boolean | 3 |
| `'ABC' = 'abc'` | `false` | boolean | 3 |
| `'A' in~ ('a', 'b')` | `true` | boolean | 3 |
| `'A' in ('a', 'b')` | `false` | boolean | 3 |
| `5 like '5'` | | refused | 3 |
| `'the quick fox' has 'fox'` | `true` | boolean | 5 |
| `'Failed login' has 'LOGIN failed'` | `true` | boolean | 5 |
| `'login' has 'log'` | `false` | boolean | 5 |
| `'Failed login' has_cs 'failed'` | `false` | boolean | 5 |
| `'Failed login' has_cs 'Failed'` | `true` | boolean | 5 |
| `'a failed login' has '"failed login"'` | `true` | boolean | 5 |
| `'login failed' has '"failed login"'` | `false` | boolean | 5 |
| `'user=bob;host=a1' has 'host a1'` | `true` | boolean | 5 |
| `'Crème brûlée' has 'BRÛLÉE'` | `true` | boolean | 5 |
| `'abc' !has 'b'` | `true` | boolean | 5 |
| `'abc' not has 'abc'` | `false` | boolean | 5 |
| `has('Failed login', 'login')` | `true` | boolean | 5 |
| `toString(null) has 'a'` | | null | 5 |
| `'abc' has '!!'` | `has no word` | refused | 5 |
| `'abc' has '"abc'` | `no other to end its phrase` | refused | 5 |
| `5 has '5'` | | refused | 5 |

## Time zones

A case with a **Zone** is worked out in that time zone, as a query with `timezone '<zone>'` is, and the others in UTC.
A time zone that is written is `UTC`, an offset as `+01:00` or a place as `Europe/London`, spelled exactly.

| Expression | Gives | Type | Zone | Stage |
| --- | --- | --- | --- | --- |
| `datetime('2024-07-01 09:30')` | `2024-07-01T08:30:00.000Z` | datetime | Europe/London | 14 |
| `datetime('2024-07-01 09:30')` | `2024-07-01T13:30:00.000Z` | datetime | America/New_York | 14 |
| `datetime('2024-07-01 09:30', 'UTC')` | `2024-07-01T09:30:00.000Z` | datetime | Europe/London | 14 |
| `datetime('2024-07-01 09:30', '+01:00')` | `2024-07-01T08:30:00.000Z` | datetime | | 14 |
| `datetime('2024-07-01 09:30', '-05:30')` | `2024-07-01T15:00:00.000Z` | datetime | | 14 |
| `datetime('2024-07-01 09:30', 'Asia/Tokyo')` | `2024-07-01T00:30:00.000Z` | datetime | Europe/London | 14 |
| `datetime('2024-07-01 09:30', 'GMT')` | `The time zone 'GMT' is written 'UTC'` | refused | | 14 |
| `datetime('2024-07-01 09:30', 'Z')` | `The time zone 'Z' is written 'UTC'` | refused | | 14 |
| `datetime('2024-07-01 09:30', 'utc')` | `The time zone 'utc' is written 'UTC'` | refused | | 14 |
| `datetime('2024-07-01 09:30', '+0100')` | `The time zone '+0100' is written '+01:00'` | refused | | 14 |
| `datetime('2024-07-01 09:30', 'GMT+1')` | `The time zone 'GMT+1' is written '+01:00'` | refused | | 14 |
| `datetime('2024-07-01 09:30', 'Etc/GMT+1')` | `is written '-01:00', as the sign of an Etc id is reversed` | refused | | 14 |
| `datetime('2024-07-01 09:30', 'europe/london')` | `is written 'Europe/London', as the name of a time zone is spelled exactly` | refused | | 14 |
| `datetime('2024-07-01 09:30', ' UTC')` | `is written 'UTC', with no space around it` | refused | | 14 |
| `datetime('2024-07-01 09:30', 'CET')` | `doesn't say which place's changes of the clock it follows` | refused | | 14 |
| `datetime('2024-07-01 09:30', 'BST')` | `doesn't say which place's changes of the clock it follows` | refused | | 14 |
| `datetime('2024-07-01 09:30', '+19:00')` | `is not an offset that there is` | refused | | 14 |
| `datetime('2024-07-01 09:30', 'Mars/Base')` | `'Mars/Base' is not a time zone that is known` | refused | | 14 |
| `datetime('2024-07-01 09:30', '')` | `A time zone can't be blank` | refused | | 14 |
| `datetime('2024-07-01 09:30', 5)` | | refused | | 14 |
| `datetime('2024-07-01 09:30', toString(null))` | | null | | 14 |
| `getHour(datetime('2024-07-01T09:30Z'))` | `10` | integer | Europe/London | 14 |
| `getHour(datetime('2024-07-01T09:30Z'), 'America/New_York')` | `5` | integer | Europe/London | 14 |
| `getHour(datetime('2024-07-01T09:30Z'), 'EST')` | `doesn't say which place's changes of the clock it follows` | refused | | 14 |
| `getHour(datetime('2024-07-01T09:30Z'), '')` | `A time zone can't be blank` | refused | | 14 |
| `getYear(date('2024-07-01'), 'UTC')` | `A date has no time zone, so 'getYear' takes none with one` | refused | | 14 |
| `formatDate(datetime('2024-07-01T09:30Z'), 'HH:mm', 'Asia/Tokyo')` | `18:30` | text | | 14 |
| `formatDate(datetime('2024-07-01T09:30Z'), 'HH:mm')` | `10:30` | text | Europe/London | 14 |
| `formatDate(datetime('2024-07-01T09:30Z'), 'HH:mm', '+0900')` | `The time zone '+0900' is written '+09:00'` | refused | | 14 |
| `parseDate('2024-07-01 09:30', 'yyyy-MM-dd HH:mm', 'Asia/Tokyo')` | `2024-07-01T00:30:00.000Z` | datetime | | 14 |
| `parseDate('2024-07-01 09:30', 'yyyy-MM-dd HH:mm', '')` | `A time zone can't be blank` | refused | | 14 |
| `floor(datetime('2024-07-01T09:30Z'), P1D)` | `2024-06-30T23:00:00.000Z` | datetime | Europe/London | 14 |
| `floor(datetime('2024-07-01T09:30Z'), P1D, 'America/New_York')` | `2024-07-01T04:00:00.000Z` | datetime | Europe/London | 14 |
| `floor(datetime('2024-07-01T09:30Z'), P1D, 'UTC')` | `2024-07-01T00:00:00.000Z` | datetime | Europe/London | 14 |
| `floor(datetime('2024-07-01T09:30Z'), P1W, date('2024-01-07'), 'Europe/Paris')` | `2024-06-29T22:00:00.000Z` | datetime | | 14 |
| `floor(datetime('2024-07-01T09:30Z'), P1D, 'GMT')` | `The time zone 'GMT' is written 'UTC'` | refused | | 14 |
| `floor(datetime('2024-07-01T09:30Z'), 1h, 'UTC')` | `'floor' reads no clock when it rounds by a duration, so a time zone could never apply` | refused | | 14 |
| `ceiling(datetime('2024-07-01T09:30Z'), 1h, datetime('2024-01-01T00:00Z'), 'UTC')` | `'ceiling' reads no clock when it rounds by a duration` | refused | | 14 |
| `floor(datetime('2024-07-01T09:30Z'), P1D, '2024-01-07')` | `An origin is a date, a datetime or a duration, as date('2024-01-07')` | refused | | 14 |
| `date(datetime('2024-06-30T23:30Z'), 'Europe/London')` | `2024-07-01` | date | | 14 |
| `date(datetime('2024-06-30T23:30Z'))` | `2024-07-01` | date | Europe/London | 14 |
| `date(datetime('2024-06-30T23:30Z'), 'GMT')` | `The time zone 'GMT' is written 'UTC'` | refused | | 14 |
| `date(date('2024-07-01'), 'UTC')` | | refused | | 14 |
| `date('2024-07-01', 'UTC')` | | refused | | 14 |
| `datetime(datetime('2024-07-01T09:30Z'), 'UTC')` | | refused | | 14 |
| `datetime('2024-07-01T09:30Z', 'UTC')` | | refused | | 14 |
| `datetime('2024-07-01T09:30+01:00', 'Europe/Paris')` | | refused | | 14 |
| `toDateTime(date('2024-07-01'), 'Asia/Tokyo')` | `2024-06-30T15:00:00.000Z` | datetime | | 14 |
| `periodBetween(date('2024-07-01'), date('2024-08-05'), 'UTC')` | `A date has no time zone, so 'periodBetween' takes none with one` | refused | | 14 |
| `periodBetween(date('2024-07-01'), datetime('2024-08-05T10:00Z'), 'UTC')` | `P1M4D` | period | | 14 |
