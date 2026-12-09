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

package stroom.query.language.functions;

import java.time.Instant;
import java.time.LocalDate;
import java.util.stream.Stream;

class TestInRange extends AbstractFunctionTest<InRange> {

    @Override
    Class<InRange> getFunctionType() {
        return InRange.class;
    }

    @Override
    Stream<TestCase> getTestCases() {
        return Stream.of(
                // inRange lower and upper
                TestCase.of("value in range",
                        ValBoolean.TRUE, ValDouble.create(5),
                        ValDouble.create(1), ValDouble.create(10)),
                // equal to lower bound
                TestCase.of("value equals lower",
                        ValBoolean.TRUE, ValDouble.create(1),
                        ValDouble.create(1), ValDouble.create(10)),
                // equal to upper bound
                TestCase.of("value equals upper",
                        ValBoolean.TRUE, ValDouble.create(10),
                        ValDouble.create(1), ValDouble.create(10)),
                // below lower bound
                TestCase.of("value below lower",
                        ValBoolean.FALSE, ValDouble.create(0), ValDouble.create(1), ValDouble.create(10)),
                // above upper bound
                TestCase.of("value above upper",
                        ValBoolean.FALSE, ValDouble.create(11), ValDouble.create(1), ValDouble.create(10)),
                // A null in any gives null.
                TestCase.of("null value",
                        ValNull.INSTANCE,
                        untypedNull(), ValDouble.create(1), ValDouble.create(10)),
                TestCase.of("null bound",
                        ValNull.INSTANCE,
                        ValDouble.create(5), ValDouble.create(1), untypedNull()),
                // An error in any is the result, even with a null.
                TestCase.of("error bound",
                        ValErr.create("bad"),
                        untypedNull(), ValErr.create("bad"), ValDouble.create(10)),
                // Text is compared by its code points.
                TestCase.of("text in range",
                        ValBoolean.TRUE, ValString.create("2023-01-05"),
                        ValString.create("2023-01-01"), ValString.create("2023-01-10")),
                TestCase.of("text of numbers",
                        ValBoolean.FALSE, ValString.create("10"),
                        ValString.create("9"), ValString.create("11")),
                // A long and a double are compared by their exact values.
                TestCase.of("long and doubles",
                        ValBoolean.TRUE, ValLong.create(1),
                        ValDouble.create(1), ValDouble.create(1)),
                // A date is its midnight in the time zone of the query, which is UTC here.
                TestCase.of("date and datetimes",
                        ValBoolean.TRUE, ValDate.create(LocalDate.parse("2023-01-05")),
                        ValDateTime.create(Instant.parse("2023-01-05T00:00:00Z")),
                        ValDateTime.create(Instant.parse("2023-01-05T00:00:00Z")))
        );
    }
}
