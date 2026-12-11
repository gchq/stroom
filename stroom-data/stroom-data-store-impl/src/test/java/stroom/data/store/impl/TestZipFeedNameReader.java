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

package stroom.data.store.impl;

import stroom.data.shared.StreamTypeNames;
import stroom.data.store.api.OutputStreamProvider;
import stroom.data.store.api.SegmentOutputStream;
import stroom.data.store.api.Store;
import stroom.data.store.api.Target;
import stroom.feed.api.FeedProperties;
import stroom.feed.api.VolumeGroupNameProvider;
import stroom.meta.api.AttributeMap;
import stroom.meta.api.MetaProperties;
import stroom.meta.api.MetaService;
import stroom.meta.api.StandardHeaderArguments;
import stroom.meta.shared.Meta;
import stroom.receive.common.StreamTargetStreamHandlers;
import stroom.receive.common.StroomStreamProcessor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;

class TestZipFeedNameReader {

    private static final String DEFAULT_FEED = "DEFAULT_FEED";

    @TempDir
    private Path tempDir;

    @Test
    void testMetaOnly() throws IOException {
        final Path zip = createZip(Map.of(
                "001.meta", "Feed:META_FEED\n",
                "001.dat", "DATA"));

        assertThat(ZipFeedNameReader.readFeedNames(zip, DEFAULT_FEED))
                .containsExactly("META_FEED");
    }

    @Test
    void testManifestOnly() throws IOException {
        final Path zip = createZip(Map.of(
                "001.mf", "Feed:MANIFEST_FEED\n",
                "001.dat", "DATA"));

        assertThat(ZipFeedNameReader.readFeedNames(zip, DEFAULT_FEED))
                .containsExactly("MANIFEST_FEED");
    }

    @Test
    void testMetaWinsOverManifest() throws IOException {
        final Path zip = createZip(Map.of(
                "001.mf", "Feed:MANIFEST_FEED\n",
                "001.meta", "Feed:META_FEED\n",
                "001.dat", "DATA"));

        assertThat(ZipFeedNameReader.readFeedNames(zip, DEFAULT_FEED))
                .containsExactly("META_FEED");
    }

    @Test
    void testManifestUsedWhenMetaHasNoFeed() throws IOException {
        final Path zip = createZip(Map.of(
                "001.mf", "Feed:MANIFEST_FEED\n",
                "001.meta", "Foo:Bar\n",
                "001.dat", "DATA"));

        assertThat(ZipFeedNameReader.readFeedNames(zip, DEFAULT_FEED))
                .containsExactly("MANIFEST_FEED");
    }

    @Test
    void testDefaultWhenMetaHasNoFeed() throws IOException {
        final Path zip = createZip(Map.of(
                "001.meta", "Foo:Bar\n",
                "001.dat", "DATA"));

        assertThat(ZipFeedNameReader.readFeedNames(zip, DEFAULT_FEED))
                .containsExactly(DEFAULT_FEED);
    }

    @Test
    void testDefaultWhenNoMetaOrManifest() throws IOException {
        final Path zip = createZip(Map.of(
                "001.dat", "DATA"));

        assertThat(ZipFeedNameReader.readFeedNames(zip, DEFAULT_FEED))
                .containsExactly(DEFAULT_FEED);
    }

    @Test
    void testFeedKeyIsCaseInsensitive() throws IOException {
        final Path zip = createZip(Map.of(
                "001.meta", "fEeD:META_FEED\n",
                "001.dat", "DATA"));

        assertThat(ZipFeedNameReader.readFeedNames(zip, DEFAULT_FEED))
                .containsExactly("META_FEED");
    }

    @Test
    void testMultipleFeedsAreDistinctAndSorted() throws IOException {
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("001.meta", "Feed:FEED_C\n");
        entries.put("001.dat", "DATA");
        entries.put("002.meta", "Feed:FEED_A\n");
        entries.put("002.dat", "DATA");
        entries.put("003.meta", "Feed:FEED_C\n");
        entries.put("003.dat", "DATA");
        entries.put("004.mf", "Feed:FEED_B\n");
        entries.put("004.dat", "DATA");
        final Path zip = createZip(entries);

        assertThat(ZipFeedNameReader.readFeedNames(zip, DEFAULT_FEED))
                .containsExactly("FEED_A", "FEED_B", "FEED_C");
    }

    @Test
    void testStreamWithNoMetaKeepsPreviousFeed() throws IOException {
        // StreamTargetStreamHandler only changes feed when it reads a .meta/.manifest, so
        // stream 002 goes into FEED_A, not the default feed.
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("001.meta", "Feed:FEED_A\n");
        entries.put("001.dat", "DATA");
        entries.put("002.dat", "DATA");
        final Path zip = createZip(entries);

        assertThat(ZipFeedNameReader.readFeedNames(zip, DEFAULT_FEED))
                .containsExactly("FEED_A");
    }

    @Test
    void testEmptyZip() throws IOException {
        final Path zip = createZip(Map.of());

        assertThat(ZipFeedNameReader.readFeedNames(zip, DEFAULT_FEED))
                .isEmpty();
    }

    @Test
    void testNotAZip() throws IOException {
        final Path file = tempDir.resolve("not_a.zip");
        Files.writeString(file, "This is not a zip");

        assertThatThrownBy(() -> ZipFeedNameReader.readFeedNames(file, DEFAULT_FEED))
                .isInstanceOf(IOException.class);
    }

    @Test
    void testNullDefaultFeed() throws IOException {
        final Path zip = createZip(Map.of(
                "001.dat", "DATA"));

        assertThatThrownBy(() -> ZipFeedNameReader.readFeedNames(zip, null))
                .isInstanceOf(NullPointerException.class);
    }

    /// The reader has to choose the same feeds as `StreamTargetStreamHandler` does when it writes
    /// the zip, otherwise the zip's feeds aren't checked properly before the upload.
    @ParameterizedTest(name = "{0}")
    @MethodSource("zipsForHandlerComparison")
    void testReaderMatchesHandler(final String description,
                                  final Map<String, String> entries) throws IOException {
        final Path zip = createZip(entries);

        final Set<String> readerFeedNames = ZipFeedNameReader.readFeedNames(zip, DEFAULT_FEED);
        final Set<String> handlerFeedNames = writeZipFeedNames(zip);

        assertThat(readerFeedNames)
                .isEqualTo(handlerFeedNames);
    }

    static Stream<Arguments> zipsForHandlerComparison() {
        return Stream.of(
                Arguments.of("meta only", orderedMap(
                        "001.meta", "Feed:META_FEED\n",
                        "001.dat", "DATA")),
                Arguments.of("manifest only", orderedMap(
                        "001.mf", "Feed:MANIFEST_FEED\n",
                        "001.dat", "DATA")),
                Arguments.of("meta wins over manifest", orderedMap(
                        "001.mf", "Feed:MANIFEST_FEED\n",
                        "001.meta", "Feed:META_FEED\n",
                        "001.dat", "DATA")),
                Arguments.of("manifest used when meta has no feed", orderedMap(
                        "001.mf", "Feed:MANIFEST_FEED\n",
                        "001.meta", "Foo:Bar\n",
                        "001.dat", "DATA")),
                Arguments.of("default when meta has no feed", orderedMap(
                        "001.meta", "Foo:Bar\n",
                        "001.dat", "DATA")),
                Arguments.of("default when no meta or manifest", orderedMap(
                        "001.dat", "DATA")),
                Arguments.of("stream with no meta keeps previous feed", orderedMap(
                        "001.meta", "Feed:FEED_A\n",
                        "001.dat", "DATA",
                        "002.dat", "DATA")),
                Arguments.of("several feeds", orderedMap(
                        "001.meta", "Feed:FEED_C\n",
                        "001.dat", "DATA",
                        "002.meta", "Feed:FEED_A\n",
                        "002.dat", "DATA",
                        "003.mf", "Feed:FEED_B\n",
                        "003.dat", "DATA",
                        "004.meta", "Foo:Bar\n",
                        "004.dat", "DATA")),
                Arguments.of("empty zip", orderedMap()));
    }

    /// Writes a zip in the same way as an upload that uses the zip's feeds.
    ///
    /// @return The names of the feeds that streams were opened for.
    private Set<String> writeZipFeedNames(final Path zip) {
        final AttributeMap attributeMap = new AttributeMap(false);
        attributeMap.put(StandardHeaderArguments.FEED, DEFAULT_FEED);
        attributeMap.put(StandardHeaderArguments.COMPRESSION, StandardHeaderArguments.COMPRESSION_ZIP);

        final Set<String> feedNames = new TreeSet<>();
        createStreamHandlers().handle(
                DEFAULT_FEED,
                StreamTypeNames.RAW_EVENTS,
                attributeMap,
                feedNames::add,
                Set.of(),
                handler -> new StroomStreamProcessor(attributeMap, handler, ignored -> {
                }).processZipFile(zip));
        return feedNames;
    }

    private static StreamTargetStreamHandlers createStreamHandlers() {
        final MetaService metaService = Mockito.mock(MetaService.class);
        Mockito.when(metaService.getTypes())
                .thenReturn(Set.of(StreamTypeNames.RAW_EVENTS));

        final AtomicLong nextId = new AtomicLong(1);
        final Store store = Mockito.mock(Store.class);
        Mockito.when(store.openTarget(any(MetaProperties.class), any()))
                .thenAnswer(invocation -> {
                    final MetaProperties metaProperties = invocation.getArgument(0);
                    return createTarget(nextId.getAndIncrement(), metaProperties.getFeedName());
                });

        return new StreamTargetStreamHandlers(
                store,
                Mockito.mock(FeedProperties.class),
                metaService,
                null,
                Mockito.mock(VolumeGroupNameProvider.class));
    }

    private static Target createTarget(final long id, final String feedName) {
        final OutputStreamProvider outputStreamProvider = Mockito.mock(OutputStreamProvider.class);
        Mockito.when(outputStreamProvider.get())
                .thenAnswer(invocation -> Mockito.mock(SegmentOutputStream.class));
        Mockito.lenient()
                .when(outputStreamProvider.get(anyString()))
                .thenAnswer(invocation -> Mockito.mock(SegmentOutputStream.class));

        final Target target = Mockito.mock(Target.class);
        Mockito.when(target.getMeta())
                .thenReturn(Meta.builder()
                        .id(id)
                        .feedName(feedName)
                        .build());
        Mockito.when(target.next())
                .thenReturn(outputStreamProvider);
        return target;
    }

    private static Map<String, String> orderedMap(final String... keysAndValues) {
        final Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put(keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }

    private Path createZip(final Map<String, String> entries) throws IOException {
        final Path zip = Files.createTempFile(tempDir, "test", ".zip");
        try (final OutputStream outputStream = Files.newOutputStream(zip);
                final ZipOutputStream zipOutputStream = new ZipOutputStream(outputStream)) {
            for (final Map.Entry<String, String> entry : entries.entrySet()) {
                zipOutputStream.putNextEntry(new ZipEntry(entry.getKey()));
                zipOutputStream.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zipOutputStream.closeEntry();
            }
        }
        return zip;
    }
}
