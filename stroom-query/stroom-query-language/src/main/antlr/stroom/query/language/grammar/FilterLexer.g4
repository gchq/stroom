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
// before it as one term. Brackets straight after a term's first character, with no space in them, are part of the
// term where they close as many as they open, so a regular expression keeps its groups, `/(a|b)`, as do `~(xml)` and a
// function of a date, `=week()`, while a bracket that starts a term, `(a b)`, groups, as does one straight after
// `and`, `or` or `not`, `not(a)`. `\` makes the next character
// part of the value.
//
// Where two rules match, the longer match wins, and of two that are as long, the first, so `and` alone is AND and
// `android` is a term.
lexer grammar FilterLexer;

@lexer::members {
    // A word that combines terms straight before a bracket, `not(a)`, is that word, and the bracket starts a group,
    // rather than the whole being a term with a group after its first character
    private void splitWord() {
        final String text = getText();
        final int open = text.indexOf('(');
        if (open < 2 || open > 3) {
            return;
        }
        final int type = switch (text.substring(0, open).toLowerCase(java.util.Locale.ROOT)) {
            case "and" -> AND;
            case "or" -> OR;
            case "not" -> NOT;
            default -> TERM;
        };
        if (type != TERM) {
            setType(type);
            _input.seek(_tokenStartCharIndex + open);
        }
    }
}

WS : [ \t\r\n]+ -> skip ;

OPEN  : '(' ;
CLOSE : ')' ;

// The words that combine terms ignore case. To find one of them as a value, quote it.
AND : A N D ;
OR  : O R ;
NOT : N O T ;

// A term: a quoted value with what comes before it, or anything else up to a space or a bracket, with any groups that
// come after its first character.
TERM : (HEAD? QUOTED | BARE) { splitWord(); } ;

// What may come before a quoted value: a name and its colon, `!` and a match type.
fragment HEAD : (NAME ':')? '!'? MATCH? ;
fragment NAME : (ESC | ~[ \t\r\n()"'\\:])+ ;
fragment MATCH : '==' | '=+' | '=^' | '=$' | '=/' | '>=' | '<=' | '=' | '^' | '$' | '/' | '~' | '?' | '>' | '<' ;

// A quoted value, in single or double quotes, in which `\` makes the next character part of it.
fragment QUOTED : '"' (ESC | ~["\\])* '"' | '\'' (ESC | ~['\\])* '\'' ;

// Anything else, quotes included, other than spaces and brackets, other than those of groups after its first
// character. A `\` at the end is itself.
fragment BARE : (ESC | '\\' | ~[ \t\r\n()\\]) (ESC | '\\' | GROUP | ~[ \t\r\n()\\])* ;
fragment GROUP : '(' (ESC | '\\' | GROUP | ~[ \t\r\n()\\])* ')' ;
fragment ESC : '\\' . ;

fragment A : [aA] ;
fragment D : [dD] ;
fragment N : [nN] ;
fragment O : [oO] ;
fragment R : [rR] ;
fragment T : [tT] ;
