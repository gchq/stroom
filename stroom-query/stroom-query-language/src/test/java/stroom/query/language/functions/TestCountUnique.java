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

import stroom.query.language.functions.ref.StoredValues;
import stroom.query.language.functions.ref.ValueReferenceIndex;

import org.junit.jupiter.api.Test;

import java.text.ParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestCountUnique {

    // Lists merged from two nodes count equal numbers once, whatever their types.
    @Test
    void mergeCountsEqualNumbersOnce() throws ParseException {
        final Compiled compiled = new Compiled();
        final StoredValues first = compiled.index.createStoredValues();
        final StoredValues second = compiled.index.createStoredValues();
        compiled.generator.set(new Val[]{ValLong.create(5)}, first);
        compiled.generator.set(new Val[]{ValDouble.create(5.0)}, second);
        compiled.generator.set(new Val[]{ValString.create("5")}, second);

        compiled.generator.merge(first, second);
        assertThat(compiled.generator.eval(first, null)).isEqualTo(ValInteger.create(2));
    }

    // A list stored or sent before values were kept as their key forms, as by a node not yet upgraded, is merged
    // by key forms too, the list merged into as well as the one merged from.
    @Test
    void mergeOfListsKeptBeforeKeyForms() throws ParseException {
        final Compiled compiled = new Compiled();
        final StoredValues first = compiled.index.createStoredValues();
        final StoredValues second = compiled.index.createStoredValues();
        compiled.generator.set(new Val[]{ValLong.create(1)}, first);
        final int slot = listSlot(first);
        first.set(slot, new ArrayList<>(List.of(ValInteger.create(1), ValLong.create(1), ValDouble.create(2.0))));
        second.set(slot, new ArrayList<>(List.of(ValShort.create((short) 2), ValFloat.create(3.0F))));

        compiled.generator.merge(first, second);
        assertThat(compiled.generator.eval(first, null)).isEqualTo(ValInteger.create(3));
    }

    // The slot of the stored values that holds the list of values seen.
    private static int listSlot(final StoredValues storedValues) {
        for (int i = 0; ; i++) {
            if (storedValues.get(i) instanceof List<?>) {
                return i;
            }
        }
    }

    private static class Compiled {

        private final ValueReferenceIndex index;
        private final Generator generator;

        private Compiled() throws ParseException {
            final FieldIndex fieldIndex = new FieldIndex();
            fieldIndex.create("val");
            final Expression expression = new ExpressionParser(new ParamFactory(new HashMap<>()))
                    .parse(ExpressionContext.builder().build(), fieldIndex, "countUnique(${val})");
            index = new ValueReferenceIndex();
            expression.addValueReferences(index);
            generator = expression.createGenerator();
        }
    }
}
