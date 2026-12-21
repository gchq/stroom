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

import stroom.lmdb.segment.SegmentInputStream;
import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.RefDataValueSegmentConsumer;

import com.sun.xml.fastinfoset.sax.SAXDocumentParser;
import net.sf.saxon.event.PipelineConfiguration;
import net.sf.saxon.event.Receiver;
import org.jvnet.fastinfoset.FastInfosetException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.lang.foreign.MemorySegment;

public class FastInfosetSegmentConsumer implements RefDataValueSegmentConsumer {

    private static final Logger LOGGER = LoggerFactory.getLogger(FastInfosetSegmentConsumer.class);

    private final SAXDocumentParser saxDocumentParser;

    public FastInfosetSegmentConsumer(final Receiver receiver,
                                         final PipelineConfiguration pipelineConfiguration) {

        final FastInfosetContentHandler fastInfosetContentHandler = new FastInfosetContentHandler();
        fastInfosetContentHandler.setPipelineConfiguration(pipelineConfiguration);
        fastInfosetContentHandler.setReceiver(receiver);

        saxDocumentParser = new SAXDocumentParser();
        saxDocumentParser.setContentHandler(fastInfosetContentHandler);
    }

    @Override
    public void consumeBytes(final MemorySegment bytes) {
        LOGGER.trace("consumeBytes()");
        try (final SegmentInputStream inputStream = new SegmentInputStream(bytes)) {
            // do the parsing which will output to the tinyBuilder
            saxDocumentParser.parse(inputStream);
        } catch (final IOException | FastInfosetException | SAXException e) {
            throw new RuntimeException("Error parsing fastInfoset bytes, "
                                       + Segments.info(bytes) + " "
                                       + e.getMessage(), e);
        }
        saxDocumentParser.reset();
    }


    // --------------------------------------------------------------------------------


    public static class Factory implements RefDataValueSegmentConsumer.Factory {

        @Override
        public RefDataValueSegmentConsumer create(
                final Receiver receiver,
                final PipelineConfiguration pipelineConfiguration) {

            return new FastInfosetSegmentConsumer(receiver, pipelineConfiguration);
        }
    }
}
