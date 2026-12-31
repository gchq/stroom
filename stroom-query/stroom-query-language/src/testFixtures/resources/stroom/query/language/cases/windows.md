# Windows

The table of cases of the windows of a `window` clause, from `stroom-query-language/docs/types-and-comparisons.md`.
Each is a window clause, without its time field, and a time, in the time zone of its row.

- **Window** is the clause from `by` on: its size, and its advance and offset if it has them.
- **Zone** is the context zone, or empty for UTC.
- **Time** is a time of a row.
- **Windows** is the number of windows that the time is in, each of which starts at or before the time and ends
  after it. It is empty for a clause that is refused.
- **Start** and **End** are the start and the end of the latest window that the time is in. For a clause that is
  refused, **Start** is `refused` and **End** is a part of the message, or empty for any message.
- **Stage** is the stage of the record's plan from which the case holds.

A case of a later stage than the one that is built isn't run, unless the system property `testAllCases` is
`true`.

## Sizes

A duration is counted on the timeline, from Monday 1970-01-05T00:00Z, and a period on the local calendar.

| Window | Zone | Time | Windows | Start | End | Stage |
| --- | --- | --- | --- | --- | --- | --- |
| `by 1h` | | `2024-03-10T10:25:00Z` | 1 | `2024-03-10T10:00:00Z` | `2024-03-10T11:00:00Z` | 18 |
| `by 1d` | Europe/London | `2024-07-01T23:30:00Z` | 1 | `2024-07-01T00:00:00Z` | `2024-07-02T00:00:00Z` | 18 |
| `by P1D` | Europe/London | `2024-07-01T23:30:00Z` | 1 | `2024-07-01T23:00:00Z` | `2024-07-02T23:00:00Z` | 18 |
| `by P1D` | Europe/London | `2024-03-31T12:00:00Z` | 1 | `2024-03-31T00:00:00Z` | `2024-03-31T23:00:00Z` | 18 |
| `by 1w` | Europe/London | `2024-07-03T10:00:00Z` | 1 | `2024-07-01T00:00:00Z` | `2024-07-08T00:00:00Z` | 18 |
| `by P1W` | Europe/London | `2024-07-03T10:00:00Z` | 1 | `2024-06-30T23:00:00Z` | `2024-07-07T23:00:00Z` | 18 |
| `by P7D` | | `2024-07-03T10:00:00Z` | 1 | `2024-07-01T00:00:00Z` | `2024-07-08T00:00:00Z` | 18 |
| `by P1M` | | `2024-02-28T23:59:59Z` | 1 | `2024-02-01T00:00:00Z` | `2024-03-01T00:00:00Z` | 18 |
| `by P1M1D` | | `2024-02-28T23:59:59Z` | | refused | | 18 |

## Offsets

| Window | Zone | Time | Windows | Start | End | Stage |
| --- | --- | --- | --- | --- | --- | --- |
| `by 1h offset 15m` | | `2024-03-10T10:10:00Z` | 1 | `2024-03-10T09:15:00Z` | `2024-03-10T10:15:00Z` | 18 |
| `by P1D offset 6h` | Europe/London | `2024-07-01T12:00:00Z` | 1 | `2024-07-01T05:00:00Z` | `2024-07-02T05:00:00Z` | 18 |
| `by P7D offset P3D` | | `2024-07-03T10:00:00Z` | 1 | `2024-06-27T00:00:00Z` | `2024-07-04T00:00:00Z` | 18 |
| `by P1M offset P14D` | | `2024-03-20T00:00:00Z` | 1 | `2024-03-15T00:00:00Z` | `2024-04-15T00:00:00Z` | 18 |
| `by P1Y offset P3M` | | `2024-03-31T23:59:59Z` | 1 | `2023-04-01T00:00:00Z` | `2024-04-01T00:00:00Z` | 18 |
| `by P1D offset -6h` | | `2024-07-01T12:00:00Z` | | refused | `18h` | 18 |
| `by 1h offset 1h` | | `2024-07-01T12:00:00Z` | | refused | | 18 |

## Advances

With an advance, a window ends at the start of the window that is the size divided by the advance later.

| Window | Zone | Time | Windows | Start | End | Stage |
| --- | --- | --- | --- | --- | --- | --- |
| `by 1h advance 15m` | | `2024-03-10T10:25:00Z` | 4 | `2024-03-10T10:15:00Z` | `2024-03-10T11:15:00Z` | 18 |
| `by P1M advance P1M offset P30D` | | `2024-03-15T00:00:00Z` | 1 | `2024-02-29T00:00:00Z` | `2024-03-31T00:00:00Z` | 18 |
| `by P1D advance 1h` | | `2024-03-10T10:25:00Z` | | refused | `24h` | 18 |
