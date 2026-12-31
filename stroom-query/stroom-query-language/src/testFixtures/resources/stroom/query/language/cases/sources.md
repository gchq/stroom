# Data sources

The table of cases of which rows a `where` finds, from `stroom-query-language/docs/types-and-comparisons.md`. Each
data source is given the rows below, and the condition of each case as StroomQL writes it, in UTC.

A source that works out a condition exactly finds just the rows of the case. One that can only narrow it, as an index
with an analyser does, finds at least them, and Stroom checks the rest, so that with Stroom's check every source finds
just them.

- **Rows** are the numbers of the rows that are found, or `none`.
- **Stage** is the stage of the record's plan from which the case holds.

A case of a later stage than the one that is built isn't run, unless the system property `testAllCases` is
`true`.

## Rows

Each value is a constant of StroomQL, read as StroomQL reads it, or `null` for none. `Name` is text, `Count` a long,
`Size` a double and `Time` a datetime.

| Row | Name | Count | Size | Time | Stage |
| --- | --- | --- | --- | --- | --- |
| 1 | `'apple'` | `5` | `1.5` | `datetime('2024-07-01T00:00:00Z')` | 0 |
| 2 | `'Apple'` | `-3` | `-0.5` | `datetime('2024-07-01T12:00:00Z')` | 0 |
| 3 | `'apple pie'` | `0` | `0.0` | `datetime('2024-06-30T00:00:00Z')` | 0 |
| 4 | `'apple*'` | `10` | `2.5` | `datetime('2024-07-02T00:00:00Z')` | 0 |
| 5 | `'crème'` | `7` | `null` | `null` | 0 |
| 6 | `'creme'` | `null` | `3.0` | `datetime('2024-07-03T00:00:00Z')` | 0 |
| 7 | `''` | `1` | `null` | `null` | 0 |
| 8 | `null` | `null` | `null` | `null` | 0 |
| 9 | `'Pie, apple'` | `2` | `0.5` | `datetime('2024-06-29T00:00:00Z')` | 0 |

## Text

| Where | Rows | Stage |
| --- | --- | --- |
| `Name = 'apple'` | 1 | 4 |
| `Name = 'Apple'` | 2 | 4 |
| `Name = 'apple*'` | 4 | 4 |
| `Name = 'apple pie'` | 3 | 4 |
| `Name = 'crème'` | 5 | 4 |
| `Name = ''` | 7 | 4 |
| `Name != 'apple'` | 2, 3, 4, 5, 6, 7, 9 | 4 |
| `Name is null` | 8 | 4 |
| `Name is not null` | 1, 2, 3, 4, 5, 6, 7, 9 | 4 |
| `Name =~ 'APPLE'` | 1, 2 | 4 |
| `Name !~ 'apple'` | 3, 4, 5, 6, 7, 9 | 4 |
| `Name in ('apple', 'creme')` | 1, 6 | 4 |
| `Name in~ ('APPLE')` | 1, 2 | 4 |
| `Name contains 'PIE'` | 3, 9 | 4 |
| `Name contains_cs 'Pie'` | 9 | 4 |
| `Name starts with 'APP'` | 1, 2, 3, 4 | 4 |
| `Name ends with 'ME'` | 5, 6 | 4 |
| `Name like 'app%'` | 1, 3, 4 | 4 |
| `Name like '%e'` | 1, 2, 3, 5, 6, 9 | 4 |
| `Name matches regex '^a'` | 1, 3, 4 | 4 |
| `Name < 'B'` | 2, 7 | 4 |
| `not (Name = 'apple')` | 2, 3, 4, 5, 6, 7, 9 | 4 |
| `not (Name != 'apple')` | 1 | 4 |
| `Name has 'apple'` | 1, 2, 3, 4, 9 | 5 |
| `Name has 'PIE apple'` | 3, 9 | 5 |
| `Name has '"apple pie"'` | 3 | 5 |
| `Name has_cs 'Apple'` | 2 | 5 |
| `Name has 'crème'` | 5 | 5 |
| `Name !has 'apple'` | 5, 6, 7 | 5 |

## Numbers

| Where | Rows | Stage |
| --- | --- | --- |
| `Count = 5` | 1 | 4 |
| `Count != 5` | 2, 3, 4, 5, 7, 9 | 4 |
| `Count < 0` | 2 | 4 |
| `Count <= 0` | 2, 3 | 4 |
| `Count > 5` | 4, 5 | 4 |
| `Count between 0 and 5` | 1, 3, 7, 9 | 4 |
| `Count in (5, 10)` | 1, 4 | 4 |
| `Count is null` | 6, 8 | 4 |
| `not (Count > 5)` | 1, 2, 3, 7, 9 | 4 |
| `Size < 0` | 2 | 4 |
| `Size = 0` | 3 | 4 |
| `Size >= 1.5` | 1, 4, 6 | 4 |

## Datetimes

| Where | Rows | Stage |
| --- | --- | --- |
| `Time = datetime('2024-07-01T00:00:00Z')` | 1 | 4 |
| `Time > datetime('2024-07-01T00:00:00Z')` | 2, 4, 6 | 4 |
| `Time < datetime('2024-07-01T00:00:00Z')` | 3, 9 | 4 |
| `Time between datetime('2024-06-30T00:00:00Z') and datetime('2024-07-01T12:00:00Z')` | 1, 2, 3 | 4 |
| `Time is null` | 5, 7, 8 | 4 |

## Logic

| Where | Rows | Stage |
| --- | --- | --- |
| `Count = 5 or Name = 'Apple'` | 1, 2 | 4 |
| `Name starts with 'apple' and Count > 0` | 1, 4 | 4 |
| `not (Count = 5 or Count = 10)` | 2, 3, 5, 7, 9 | 4 |
