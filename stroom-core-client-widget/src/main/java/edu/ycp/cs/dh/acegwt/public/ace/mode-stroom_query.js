// You can use https://ace.c9.io/tool/mode_creator.html to test the highlight rules
// Copy from === mode_creator START === to === mode_creator END ===
// and paste into the mode_creator left pane. Paste some example sQL in the right pane

// ([\w]+?|"[\w ]+?")\s*\((\w+)\s*=\s*(\w+)

// When you add a new mode, you need to add a reference to the file in app.html

// First define the highlight rules

define("ace/mode/stroom_query_highlight_rules",["require","exports","module","ace/lib/oop","ace/mode/text_highlight_rules"], function(require, exports, module) {
"use strict";

// === mode_creator START ===

var oop = require("../lib/oop");
var TextHighlightRules = require("./text_highlight_rules").TextHighlightRules;

// The tokens follow the lexer of StroomQL, StroomQLLexer.g4 in stroom-query-language, and TestStroomQueryMode
// there checks these tables against it, so a change to either is made to both. Keywords ignore case and units
// don't, as in the lexer, so no rule is case insensitive (that flag would apply to all of them) and each word is
// written to match either case.

// The words that are keywords wherever they are.
var KEYWORDS = ["from", "where", "filter", "eval", "expand", "select", "sort", "group", "by", "having", "limit",
    "window", "show", "join", "on", "as"];

// The words that are operators.
var OPERATOR_WORDS = ["and", "or", "not", "between", "is", "distinct", "in", "in~", "like", "like~", "matches",
    "regex", "regex~", "contains", "contains_cs", "starts", "ends", "with", "with_cs", "startswith",
    "startswith_cs", "endswith", "endswith_cs", "has", "has_cs", "!in", "!in~", "!contains", "!contains_cs",
    "!startswith", "!startswith_cs", "!endswith", "!endswith_cs", "!has", "!has_cs"];

// The words that are values.
var CONSTANTS = ["true", "false", "null"];

// Words that are names to the lexer but mean something in one place, which the reader of the query checks. Each is
// coloured as a keyword only in its place, so that a field with its name is coloured as a field elsewhere.
var CONTEXT_WORDS = ["sql", "timezone", "within", "before", "after", "asc", "desc", "dictionary", "advance",
    "offset", "inner", "left", "right", "full", "outer", "semi", "anti"];

// The literals, in the order they are tried, as the lexer takes the longest match: a bare datetime before a bare
// date, a duration or a period before what has the shape of one and is refused, those before a number, and a number
// with a point before a whole one. A literal with a letter, a digit, '_' or '.' straight after it is refused, so
// isn't coloured as one. What the lexer reads as one word and its reader refuses is coloured as wrong: a bare date or
// datetime, as there is no literal of either, and the shape of a duration or of ISO 8601 that is not a literal, as
// 1M, 1y, 1.5h, PT1H, P1DT2H and p1d.
var INTEGER = "(?:0|[1-9](?:_?[0-9])*)";
var DIGITS = "[0-9](?:_?[0-9])*";
var EXPONENT = "[eE][+-]?" + DIGITS;
var END = "(?![\\w.])";
var ISO_NUMBER = "[0-9]+(?:[.][0-9]+)?";
var LITERALS = [
    ["BARE_DATETIME", "[0-9]{4}-[0-9]{1,2}-[0-9]{1,2}[Tt][0-9]{2}:[0-9]{2}(?::[0-9]{2}(?:[.,][0-9]+)?)?"
        + "(?:[Zz]|[+-][0-9]{2}(?::?[0-9]{2}(?::?[0-9]{2})?)?)?"],
    ["BARE_DATE", "[0-9]{4}-[0-9]{1,2}-[0-9]{1,2}"],
    ["DURATION", "(?:" + INTEGER + "(?:ns|us|ms|s|m|h|d|w))+" + END],
    ["PERIOD", "P(?:" + INTEGER + "[YMWD])+" + END],
    ["BAD_DURATION", "(?:" + DIGITS + "(?:\\." + DIGITS + ")?"
        + "(?:[nN][sS]|[uU][sS]|[mM][sS]|[mM][oO][nN]|[sS]|[mM]|[hH]|[dD]|[wW]|[yY]))+" + END],
    ["BAD_PERIOD", "[pP](?:(?:" + ISO_NUMBER + "[yYmMwWdD])+(?:[tT](?:" + ISO_NUMBER + "[hHmMsS])*)?"
        + "|[tT](?:" + ISO_NUMBER + "[hHmMsS])+)" + END],
    ["DOUBLE", "(?:" + INTEGER + "\\." + DIGITS + "(?:" + EXPONENT + ")?|\\." + DIGITS + "(?:" + EXPONENT + ")?|"
        + INTEGER + EXPONENT + ")" + END],
    ["LONG", "(?:0x[0-9a-fA-F](?:_?[0-9a-fA-F])*|" + INTEGER + ")" + END]
];

// The literals that are coloured as wrong, as their readers refuse them.
var REFUSED_LITERALS = ["BARE_DATETIME", "BARE_DATE", "BAD_DURATION", "BAD_PERIOD"];

// What is left of a literal that is refused, as the 7 of 07, which is coloured as wrong rather than as a number.
var REFUSED_LITERAL = "[0-9][\\w.]*|\\.[0-9][\\w.]*";

// A name of the lexer: letters of any alphabet, digits and '_'. JavaScript's regular expressions here can't name
// letters, so these are the ranges of letters, less the signs among them, as × and ÷.
var LETTER = "a-zA-Z_\\u00AA\\u00B5\\u00BA\\u00C0-\\u00D6\\u00D8-\\u00F6\\u00F8-\\u02FF\\u0370-\\u03F5\\u03F7-\\u0481"
    + "\\u048A-\\u1FFF\\u2C00-\\u2DFF\\u3040-\\uD7FF\\uF900-\\uFDCF\\uFDF0-\\uFFEF";
var NAME = "[" + LETTER + "][" + LETTER + "0-9]*";

// A word in either case, as [fF][rR][oO][mM].
var anyCase = function(word) {
    return word.replace(/[~!]/g, "\\$&").replace(/[a-zA-Z]/g, function(c) {
        return "[" + c.toLowerCase() + c.toUpperCase() + "]";
    });
};

// Any of some words, longest first so that 'startswith_cs' isn't read as 'startswith', other than as the name of a
// function, as `contains(` is.
var wordsRegex = function(words) {
    var sorted = words.slice().sort(function(a, b) { return b.length - a.length; });
    return "(?:" + sorted.map(anyCase).join("|") + ")(?![\\w~])(?!\\s*\\()";
};

var literalRules = LITERALS.map(function(literal) {
    return {
        token : REFUSED_LITERALS.indexOf(literal[0]) >= 0 ? "invalid" : "constant.numeric",
        regex : literal[1]
    };
}).concat([{
    token : "invalid",
    regex : REFUSED_LITERAL
}]);

var StroomQueryHighlightRules = function() {

    this.$rules = {
        "start" : [ {
            token : "comment",
            regex : "//.*$"
        },  {
            token : "comment",
            start : "/\\*",
            end : "\\*/"
        }, {
            // """ text, which may span lines, e.g. the SQL of a sql clause. A run of more than
            // three quotes closes on its last three, so the text can end with a quote.
            token : "string.quoted.triple",
            start : /"""/,
            end : /"{3,}/
        }, {
            // A condition, whose 'from' isn't that of a query.
            token : "keyword.operator",
            regex : "(?:" + anyCase("is") + "\\s+(?:" + anyCase("not") + "\\s+)?)?" + anyCase("distinct") + "\\s+"
                    + anyCase("from") + "(?!\\w)"
        }, {
            token : "keyword", // From Dual | From "My View"
            regex : "(?:" + anyCase("from") + "|" + anyCase("show") + ")(?!\\w)",
            next : "doc-rule" // All subsequent matching done with doc-rule set
        }, {
            token : "keyword.operator", // in dictionary, !in dictionary
            regex : "(?<=(?:^|[^\\w])!?" + anyCase("in") + "~?\\s+)" + anyCase("dictionary") + "(?!\\w)",
            next : "doc-rule" // All subsequent matching done with doc-rule set
        }, {
            token : "keyword.operator", // Between
            regex : anyCase("between") + "(?!\\w)",
            next : "between-rule"
        }, {
            include : "literals-rule"
        }, {
            token : ["variable", "variable", "text", "variable" ], // ${xxx}
            regex : '(\\$)(\\{)([^}\\r\\n]+)(})'
        },  {
            // A join line, e.g. 'left outer join "HR Users"'. Its kind is only a keyword as part of one.
            token : "keyword",
            regex : "(?:" + anyCase("inner") + "|" + anyCase("left") + "(?:\\s+(?:" + anyCase("outer") + "|"
                    + anyCase("semi") + "|" + anyCase("anti") + "))?|(?:" + anyCase("right") + "|" + anyCase("full")
                    + ")(?:\\s+" + anyCase("outer") + ")?|" + anyCase("semi") + "|" + anyCase("anti") + ")\\s+"
                    + anyCase("join") + "(?!\\w)",
            next : "doc-rule" // The joined data source, as after from
        },  {
            token : "keyword",
            regex : anyCase("join") + "(?!\\w)",
            next : "doc-rule" // The joined data source, as after from
        },  {
            // The words of one place: sql before its text, timezone before its zone, as text or param(, within
            // before a size, before or after after one, asc or desc after a sort item's field and at its end, and
            // advance or offset before a size.
            token : "keyword",
            regex : anyCase("sql") + "(?=\\s*[\"'])"
                    + "|" + anyCase("timezone") + "(?=\\s*[\"']|\\s+" + anyCase("param") + "\\s*\\()"
                    + "|" + anyCase("within") + "(?=\\s+[0-9P])"
                    + "|(?<=" + anyCase("within") + "\\s+[\\w.]+\\s+)(?:" + anyCase("before") + "|"
                    + anyCase("after") + ")(?!\\w)"
                    + "|(?<=[\\w)}\"'`]\\s+)(?:" + anyCase("asc") + "|" + anyCase("desc") + ")"
                    + "(?=\\s*(?:,|$|//|/\\*|" + KEYWORDS.map(anyCase).join("|") + ")(?!\\w))"
                    + "|(?:" + anyCase("advance") + "|" + anyCase("offset") + ")(?=\\s+-?[0-9P])"
        },  {
            token : "keyword",
            regex : wordsRegex(KEYWORDS)
        },  {
            token : "constant.language",
            regex : wordsRegex(CONSTANTS)
        },  {
            token : "keyword.operator",
            regex : wordsRegex(OPERATOR_WORDS)
        },  {
            token : ["support.function", "text", "paren.lparen" ], // Un-quoted func, 'foo('
            regex : "(" + NAME + ")(\\s*)(\\()"
        }, {
            token : "keyword.operator",
            regex : /==|=~|!=|!~|<=|>=|<|>|=|\+|-|\*|\/|%|\^/
        }, {
            token : "paren.lparen",
            regex : /[\(\[]/
        }, {
            token : "paren.rparen",
            regex : /[\)\]]/
        }, {
            include : "identifiers-rule"
        }, {
            token : "string.quoted.double",           // " text
            regex : /"(?:\\.|[^"\\\r\n])*"/
        }, {
            token : "string.quoted.single",           // ' text
            regex : /'(?:\\.|[^'\\\r\n])*'/
        },  {
            token : "text",
            regex : /\s+/
        }],

        "between-rule" : [ {
            token : "keyword.operator",
            regex : anyCase("and") + "(?!\\w)",
            next : "start"
        }, {
            include : "literals-rule"
        }, {
            include : "identifiers-rule"
        }, {
            token : "string.quoted.double",
            regex : /"(?:\\.|[^"\\\r\n])*"/
        }, {
            token : "string.quoted.single",
            regex : /'(?:\\.|[^'\\\r\n])*'/
        },  {
            token : "text",
            regex : /\s+/
        }],

        // For highlighting a Doc name, e.g. show/from/dictionary
        "doc-rule" : [ {
            // A bracketed query, e.g. 'from (from MyDoc ...)', so back to the main rules.
            token : "paren.lparen",
            regex : /\(/,
            next : "start"
        },  {
            token : "support.type", // e.g. '"My Doc"'
            regex : /"(?:\\.|[^"\\\r\n])*"/,
            next : "start"
        },  {
            token : "support.type", // e.g. ''My Doc''
            regex : /'(?:\\.|[^'\\\r\n])*'/,
            next : "start"
        },  {
            token : "support.type", // e.g. ${My Doc}
            regex : "\\$\\{[^}\\r\\n]+}",
            next : "start"
        },  {
            token : "support.type", // e.g. MyDoc
            regex : NAME,
            next : "start"
        },  {
            token : "text",
            regex : /\s+/
        }]

    };
    // Common regex to include above
    this.addRules( {
        "literals-rule" : literalRules,

        "identifiers-rule" : [{
            token : "identifier",
            regex : NAME
        }]
    });

    this.normalizeRules();
};

oop.inherits(StroomQueryHighlightRules, TextHighlightRules);

exports.StroomQueryHighlightRules = StroomQueryHighlightRules;

// === mode_creator END ===

});


// Now define the mode


define("ace/mode/stroom_query",["require","exports","module","ace/lib/oop","ace/mode/text","ace/mode/stroom_query_highlight_rules"], function(require, exports, module) {
"use strict";

var oop = require("../lib/oop");
var TextMode = require("./text").Mode;
var StroomQueryHighlightRules = require("./stroom_query_highlight_rules").StroomQueryHighlightRules;

var Mode = function() {
    this.HighlightRules = StroomQueryHighlightRules;
    this.$behaviour = this.$defaultBehaviour;
};
oop.inherits(Mode, TextMode);

(function() {
    this.lineCommentStart = "//";
    this.blockComment = {start: "/*", end: "*/"};
//    this.lineCommentStart = "--";

    this.$id = "ace/mode/stroom_query";
    this.snippetFileId = "ace/snippets/stroom_query";
}).call(Mode.prototype);

exports.Mode = Mode;

});                (function() {
                    window.require(["ace/mode/stroom_query"], function(m) {
                        if (typeof module == "object" && typeof exports == "object" && module) {
                            module.exports = m;
                        }
                    });
                })();
