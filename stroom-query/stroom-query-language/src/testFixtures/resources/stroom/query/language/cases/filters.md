# Quick filters and column filters

The table of cases of how quick filters and column filters are read, from "Quick filters" and "Column filters" in
`stroom-query-language/docs/types-and-comparisons.md`. The list has the fields `name`, which a term with no name looks
in, `type`, `status`, which can only be equal or not, and `created`, a date. **Reads** is the expression that is
read: `and(…)`, `or(…)` and `not(…)`, and a term as its field, its condition and its value. A filter that is refused
**Says** what is wrong, **At** the text that is wrong.

## Terms

| Typed | Reads | Says | At | Stage |
| --- | --- | --- | --- | --- |
| `abc` | `name contains abc` | | | 6 |
| `ABC` | `name contains ABC` | | | 6 |
| `a b` | `and(name contains a, name contains b)` | | | 6 |
| `  a   b  ` | `and(name contains a, name contains b)` | | | 6 |
| `"failed login"` | `name contains failed login` | | | 6 |
| `'failed login'` | `name contains failed login` | | | 6 |
| `"5"` | `name contains 5` | | | 6 |
| `O'Brien` | `name contains O'Brien` | | | 6 |
| `O'Brien's` | `name contains O'Brien's` | | | 6 |
| `say"hi"` | `name contains say"hi"` | | | 6 |
| `"it\"s"` | `name contains it"s` | | | 6 |
| `!` | `name contains !` | | | 6 |
| `android` | `name contains android` | | | 6 |
| `"and"` | `name contains and` | | | 6 |
| `+abc` | `name contains +abc` | | | 6 |
| `"failed login` | | `The quote isn't closed` | `"failed` | 6 |
| `"a b"c` | | `Put a space after the closing quote` | `c` | 6 |
| `"ab"c` | | `Put a space after the closing quote` | `c` | 6 |
| `"a b"or c` | | `Put a space after the closing quote` | `or` | 6 |
| `"a b"(c)` | | `Put a space after the closing quote` | `(` | 6 |

## Combining terms

`not` binds first, then `or`, then `and`, and a space is `and`.

| Typed | Reads | Says | At | Stage |
| --- | --- | --- | --- | --- |
| `a or b` | `or(name contains a, name contains b)` | | | 6 |
| `a OR b` | `or(name contains a, name contains b)` | | | 6 |
| `a and b` | `and(name contains a, name contains b)` | | | 6 |
| `a b or c` | `and(name contains a, or(name contains b, name contains c))` | | | 6 |
| `a and b or c` | `and(name contains a, or(name contains b, name contains c))` | | | 6 |
| `a or b c` | `and(or(name contains a, name contains b), name contains c)` | | | 6 |
| `a or b or c` | `or(name contains a, name contains b, name contains c)` | | | 6 |
| `not a` | `not(name contains a)` | | | 6 |
| `not a or b` | `or(not(name contains a), name contains b)` | | | 6 |
| `not not a` | `not(not(name contains a))` | | | 6 |
| `(a b) or c` | `or(and(name contains a, name contains b), name contains c)` | | | 6 |
| `(a)` | `name contains a` | | | 6 |
| `((a or b))` | `or(name contains a, name contains b)` | | | 6 |
| `not (a or b)` | `not(or(name contains a, name contains b))` | | | 6 |
| `x(y)` | `name contains x(y)` | | | 6 |
| `x (y)` | `and(name contains x, name contains y)` | | | 6 |
| `(x)(y)` | `and(name contains x, name contains y)` | | | 6 |
| `x(y z)` | `and(name contains x, and(name contains y, name contains z))` | | | 6 |
| `not(a)` | `not(name contains a)` | | | 6 |
| `NOT(a b)` | `not(and(name contains a, name contains b))` | | | 6 |
| `a and(b or c)` | `and(name contains a, or(name contains b, name contains c))` | | | 6 |
| `a or(b)` | `or(name contains a, name contains b)` | | | 6 |
| `note(a)` | `name contains note(a)` | | | 6 |
| `"not"(a)` | | `Put a space after the closing quote` | `(a)` | 6 |
| `not (a)` | `not(name contains a)` | | | 6 |
| `a and` | | `'and' needs a term after it` | `and` | 6 |
| `a or` | | `'or' needs a term after it` | `or` | 6 |
| `not` | | `'not' needs a term after it` | `not` | 6 |
| `and a` | | `'and' needs a term before it` | `and` | 6 |
| `a or or b` | | `'or' needs a term after it` | `or` | 6 |
| `(a b` | | `The bracket isn't closed` | `(` | 6 |
| `a)` | | `There is no bracket for this one to close` | `)` | 6 |
| `()` | | `Brackets need a term between them` | `)` | 6 |
| `(a or)` | | `'or' needs a term after it` | `or` | 6 |

## Match types

| Typed | Reads | Says | At | Stage |
| --- | --- | --- | --- | --- |
| `=abc` | `name = abc` | | | 6 |
| `=a*c` | `name = a*c` | | | 6 |
| `=a\*c` | `name = a\*c` | | | 6 |
| `^abc` | `name starts with abc` | | | 6 |
| `$abc` | `name ends with abc` | | | 6 |
| `/a.c` | `name matches regex a.c` | | | 6 |
| `/a\.c` | `name matches regex a\.c` | | | 6 |
| `~abc` | `name matches regex \Qa\E.*?\Qb\E.*?\Qc\E` | | | 6 |
| `?ABC` | `name word boundary ABC` | | | 6 |
| `>5` | `name > 5` | | | 6 |
| `>=5` | `name >= 5` | | | 6 |
| `<5` | `name < 5` | | | 6 |
| `<=5` | `name <= 5` | | | 6 |
| `!abc` | `not(name contains abc)` | | | 6 |
| `!=abc` | `not(name = abc)` | | | 6 |
| `==abc` | `name == abc` | | | 6 |
| `=+abc` | `name contains (CS) abc` | | | 6 |
| `=^abc` | `name starts with (CS) abc` | | | 6 |
| `=$abc` | `name ends with (CS) abc` | | | 6 |
| `=/a.c` | `name matches regex (CS) a.c` | | | 6 |
| `\=abc` | `name contains =abc` | | | 6 |
| `\!abc` | `name contains !abc` | | | 6 |
| `="a b"` | `name = a b` | | | 6 |
| `/(error\|fail)` | `name matches regex (error\|fail)` | | | 6 |
| `/^a(b(c)?)?$` | `name matches regex ^a(b(c)?)?$` | | | 6 |
| `=/(A)` | `name matches regex (CS) (A)` | | | 6 |
| `!/(a)` | `not(name matches regex (a))` | | | 6 |
| `(/a)` | `name matches regex a` | | | 6 |
| `(/(a) or b)` | `or(name matches regex (a), name contains b)` | | | 6 |
| `/a\(` | `name matches regex a\(` | | | 6 |
| `/a(` | | `The bracket isn't closed` | `(` | 6 |
| `/[abc` | | `'[abc' isn't a regular expression: Unclosed character class` | `/[abc` | 6 |
| `type:/a{2` | | `'a{2' isn't a regular expression` | `type:/a{2` | 6 |
| `=week()` | `name = week()` | | | 6 |
| `>=now()-1d` | `name >= now()-1d` | | | 6 |
| `~(x)` | `name matches regex \Q(\E.*?\Qx\E.*?\Q)\E` | | | 6 |
| `=` | `name = ` | | | 6 |
| `!=` | `not(name = )` | | | 6 |
| `/` | | `'/' needs a value after it` | `/` | 6 |
| `^` | | `'^' needs a value after it` | `^` | 6 |
| `~""` | | `'~' needs a value after it` | `~""` | 6 |
| `!"a b"` | `not(name contains a b)` | | | 6 |

## Names of fields

| Typed | Reads | Says | At | Stage |
| --- | --- | --- | --- | --- |
| `type:abc` | `type contains abc` | | | 6 |
| `TYPE:abc` | `type contains abc` | | | 6 |
| `type:^abc` | `type starts with abc` | | | 6 |
| `type:!abc` | `not(type contains abc)` | | | 6 |
| `type:"a b"` | `type contains a b` | | | 6 |
| `status:OK` | `status = OK` | | | 6 |
| `status:a\*b` | `status = a\*b` | | | 6 |
| `enabled:true` | `enabled = true` | | | 6 |
| `enabled:FALSE` | `enabled = false` | | | 6 |
| `enabled:1` | `enabled = true` | | | 6 |
| `enabled:!=0` | `not(enabled = false)` | | | 6 |
| `enabled:abc` | | `'abc' can't be read as 'enabled', which is true or false` | `enabled:abc` | 6 |
| `id:5` | `id = 5` | | | 6 |
| `id:>1e3` | `id > 1000` | | | 6 |
| `id:5.0` | `id = 5` | | | 6 |
| `id:5.5` | | `'5.5' can't be read as 'id', which is a whole number` | `id:5.5` | 6 |
| `id:abc` | | `'abc' can't be read as 'id', which is a whole number` | `id:abc` | 6 |
| `status:a*b` | `status = a*b` | | | 6 |
| `type:/(a)` | `type matches regex (a)` | | | 6 |
| `status:!OK` | `not(status = OK)` | | | 6 |
| `created:>2024-07-01` | `created > 2024-07-01` | | | 6 |
| `12:30` | `name contains 12:30` | | | 6 |
| `http://host` | `name contains http://host` | | | 6 |
| `type\:abc` | `name contains type:abc` | | | 6 |
| `status:^OK` | | `'status' can't be matched by 'starts with'` | `status:^OK` | 6 |
