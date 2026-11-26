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
import stroom.util.logging.LogUtil;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;

public final class ValSerialiser {

    /// The byte before a datetime that has a part of a millisecond, which is not the id of a type. A datetime of
    /// whole milliseconds has the id of its type and is stored as it always was, so that its bytes, and the hash of
    /// them for a distinct count, are as they were.
    public static final byte DATETIME_WITH_NANOS_ID = 64;
    /// The byte before a duration that has a part of a millisecond, which is not the id of a type.
    public static final byte DURATION_WITH_NANOS_ID = 65;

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
                input -> ValDuration.ofStored(input.readLong(), 0),
                (output, value) -> output.writeLong(value.toLong()));
        SERIALISERS[Type.BYTE.getId()] = new Serialiser(
                input -> ValByte.create(input.readByte()),
                (output, value) -> output.writeByte(((ValByte) value).getValue()));
        SERIALISERS[Type.SHORT.getId()] = new Serialiser(
                input -> ValShort.create(input.readShort()),
                (output, value) -> output.writeShort(((ValShort) value).getValue()));
        SERIALISERS[Type.XML.getId()] = new Serialiser(
                input -> ValXml.create(input.readBytes()),
                (output, value) -> output.writeBytes(((ValXml) value).getBytes()));
        // The scale, and the digits as a whole number in as few bytes as it needs.
        SERIALISERS[Type.DECIMAL.getId()] = new Serialiser(
                input -> {
                    final int scale = input.readByte();
                    return ValDecimal.create(new BigDecimal(new BigInteger(input.readBytes()), scale));
                },
                (output, value) -> {
                    final BigDecimal decimal = ((ValDecimal) value).getValue();
                    output.writeByte((byte) decimal.scale());
                    output.writeBytes(decimal.unscaledValue().toByteArray());
                });
        // The days since 1970-01-01.
        SERIALISERS[Type.DATE.getId()] = new Serialiser(
                input -> ValDate.ofEpochDay(input.readInt()),
                (output, value) -> output.writeInt(((ValDate) value).getEpochDay()));
        // 4 bytes for IPv4 and 16 for IPv6.
        SERIALISERS[Type.IP.getId()] = new Serialiser(
                input -> ValIp.create(input.readBytes()),
                (output, value) -> output.writeBytes(((ValIp) value).getBytes()));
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
            return ValDateTime.ofStored(reader.readLong(), reader.readInt());
        } else if (id == DURATION_WITH_NANOS_ID) {
            return ValDuration.ofStored(reader.readLong(), reader.readInt());
        }
        final Serialiser serialiser = SERIALISERS[id];
        return serialiser.reader.apply(reader);
    }

    public static void write(final DataWriter writer, final Val val) {
        if (val instanceof final ValDateTime dateTime && dateTime.getNanoOfMilli() != 0) {
            writer.writeByte(DATETIME_WITH_NANOS_ID);
            writer.writeLong(dateTime.getEpochMs());
            writer.writeInt(dateTime.getNanoOfMilli());
            return;
        } else if (val instanceof final ValDuration duration && duration.getNanoOfMilli() != 0) {
            writer.writeByte(DURATION_WITH_NANOS_ID);
            writer.writeLong(duration.getMilliseconds());
            writer.writeInt(duration.getNanoOfMilli());
            return;
        }
        final byte id = val.type().getId();
        writer.writeByte(id);
        final Serialiser serialiser = SERIALISERS[id];
        Objects.requireNonNull(serialiser, () -> LogUtil.message("No serialiser found for val type: {}, id: {}",
                val.type(), id));

        serialiser.writer.accept(writer, val);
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
