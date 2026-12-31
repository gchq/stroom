/*
 * Copyright 2020 Crown Copyright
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

import stroom.query.language.functions.ref.DataReader;
import stroom.query.language.functions.ref.DataWriter;
import stroom.query.language.functions.ref.KryoDataReader;
import stroom.query.language.functions.ref.KryoDataWriter;
import stroom.util.logging.LogUtil;

import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;

public final class ValSerialiser {

    /// The byte before a datetime that has a part of a millisecond, in the form of [CompactTime], which is not the id
    /// of a type. A datetime of whole milliseconds has the id of its type and is stored as it always was, so that its
    /// bytes, which are also the keys of Plan B's lookups and of stored groups and the input of the hashes of
    /// distinct counts, are as they were.
    public static final byte DATETIME_WITH_NANOS_ID = 64;
    /// The byte before a duration that is not whole milliseconds of 64 bits, in the long form of [DurationBytes],
    /// which is not the id of a type.
    public static final byte DURATION_LONG_FORM_ID = DurationBytes.LONG_FORM_ID;
    /// The byte in place of the id of the type of the values of a list of `any`.
    private static final byte ANY_ELEMENT_TYPE_ID = -1;

    private static final int maxId = Arrays.stream(Type.values())
            .mapToInt(Type::getId)
            .max()
            .orElse(0);
    private static final Serialiser[] SERIALISERS = new Serialiser[maxId + 1];

    static {
        SERIALISERS[Type.NULL.getId()] = new Serialiser(
                input -> ValNull.INSTANCE,
                (output, value) -> {
                });
        SERIALISERS[Type.BOOLEAN.getId()] = new Serialiser(
                input -> ValBoolean.create(input.readBoolean()),
                (output, value) -> output.writeBoolean(value.toBoolean()));
        SERIALISERS[Type.FLOAT.getId()] = new Serialiser(
                input -> ValFloat.create(input.readFloat()),
                (output, value) -> output.writeFloat(value.toFloat()));
        SERIALISERS[Type.DOUBLE.getId()] = new Serialiser(
                input -> ValDouble.create(input.readDouble()),
                (output, value) -> output.writeDouble(value.toDouble()));
        SERIALISERS[Type.INTEGER.getId()] = new Serialiser(
                input -> ValInteger.create(input.readInt()),
                (output, value) -> output.writeInt(value.toInteger()));
        SERIALISERS[Type.LONG.getId()] = new Serialiser(
                input -> ValLong.create(input.readLong()),
                (output, value) -> output.writeLong(value.toLong()));
        SERIALISERS[Type.DATETIME.getId()] = new Serialiser(
                input -> ValDateTime.ofStored(input.readLong()),
                (output, value) -> output.writeLong(((ValDateTime) value).getEpochMs()));
        SERIALISERS[Type.STRING.getId()] = new Serialiser(
                input -> ValString.create(input.readString()),
                (output, value) -> output.writeString(value.toString()));
        SERIALISERS[Type.ERR.getId()] = new Serialiser(
                input -> ValErr.create(input.readString()),
                (output, value) -> output.writeString(((ValErr) value).getMessage()));
        SERIALISERS[Type.DURATION.getId()] = new Serialiser(
                input -> ValDuration.create(input.readLong()),
                (output, value) -> output.writeLong(DurationBytes.toMillis(((ValDuration) value).toDuration())));
        SERIALISERS[Type.BYTE.getId()] = new Serialiser(
                input -> ValByte.create(input.readByte()),
                (output, value) -> output.writeByte(((ValByte) value).getValue()));
        SERIALISERS[Type.SHORT.getId()] = new Serialiser(
                input -> ValShort.create(input.readShort()),
                (output, value) -> output.writeShort(((ValShort) value).getValue()));
        SERIALISERS[Type.XML.getId()] = new Serialiser(
                input -> ValXml.create(input.readBytes()),
                (output, value) -> output.writeBytes(((ValXml) value).getBytes()));
        // The scale, the number of bytes of the digits, from 1 to 16, and the digits as a whole number in as few bytes
        // as it needs.
        SERIALISERS[Type.DECIMAL.getId()] = new Serialiser(
                input -> {
                    final int scale = input.readByte();
                    final byte[] digits = input.readRawBytes(input.readByteUnsigned());
                    return ValDecimal.create(new BigDecimal(new BigInteger(digits), scale));
                },
                (output, value) -> {
                    final BigDecimal decimal = ((ValDecimal) value).getValue();
                    final byte[] digits = decimal.unscaledValue().toByteArray();
                    output.writeByte((byte) decimal.scale());
                    output.writeByteUnsigned(digits.length);
                    output.writeRawBytes(digits);
                });
        // The days since 1970-01-01.
        SERIALISERS[Type.DATE.getId()] = new Serialiser(
                input -> ValDate.ofEpochDay(input.readInt()),
                (output, value) -> output.writeInt(((ValDate) value).getEpochDay()));
        // The number of bytes, and then 4 bytes for IPv4 and 16 for IPv6.
        SERIALISERS[Type.IP.getId()] = new Serialiser(
                input -> ValIp.create(input.readRawBytes(input.readByteUnsigned())),
                (output, value) -> {
                    final byte[] bytes = ((ValIp) value).getBytes();
                    output.writeByteUnsigned(bytes.length);
                    output.writeRawBytes(bytes);
                });
        // The id of the type of the values, or ANY_ELEMENT_TYPE_ID for any, the number of values, and then each value
        // with the id of its type.
        SERIALISERS[Type.LIST.getId()] = new Serialiser(
                input -> {
                    final int typeId = input.readByte();
                    final Type elementType = typeId == ANY_ELEMENT_TYPE_ID
                            ? null
                            : Type.PRIMITIVE_VALUE_CONVERTER.fromPrimitiveValueOrThrow((byte) typeId);
                    final int count = input.readVarInt();
                    final List<Val> values = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        values.add(read(input));
                    }
                    return ValList.create(elementType, values);
                },
                (output, value) -> {
                    final ValList list = (ValList) value;
                    output.writeByte(list.getElementType() == null
                            ? ANY_ELEMENT_TYPE_ID
                            : list.getElementType().getId());
                    output.writeVarInt(list.size());
                    for (final Val element : list.getValues()) {
                        write(output, element);
                    }
                });
        // Its text, with no spaces.
        SERIALISERS[Type.JSON.getId()] = new Serialiser(
                input -> ValJson.parse(input.readString()),
                (output, value) -> output.writeString(((ValJson) value).getText()));
        SERIALISERS[Type.PERIOD.getId()] = new Serialiser(
                input -> ValPeriod.create(0, input.readInt(), input.readInt()),
                (output, value) -> {
                    final ValPeriod period = (ValPeriod) value;
                    output.writeInt(period.getMonths());
                    output.writeInt(period.getDays());
                });
    }

    public static Val read(final DataReader reader) {
        final int id = reader.readByte();
        if (id == DATETIME_WITH_NANOS_ID) {
            return ValDateTime.ofStored(CompactTime.readDateTime(reader::readByte));
        } else if (id == DURATION_LONG_FORM_ID) {
            return readLongDuration(reader);
        }
        final Serialiser serialiser = SERIALISERS[id];
        return serialiser.reader.apply(reader);
    }

    public static void write(final DataWriter writer, final Val val) {
        if (val instanceof final ValDateTime dateTime && dateTime.getNanoOfMilli() != 0) {
            writer.writeByte(DATETIME_WITH_NANOS_ID);
            writer.writeRawBytes(CompactTime.writeDateTime(dateTime.toInstant()));
            return;
        } else if (val instanceof final ValDuration duration && !duration.isWholeMillis()) {
            writer.writeByte(DURATION_LONG_FORM_ID);
            writer.writeRawBytes(DurationBytes.toLongForm(duration.toDuration()));
            return;
        }
        final byte id = val.type().getId();
        writer.writeByte(id);
        final Serialiser serialiser = SERIALISERS[id];
        Objects.requireNonNull(serialiser, () -> LogUtil.message("No serialiser found for val type: {}, id: {}",
                val.type(), id));

        serialiser.writer.accept(writer, val);
    }

    // A stored duration that can't be one, as it is the one that is out of range or its nanoseconds are not those of
    // a second, is an error for that value, and the rest of the read carries on.
    private static Val readLongDuration(final DataReader reader) {
        final byte[] bytes = reader.readRawBytes(DurationBytes.LONG_FORM_LENGTH);
        try {
            return ValDuration.create(DurationBytes.readLongForm(bytes));
        } catch (final ArithmeticException | IllegalArgumentException e) {
            return ValErr.create(e.getMessage());
        }
    }

    /// Writes the bytes of a value that follow the id of its type, as a store that writes the id itself keeps them,
    /// such as Plan B.
    ///
    /// @param val The value, which isn't a datetime with a part of a millisecond or a duration in the long form.
    /// @return The bytes after the id of its type.
    public static byte[] toBytesAfterType(final Val val) {
        try (final Output output = new Output(64, -1)) {
            final DataWriter writer = new KryoDataWriter(output);
            SERIALISERS[val.type().getId()].writer.accept(writer, val);
            return output.toBytes();
        }
    }

    /// Reads the bytes of a value that follow the id of its type, as [#toBytesAfterType(Val)] writes them.
    ///
    /// @param type  The type.
    /// @param bytes The bytes after its id.
    /// @return The value.
    public static Val fromBytesAfterType(final Type type, final byte[] bytes) {
        try (final DataReader reader = new KryoDataReader(new Input(bytes))) {
            return SERIALISERS[type.getId()].reader.apply(reader);
        }
    }

    public static Val[] readArray(final DataReader reader) {
        Val[] values = Val.emptyArray();

        final int valueCount = reader.readByteUnsigned();
        if (valueCount > 0) {
            values = new Val[valueCount];
            for (int i = 0; i < valueCount; i++) {
                values[i] = read(reader);
            }
        }

        return values;
    }

    public static void writeArray(final DataWriter writer, final Val[] values) {
        if (values.length > 255) {
            throw new RuntimeException("You can only write a maximum of " + 255 + " values");
        }
        writer.writeByteUnsigned(values.length);
        for (final Val val : values) {
            write(writer, val);
        }
    }

    /**
     * For testing to ensure we have all types covered
     */
    static Serialiser getSerialiser(final int id) {
        return SERIALISERS[id];
    }


    // --------------------------------------------------------------------------------


    /**
     * Package private for testing
     */
    static class Serialiser {

        final Function<DataReader, Val> reader;
        final BiConsumer<DataWriter, Val> writer;

        public Serialiser(final Function<DataReader, Val> reader,
                          final BiConsumer<DataWriter, Val> writer) {
            this.reader = reader;
            this.writer = writer;
        }
    }
}
