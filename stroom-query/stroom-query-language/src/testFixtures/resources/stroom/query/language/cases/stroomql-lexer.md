# StroomQL tokens

The table of cases of how StroomQL's lexer splits text into tokens, from "Writing values" in
`stroom-query-language/docs/types-and-comparisons.md`. **Tokens** are the types of the tokens in order, without spaces.
The lexer only finds where each token ends. Its reader checks the text of a token, and the parser refuses tokens with
nothing between them that a letter or a digit begins, so `07`, `5L` and `1d2h` are two tokens here and refused there.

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
| `2024-07-01` | `DATE` | 0 |
| `2024-07-01T09:30` | `DATETIME` | 0 |
| `2024-07-01T09:30Z` | `DATETIME` | 0 |
| `2024-07-01T09:30:00.123456789+01:00` | `DATETIME` | 0 |
| `2024-07-01T09:30:00+0100` | `DATETIME` | 0 |
| `2024-07-01T09:30:00-05` | `DATETIME` | 0 |
| `2024-7-1` | `BAD_DATE` | 0 |
| `2024-10` | `BAD_DATE` | 0 |
| `2024 - 7` | `LONG MINUS LONG` | 0 |
| `2024-07-01T09:30-10h` | `DATETIME NAME` | 0 |
| `2024-07-01 - 1d` | `DATE MINUS PERIOD` | 0 |
| `90m` | `DURATION` | 0 |
| `1h30m` | `DURATION` | 0 |
| `1.5h` | `DURATION` | 0 |
| `250us` | `DURATION` | 0 |
| `1ms` | `DURATION` | 0 |
| `1ns` | `DURATION` | 0 |
| `1_000ms` | `DURATION` | 0 |
| `007s` | `LONG LONG DURATION` | 0 |
| `0.5h` | `DURATION` | 0 |
| `1d` | `PERIOD` | 0 |
| `3M` | `PERIOD` | 0 |
| `3mon` | `PERIOD` | 0 |
| `1y2M` | `PERIOD` | 0 |
| `1w2d` | `PERIOD` | 0 |
| `1d2h` | `PERIOD DURATION` | 0 |
| `1.5d` | `DOUBLE NAME` | 0 |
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
