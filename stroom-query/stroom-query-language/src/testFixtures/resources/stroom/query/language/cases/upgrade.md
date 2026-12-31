# Upgrade

The table of cases of what saved text becomes when Stroom is upgraded, from
`stroom-query-language/docs/types-and-comparisons.md`.

- **Saved** is the text as it was saved, in the language that Stroom had before these rules.
- **Becomes** is the text that the upgrade writes in its place. It is the saved text where nothing is rewritten, and
  empty where the saved text has no new form.
- **Outcome** is `silent` for a rewrite that is exact and is not listed, `warning` for one that is made and is listed
  as a warning, and `error` for text that is listed as an error and left as it is.
- **In** is where the text is saved, for an outcome that goes by it: `rule` for an analytic rule or a report, which
  ran in UTC, `elsewhere` for anything else, and `any` for both.
- **Stage** is the stage of the record's plan from which the case holds.

A case of a later stage than the one that is built isn't run, unless the system property `testAllCases` is
`true`.

## Window clauses that become periods

A size in `d`, `w`, `M` or `y` followed the local calendar, and becomes a period. A size in days was counted from
1 January 1970, and the new count is from Monday 5 January 1970, so it takes an offset that keeps its starts.

| Saved | Becomes | Outcome | In | Stage |
| --- | --- | --- | --- | --- |
| `window Time by 1d` | `window Time by P1D` | silent | any | 22 |
| `window Time by 2d` | `window Time by P2D` | silent | any | 22 |
| `window Time by 3d` | `window Time by P3D offset P2D` | silent | any | 22 |
| `window Time by 7d` | `window Time by P7D offset P3D` | silent | any | 22 |
| `window Time by 7d advance 1d` | `window Time by P7D advance P1D` | silent | any | 22 |
| `window Time by 6d advance 3d` | `window Time by P6D advance P3D offset P2D` | silent | any | 22 |
| `window Time by 1w` | `window Time by P1W` | silent | any | 22 |
| `window Time by 7d offset 1d` | `window Time by P7D offset P4D` | silent | any | 22 |
| `window Time by 7d advance 1d offset 1h` | `window Time by P7D advance P1D offset 1h` | silent | any | 22 |
| `window Time by 2d offset 6h` | `window Time by P2D offset 6h` | silent | any | 22 |
| `window Time by 1d offset -6h` | `window Time by P1D offset 18h` | silent | any | 22 |
| `window Time by 1M offset 6h` | `window Time by P1M offset 6h` | silent | any | 22 |
| `window Time by 1M offset 14d` | `window Time by P1M offset P14D` | silent | any | 22 |
| `window Time by 1M offset 30d` | `window Time by P1M offset P30D` | warning | any | 22 |
| `window Time by 1M offset -1d` | | error | any | 22 |
| `window Time by 1M offset 36h` | | error | any | 22 |

## Window clauses whose size is a duration

A size in `ms` to `h` stays a duration, and a size in `d` or `w` is written as one where its advance or its offset
can't be written beside a period. The old count was from the start of 1 January 1970, and the new count is from Monday
5 January 1970, so the window takes an added offset that keeps the old starts.

| Saved | Becomes | Outcome | In | Stage |
| --- | --- | --- | --- | --- |
| `window Time by 5m` | `window Time by 5m` | silent | any | 22 |
| `window Time by 1h` | `window Time by 1h` | silent | rule | 22 |
| `window Time by 1h` | `window Time by 1h` | warning | elsewhere | 22 |
| `window Time by 7h` | `window Time by 7h offset 2h` | silent | rule | 22 |
| `window Time by 7h offset 1h` | `window Time by 7h offset 3h` | silent | rule | 22 |
| `window Time by 7d offset 1h` | `window Time by 168h offset 73h` | silent | rule | 22 |
| `window Time by 7d offset 1h` | `window Time by 168h offset 73h` | warning | elsewhere | 22 |
| `window Time by 1w offset 30h` | `window Time by 168h offset 30h` | silent | rule | 22 |
| `window Time by 2d offset 30h` | `window Time by 48h offset 30h` | silent | rule | 22 |
| `window Time by 1d advance 1h` | `window Time by 24h advance 1h` | silent | rule | 22 |
| `window Time by 1w advance 1h` | `window Time by 168h advance 1h` | silent | rule | 22 |
| `window Time by 7d advance 7h` | `window Time by 168h advance 7h offset 2h` | silent | rule | 22 |
| `window Time by 7d advance 7h offset 1h` | `window Time by 168h advance 7h offset 3h` | silent | rule | 22 |
