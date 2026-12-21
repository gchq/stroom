/*
 * Copyright 2025 Crown Copyright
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

package stroom.planb.impl.serde.val;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.query.language.functions.Type;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValBoolean;
import stroom.query.language.functions.ValByte;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValFloat;
import stroom.query.language.functions.ValInteger;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValShort;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.ValXml;
import stroom.util.shared.NullSafe;

import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

public class ValSerdeUtil {

    private static final byte[] EMPTY_BYTES = new byte[0];

    public static byte[] getBytes(final Val val) {
        final String string = val.toString();
        return NullSafe.getOrElse(string, str -> str.getBytes(StandardCharsets.UTF_8), EMPTY_BYTES);
    }

    /// Writes a value as its type id followed by its bytes.
    ///
    /// @param val      The value.
    /// @param function Receives the bytes, a heap segment.
    /// @param <R>      The type of the result.
    /// @return What the function returns.
    public static <R> R write(final Val val,
                              final Function<MemorySegment, R> function) {
        return write(val, function, Addition.NONE, Addition.NONE);
    }

    /// Writes a value as its type id followed by its bytes, with other bytes before and after it.
    ///
    /// @param val      The value.
    /// @param function Receives the bytes, a heap segment.
    /// @param prefix   What to write before the value.
    /// @param suffix   What to write after the value.
    /// @param <R>      The type of the result.
    /// @return What the function returns.
    public static <R> R write(final Val val,
                              final Function<MemorySegment, R> function,
                              final Addition prefix,
                              final Addition suffix) {
        final Type type = val.type();
        final byte[] bytes = switch (type) {
            case STRING, ERR -> val.toString().getBytes(StandardCharsets.UTF_8);
            case XML -> ((ValXml) val).getBytes();
            default -> null;
        };
        final int valueLength = switch (type) {
            case NULL -> 0;
            case BOOLEAN, BYTE -> Byte.BYTES;
            case SHORT -> Short.BYTES;
            case INTEGER -> Integer.BYTES;
            case LONG, DURATION, DATE -> Long.BYTES;
            case FLOAT -> Float.BYTES;
            case DOUBLE -> Double.BYTES;
            case STRING, ERR, XML -> bytes.length;
        };
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR,
                prefix.getLength() + 1 + valueLength + suffix.getLength());
        prefix.getConsumer().accept(writer);
        writer.writeByte(type.getId());
        switch (type) {
            case NULL -> {
                // Nothing more to write.
            }
            case BOOLEAN -> writer.writeByte(val.toBoolean()
                    ? (byte) 1
                    : (byte) 0);
            case BYTE -> writer.writeByte(((ValByte) val).getValue());
            case SHORT -> writer.writeShort(((ValShort) val).getValue());
            case INTEGER -> writer.writeInt(val.toInteger());
            case LONG, DURATION, DATE -> writer.writeLong(val.toLong());
            case FLOAT -> writer.writeFloat(val.toFloat());
            case DOUBLE -> writer.writeDouble(val.toDouble());
            case STRING, ERR, XML -> writer.writeBytes(bytes);
        }
        suffix.getConsumer().accept(writer);
        return function.apply(writer.toSegment());
    }

    /// Reads a value written by [#write], taking every remaining byte for strings, errors and XML.
    ///
    /// @param reader Where to read the value from, at its offset.
    /// @return The value.
    public static Val read(final SegmentReader reader) {
        final byte b = reader.readByte();
        final Type type = Type.PRIMITIVE_VALUE_CONVERTER.fromPrimitiveValue(b);
        return switch (type) {
            case NULL -> ValNull.INSTANCE;
            case BOOLEAN -> ValBoolean.create(reader.readByte() != 0);
            case BYTE -> ValByte.create(reader.readByte());
            case SHORT -> ValShort.create(reader.readShort());
            case INTEGER -> ValInteger.create(reader.readInt());
            case LONG -> ValLong.create(reader.readLong());
            case FLOAT -> ValFloat.create(reader.readFloat());
            case DOUBLE -> ValDouble.create(reader.readDouble());
            case DATE -> ValDate.create(reader.readLong());
            case DURATION -> ValDuration.create(reader.readLong());
            case STRING -> ValString.create(reader.readUtf8Rest());
            case XML -> ValXml.create(Segments.toBytes(reader.readRest()));
            case ERR -> ValErr.create(reader.readUtf8Rest());
        };
    }

    /// Reads a value written by [#write] that fills the whole segment.
    ///
    /// @param segment The bytes of the value.
    /// @return The value.
    public static Val read(final MemorySegment segment) {
        return read(new SegmentReader(segment));
    }

    public static void writeBoolean(final Val val, final SegmentWriter writer) {
        writer.writeByte(getBoolean(val)
                ? (byte) 1
                : (byte) 0);
    }

    public static void writeByte(final Val val, final SegmentWriter writer) {
        writer.writeByte(getByte(val));
    }

    public static void writeShort(final Val val, final SegmentWriter writer) {
        writer.writeShort(getShort(val));
    }

    public static void writeInteger(final Val val, final SegmentWriter writer) {
        writer.writeInt(getInteger(val));
    }

    public static void writeLong(final Val val, final SegmentWriter writer) {
        writer.writeLong(getLong(val));
    }

    public static void writeFloat(final Val val, final SegmentWriter writer) {
        writer.writeFloat(getFloat(val));
    }

    public static void writeDouble(final Val val, final SegmentWriter writer) {
        writer.writeDouble(getDouble(val));
    }

    public static void writeDate(final Val val, final SegmentWriter writer) {
        writer.writeLong(getDate(val));
    }

    private static boolean getBoolean(final Val val) {
        try {
            if (Type.BOOLEAN.equals(val.type())) {
                final ValBoolean valBoolean = (ValBoolean) val;
                return Objects.requireNonNullElse(valBoolean.toBoolean(), false);
            } else {
                return Objects.requireNonNullElse(val.toBoolean(), false);
            }
        } catch (final NumberFormatException | NullPointerException e) {
            throw new RuntimeException("Expected val to be a byte but could not parse '" +
                                       val +
                                       "' as boolean");
        }
    }

    private static byte getByte(final Val val) {
        try {
            if (Type.BYTE.equals(val.type())) {
                final ValByte valByte = (ValByte) val;
                return valByte.getValue();
            } else {
                return Byte.parseByte(val.toString());
            }
        } catch (final NumberFormatException | NullPointerException e) {
            throw new RuntimeException("Expected val to be a byte but could not parse '" +
                                       val +
                                       "' as byte");
        }
    }

    private static short getShort(final Val val) {
        try {
            if (Type.SHORT.equals(val.type())) {
                final ValShort valShort = (ValShort) val;
                return valShort.getValue();
            } else {
                return Short.parseShort(val.toString());
            }
        } catch (final NumberFormatException | NullPointerException e) {
            throw new RuntimeException("Expected val to be a short but could not parse '" +
                                       val +
                                       "' as short");
        }
    }

    private static int getInteger(final Val val) {
        try {
            if (Type.INTEGER.equals(val.type())) {
                final ValInteger valInteger = (ValInteger) val;
                return valInteger.toInteger();
            } else {
                return val.toInteger();
            }
        } catch (final NumberFormatException | NullPointerException e) {
            throw new RuntimeException("Expected val to be an integer but could not parse '" +
                                       val +
                                       "' as integer");
        }
    }

    private static long getLong(final Val val) {
        try {
            if (Type.LONG.equals(val.type())) {
                final ValLong valLong = (ValLong) val;
                return valLong.toLong();
            } else {
                return val.toLong();
            }
        } catch (final NumberFormatException | NullPointerException e) {
            throw new RuntimeException("Expected val to be a long but could not parse '" +
                                       val +
                                       "' as long");
        }
    }

    private static float getFloat(final Val val) {
        try {
            if (Type.FLOAT.equals(val.type())) {
                final ValFloat valFloat = (ValFloat) val;
                return valFloat.toFloat();
            } else {
                return Float.parseFloat(val.toString());
            }
        } catch (final NumberFormatException | NullPointerException e) {
            throw new RuntimeException("Expected val to be a float but could not parse '" +
                                       val +
                                       "' as float");
        }
    }

    private static double getDouble(final Val val) {
        try {
            if (Type.DOUBLE.equals(val.type())) {
                final ValDouble valDouble = (ValDouble) val;
                return valDouble.toDouble();
            } else {
                return Double.parseDouble(val.toString());
            }
        } catch (final NumberFormatException | NullPointerException e) {
            throw new RuntimeException("Expected val to be a double but could not parse '" +
                                       val +
                                       "' as double");
        }
    }

    private static long getDate(final Val val) {
        try {
            if (Type.DATE.equals(val.type())) {
                final ValDate valDate = (ValDate) val;
                return valDate.toLong();
            } else {
                return val.toLong();
            }
        } catch (final NumberFormatException | NullPointerException e) {
            throw new RuntimeException("Expected val to be a date but could not parse '" +
                                       val +
                                       "' as date");
        }
    }

    /// Bytes to write before or after a value.
    public static class Addition {

        public static final Addition NONE = new Addition(0, writer -> {
        });

        private final int length;
        private final Consumer<SegmentWriter> consumer;

        public Addition(final int length, final Consumer<SegmentWriter> consumer) {
            this.length = length;
            this.consumer = consumer;
        }

        public int getLength() {
            return length;
        }

        public Consumer<SegmentWriter> getConsumer() {
            return consumer;
        }
    }
}
