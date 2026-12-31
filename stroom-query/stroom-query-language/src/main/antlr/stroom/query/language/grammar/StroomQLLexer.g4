/*
 * Copyright 2026 Crown Copyright
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// The tokens of StroomQL, as stroom-query-language/docs/types-and-comparisons.md has them under "Writing values".
//
// The lexer only finds where each token ends. What a token's text must be is checked by its reader, which says what
// is wrong in words of the record: a number out of range, an impossible date, a fraction of a second of more than 9
// digits. So is a literal that a letter or a digit comes straight after, such as `07`, `5L` and `1h30x`, which are two
// tokens with nothing between them.
//
// Where two rules match, the longer match wins, and of two that are as long, the first.
lexer grammar StroomQLLexer;

// Comments, which are kept out of the way of the parser.
LINE_COMMENT  : '//' ~[\r\n]* -> channel(HIDDEN) ;
BLOCK_COMMENT : '/*' .*? '*/' -> channel(HIDDEN) ;

// Keywords ignore case. Units don't, so the lexer as a whole can't. A name that is a keyword is written `${…}`.
TRUE  : T R U E ;
FALSE : F A L S E ;
NULL  : N U L L ;

AND      : A N D ;
OR       : O R ;
NOT      : N O T ;
BETWEEN  : B E T W E E N ;
IS       : I S ;
DISTINCT : D I S T I N C T ;
FROM     : F R O M ;

// The keywords of queries: the words that start clauses, and `by` and `as`. Words that only mean something in one
// place, such as `asc`, `sql`, `within` and the kinds of join, are names, and the reader of the query checks them.
WHERE  : W H E R E ;
FILTER : F I L T E R ;
EVAL   : E V A L ;
EXPAND : E X P A N D ;
SELECT : S E L E C T ;
SORT   : S O R T ;
GROUP  : G R O U P ;
BY     : B Y ;
HAVING : H A V I N G ;
LIMIT  : L I M I T ;
WINDOW : W I N D O W ;
SHOW   : S H O W ;
JOIN   : J O I N ;
ON     : O N ;
AS     : A S ;

// The text operators. `_cs` and `~` are written with no space before them. `matches regex`, `starts with` and
// `ends with` are two words, and Kusto's `startswith` and `endswith` one.
LIKE          : L I K E ;
LIKE_TILDE    : L I K E '~' ;
IN            : I N ;
IN_TILDE      : I N '~' ;
MATCHES       : M A T C H E S ;
REGEX         : R E G E X ;
REGEX_TILDE   : R E G E X '~' ;
CONTAINS      : C O N T A I N S ;
CONTAINS_CS   : C O N T A I N S CS ;
STARTS        : S T A R T S ;
ENDS          : E N D S ;
WITH          : W I T H ;
WITH_CS       : W I T H CS ;
STARTSWITH    : S T A R T S W I T H ;
STARTSWITH_CS : S T A R T S W I T H CS ;
ENDSWITH      : E N D S W I T H ;
ENDSWITH_CS   : E N D S W I T H CS ;
HAS           : H A S ;
HAS_CS        : H A S CS ;

// Kusto's `!` before a text operator, with no space, as in `!contains` and `!in~`.
BANG_IN            : '!' I N ;
BANG_IN_TILDE      : '!' I N '~' ;
BANG_CONTAINS      : '!' C O N T A I N S ;
BANG_CONTAINS_CS   : '!' C O N T A I N S CS ;
BANG_STARTSWITH    : '!' S T A R T S W I T H ;
BANG_STARTSWITH_CS : '!' S T A R T S W I T H CS ;
BANG_ENDSWITH      : '!' E N D S W I T H ;
BANG_ENDSWITH_CS   : '!' E N D S W I T H CS ;
BANG_HAS           : '!' H A S ;
BANG_HAS_CS        : '!' H A S CS ;

// Text. Triple quotes hold text exactly as written. Quotes straight after the last three are part of the text, so it
// can end with one.
TRIPLE_TEXT : '"""' .*? '"""' '"'* ;
TEXT        : '\'' (ESCAPE | ~['\\\r\n])* '\''
            | '"' (ESCAPE | ~["\\\r\n])* '"'
            ;
// Text with an escape that isn't one, as in 'C:\Users', so that it can be refused with the reason.
BAD_TEXT    : '\'' ('\\' ~[\r\n] | ~['\\\r\n])* '\''
            | '"' ('\\' ~[\r\n] | ~["\\\r\n])* '"'
            ;

// There is no literal of a date or of a datetime. A bare one, padded or not, is read as one word, so that it is
// refused at its place, with what to write, and is not a subtraction.
BARE_DATETIME : DIGIT4 '-' DIGIT DIGIT? '-' DIGIT DIGIT? [Tt] DIGIT DIGIT ':' DIGIT DIGIT
                (':' DIGIT DIGIT ([.,] DIGIT+)?)? OFFSET? ;
BARE_DATE     : DIGIT4 '-' DIGIT DIGIT? '-' DIGIT DIGIT? ;

// A duration is whole numbers and units in lower case, and a period is the date form of ISO 8601 in upper case.
// Their readers check the order of the units and parts, and the range.
DURATION : (INTEGER ('ns' | 'us' | 'ms' | 's' | 'm' | 'h' | 'd' | 'w'))+ ;
PERIOD   : 'P' (INTEGER [YMWD])+ ;
// What has the shape of a duration or a period and is refused with what to write: a fraction, a unit in upper
// case, the old units of months and years, a number that starts with a zero, as in `1.5h`, `1H`, `1M`, `3mon`, `1y`
// and `007s`, and the shape of ISO 8601 in any case, as in `PT1H`, `P1DT2H`, `p1d` and `P01D`. They are before
// NAME, so a word of the shape of ISO 8601 is never a name. A comma is never part of one, as it parts the arguments
// of a function, so `greatest(p99,5m)` is a name, a comma and a duration.
BAD_DURATION : (DIGITS ('.' DIGITS)? (N S | U S | M S | S | M | H | D | W | M O N | Y))+ ;
BAD_PERIOD   : P (DIGIT+ ('.' DIGIT+)? (Y | M | W | D))+ (T (DIGIT+ ('.' DIGIT+)? (H | M | S))*)?
             | P T (DIGIT+ ('.' DIGIT+)? (H | M | S))+
             ;

DOUBLE : INTEGER '.' DIGITS EXPONENT?
       | '.' DIGITS EXPONENT?
       | INTEGER EXPONENT
       ;
LONG   : INTEGER
       | '0x' HEX_DIGIT ('_'? HEX_DIGIT)*
       ;

// A name, of letters of any alphabet, or one in `${…}` that has a space or a symbol, or is a keyword. There is no
// escape in `${…}`, so a name with a `}` can't be written.
NAME       : [\p{L}_] [\p{L}\p{Nd}_]* ;
BRACED_NAME: '${' ~[}\r\n]+ '}' ;

LEFT_PAREN    : '(' ;
RIGHT_PAREN   : ')' ;
LEFT_BRACKET  : '[' ;
RIGHT_BRACKET : ']' ;
COMMA         : ',' ;
DOT           : '.' ;
PLUS          : '+' ;
MINUS         : '-' ;
TIMES         : '*' ;
DIVIDE        : '/' ;
MODULUS       : '%' ;
POWER         : '^' ;
EQUALS        : '=' ;
DOUBLE_EQUALS : '==' ;
EQUALS_TILDE  : '=~' ;
NOT_EQUALS    : '!=' ;
NOT_TILDE     : '!~' ;
LESS          : '<' ;
LESS_EQUAL    : '<=' ;
GREATER       : '>' ;
GREATER_EQUAL : '>=' ;

WHITESPACE : [ \t\r\n]+ -> channel(HIDDEN) ;

// Anything else, so that the parser refuses it with where it is, and the lexer never fails.
UNKNOWN : . ;

fragment ESCAPE    : '\\' ([\\'"nrt] | 'u' HEX_DIGIT HEX_DIGIT HEX_DIGIT HEX_DIGIT) ;
fragment OFFSET    : [Zz] | [+-] DIGIT DIGIT (':'? DIGIT DIGIT (':'? DIGIT DIGIT)?)? ;
fragment INTEGER   : '0' | [1-9] ('_'? DIGIT)* ;
fragment DIGITS    : DIGIT ('_'? DIGIT)* ;
fragment EXPONENT  : [eE] [+-]? DIGITS ;
fragment DIGIT4    : DIGIT DIGIT DIGIT DIGIT ;
fragment DIGIT     : [0-9] ;
fragment HEX_DIGIT : [0-9a-fA-F] ;

fragment CS : '_' C S ;

fragment A : [aA] ;
fragment B : [bB] ;
fragment C : [cC] ;
fragment D : [dD] ;
fragment E : [eE] ;
fragment F : [fF] ;
fragment G : [gG] ;
fragment H : [hH] ;
fragment I : [iI] ;
fragment J : [jJ] ;
fragment K : [kK] ;
fragment L : [lL] ;
fragment M : [mM] ;
fragment N : [nN] ;
fragment O : [oO] ;
fragment P : [pP] ;
fragment R : [rR] ;
fragment S : [sS] ;
fragment T : [tT] ;
fragment U : [uU] ;
fragment V : [vV] ;
fragment W : [wW] ;
fragment X : [xX] ;
fragment Y : [yY] ;
