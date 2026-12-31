# Reading text

The table of cases of how text is read as each type, by casts and by data sources that have text, from "Reading text"
in `stroom-query-language/docs/types-and-comparisons.md`.

- **Type** is the type that the text is read as. A datetime is read in UTC unless a zone follows it.
- **Gives** is the value in Java's form of it: ISO 8601 for a date, datetime, duration and period, a period in months
  and days, and the shortest form of an IP address. `null` is text that can't be read.
- **Stage** is the stage of the record's plan from which the case holds.

## Long

| Type | Text | Gives | Stage |
| --- | --- | --- | --- |
| long | `5` | `5` | 1 |
| long | `+5` | `5` | 1 |
| long | `-5` | `-5` | 1 |
| long | `005` | `5` | 1 |
| long | `5.0` | `5` | 1 |
| long | `1e3` | `1000` | 1 |
| long | `1.5E1` | `15` | 1 |
| long | ` 5 ` | `5` | 1 |
| long | `-0` | `0` | 1 |
| long | `5.7` | `null` | 1 |
| long | `5.` | `5` | 1 |
| long | `9223372036854775807` | `9223372036854775807` | 1 |
| long | `-9223372036854775808` | `-9223372036854775808` | 1 |
| long | `9223372036854775808` | `null` | 1 |
| long | `1e19` | `null` | 1 |
| long | `1e99999` | `null` | 1 |
| long | `1e-99999` | `null` | 1 |
| long | `0x1F` | `null` | 1 |
| long | `1_000` | `null` | 1 |
| long | `1,000` | `null` | 1 |
| long | `five` | `null` | 1 |
| long | `` | `null` | 1 |
| long | `   ` | `null` | 1 |

## Double

| Type | Text | Gives | Stage |
| --- | --- | --- | --- |
| double | `5.7` | `5.7` | 1 |
| double | `.5` | `0.5` | 1 |
| double | `-.5` | `-0.5` | 1 |
| double | `1.5E-3` | `0.0015` | 1 |
| double | `5` | `5.0` | 1 |
| double | `-0.0` | `0.0` | 1 |
| double | `0.1` | `0.1` | 1 |
| double | `1e308` | `1.0E308` | 1 |
| double | `1e309` | `null` | 1 |
| double | `1e-400` | `null` | 1 |
| double | `0e-400` | `0.0` | 1 |
| double | `NaN` | `null` | 1 |
| double | `Infinity` | `null` | 1 |
| double | `-Infinity` | `null` | 1 |
| double | `0x1p3` | `null` | 1 |
| double | `1.5f` | `null` | 1 |
| double | `1.5d` | `null` | 1 |

## Decimal

| Type | Text | Gives | Stage |
| --- | --- | --- | --- |
| decimal | `0.10` | `0.1` | 1 |
| decimal | `-0.10` | `-0.1` | 1 |
| decimal | `1e3` | `1000` | 1 |
| decimal | `-0` | `0` | 1 |
| decimal | `0.000` | `0` | 1 |
| decimal | `12345678901234567890123456789012345678` | `12345678901234567890123456789012345678` | 1 |
| decimal | `123456789012345678901234567890123456789` | `null` | 1 |
| decimal | `0.12345678901234567890123456789012345678` | `0.12345678901234567890123456789012345678` | 1 |
| decimal | `0.123456789012345678901234567890123456789` | `null` | 1 |
| decimal | `1e-38` | `0.00000000000000000000000000000000000001` | 1 |
| decimal | `1e-39` | `null` | 1 |
| decimal | `1e37` | `10000000000000000000000000000000000000` | 1 |
| decimal | `1e38` | `null` | 1 |
| decimal | `NaN` | `null` | 1 |

## Boolean

| Type | Text | Gives | Stage |
| --- | --- | --- | --- |
| boolean | `true` | `true` | 1 |
| boolean | `TRUE` | `true` | 1 |
| boolean | `False` | `false` | 1 |
| boolean | `1` | `true` | 1 |
| boolean | `0` | `false` | 1 |
| boolean | ` true ` | `true` | 1 |
| boolean | `yes` | `null` | 1 |
| boolean | `2` | `null` | 1 |
| boolean | `1.0` | `null` | 1 |
| boolean | `t` | `null` | 1 |

## Date

| Type | Text | Gives | Stage |
| --- | --- | --- | --- |
| date | `2024-07-01` | `2024-07-01` | 1 |
| date | `2024-02-29` | `2024-02-29` | 1 |
| date | `0001-01-01` | `0001-01-01` | 1 |
| date | `9999-12-31` | `9999-12-31` | 1 |
| date | `2023-02-29` | `null` | 1 |
| date | `2024-02-30` | `null` | 1 |
| date | `2024-13-01` | `null` | 1 |
| date | `0000-01-01` | `null` | 1 |
| date | `2024-7-1` | `null` | 1 |
| date | `24-07-01` | `null` | 1 |
| date | `+2024-07-01` | `null` | 1 |
| date | `2024-07-01T00:00` | `null` | 1 |
| date | `20240701` | `null` | 1 |

## Datetime

| Type | Text | Gives | Stage |
| --- | --- | --- | --- |
| datetime | `2024-07-01T09:30:00Z` | `2024-07-01T09:30:00Z` | 1 |
| datetime | `2024-07-01T09:30` | `2024-07-01T09:30:00Z` | 1 |
| datetime | `2024-07-01t09:30z` | `2024-07-01T09:30:00Z` | 1 |
| datetime | `2024-07-01` | `null` | 12 |
| datetime | `2024-07-01T09:30:00.123456789+01:00` | `2024-07-01T08:30:00.123456789Z` | 1 |
| datetime | `2024-07-01T09:30:00.1234567891234Z` | `null` | 12 |
| datetime | `2024-07-01T09:30:00.9999999999Z` | `null` | 12 |
| datetime | `2024-07-01T09:30:00.5Z` | `2024-07-01T09:30:00.500Z` | 1 |
| datetime | `2024-07-01T09:30+0100` | `2024-07-01T08:30:00Z` | 1 |
| datetime | `2024-07-01T09:30-05` | `2024-07-01T14:30:00Z` | 1 |
| datetime | `2024-07-01T24:00` | `null` | 12 |
| datetime | `2024-07-01T24:00:01` | `null` | 1 |
| datetime | `2024-07-01T25:00` | `null` | 1 |
| datetime | `2024-06-30T23:59:60Z` | `2024-07-01T00:00:00Z` | 12 |
| datetime | `2024-02-30T09:30` | `null` | 1 |
| datetime | `2024-07-01 09:30` | `2024-07-01T09:30:00Z` | 12 |
| datetime | `2024-07-01T9:30` | `null` | 1 |
| datetime | `2024-07-01T09:30+19:00` | `null` | 1 |
| datetime | `0001-01-01T00:00Z` | `0001-01-01T00:00:00Z` | 1 |
| datetime | `0001-01-01T00:00+01:00` | `null` | 1 |
| datetime | `9999-12-31T23:59:59.999999999Z` | `9999-12-31T23:59:59.999999999Z` | 1 |
| datetime | `9999-12-31T23:59:59-01:00` | `null` | 1 |
| datetime | `1719826200000` | `null` | 1 |
| datetime | `2024-07-01  09:30` | `null` | 12 |
| datetime | `2024-07-01T09:30:00.123456789Z` | `2024-07-01T09:30:00.123456789Z` | 12 |
| datetime | `2024-07-01T09:30[Europe/London]` | `2024-07-01T08:30:00Z` | 12 |
| datetime | `2024-07-01T09:30+01:00[Europe/London]` | `2024-07-01T08:30:00Z` | 12 |
| datetime | `2024-07-01T09:30Z[Europe/London]` | `null` | 12 |
| datetime | `2024-07-01T09:30Z[UTC]` | `2024-07-01T09:30:00Z` | 12 |
| datetime | `2024-07-01T09:30[Mars/Base]` | `null` | 12 |
| datetime | `2024-07-01T09:30+01:00:30` | `2024-07-01T08:29:30Z` | 12 |
| datetime Europe/London | `2024-07-01T09:30` | `2024-07-01T08:30:00Z` | 1 |
| datetime Europe/London | `2024-07-01T09:30Z` | `2024-07-01T09:30:00Z` | 1 |
| datetime Europe/London | `2024-01-01` | `null` | 12 |
| datetime Europe/London | `2024-03-31T01:30` | `2024-03-31T01:30:00Z` | 1 |
| datetime Europe/London | `2024-10-27T01:30` | `2024-10-27T00:30:00Z` | 1 |

## Duration

| Type | Text | Gives | Stage |
| --- | --- | --- | --- |
| duration | `90m` | `PT1H30M` | 1 |
| duration | `1h30m` | `PT1H30M` | 1 |
| duration | `1.5h` | `null` | 12 |
| duration | `250us` | `PT0.00025S` | 1 |
| duration | `1ns` | `PT0.000000001S` | 1 |
| duration | `0.5ns` | `null` | 12 |
| duration | `1d` | `PT24H` | 1 |
| duration | `1w` | `PT168H` | 1 |
| duration | `1.5d` | `null` | 12 |
| duration | `0.5w` | `null` | 12 |
| duration | `1d 2h` | `null` | 12 |
| duration | `-1d2h` | `PT-26H` | 1 |
| duration | `- 1h` | `null` | 12 |
| duration | `+1h` | `PT1H` | 1 |
| duration | `PT1H30M` | `PT1H30M` | 1 |
| duration | `-PT1H` | `PT-1H` | 1 |
| duration | `P1D` | `null` | 12 |
| duration | `1.02:30:00` | `null` | 12 |
| duration | `-00:00:01.5` | `null` | 12 |
| duration | `02:30` | `null` | 12 |
| duration | `00:00:00.1234567891` | `null` | 12 |
| duration | `26:30:00` | `null` | 1 |
| duration | `00:60:00` | `null` | 1 |
| duration | `1M` | `null` | 1 |
| duration | `1y` | `null` | 1 |
| duration | `1mon` | `null` | 1 |
| duration | `P1M` | `null` | 1 |
| duration | `1H` | `null` | 1 |
| duration | `5` | `null` | 1 |
| duration | `1h-` | `null` | 1 |
| duration | `4000000d` | `PT96000000H` | 13 |
| duration | `9223372036854775807s999ms999us999ns` | `PT2562047788015215H30M7.999999999S` | 13 |
| duration | `-9223372036854775807s` | `PT-2562047788015215H-30M-7S` | 13 |
| duration | `9223372036854775808s` | `null` | 13 |
| duration | `106751991167301d` | `null` | 13 |
| duration | `99999999999999999999.00:00:00` | `null` | 1 |
| duration | `PT0,5S` | `null` | 12 |
| duration | `PT0.5S` | `PT0.5S` | 12 |
| duration | `PT1.5S` | `PT1.5S` | 12 |
| duration | `PT24H` | `PT24H` | 12 |
| duration | `pt1h` | `null` | 12 |
| duration | `P1DT2H` | `null` | 12 |
| duration | `30m1h` | `null` | 12 |
| duration | `1h1h` | `null` | 12 |
| duration | `007s` | `PT7S` | 12 |
| duration | `0s` | `PT0S` | 12 |

## Period

| Type | Text | Gives | Stage |
| --- | --- | --- | --- |
| period | `1d` | `null` | 12 |
| period | `3M` | `null` | 12 |
| period | `3mon` | `null` | 12 |
| period | `1y2M3d` | `null` | 12 |
| period | `1w2d` | `null` | 12 |
| period | `-1y` | `null` | 12 |
| period | `1y 2M` | `null` | 12 |
| period | `P1Y2M3D` | `P14M3D` | 1 |
| period | `P2W` | `P14D` | 1 |
| period | `-P1M` | `P-1M` | 1 |
| period | `P1M-3D` | `P1M-3D` | 1 |
| period | `-P1M-3D` | `null` | 12 |
| period | `P0D` | `P0D` | 12 |
| period | `P1W2D` | `P9D` | 12 |
| period | `p1d` | `null` | 12 |
| period | `P1D1M` | `null` | 12 |
| period | `P1DT2H` | `null` | 12 |
| period | `PT1H` | `null` | 12 |
| period | `1.5d` | `null` | 1 |
| period | `1h` | `null` | 1 |
| period | `1d2h` | `null` | 1 |
| period | `PT1H` | `null` | 1 |
| period | `5` | `null` | 1 |
| period | `99999999999d` | `null` | 1 |

## IP address

| Type | Text | Gives | Stage |
| --- | --- | --- | --- |
| ip | `10.0.0.1` | `10.0.0.1` | 1 |
| ip | ` 10.0.0.1 ` | `10.0.0.1` | 1 |
| ip | `::1` | `::1` | 1 |
| ip | `2001:DB8:0:0:0:0:0:1` | `2001:db8::1` | 1 |
| ip | `2001:db8::1` | `2001:db8::1` | 1 |
| ip | `::ffff:10.0.0.1` | `10.0.0.1` | 1 |
| ip | `256.0.0.1` | `null` | 1 |
| ip | `10.0.0` | `null` | 1 |
| ip | `localhost` | `null` | 1 |
| ip | `example.com` | `null` | 1 |
| ip | `10.0.0.1/24` | `null` | 1 |
| ip | `fe80::1%eth0` | `null` | 1 |
| ip | `fe80::1%nosuch0` | `null` | 1 |
