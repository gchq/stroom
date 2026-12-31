# StroomQL tokens

The table of cases of how StroomQL's lexer splits text into tokens, from "Writing values" in
`stroom-query-language/docs/types-and-comparisons.md`. **Tokens** are the types of the tokens in order, without spaces.
The lexer only finds where each token ends. Its reader checks the text of a token, and the parser refuses tokens with
nothing between them that a letter or a digit begins, so `07` and `5L` are two tokens here and refused there. A word with the shape of a date, a datetime, a duration or
ISO 8601 that is not a literal is one token here, which its reader refuses with what to write.

## Values

| Typed | Tokens | Stage |
| --- | --- | --- |
| `5` | `LONG` | 0 |
| `0x1F` | `LONG` | 0 |
| `1_000` | `LONG` | 0 |
| `5.5` | `DOUBLE` | 0 |
| `.5` | `DOUBLE` | 0 |
| `1e3` | `DOUBLE` | 0 |
| `1.5E-3` | `DOUBLE` | 0 |
| `1_000.000_1` | `DOUBLE` | 0 |
| `true` | `TRUE` | 0 |
| `FALSE` | `FALSE` | 0 |
| `Null` | `NULL` | 0 |
| `'it\'s'` | `TEXT` | 0 |
| `"a 'b'"` | `TEXT` | 0 |
| `'tab\there\u0041'` | `TEXT` | 0 |
| `"""C:\Users"""` | `TRIPLE_TEXT` | 0 |
| `"""a "quoted" word"""` | `TRIPLE_TEXT` | 0 |
| `"""say "hi""""` | `TRIPLE_TEXT` | 0 |
| `"""a""" + """b"""` | `TRIPLE_TEXT PLUS TRIPLE_TEXT` | 0 |
| `'C:\Users'` | `BAD_TEXT` | 0 |
| `2024-07-01` | `BARE_DATE` | 12 |
| `2024-07-01T09:30` | `BARE_DATETIME` | 12 |
| `2024-07-01T09:30Z` | `BARE_DATETIME` | 12 |
| `2024-07-01T09:30:00.123456789+01:00` | `BARE_DATETIME` | 12 |
| `2024-07-01T09:30:00+0100` | `BARE_DATETIME` | 12 |
| `2024-07-01T09:30:00-05` | `BARE_DATETIME` | 12 |
| `2024-07-01t09:30z` | `BARE_DATETIME` | 12 |
| `2024-7-1` | `BARE_DATE` | 12 |
| `2024-10` | `LONG MINUS LONG` | 12 |
| `2024 - 7` | `LONG MINUS LONG` | 0 |
| `2024-07-01T09:30-10h` | `BARE_DATETIME NAME` | 12 |
| `2024-07-01 - 1d` | `BARE_DATE MINUS DURATION` | 12 |
| `date('2024-07-01') - P1D` | `NAME LEFT_PAREN TEXT RIGHT_PAREN MINUS PERIOD` | 12 |
| `90m` | `DURATION` | 0 |
| `1h30m` | `DURATION` | 0 |
| `1.5h` | `BAD_DURATION` | 12 |
| `250us` | `DURATION` | 0 |
| `1ms` | `DURATION` | 0 |
| `1ns` | `DURATION` | 0 |
| `1_000ms` | `DURATION` | 0 |
| `007s` | `BAD_DURATION` | 12 |
| `0.5h` | `BAD_DURATION` | 12 |
| `1d` | `DURATION` | 12 |
| `1w` | `DURATION` | 12 |
| `3M` | `BAD_DURATION` | 12 |
| `1y` | `BAD_DURATION` | 12 |
| `1H` | `BAD_DURATION` | 12 |
| `1MS` | `BAD_DURATION` | 12 |
| `3mon` | `BAD_DURATION` | 12 |
| `1y2M` | `BAD_DURATION` | 12 |
| `1w2d` | `DURATION` | 12 |
| `1d2h` | `DURATION` | 12 |
| `30m1h` | `DURATION` | 12 |
| `P1D` | `PERIOD` | 12 |
| `P3M` | `PERIOD` | 12 |
| `P1Y2M3D` | `PERIOD` | 12 |
| `P2W` | `PERIOD` | 12 |
| `P1_000D` | `PERIOD` | 12 |
| `P1D1M` | `PERIOD` | 12 |
| `P01D` | `BAD_PERIOD` | 12 |
| `PT1H` | `BAD_PERIOD` | 12 |
| `P1DT2H` | `BAD_PERIOD` | 12 |
| `p1d` | `BAD_PERIOD` | 12 |
| `pt1h` | `BAD_PERIOD` | 12 |
| `P1.5D` | `BAD_PERIOD` | 12 |
| `p99,5m` | `NAME COMMA DURATION` | 12 |
| `P1,5D` | `NAME COMMA BAD_DURATION` | 12 |
| `P2,1w` | `NAME COMMA DURATION` | 12 |
| `PT0,5S` | `NAME COMMA BAD_DURATION` | 12 |
| `P1M-3D` | `PERIOD MINUS BAD_DURATION` | 12 |
| `P1M - P3D` | `PERIOD MINUS PERIOD` | 12 |
| `-P1M` | `MINUS PERIOD` | 12 |
| `P` | `NAME` | 12 |
| `P1` | `NAME` | 12 |
| `P1Dx` | `NAME` | 12 |
| `${p1d}` | `BRACED_NAME` | 12 |
| `1.5d` | `BAD_DURATION` | 12 |
| `07` | `LONG LONG` | 0 |
| `5L` | `LONG NAME` | 0 |
| `5.` | `LONG DOT` | 0 |

## Names and operators

| Typed | Tokens | Stage |
| --- | --- | --- |
| `Name` | `NAME` | 0 |
| `_name2` | `NAME` | 0 |
| `Größe` | `NAME` | 0 |
| `Prénom > 5` | `NAME GREATER LONG` | 0 |
| `${My field}` | `BRACED_NAME` | 0 |
| `${true}` | `BRACED_NAME` | 0 |
| `logon.UserId` | `NAME DOT NAME` | 0 |
| `trueish` | `NAME` | 0 |
| `toLong('5')` | `NAME LEFT_PAREN TEXT RIGHT_PAREN` | 0 |
| `['a', 'b']` | `LEFT_BRACKET TEXT COMMA TEXT RIGHT_BRACKET` | 0 |
| `-2 ^ 2` | `MINUS LONG POWER LONG` | 0 |
| `a+b-c*d/e%f` | `NAME PLUS NAME MINUS NAME TIMES NAME DIVIDE NAME MODULUS NAME` | 0 |
| `a = b != c` | `NAME EQUALS NAME NOT_EQUALS NAME` | 0 |
| `a < b <= c > d >= e` | `NAME LESS NAME LESS_EQUAL NAME GREATER NAME GREATER_EQUAL NAME` | 0 |
| `#` | `UNKNOWN` | 0 |
| `'unended` | `UNKNOWN NAME` | 0 |

## Keywords, text operators and comments

| Typed | Tokens | Stage |
| --- | --- | --- |
| `a and b OR not c` | `NAME AND NAME OR NOT NAME` | 3 |
| `x between 1 and 5` | `NAME BETWEEN LONG AND LONG` | 3 |
| `x is not null` | `NAME IS NOT NULL` | 3 |
| `x is distinct from y` | `NAME IS DISTINCT FROM NAME` | 3 |
| `x like 'a%'` | `NAME LIKE TEXT` | 3 |
| `x like~ 'a%'` | `NAME LIKE_TILDE TEXT` | 3 |
| `x like ~'a%'` | `NAME LIKE UNKNOWN TEXT` | 3 |
| `x in (1, 2)` | `NAME IN LEFT_PAREN LONG COMMA LONG RIGHT_PAREN` | 3 |
| `x in~ ('a')` | `NAME IN_TILDE LEFT_PAREN TEXT RIGHT_PAREN` | 3 |
| `x !in~ ('a')` | `NAME BANG_IN_TILDE LEFT_PAREN TEXT RIGHT_PAREN` | 3 |
| `x matches regex 'a'` | `NAME MATCHES REGEX TEXT` | 3 |
| `x matches regex~ 'a'` | `NAME MATCHES REGEX_TILDE TEXT` | 3 |
| `x contains 'a'` | `NAME CONTAINS TEXT` | 3 |
| `x Contains_CS 'a'` | `NAME CONTAINS_CS TEXT` | 3 |
| `x !contains_cs 'a'` | `NAME BANG_CONTAINS_CS TEXT` | 3 |
| `x starts with 'a'` | `NAME STARTS WITH TEXT` | 3 |
| `x ends with_cs 'a'` | `NAME ENDS WITH_CS TEXT` | 3 |
| `x startswith 'a'` | `NAME STARTSWITH TEXT` | 3 |
| `x !endswith 'a'` | `NAME BANG_ENDSWITH TEXT` | 3 |
| `x has 'a'` | `NAME HAS TEXT` | 3 |
| `x == y` | `NAME DOUBLE_EQUALS NAME` | 3 |
| `x =~ y` | `NAME EQUALS_TILDE NAME` | 3 |
| `x !~ y` | `NAME NOT_TILDE NAME` | 3 |
| `${and}` | `BRACED_NAME` | 3 |
| `andy` | `NAME` | 3 |
| `contains(a, b)` | `CONTAINS LEFT_PAREN NAME COMMA NAME RIGHT_PAREN` | 3 |
| `1 // the rest` | `LONG` | 3 |
| `1 /* a */ + 2` | `LONG PLUS LONG` | 3 |
| `a / b` | `NAME DIVIDE NAME` | 3 |
