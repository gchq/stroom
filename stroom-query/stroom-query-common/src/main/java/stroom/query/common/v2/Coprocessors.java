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

package stroom.query.common.v2;

import stroom.docref.DocRef;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.ValuesConsumer;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.query.language.functions.ref.LeftOut;

import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;

import java.util.Set;
import java.util.function.BiConsumer;

public interface Coprocessors extends ValuesConsumer {

    void readPayloads(Input input);

    void writePayloads(Output output);

    ErrorConsumer getErrorConsumer();

    ExpressionContext getExpressionContext();

    @Override
    default LeftOut getLeftOut() {
        final ExpressionContext expressionContext = getExpressionContext();
        return expressionContext == null
                ? null
                : expressionContext.getLeftOut();
    }

    Coprocessor get(int coprocessorId);

    boolean isPresent();

    FieldIndex getFieldIndex();

    void forEachExtractionCoprocessor(BiConsumer<DocRef, Set<Coprocessor>> consumer);

    long getByteSize();
}
