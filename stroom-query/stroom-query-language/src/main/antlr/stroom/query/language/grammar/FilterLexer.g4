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

// The tokens of quick filters and column filters, as stroom-query-language/docs/types-and-comparisons.md has them
// under "Quick filters" and "Column filters".
//
// A term is everything up to a space or a bracket, so that a person can type a value as they see it, `12:30`,
// `http://host` or `O'Brien`, with nothing more. What a term holds, a name of a field, `!`, a match type and its value,
// is read from its text by FilterReader, which knows the fields of the list. A quote keeps a space in a value only
// where it starts the value, after any name, `!` and match type, so the lexer takes a quoted value with what comes
// before it as one term. A regular expression, of `/` or `=/`, keeps its groups, so `/(a|b)` is one term, where its
// brackets close as many as they open. `\` makes the next character part of the value.
//
// Where two rules match, the longer match wins, and of two that are as long, the first, so `and` alone is AND and
// `android` is a term.
lexer grammar FilterLexer;

WS : [ \t\r\n]+ -> skip ;

OPEN  : '(' ;
CLOSE : ')' ;

// The words that combine terms ignore case. To find one of them as a value, quote it.
AND : A N D ;
OR  : O R ;
NOT : N O T ;

// A term: a quoted value with what comes before it, a regular expression with its groups, or anything else up to a
// space or a bracket.
TERM : HEAD? QUOTED | REGEX | BARE ;

// What may come before a quoted value: a name and its colon, `!` and a match type.
fragment HEAD : (NAME ':')? '!'? MATCH? ;
fragment NAME : (ESC | ~[ \t\r\n()"'\\:])+ ;
fragment MATCH : '==' | '=+' | '=^' | '=$' | '=/' | '>=' | '<=' | '=' | '^' | '$' | '/' | '~' | '?' | '>' | '<' ;

// A quoted value, in single or double quotes, in which `\` makes the next character part of it.
fragment QUOTED : '"' (ESC | ~["\\])* '"' | '\'' (ESC | ~['\\])* '\'' ;

// A regular expression, with its name and `!`, whose groups are part of it where their brackets close them.
fragment REGEX : (NAME ':')? '!'? '='? '/' (ESC | '\\' | GROUP | ~[ \t\r\n()\\])* ;
fragment GROUP : '(' (ESC | '\\' | GROUP | ~[ \t\r\n()\\])* ')' ;

// Anything else, quotes included, other than spaces and brackets. A `\` at the end is itself.
fragment BARE : (ESC | '\\' | ~[ \t\r\n()\\])+ ;
fragment ESC : '\\' . ;

fragment A : [aA] ;
fragment D : [dD] ;
fragment N : [nN] ;
fragment O : [oO] ;
fragment R : [rR] ;
fragment T : [tT] ;
