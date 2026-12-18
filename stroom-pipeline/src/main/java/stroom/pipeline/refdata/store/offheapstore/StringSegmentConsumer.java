/*
 * Copyright 2018 Crown Copyright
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

package stroom.pipeline.refdata.store.offheapstore;

import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.RefDataValueSegmentConsumer;
import stroom.pipeline.refdata.store.offheapstore.serdes.StringValueSerde;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import net.sf.saxon.event.PipelineConfiguration;
import net.sf.saxon.event.Receiver;
import net.sf.saxon.event.ReceiverOptions;
import net.sf.saxon.trans.XPathException;

import java.lang.foreign.MemorySegment;

public class StringSegmentConsumer implements RefDataValueSegmentConsumer {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(StringSegmentConsumer.class);

    private final Receiver receiver;

    StringSegmentConsumer(final Receiver receiver) {
        this.receiver = receiver;
    }

    @Override
    public void consumeBytes(final MemorySegment bytes) {
        LOGGER.trace("consumeBytes()");

        // we should only be consuming string type values
        final String str = StringValueSerde.extractValue(bytes);

        LOGGER.trace(() -> LogUtil.message("str {}, bytes {}",
                str, Segments.info(bytes)));

        try {
            // For a bitmap lookup characters() is called once per matched bit position; the
            // space delimiting of those values is done by the receiver.
            receiver.characters(str, RefDataValueProxyConsumer.NULL_LOCATION, ReceiverOptions.WHOLE_TEXT_NODE);
        } catch (final XPathException e) {
            throw new RuntimeException(LogUtil.message("Error passing string {} to receiver", str), e);
        }
    }


    // --------------------------------------------------------------------------------


    public static class Factory implements RefDataValueSegmentConsumer.Factory {

        @Override
        public RefDataValueSegmentConsumer create(final Receiver receiver,
                                                     final PipelineConfiguration pipelineConfiguration) {
            return new StringSegmentConsumer(receiver);
        }
    }
}
