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

// The grammar of quick filters and column filters, as stroom-query-language/docs/types-and-comparisons.md has them
// under "Quick filters" and "Column filters". A column filter is a quick filter of one column, so it has no names of
// fields, which FilterReader sees to as it reads each term.
//
// `not` binds first, then `or`, then `and`, as in Splunk's search bar, and a space is the same as `and`. So `a b or c`
// and `a and b or c` are both `a and (b or c)`. StroomQL is the other way about, as its expressions are.
parser grammar FilterParser;

options {
    tokenVocab = FilterLexer;
}

// A quick filter, which is empty where nothing is typed.
quickFilter : expression? EOF ;

// A column filter, which is empty where nothing is typed.
columnFilter : expression? EOF ;

// Terms that must all match, with `and` between them or only a space.
expression : disjunction (AND? disjunction)* ;

// Terms of which one must match.
disjunction : negation (OR negation)* ;

// A term that must not match.
negation : NOT negation | primary ;

primary : OPEN expression CLOSE | TERM ;
