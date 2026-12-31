# Patterns

The table of cases of what a pattern writes, and whether it reads what it wrote, from
`stroom-query-language/docs/types-and-comparisons.md`. Each is worked out with no rows, on 2024-07-01 at 12:00.

- **Type** is the type of the value: `date`, `datetime`, `duration` or `period`, which is written by `formatDate()`,
  `formatDatetime()`, `formatDuration()` or `formatPeriod()`.
- **Value** is an expression that gives the value.
- **Pattern** is the pattern, or the name of a style, without its quotes.
- **Zone** is the context zone, which a datetime is written and read in, or empty for UTC.
- **Text** is what the pattern writes of the value.
- **Reads back** is `yes` if `parseDate()` or `parseDatetime()`, with the same pattern, reads the text as the value,
  and `no` if the text is not read back, as nothing reads a duration or a period with a pattern.
- **Stage** is the stage of the record's plan from which the case holds.

A case of a later stage than the one that is built isn't run, unless the system property `testAllCases` is
`true`.

## Durations

| Type | Value | Pattern | Zone | Text | Reads back | Stage |
| --- | --- | --- | --- | --- | --- | --- |
| duration | `25h30m15s` | `{h} hours, {m} minutes` | | `25 hours, 30 minutes` | no | 16 |
| duration | `1h1m` | `{h:long}, {m:long}` | | `1 hour, 1 minute` | no | 16 |
| duration | `25h30m15s` | `{d}d {h:2}:{m:2}:{s:2}` | | `1d 01:30:15` | no | 16 |
| duration | `-1h30m` | `{h}h {m}m` | | `-1h 30m` | no | 16 |
| duration | `25h30m15s` | `clock` | | `25:30:15` | no | 16 |
| duration | `1h59m` | `largest` | | `1 hour` | no | 16 |

## Periods

| Type | Value | Pattern | Zone | Text | Reads back | Stage |
| --- | --- | --- | --- | --- | --- | --- |
| period | `P1Y2M3D` | `{years} years, {months} months, {days} days` | | `1 years, 2 months, 3 days` | no | 16 |
| period | `P1Y2M` | `{months} months` | | `14 months` | no | 16 |
| period | `P17D` | `{weeks}w {days}d` | | `2w 3d` | no | 16 |
| period | `P1Y2M` | `long` | | `1 year, 2 months` | no | 16 |

## Dates and datetimes

| Type | Value | Pattern | Zone | Text | Reads back | Stage |
| --- | --- | --- | --- | --- | --- | --- |
| date | `date('2024-07-01')` | `{dayOfWeek:name} {day:1} {month:name} {year}` | | `Monday 1 July 2024` | yes | 16 |
| date | `date('2024-03-01')` | `{year}{month}{day}` | | `20240301` | yes | 16 |
| datetime | `datetime('2024-07-01T09:00:00Z')` | `{day} {month:short} {year} {hour}:{minute} {offset}` | Europe/London | `01 Jul 2024 10:00 +01:00` | yes | 16 |
| datetime | `datetime('2024-07-01T13:05:00Z')` | `{hour12:1}:{minute} {ampm}` | Europe/London | `2:05 PM` | no | 16 |
| datetime | `datetime('2024-03-01T10:00:00.250Z')` | `{year}-{month}-{day} {hour}:{minute}:{second},{millisecond}` | | `2024-03-01 10:00:00,250` | yes | 16 |
| datetime | `datetime('2024-03-01T10:00:00Z')` | `{day}/{month:short}/{year}:{hour}:{minute}:{second} {offset:basicNumeric}` | | `01/Mar/2024:10:00:00 +0000` | yes | 16 |
