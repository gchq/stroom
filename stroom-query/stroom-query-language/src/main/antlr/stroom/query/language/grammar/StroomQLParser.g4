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

// The grammar of StroomQL, as stroom-query-language/docs/types-and-comparisons.md has it under "Writing values" and
// "Operators". It has one entry rule for each place that StroomQL is written: a query, an expression and a date
// term.
//
// The levels of the operators are, from the first to be applied: signs, `^`, `*` `/` `%`, `+` `-`, the comparisons
// and the text operators, `not`, `and`, `or`. Those at one level go from left to right. A comparison of a comparison,
// as in `a < b < c`, is read so that it can be refused with the reason.
parser grammar StroomQLParser;

options { tokenVocab = StroomQLLexer; }

@members {
    // Whether the next words are the start of a timezone clause: `timezone`, and then text in quotes or `param(`.
    private boolean isTimezoneClause() {
        if (!_input.LT(1).getText().equalsIgnoreCase("timezone")) {
            return false;
        }
        final int next = _input.LA(2);
        if (next == TEXT || next == TRIPLE_TEXT || next == BAD_TEXT) {
            return true;
        }
        return next == NAME && _input.LT(2).getText().equalsIgnoreCase("param") && _input.LA(3) == LEFT_PAREN;
    }
}

queryEntry : query EOF ;

expressionEntry : expression EOF ;

// A date term, or an end of a time range, is an expression that is worked out once, to a datetime, as day() - P1W.
dateTermEntry : expression EOF ;

// A query. Its clauses can be written in any order here, so that one that is out of order is refused with the
// reason, by the reader of the query, rather than as a word that is not expected.
query : clause+ ;

clause : FROM source alias? sql?                                         # fromClause
       | NAME* JOIN source alias? sql? (ON expression? joinWindow?)?     # joinClause
       | WHERE expression                                                # whereClause
       | EVAL name EQUALS expression                                     # evalClause
       // A row for each value of a list, as in `expand Groups` or `expand g = parseJson(Doc)['groups']`, with
       // its position if `with index i` is written.
       | EXPAND name (EQUALS expression)? (WITH NAME name)?                # expandClause
       | WINDOW windowPart*                                              # windowClause
       | FILTER expression                                               # filterClause
       | SORT BY sortItem (COMMA sortItem)*                              # sortClause
       | GROUP BY qualifiedName (COMMA qualifiedName)*                   # groupClause
       | HAVING expression                                               # havingClause
       | LIMIT LONG (COMMA LONG)*                                        # limitClause
       | SELECT selectItem (COMMA selectItem)*                           # selectClause
       | SHOW AS? name (LEFT_PAREN (showParam (COMMA showParam)*)? RIGHT_PAREN)? # showClause
       // The context zone of the query, as `timezone 'Europe/London'` or `timezone param('tz')`. `timezone` is a
       // word of the language only here, where a clause can start and text in quotes or `param(` follows it.
       | {isTimezoneClause()}? NAME zone                                 # timezoneClause
       // A sql clause out of place, or a word and a value that are not a clause, which the reader refuses.
       | NAME (TEXT | TRIPLE_TEXT | BAD_TEXT | LONG | DOUBLE | BRACED_NAME)+ # sqlClause
       ;

// A data source: its name, which may be in quotes, a parameter, as `param('Source')`, or a query in brackets.
source : name                                                            # nameSource
       | (TEXT | TRIPLE_TEXT | BAD_TEXT)                                 # textSource
       | NAME LEFT_PAREN (name | TEXT | BAD_TEXT)? RIGHT_PAREN           # paramSource
       | LEFT_PAREN query RIGHT_PAREN                                    # querySource
       ;

// The zone of a timezone clause: constant text, or a parameter, as `param('tz')`, which the reader of the query
// checks.
zone : (TEXT | TRIPLE_TEXT | BAD_TEXT)                                   # textZone
     | NAME LEFT_PAREN (name | TEXT | BAD_TEXT)? RIGHT_PAREN             # paramZone
     ;

alias : AS (name | TEXT | BAD_TEXT) ;

// `sql` and the SQL to run, as `sql """select * from t"""`. It is only a keyword straight after a data source,
// so it is the word that is checked, and what follows it is checked by the reader of the query, which says what is
// wrong with it.
sql : {_input.LT(1).getText().equalsIgnoreCase("sql")}?
      NAME (TEXT | TRIPLE_TEXT | BAD_TEXT | LONG | DOUBLE | BRACED_NAME)* ;

// A time window of a join, as `within 10m after EventTime`. Its parts are checked by the reader of the query, which
// says which is missing or wrong.
joinWindow : {_input.LT(1).getText().equalsIgnoreCase("within")}? NAME
             size=(DURATION | PERIOD | BAD_DURATION | BAD_PERIOD | LONG | DOUBLE | NAME)? direction=NAME? qualifiedName? ;

// A window, as `EventTime by P1D advance 1h offset -6h`, which the reader of the query checks.
windowPart : name | BY | DURATION | PERIOD | BAD_DURATION | BAD_PERIOD | LONG | DOUBLE | MINUS | DOT | TEXT | LEFT_PAREN | RIGHT_PAREN | COMMA ;

// A sort of a field, as `Name desc nulls last ignoring case`, its options in any order. The words are checked by
// the reader of the query.
sortItem : qualifiedName
           ({!_input.LT(1).getText().equalsIgnoreCase("nulls")
             && !_input.LT(1).getText().equalsIgnoreCase("ignoring")}? direction=NAME)?
           sortOption* ;

sortOption : {_input.LT(1).getText().equalsIgnoreCase("nulls")}? NAME place=NAME?            # nullsOption
           | {_input.LT(1).getText().equalsIgnoreCase("ignoring")}? NAME caseWord=NAME?      # ignoringCaseOption
           | {_input.LT(1).getText().matches("(?i)asc|desc|ascending|descending")}? NAME   # directionOption
           ;

selectItem : TIMES                                                       # allSelectItem
           | expression (AS (name | TEXT | BAD_TEXT))?                   # expressionSelectItem
           ;

showParam : name EQUALS showValue ;

showValue : qualifiedName | TEXT | TRIPLE_TEXT | BAD_TEXT | MINUS? (LONG | DOUBLE) | TRUE | FALSE ;

qualifiedName : name (DOT name)* ;

expression : orExpression ;

orExpression  : andExpression (OR andExpression)* ;
andExpression : notExpression (AND notExpression)* ;
notExpression : NOT notExpression
              | comparison
              ;

comparison : additive condition* ;

condition : comparisonOperator additive                       # compareCondition
          | NOT? BETWEEN additive AND additive                # betweenCondition
          | inOperator inValues                               # inCondition
          | IS NOT? NULL                                      # isNullCondition
          | IS NOT? DISTINCT FROM additive                    # distinctCondition
          | textOperator additive                             # textCondition
          ;

comparisonOperator : EQUALS | DOUBLE_EQUALS | NOT_EQUALS | EQUALS_TILDE | NOT_TILDE
                   | LESS | LESS_EQUAL | GREATER | GREATER_EQUAL
                   ;

inOperator : NOT? (IN | IN_TILDE)
           | BANG_IN
           | BANG_IN_TILDE
           ;

// A query in brackets, which where makes a join, values in brackets, a dictionary, as `dictionary Words`, or else a
// list, as in `x in Groups`.
inValues : LEFT_PAREN query RIGHT_PAREN
         | LEFT_PAREN expression (COMMA expression)* RIGHT_PAREN
         | NAME (name | TEXT | BAD_TEXT)
         | additive
         ;

textOperator : NOT? (LIKE | LIKE_TILDE)
             | NOT? MATCHES (REGEX | REGEX_TILDE)
             | NOT? (CONTAINS | CONTAINS_CS | STARTSWITH | STARTSWITH_CS | ENDSWITH | ENDSWITH_CS | HAS | HAS_CS)
             | NOT? (STARTS | ENDS) (WITH | WITH_CS)
             | BANG_CONTAINS | BANG_CONTAINS_CS | BANG_STARTSWITH | BANG_STARTSWITH_CS
             | BANG_ENDSWITH | BANG_ENDSWITH_CS | BANG_HAS | BANG_HAS_CS
             ;

additive       : multiplicative ((PLUS | MINUS) multiplicative)* ;
multiplicative : power ((TIMES | DIVIDE | MODULUS) power)* ;
power          : unary (POWER unary)* ;
unary          : (MINUS | PLUS) unary
               | postfix
               ;

// A value picked from a list or JSON, as in `x[0]` or `doc['name']`.
postfix : primary (LEFT_BRACKET expression RIGHT_BRACKET)* ;

primary : literal                                                    # literalPrimary
        | functionName LEFT_PAREN query RIGHT_PAREN                          # queryPrimary
        | functionName LEFT_PAREN (expression (COMMA expression)*)? RIGHT_PAREN # functionPrimary
        | name (DOT name)*                                           # namePrimary
        | LEFT_PAREN expression RIGHT_PAREN                          # bracketsPrimary
        | LEFT_BRACKET (expression (COMMA expression)*)? RIGHT_BRACKET # listPrimary
        ;

// The keywords that are also the names of functions.
functionName : NAME | TRUE | FALSE | NULL | AND | OR | CONTAINS | CONTAINS_CS | DISTINCT | HAS | HAS_CS ;

name : NAME | BRACED_NAME ;

literal : LONG | DOUBLE | TEXT | TRIPLE_TEXT | TRUE | FALSE | NULL | DURATION | PERIOD
        | BAD_TEXT | BARE_DATE | BARE_DATETIME | BAD_DURATION | BAD_PERIOD
        ;
