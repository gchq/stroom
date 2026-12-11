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

package stroom.receive;


import stroom.data.shared.StreamTypeNames;
import stroom.data.store.mock.MockStore;
import stroom.data.zip.StroomZipFileType;
import stroom.docref.DocRef;
import stroom.feed.api.FeedProperties;
import stroom.feed.api.FeedStore;
import stroom.feed.api.VolumeGroupNameProvider;
import stroom.feed.shared.FeedDoc;
import stroom.meta.api.AttributeMap;
import stroom.meta.api.MetaService;
import stroom.meta.api.StandardHeaderArguments;
import stroom.receive.common.ProgressHandler;
import stroom.receive.common.StreamHandler;
import stroom.receive.common.StreamTargetStreamHandlers;
import stroom.receive.common.StroomStreamProcessor;
import stroom.test.AbstractProcessIntegrationTest;
import stroom.test.common.util.test.FileSystemTestUtil;
import stroom.util.shared.PermissionException;

import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestStreamTargetStreamHandler extends AbstractProcessIntegrationTest {

    @Inject
    private MockStore streamStore;
    @Inject
    private FeedProperties feedProperties;
    @Inject
    private FeedStore feedStore;
    @Inject
    private MetaService metaService;
    @Inject
    private VolumeGroupNameProvider volumeGroupNameProvider;

    /**
     * This test is used to check that feeds that are set to be reference feeds
     * do not aggregate streams.
     *
     * @throws IOException
     */
    @Test
    void testReferenceNonAggregation() {
        streamStore.clear();

        final String feedName = FileSystemTestUtil.getUniqueTestString();
        final DocRef feedRef = feedStore.createDocument(feedName);
        final FeedDoc feedDoc = feedStore.readDocument(feedRef).copy().reference(true).build();
        feedStore.writeDocument(feedDoc);

        final AttributeMap attributeMap = new AttributeMap();
//        attributeMap.put(StandardHeaderArguments.FEED, feedName);
//        attributeMap.put(StandardHeaderArguments.TYPE, StreamTypeNames.RAW_REFERENCE);

        final StreamTargetStreamHandlers streamTargetStreamHandlers = new StreamTargetStreamHandlers(
                streamStore,
                feedProperties,
                metaService,
                null,
                volumeGroupNameProvider);
        final ProgressHandler progressHandler = new ProgressHandler("Test");
        streamTargetStreamHandlers.handle(feedName, StreamTypeNames.RAW_EVENTS, attributeMap, handler -> {
            try {
                handler.addEntry("1" + StroomZipFileType.META.getDotExtension(),
                        new ByteArrayInputStream(new byte[0]), progressHandler);
                handler.addEntry("1" + StroomZipFileType.CONTEXT.getDotExtension(),
                        new ByteArrayInputStream(new byte[0]), progressHandler);
                handler.addEntry("1" + StroomZipFileType.DATA.getDotExtension(),
                        new ByteArrayInputStream(new byte[0]), progressHandler);
                handler.addEntry("2" + StroomZipFileType.META.getDotExtension(),
                        new ByteArrayInputStream(new byte[0]), progressHandler);
                handler.addEntry("2" + StroomZipFileType.CONTEXT.getDotExtension(),
                        new ByteArrayInputStream(new byte[0]), progressHandler);
                handler.addEntry("2" + StroomZipFileType.DATA.getDotExtension(),
                        new ByteArrayInputStream(new byte[0]), progressHandler);
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });

        assertThat(streamStore.getStreamStoreCount()).isEqualTo(2);
    }

    /**
     * This test is used to check that separate streams are created if the feed
     * changes.
     *
     * @throws IOException
     */
    @Test
    void testFeedChange() {
        streamStore.clear();

        final String feedName1 = FileSystemTestUtil.getUniqueTestString();
        final AttributeMap attributeMap1 = new AttributeMap();
        attributeMap1.put(StandardHeaderArguments.FEED, feedName1);
        attributeMap1.put(StandardHeaderArguments.TYPE, StreamTypeNames.RAW_EVENTS);

        final String feedName2 = FileSystemTestUtil.getUniqueTestString();
        final AttributeMap attributeMap2 = new AttributeMap();
        attributeMap2.put(StandardHeaderArguments.FEED, feedName2);
        attributeMap2.put(StandardHeaderArguments.TYPE, StreamTypeNames.RAW_EVENTS);

        final ProgressHandler progressHandler = new ProgressHandler("Test");
        final StreamTargetStreamHandlers streamTargetStreamHandlers = new StreamTargetStreamHandlers(
                streamStore,
                feedProperties,
                metaService,
                null,
                volumeGroupNameProvider);
        streamTargetStreamHandlers.handle(feedName1, StreamTypeNames.RAW_EVENTS, attributeMap1, handler -> {
            try {
                handler.addEntry("1" + StroomZipFileType.META.getDotExtension(),
                        new ByteArrayInputStream(new byte[0]), progressHandler);
                handler.addEntry("1" + StroomZipFileType.CONTEXT.getDotExtension(),
                        new ByteArrayInputStream(new byte[0]), progressHandler);
                handler.addEntry("1" + StroomZipFileType.DATA.getDotExtension(),
                        new ByteArrayInputStream(new byte[0]), progressHandler);
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });

        streamTargetStreamHandlers.handle(feedName2, StreamTypeNames.RAW_EVENTS, attributeMap2, handler -> {
            try {
                handler.addEntry("2" + StroomZipFileType.META.getDotExtension(),
                        new ByteArrayInputStream(new byte[0]), progressHandler);
                handler.addEntry("2" + StroomZipFileType.CONTEXT.getDotExtension(),
                        new ByteArrayInputStream(new byte[0]), progressHandler);
                handler.addEntry("2" + StroomZipFileType.DATA.getDotExtension(),
                        new ByteArrayInputStream(new byte[0]), progressHandler);
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });

        assertThat(streamStore.getStreamStoreCount()).isEqualTo(2);
    }

    /**
     * This test is used to check that streams are aggregated if the feed is not
     * reference.
     */
    @Test
    void testFeedAggregation() {
        streamStore.clear();

        final String feedName = FileSystemTestUtil.getUniqueTestString();
        final AttributeMap attributeMap = new AttributeMap();
        attributeMap.put(StandardHeaderArguments.FEED, feedName);
        attributeMap.put(StandardHeaderArguments.TYPE, StreamTypeNames.RAW_EVENTS);

        final ProgressHandler progressHandler = new ProgressHandler("Test");
        final StreamTargetStreamHandlers streamTargetStreamHandlers = new StreamTargetStreamHandlers(
                streamStore,
                feedProperties,
                metaService,
                null,
                volumeGroupNameProvider);
        streamTargetStreamHandlers.handle(feedName, StreamTypeNames.RAW_EVENTS, attributeMap, handler -> {
            try {
                handler.addEntry("1" + StroomZipFileType.META.getDotExtension(),
                        new ByteArrayInputStream(new byte[0]), progressHandler);
                handler.addEntry("1" + StroomZipFileType.CONTEXT.getDotExtension(),
                        new ByteArrayInputStream(new byte[0]), progressHandler);
                handler.addEntry("1" + StroomZipFileType.DATA.getDotExtension(),
                        new ByteArrayInputStream(new byte[0]), progressHandler);
                handler.addEntry("2" + StroomZipFileType.META.getDotExtension(),
                        new ByteArrayInputStream(new byte[0]), progressHandler);
                handler.addEntry("2" + StroomZipFileType.CONTEXT.getDotExtension(),
                        new ByteArrayInputStream(new byte[0]), progressHandler);
                handler.addEntry("2" + StroomZipFileType.DATA.getDotExtension(),
                        new ByteArrayInputStream(new byte[0]), progressHandler);
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });

        assertThat(streamStore.getStreamStoreCount()).isEqualTo(1);
    }

    /// Check that the feed in the global attribute map wins over the feed in a
    /// `.meta` entry when the map is set to override embedded meta.
    @Test
    void testOverrideEmbeddedMeta_meta() {
        assertOverrideEmbeddedFeed(StroomZipFileType.META);
    }

    /// Check that the feed in the global attribute map wins over the feed in a
    /// `.mf` (manifest) entry when the map is set to override embedded meta.
    @Test
    void testOverrideEmbeddedMeta_manifest() {
        assertOverrideEmbeddedFeed(StroomZipFileType.MANIFEST);
    }

    /// Check that the feed in a `.meta` entry wins over the feed in the global
    /// attribute map when the map is not set to override embedded meta.
    @Test
    void testNoOverrideEmbeddedMeta() {
        streamStore.clear();

        final String selectedFeedName = FileSystemTestUtil.getUniqueTestString();
        final String embeddedFeedName = FileSystemTestUtil.getUniqueTestString();
        final AttributeMap attributeMap = new AttributeMap(false);
        attributeMap.put(StandardHeaderArguments.FEED, selectedFeedName);
        attributeMap.put(StandardHeaderArguments.TYPE, StreamTypeNames.RAW_EVENTS);

        addEntries(selectedFeedName, attributeMap, StroomZipFileType.META, embeddedFeedName);

        assertThat(streamStore.getStreamStoreCount())
                .isEqualTo(1);
        assertThat(streamStore.getLastMeta().getFeedName())
                .isEqualTo(embeddedFeedName);
    }

    /// A feed that the validator rejects must not have a stream opened for it, so nothing is
    /// written to it and it isn't added to the meta store's feeds.
    @Test
    void testFeedNameValidatorRejectsEmbeddedFeed() {
        streamStore.clear();

        final String selectedFeedName = FileSystemTestUtil.getUniqueTestString();
        final String embeddedFeedName = FileSystemTestUtil.getUniqueTestString();
        final AttributeMap attributeMap = new AttributeMap(false);
        attributeMap.put(StandardHeaderArguments.FEED, selectedFeedName);

        assertThatThrownBy(() -> createStreamTargetStreamHandlers().handle(
                selectedFeedName,
                StreamTypeNames.RAW_EVENTS,
                attributeMap,
                rejectFeed(embeddedFeedName),
                Set.of(),
                handler -> addEntry(handler, "1.meta", StandardHeaderArguments.FEED + ":" + embeddedFeedName)))
                .isInstanceOf(PermissionException.class)
                .hasMessageContaining(embeddedFeedName);

        assertThat(streamStore.getStreamStoreCount())
                .isZero();
        assertThat(streamStore.getLastMeta())
                .isNull();
        assertThat(metaService.getFeeds())
                .doesNotContain(embeddedFeedName);
    }

    /// The same as [#testFeedNameValidatorRejectsEmbeddedFeed()] but for a zip that is read as a
    /// stream, e.g. a file uploaded with `Compression: ZIP` set. The validator must still be called,
    /// as nothing checks the zip's feeds before it is read.
    @Test
    void testFeedNameValidatorRejectsFeedInZipStream() throws IOException {
        streamStore.clear();

        final String selectedFeedName = FileSystemTestUtil.getUniqueTestString();
        final String embeddedFeedName = FileSystemTestUtil.getUniqueTestString();
        final AttributeMap attributeMap = new AttributeMap(false);
        attributeMap.put(StandardHeaderArguments.FEED, selectedFeedName);
        attributeMap.put(StandardHeaderArguments.COMPRESSION, StandardHeaderArguments.COMPRESSION_ZIP);

        // A stream size in the .meta lets it be sent before the data, so it can change the feed.
        final byte[] zip = createZip(
                "001.meta", StandardHeaderArguments.FEED + ":" + embeddedFeedName + "\n"
                            + StandardHeaderArguments.STREAM_SIZE + ":4\n",
                "001.dat", "DATA");

        final ProgressHandler progressHandler = new ProgressHandler("Test");
        assertThatThrownBy(() -> createStreamTargetStreamHandlers().handle(
                selectedFeedName,
                StreamTypeNames.RAW_EVENTS,
                attributeMap,
                rejectFeed(embeddedFeedName),
                Set.of(),
                handler -> new StroomStreamProcessor(attributeMap, handler, progressHandler)
                        .processInputStream(new ByteArrayInputStream(zip), "Upload")))
                .hasMessageContaining(embeddedFeedName);

        assertThat(streamStore.getStreamStoreCount())
                .isZero();
        assertThat(metaService.getFeeds())
                .doesNotContain(embeddedFeedName);
    }

    /// Keys that always override must replace the values in a `.meta` entry, even though the
    /// rest of the `.meta` entry, including its feed, wins over the global attributes.
    @Test
    void testAlwaysOverrideKeys() {
        streamStore.clear();

        final String selectedFeedName = FileSystemTestUtil.getUniqueTestString();
        final String embeddedFeedName = FileSystemTestUtil.getUniqueTestString();
        final AttributeMap attributeMap = new AttributeMap(false);
        attributeMap.put(StandardHeaderArguments.FEED, selectedFeedName);
        attributeMap.put("UploadedBy", "server.user");
        attributeMap.put("Foo", "FromServer");

        createStreamTargetStreamHandlers().handle(
                selectedFeedName,
                StreamTypeNames.RAW_EVENTS,
                attributeMap,
                feedName -> {
                },
                // Case is ignored.
                Set.of("uploadedby"),
                handler -> {
                    addEntry(handler, "1.meta", StandardHeaderArguments.FEED + ":" + embeddedFeedName + "\n"
                                                + "UploadedBy:someone.else\n"
                                                + "Foo:FromZip\n");
                    addEntry(handler, "1.dat", "DATA");
                });

        assertThat(streamStore.getLastMeta().getFeedName())
                .isEqualTo(embeddedFeedName);
        final String storedMeta = new String(
                streamStore.getFileData().get(streamStore.getLastMeta().getId()).get(StreamTypeNames.META),
                StandardCharsets.UTF_8);
        assertThat(storedMeta)
                .contains("UploadedBy:server.user")
                .contains("Foo:FromZip")
                .doesNotContain("someone.else")
                .doesNotContain("FromServer");
    }

    private StreamTargetStreamHandlers createStreamTargetStreamHandlers() {
        return new StreamTargetStreamHandlers(
                streamStore,
                feedProperties,
                metaService,
                null,
                volumeGroupNameProvider);
    }

    private static Consumer<String> rejectFeed(final String rejectedFeedName) {
        return feedName -> {
            if (rejectedFeedName.equals(feedName)) {
                throw new PermissionException(null, "You do not have permission to update feed " + feedName);
            }
        };
    }

    private static void addEntry(final StreamHandler handler,
                                 final String entryName,
                                 final String content) {
        try {
            handler.addEntry(entryName,
                    new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)),
                    new ProgressHandler("Test"));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static byte[] createZip(final String... namesAndContents) throws IOException {
        final ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();
        try (final ZipOutputStream zipOutputStream = new ZipOutputStream(byteArrayOutputStream)) {
            for (int i = 0; i < namesAndContents.length; i += 2) {
                zipOutputStream.putNextEntry(new ZipEntry(namesAndContents[i]));
                zipOutputStream.write(namesAndContents[i + 1].getBytes(StandardCharsets.UTF_8));
                zipOutputStream.closeEntry();
            }
        }
        return byteArrayOutputStream.toByteArray();
    }

    private void assertOverrideEmbeddedFeed(final StroomZipFileType embeddedMetaType) {
        streamStore.clear();

        final String selectedFeedName = FileSystemTestUtil.getUniqueTestString();
        final String embeddedFeedName = FileSystemTestUtil.getUniqueTestString();
        final AttributeMap attributeMap = new AttributeMap(true);
        attributeMap.put(StandardHeaderArguments.FEED, selectedFeedName);
        attributeMap.put(StandardHeaderArguments.TYPE, StreamTypeNames.RAW_EVENTS);

        addEntries(selectedFeedName, attributeMap, embeddedMetaType, embeddedFeedName);

        assertThat(streamStore.getStreamStoreCount())
                .isEqualTo(1);
        assertThat(streamStore.getLastMeta().getFeedName())
                .isEqualTo(selectedFeedName);
    }

    private void addEntries(final String feedName,
                            final AttributeMap attributeMap,
                            final StroomZipFileType embeddedMetaType,
                            final String embeddedFeedName) {
        final byte[] embeddedMeta = (StandardHeaderArguments.FEED + ":" + embeddedFeedName + "\n")
                .getBytes(StandardCharsets.UTF_8);

        final ProgressHandler progressHandler = new ProgressHandler("Test");
        final StreamTargetStreamHandlers streamTargetStreamHandlers = new StreamTargetStreamHandlers(
                streamStore,
                feedProperties,
                metaService,
                null,
                volumeGroupNameProvider);
        streamTargetStreamHandlers.handle(feedName, StreamTypeNames.RAW_EVENTS, attributeMap, handler -> {
            try {
                handler.addEntry("1" + embeddedMetaType.getDotExtension(),
                        new ByteArrayInputStream(embeddedMeta), progressHandler);
                handler.addEntry("1" + StroomZipFileType.DATA.getDotExtension(),
                        new ByteArrayInputStream("DATA".getBytes(StandardCharsets.UTF_8)), progressHandler);
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }
}
