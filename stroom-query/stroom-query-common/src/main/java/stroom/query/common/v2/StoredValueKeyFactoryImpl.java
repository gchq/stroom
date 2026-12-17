/*
 * Copyright 2023 Crown Copyright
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

package stroom.query.common.v2;

import stroom.query.language.functions.Generator;
import stroom.query.language.functions.GroupValues;
import stroom.query.language.functions.Millis;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ref.StoredValues;

import java.util.ArrayList;
import java.util.List;

class StoredValueKeyFactoryImpl implements StoredValueKeyFactory {

    private final CompiledDepths compiledDepths;
    private final Generator[][] groupGenerators;
    // For each depth, whether each group value can be of more than one kind
    private final boolean[][] groupAnyTypes;
    private final Generator timeGenerator;
    private final ValHasher valHasher;

    StoredValueKeyFactoryImpl(final CompiledDepths compiledDepths,
                              final CompiledColumn[] compiledColumnArray,
                              final KeyFactoryConfig keyFactoryConfig,
                              final ValHasher valHasher) {
        this.compiledDepths = compiledDepths;
        this.valHasher = valHasher;
        final Generator[][] groupGenerators;
        Generator timeGenerator = null;

        final boolean[][] groupIndicesByDepth = compiledDepths.getGroupIndicesByDepth();
        final int[] groupSizeByDepth = compiledDepths.getGroupSizeByDepth();
        groupGenerators = new Generator[groupSizeByDepth.length][];
        final boolean[][] groupAnyTypes = new boolean[groupSizeByDepth.length][];
        for (int depth = 0; depth < groupIndicesByDepth.length; depth++) {
            final boolean[] groupIndices = groupIndicesByDepth[depth];
            final List<Generator> list = new ArrayList<>(groupSizeByDepth[depth]);
            final List<Boolean> anyTypes = new ArrayList<>(groupSizeByDepth[depth]);
            for (int i = 0; i < compiledColumnArray.length; i++) {
                final CompiledColumn compiledColumn = compiledColumnArray[i];
                final Generator generator = compiledColumn.getGenerator();
                // If we are grouping at this level then evaluate the expression and add to the group values.
                if (groupIndices[i]) {
                    list.add(generator);
                    anyTypes.add(compiledColumn.isAnyType());
                }

                // Get the value if this is a special field.
                if (i == keyFactoryConfig.getTimeColumnIndex()) {
                    timeGenerator = generator;
                }
            }
            groupGenerators[depth] = list.toArray(new Generator[0]);
            groupAnyTypes[depth] = new boolean[anyTypes.size()];
            for (int i = 0; i < anyTypes.size(); i++) {
                groupAnyTypes[depth][i] = anyTypes.get(i);
            }
        }

        this.groupGenerators = groupGenerators;
        this.groupAnyTypes = groupAnyTypes;
        this.timeGenerator = timeGenerator;
    }

    @Override
    public Val[] getGroupValues(final int depth, final StoredValues storedValues) {
        final boolean grouped = depth <= compiledDepths.getMaxGroupDepth();

        if (grouped) {
            final Generator[] generators = groupGenerators[depth];
            final boolean[] anyTypes = groupAnyTypes[depth];
            final Val[] values = new Val[generators.length];
            for (int i = 0; i < generators.length; i++) {
                final Val value = generators[i].eval(storedValues, null);
                // Where kinds meet, a number has one form, so that 5 and 5.0 are one group
                values[i] = anyTypes[i]
                        ? GroupValues.keyForm(value)
                        : value;
            }
            return values;
        }
        return Val.emptyArray();
    }

    @Override
    public long getGroupHash(final int depth, final StoredValues storedValues) {
        final Val[] groupValues = getGroupValues(depth, storedValues);
        return hash(groupValues);
    }

    @Override
    public long hash(final Val[] groupValues) {
        return valHasher.hash(groupValues);
    }

    @Override
    public long getTimeMs(final StoredValues storedValues) {
        long timeMs = 0;
        if (timeGenerator != null) {
            final Long val = Millis.cutOff(timeGenerator.eval(storedValues, null));
            if (val != null) {
                timeMs = val;
            }
        }
        return timeMs;
    }
}
