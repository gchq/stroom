/*
 * Copyright 2021 Crown Copyright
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

import java.util.stream.Stream;

class TestTypeOf extends AbstractFunctionTest<TypeOf> {

    @Override
    Class<TypeOf> getFunctionType() {
        return TypeOf.class;
    }

    @Override
    Stream<TestCase> getTestCases() {
        return Stream.of(
                TestCase.of("string",
                        "string",
                        ValString.create("x")),
                TestCase.of("long",
                        "long",
                        ValLong.create(1L)),
                // A narrower number is only a way to store a long or a double.
                TestCase.of("integer",
                        "long",
                        ValInteger.create(1)),
                TestCase.of("byte",
                        "long",
                        ValByte.create((byte) 1)),
                TestCase.of("float",
                        "double",
                        ValFloat.create(1.2F)),
                TestCase.of("decimal",
                        "decimal",
                        ValDecimal.create(java.math.BigDecimal.ONE)),
                TestCase.of("date",
                        "date",
                        ValDate.ofEpochDay(0)),
                TestCase.of("datetime",
                        "datetime",
                        ValDateTime.create(0L)),
                TestCase.of("duration",
                        "duration",
                        ValDuration.create(1L)),
                TestCase.of("period",
                        "period",
                        ValPeriod.create(0, 1, 0)),
                TestCase.of("ip",
                        "ip",
                        ValIp.create(new byte[]{10, 0, 0, 1})),
                TestCase.of("double",
                        "double",
                        ValDouble.create(1.2)),
                TestCase.of("error",
                        "error",
                        ValErr.INSTANCE),
                TestCase.of("null",
                        "null",
                        ValNull.INSTANCE),
                TestCase.of("boolean",
                        "boolean",
                        ValBoolean.TRUE)
        );
    }
}
