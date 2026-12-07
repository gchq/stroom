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
// "Operators". It has one entry rule for each place that StroomQL is written: an expression, a date term, and a
// query to come.
//
// The levels of the operators are, from the first to be applied: signs, `^`, `*` `/` `%`, `+` `-`, the comparisons
// and the text operators, `not`, `and`, `or`. Those at one level go from left to right. A comparison of a comparison,
// as in `a < b < c`, is read so that it can be refused with the reason.
parser grammar StroomQLParser;

options { tokenVocab = StroomQLLexer; }

expressionEntry : expression EOF ;

// A date term, or an end of a time range, is an expression that is worked out once, to a datetime, as day() - 1w.
dateTermEntry : expression EOF ;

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

// Values in brackets, or else a list, which is refused until lists are built.
inValues : LEFT_PAREN expression (COMMA expression)* RIGHT_PAREN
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

// An index, which is refused until lists and JSON are built.
postfix : primary (LEFT_BRACKET expression RIGHT_BRACKET)* ;

primary : literal                                                    # literalPrimary
        | functionName LEFT_PAREN (expression (COMMA expression)*)? RIGHT_PAREN # functionPrimary
        | name (DOT name)*                                           # namePrimary
        | LEFT_PAREN expression RIGHT_PAREN                          # bracketsPrimary
        | LEFT_BRACKET (expression (COMMA expression)*)? RIGHT_BRACKET # listPrimary
        ;

// The keywords that are also the names of functions.
functionName : NAME | TRUE | FALSE | NULL | AND | OR | CONTAINS | DISTINCT ;

name : NAME | BRACED_NAME ;

literal : LONG | DOUBLE | TEXT | TRIPLE_TEXT | TRUE | FALSE | NULL | DATE | DATETIME | DURATION | PERIOD
        | BAD_TEXT | BAD_DATE
        ;
