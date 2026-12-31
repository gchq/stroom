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

package stroom.query.language.functions;

import java.text.ParseException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/// The types that the arguments of a function take, as the [FunctionArg]s of its [FunctionDef] say, so that what the
/// help says is what is checked. Text is only read as another type by the casts, `to…()`, and by `parse…()`, so a
/// constant of a type that an argument doesn't take, such as `getYear('2024-07-01')` or `'5' * 2`, is refused when
/// the expression is parsed, with the cast that would make it one, and so is a field or a function of such a type,
/// as [StaticTypes] knows it when the expression is compiled.
///
/// A value of a row of a type that an argument doesn't take, which can only come from a field or function of type
/// `any`, is an error for the row, which [#notTaken] words.
final class ArgTypes {

    // The types that every number is, as a narrower number is only a way to store a long or a double.
    private static final Set<Type> NUMBERS = EnumSet.of(Type.LONG, Type.DOUBLE, Type.DECIMAL);

    // The FunctionDef of each class of function, which reading annotations each time would be slow to find.
    private static final ClassValue<FunctionDef> DEFS = new ClassValue<>() {
        @Override
        protected FunctionDef computeValue(final Class<?> type) {
            return type.getAnnotation(FunctionDef.class);
        }
    };

    private static final Pattern WORD = Pattern.compile("\\p{L}[\\p{L}\\p{Nd}_]*");
    // The operators whose names are words, other than those that are functions too, such as contains.
    private static final Set<String> OPERATOR_WORDS = Set.of(
            Like.NAME, In.NAME, StartsWith.KUSTO, StartsWith.KUSTO_CS, EndsWith.KUSTO, EndsWith.KUSTO_CS,
            Contains.CS);

    private ArgTypes() {
        // Utility class.
    }

    /// Refuses an argument of a type that the function doesn't take there, as it is known when the expression is
    /// compiled.
    ///
    /// @param function The function, whose class has the [FunctionDef] that says what it takes.
    /// @param name     The name that the function is called by, for an error.
    /// @param params   Its arguments, of which those whose types are known are checked.
    /// @throws ParseException If an argument is of a type that no signature of the function takes there.
    static void check(final Function function, final String name, final Param[] params) throws ParseException {
        final FunctionDef def = DEFS.get(function.getClass());
        if (def == null) {
            return;
        }
        for (int i = 0; i < params.length; i++) {
            final Type type = StaticTypes.valueOf(params[i]);
            if (type != null) {
                final List<Class<? extends Val>> taken = takenAt(def, params.length, i);
                if (taken != null && !takes(taken, type)) {
                    throw new ParseException(refusal(name, params.length, i, type, taken), 0);
                }
            }
        }
    }

    /// Says that a value of a row is of a type that the function doesn't take, for an error for the row.
    ///
    /// @param name   The name that the function is called by.
    /// @param val    The value, which is not null or an error.
    /// @param wanted What the function takes, such as `a date or a datetime`.
    /// @param cast   The cast that would make text the type, such as `toDateTime`, or `null` for none.
    /// @return The message.
    static String notTaken(final String name, final Val val, final String wanted, final String cast) {
        return describe(name) + " takes " + wanted + ", but is given " + Casts.lowerArticle(val.type())
               + advice(val.type(), cast);
    }

    /// Finds what a function gives for arguments that aren't all values: the first error, as an error comes
    /// before a null wherever each is, and otherwise the first null.
    ///
    /// @param vals The arguments, all of which have been worked out.
    /// @return The first error, or else the first null, or `null` if all are values.
    static Val notAValue(final Val... vals) {
        Val firstNull = null;
        for (final Val val : vals) {
            if (val.type().isError()) {
                return val;
            } else if (firstNull == null && !val.type().isValue()) {
                firstNull = val;
            }
        }
        return firstNull;
    }

    /// Reads a condition, which is a boolean, or a number, which is true if it isn't 0. Text is only read as a
    /// boolean by `toBoolean()`.
    ///
    /// @param name The name of the function, for an error.
    /// @param val  The condition, which is not null or an error.
    /// @return Whether it is true.
    /// @throws IllegalArgumentException If it is not a boolean or a number.
    static boolean condition(final String name, final Val val) {
        if (val instanceof ValBoolean || val.type().isNumber()) {
            final Boolean condition = val.toBoolean();
            if (condition != null) {
                return condition;
            }
        }
        throw new IllegalArgumentException(notTaken(name, val, "a boolean", "toBoolean"));
    }

    /// Tells whether a type is one that the types of an argument take.
    ///
    /// @param taken The types of the argument, as its [FunctionArg] says.
    /// @param type  The type of a value.
    /// @return True if the argument takes it.
    static boolean takes(final List<Class<? extends Val>> taken, final Type type) {
        for (final Class<? extends Val> argType : taken) {
            if (types(argType).contains(kind(type))) {
                return true;
            }
        }
        return false;
    }

    // The types that an argument of the class takes.
    private static Set<Type> types(final Class<? extends Val> argType) {
        if (Val.class.equals(argType)) {
            return EnumSet.allOf(Type.class);
        } else if (ValNumber.class.equals(argType) || ValDouble.class.equals(argType)
                   || ValFloat.class.equals(argType)) {
            return NUMBERS;
        } else if (ValLong.class.equals(argType) || ValInteger.class.equals(argType)
                   || ValShort.class.equals(argType) || ValByte.class.equals(argType)) {
            return EnumSet.of(Type.LONG);
        } else if (ValDecimal.class.equals(argType)) {
            return EnumSet.of(Type.LONG, Type.DECIMAL);
        } else if (ValBoolean.class.equals(argType)) {
            // A number is true if it isn't 0.
            final Set<Type> types = EnumSet.copyOf(NUMBERS);
            types.add(Type.BOOLEAN);
            return types;
        } else if (ValString.class.equals(argType)) {
            return EnumSet.of(Type.STRING);
        } else if (ValDate.class.equals(argType)) {
            return EnumSet.of(Type.DATE);
        } else if (ValDateTime.class.equals(argType)) {
            return EnumSet.of(Type.DATETIME);
        } else if (ValDuration.class.equals(argType)) {
            return EnumSet.of(Type.DURATION);
        } else if (ValPeriod.class.equals(argType)) {
            return EnumSet.of(Type.PERIOD);
        } else if (ValIp.class.equals(argType)) {
            return EnumSet.of(Type.IP);
        } else if (ValXml.class.equals(argType)) {
            return EnumSet.of(Type.XML);
        } else if (ValList.class.equals(argType)) {
            return EnumSet.of(Type.LIST);
        } else if (ValJson.class.equals(argType)) {
            return EnumSet.of(Type.JSON);
        }
        return EnumSet.noneOf(Type.class);
    }

    // The types that the signatures of the function that have this many arguments take at a position, or null if no
    // signature has this many.
    private static List<Class<? extends Val>> takenAt(final FunctionDef def, final int count, final int pos) {
        List<Class<? extends Val>> taken = null;
        for (final FunctionSignature signature : def.signatures()) {
            final FunctionArg arg = argAt(signature.args(), count, pos);
            if (arg != null) {
                if (taken == null) {
                    taken = new ArrayList<>();
                }
                for (final Class<? extends Val> argType : arg.argType()) {
                    if (!taken.contains(argType)) {
                        taken.add(argType);
                    }
                }
            }
        }
        return taken;
    }

    // The argument at a position of a signature with this many arguments, or null if it can't have this many.
    private static FunctionArg argAt(final FunctionArg[] args, final int count, final int pos) {
        int varargs = -1;
        int required = 0;
        for (int i = 0; i < args.length; i++) {
            if (args[i].isVarargs()) {
                varargs = i;
                required += args[i].minVarargsCount();
            } else if (!args[i].isOptional()) {
                required++;
            }
        }
        if (count < required || (varargs < 0 && count > args.length)) {
            return null;
        } else if (varargs < 0 || pos < varargs) {
            return args[pos];
        }
        // Those after the varargs are the last ones.
        final int after = args.length - varargs - 1;
        return pos >= count - after
                ? args[args.length - (count - pos)]
                : args[varargs];
    }

    private static Type kind(final Type type) {
        return switch (type) {
            case BYTE, SHORT, INTEGER -> Type.LONG;
            case FLOAT -> Type.DOUBLE;
            default -> type;
        };
    }

    private static String refusal(final String name,
                                  final int count,
                                  final int pos,
                                  final Type type,
                                  final List<Class<? extends Val>> taken) {
        final StringBuilder sb = new StringBuilder(describe(name)).append(" takes ").append(names(taken));
        if (count > 1) {
            sb.append(" as its ").append(ordinal(pos + 1)).append(" argument");
        }
        sb.append(", but is given ").append(Casts.lowerArticle(type));
        return sb.append(advice(type, cast(taken))).toString();
    }

    // A function is named with its brackets, and an operator, such as 'like' or '+', in quotes.
    private static String describe(final String name) {
        return WORD.matcher(name).matches() && !OPERATOR_WORDS.contains(name.toLowerCase(Locale.ROOT))
                ? name + "()"
                : "'" + name + "'";
    }

    // How to make a value of the type one that is taken, after the cast that makes text one.
    private static String advice(final Type given, final String cast) {
        if (given == Type.STRING && cast != null) {
            return ". Cast it, as in " + cast + "(x)";
        } else if (given.isNumber() && "toDateTime".equals(cast)) {
            return ". Make a number a datetime with its unit, as in fromEpoch(x, 'ms')";
        } else if (given.isNumber() && "toDuration".equals(cast)) {
            return ". Make a number a duration with its unit, as in x * 1ms";
        } else if (given == Type.PERIOD && "toDuration".equals(cast)) {
            return ". A period has no fixed length, so is never a duration";
        } else if ("toString".equals(cast)) {
            return ". Cast it, as in toString(x)";
        }
        return "";
    }

    // The cast that makes text a type that is taken, of those that the first type taken is, so that a datetime is
    // preferred to a date, and a double to a long.
    private static String cast(final List<Class<? extends Val>> taken) {
        if (taken.isEmpty()) {
            return null;
        }
        final Set<Type> types = types(taken.getFirst());
        final Set<Type> all = EnumSet.noneOf(Type.class);
        taken.forEach(argType -> all.addAll(types(argType)));
        if (all.contains(Type.DATETIME) && (types.contains(Type.DATE) || types.contains(Type.DATETIME))) {
            return "toDateTime";
        } else if (types.contains(Type.DATE)) {
            return "toDate";
        } else if (types.contains(Type.BOOLEAN)) {
            return "toBoolean";
        } else if (all.contains(Type.DURATION) && !types.contains(Type.DOUBLE)) {
            // Text where a whole number or a duration is taken, as the decimal places or the multiple of floor(),
            // is far more often a duration.
            return "toDuration";
        } else if (types.contains(Type.DOUBLE)) {
            return "toDouble";
        } else if (types.contains(Type.DECIMAL)) {
            return "toDecimal";
        } else if (types.contains(Type.LONG)) {
            return "toLong";
        } else if (types.contains(Type.DURATION)) {
            return "toDuration";
        } else if (types.contains(Type.PERIOD)) {
            return "toPeriod";
        } else if (types.contains(Type.IP)) {
            return "toIp";
        } else if (types.contains(Type.STRING)) {
            return "toString";
        }
        return null;
    }

    /// Names the types that an argument takes, as the help and the errors do.
    ///
    /// @param taken The types, as its [FunctionArg] says.
    /// @return The names, such as `a date or a datetime`.
    static String names(final List<Class<? extends Val>> taken) {
        final List<String> names = new ArrayList<>();
        for (final Class<? extends Val> argType : taken) {
            final String name = name(argType);
            if (!names.contains(name)) {
                names.add(name);
            }
        }
        if (names.size() == 1) {
            return names.getFirst();
        }
        return String.join(", ", names.subList(0, names.size() - 1)) + " or " + names.getLast();
    }

    private static String name(final Class<? extends Val> argType) {
        if (Val.class.equals(argType)) {
            return "any value";
        } else if (ValBoolean.class.equals(argType)) {
            return "a boolean";
        }
        final Set<Type> types = types(argType);
        if (types.containsAll(NUMBERS)) {
            return "a number";
        } else if (types.contains(Type.DECIMAL)) {
            return Casts.lowerArticle(Type.DECIMAL);
        }
        return types.isEmpty()
                ? "a value"
                : Casts.lowerArticle(types.iterator().next());
    }

    private static String ordinal(final int number) {
        final int lastTwo = number % 100;
        if (lastTwo >= 11 && lastTwo <= 13) {
            return number + "th";
        }
        return switch (number % 10) {
            case 1 -> number + "st";
            case 2 -> number + "nd";
            case 3 -> number + "rd";
            default -> number + "th";
        };
    }
}
