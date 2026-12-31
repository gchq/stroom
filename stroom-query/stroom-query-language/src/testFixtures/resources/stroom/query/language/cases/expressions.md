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
| `9223372036854775807 + 1` | | error | 3 |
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
| `floor(datetime('2024-07-01T09:30Z'), P1D, '2024-01-07')` | `An origin is a date or a datetime. Cast it, as in toDateTime(x)` | refused | | 14 |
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
