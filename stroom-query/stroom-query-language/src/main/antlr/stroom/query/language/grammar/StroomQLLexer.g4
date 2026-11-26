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
// digits. So is a literal that a letter or a digit comes straight after, such as `07`, `5L` and `1d2h`, which are two
// tokens with nothing between them.
//
// Where two rules match, the longer match wins, and of two that are as long, the first.
lexer grammar StroomQLLexer;

// Keywords ignore case. Units don't, so the lexer as a whole can't.
TRUE  : T R U E ;
FALSE : F A L S E ;
NULL  : N U L L ;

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

// A date, and anything of its shape that isn't one, as `2024-7-1` and `2024-10` are not arithmetic.
DATE      : DIGIT4 '-' DIGIT DIGIT '-' DIGIT DIGIT ;
DATETIME  : DATE 'T' DIGIT DIGIT ':' DIGIT DIGIT (':' DIGIT DIGIT ('.' DIGIT+)?)? OFFSET? ;
BAD_DATE  : DIGIT4 ('-' DIGIT DIGIT?) ('-' DIGIT DIGIT?)? ;

// Exact units make a duration, and calendar units a period. `m` is a minute and `M` or `mon` a month.
DURATION : (INTEGER ('.' DIGITS)? ('ns' | 'us' | 'ms' | 's' | 'm' | 'h'))+ ;
PERIOD   : (INTEGER ('d' | 'w' | 'M' | 'mon' | 'y'))+ ;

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
NOT_EQUALS    : '!=' ;
LESS          : '<' ;
LESS_EQUAL    : '<=' ;
GREATER       : '>' ;
GREATER_EQUAL : '>=' ;

WHITESPACE : [ \t\r\n]+ -> channel(HIDDEN) ;

// Anything else, so that the parser refuses it with where it is, and the lexer never fails.
UNKNOWN : . ;

fragment ESCAPE    : '\\' ([\\'"nrt] | 'u' HEX_DIGIT HEX_DIGIT HEX_DIGIT HEX_DIGIT) ;
fragment OFFSET    : 'Z' | [+-] DIGIT DIGIT (':'? DIGIT DIGIT)? ;
fragment INTEGER   : '0' | [1-9] ('_'? DIGIT)* ;
fragment DIGITS    : DIGIT ('_'? DIGIT)* ;
fragment EXPONENT  : [eE] [+-]? DIGITS ;
fragment DIGIT4    : DIGIT DIGIT DIGIT DIGIT ;
fragment DIGIT     : [0-9] ;
fragment HEX_DIGIT : [0-9a-fA-F] ;

fragment A : [aA] ;
fragment E : [eE] ;
fragment F : [fF] ;
fragment L : [lL] ;
fragment N : [nN] ;
fragment R : [rR] ;
fragment S : [sS] ;
fragment T : [tT] ;
fragment U : [uU] ;
