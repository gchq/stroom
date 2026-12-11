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

package stroom.data.store.upload;


import stroom.data.shared.StreamTypeNames;
import stroom.data.shared.UploadDataRequest;
import stroom.data.shared.UploadFeedSource;
import stroom.data.store.api.DataService;
import stroom.data.store.api.InputStreamProvider;
import stroom.data.store.api.OutputStreamProvider;
import stroom.data.store.api.Source;
import stroom.data.store.api.Store;
import stroom.data.store.api.Target;
import stroom.data.store.impl.DataDownloadSettings;
import stroom.data.store.impl.DataDownloadTaskHandler;
import stroom.data.store.impl.DataUploadTaskHandler;
import stroom.data.zip.StroomZipFile;
import stroom.data.zip.StroomZipFileType;
import stroom.feed.api.FeedStore;
import stroom.meta.api.MetaProperties;
import stroom.meta.api.MetaService;
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaExpressionUtil;
import stroom.meta.shared.Status;
import stroom.resource.api.ResourceStore;
import stroom.task.api.TaskManager;
import stroom.test.AbstractCoreIntegrationTest;
import stroom.test.CommonTestScenarioCreator;
import stroom.test.common.util.test.FileSystemTestUtil;
import stroom.util.io.StreamUtil;
import stroom.util.shared.ResourceKey;
import stroom.util.string.StringIdUtil;

import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestStreamUploadDownloadTaskHandler extends AbstractCoreIntegrationTest {

    // Most of these tests upload to feeds that have no feed document, so don't check the feeds.
    private static final Consumer<String> ANY_FEED = feedName -> {
    };

    @Inject
    private CommonTestScenarioCreator commonTestScenarioCreator;
    @Inject
    private Store streamStore;
    @Inject
    private MetaService metaService;
    @Inject
    private TaskManager taskManager;
    @Inject
    private DataUploadTaskHandler dataUploadTaskHandler;
    @Inject
    private DataDownloadTaskHandler dataDownloadTaskHandler;
    @Inject
    private DataService dataService;
    @Inject
    private FeedStore feedStore;
    @Inject
    private ResourceStore resourceStore;

    @Test
    void testDownload() throws IOException {
        final int entryCount = 2;

        final String feedName = FileSystemTestUtil.getUniqueTestString();
        for (int i = 1; i <= entryCount; i++) {
            commonTestScenarioCreator.createSample2LineRawFile(feedName, StreamTypeNames.RAW_EVENTS);
        }

        final FindMetaCriteria findMetaCriteria = new FindMetaCriteria();
        findMetaCriteria.setExpression(MetaExpressionUtil.createFeedExpression(feedName));

        assertThat(metaService.find(findMetaCriteria).size()).isEqualTo(entryCount);

        final Path file = Files.createTempFile(getCurrentTestDir(), "TestStreamDownloadTaskHandler", ".zip");
        final DataDownloadSettings streamDownloadSettings = new DataDownloadSettings();

        String format = file.getFileName().toString();
        format = format.substring(0, format.indexOf("."));
        dataDownloadTaskHandler.downloadData(findMetaCriteria, getCurrentTestDir(), format, streamDownloadSettings);

        assertThat(metaService.find(findMetaCriteria).size()).isEqualTo(entryCount);

        try (final StroomZipFile stroomZipFile = new StroomZipFile(file)) {
            for (int i = 1; i <= entryCount; i++) {
                final String baseName = StringIdUtil.idToString(i);
                assertThat(stroomZipFile.containsEntry(baseName, StroomZipFileType.MANIFEST)).isTrue();
                assertThat(stroomZipFile.containsEntry(baseName, StroomZipFileType.DATA)).isTrue();
                assertThat(stroomZipFile.containsEntry(baseName, StroomZipFileType.CONTEXT)).isFalse();
                assertThat(stroomZipFile.containsEntry(baseName, StroomZipFileType.META)).isFalse();
            }
        }

        dataUploadTaskHandler.uploadData("test.zip", file, feedName,
                StreamTypeNames.RAW_EVENTS, null, null, UploadFeedSource.SELECTED_FEED, ANY_FEED);

        assertThat(metaService.find(findMetaCriteria).size()).isEqualTo(entryCount + 1);
    }

    @Test
    void testUploadFlatFile() throws IOException {
        final String feedName = FileSystemTestUtil.getUniqueTestString();
        final FindMetaCriteria findMetaCriteria = new FindMetaCriteria();
        findMetaCriteria.setExpression(MetaExpressionUtil.createFeedExpression(feedName));

        final Path file = Files.createTempFile(getCurrentTestDir(), "TestStreamDownloadTaskHandler", ".dat");
        Files.write(file, "TEST".getBytes());

        dataUploadTaskHandler.uploadData("test.dat", file, feedName,
                StreamTypeNames.RAW_EVENTS, null, "Foo:One\nBar:Two\n", UploadFeedSource.SELECTED_FEED, ANY_FEED);

        assertThat(metaService.find(findMetaCriteria).size()).isEqualTo(1);
    }

    @Test
    void testDownloadNestedComplex() throws IOException {
        final Path file = Files.createTempFile(getCurrentTestDir(), "TestStreamDownloadTaskHandler", ".zip");
        final String feedName = FileSystemTestUtil.getUniqueTestString();

        final MetaProperties metaProperties = MetaProperties.builder()
                .feedName(feedName)
                .typeName(StreamTypeNames.RAW_EVENTS)
                .build();
        final Meta originalMeta;

        try (final Target streamTarget = streamStore.openTarget(metaProperties)) {
            originalMeta = streamTarget.getMeta();

            for (int i = 1; i <= 2; i++) {
                try (final OutputStreamProvider outputStreamProvider = streamTarget.next()) {
                    try (final OutputStream outputStream = outputStreamProvider.get()) {
                        outputStream.write(("DATA" + i).getBytes(StreamUtil.DEFAULT_CHARSET));
                    }

                    try (final OutputStream outputStream = outputStreamProvider.get(StreamTypeNames.META)) {
                        outputStream.write(("META:" + i + "\nX:" + i + "\n").getBytes(StreamUtil.DEFAULT_CHARSET));
                    }

                    try (final OutputStream outputStream = outputStreamProvider.get(StreamTypeNames.CONTEXT)) {
                        outputStream.write(("CONTEXT" + i).getBytes(StreamUtil.DEFAULT_CHARSET));
                    }
                }
            }
        }

        final FindMetaCriteria findMetaCriteria = new FindMetaCriteria();
        findMetaCriteria.setExpression(MetaExpressionUtil.createFeedExpression(feedName));
        final DataDownloadSettings streamDownloadSettings = new DataDownloadSettings();

        assertThat(metaService.find(findMetaCriteria).size()).isEqualTo(1);

        String format = file.getFileName().toString();
        format = format.substring(0, format.indexOf("."));
        dataDownloadTaskHandler.downloadData(findMetaCriteria, getCurrentTestDir(), format, streamDownloadSettings);

        try (final StroomZipFile stroomZipFile = new StroomZipFile(file)) {
            assertThat(stroomZipFile.containsEntry("001_1", StroomZipFileType.MANIFEST)).isTrue();
            assertThat(stroomZipFile.containsEntry("001_1", StroomZipFileType.META)).isTrue();
            assertThat(stroomZipFile.containsEntry("001_1", StroomZipFileType.CONTEXT)).isTrue();
            assertThat(stroomZipFile.containsEntry("001_1", StroomZipFileType.DATA)).isTrue();
            assertThat(stroomZipFile.containsEntry("001_2", StroomZipFileType.META)).isTrue();
            assertThat(stroomZipFile.containsEntry("001_2", StroomZipFileType.CONTEXT)).isTrue();
            assertThat(stroomZipFile.containsEntry("001_2", StroomZipFileType.DATA)).isTrue();
        }

        final String extraMeta = "Z:ALL\n";

        dataUploadTaskHandler.uploadData("test.zip", file, feedName,
                StreamTypeNames.RAW_EVENTS, null, extraMeta, UploadFeedSource.SELECTED_FEED, ANY_FEED);

        final List<Meta> streamList = metaService.find(findMetaCriteria).getValues();

        assertThat(streamList.size()).isEqualTo(2);

        for (final Meta meta : streamList) {
            assertThat(meta.getStatus()).isEqualTo(Status.UNLOCKED);
            try (final Source streamSource = streamStore.openSource(meta.getId())) {
                for (int i = 1; i <= streamSource.count(); i++) {
                    try (final InputStreamProvider inputStreamProvider = streamSource.get(i - 1)) {
                        assertThat(StreamUtil.streamToString(inputStreamProvider.get(), false))
                                .isEqualTo("DATA" + i);
                        assertThat(StreamUtil.streamToString(inputStreamProvider.get(StreamTypeNames.CONTEXT),
                                false))
                                .isEqualTo("CONTEXT" + i);

                        if (originalMeta.equals(meta)) {
                            assertContains(StreamUtil.streamToString(inputStreamProvider.get(StreamTypeNames.META),
                                    false),
                                    "META:" + i, "X:" + i);
                        } else {
                            assertContains(StreamUtil.streamToString(inputStreamProvider.get(StreamTypeNames.META),
                                    false),
                                    "UploadedBy:admin", "META:" + i + "\n", "X:" + i + "\n", "Z:ALL\n");
                        }
                    }
                }
            }
        }
    }

    /// Uploading a zip exported from one feed into another, letting the selected feed win.
    /// Every stream should go into the selected feed, even though the zip's manifests name
    /// the feed it was exported from.
    @Test
    void testUploadToDifferentFeed_selectedFeed() throws IOException {
        final String exportFeedName = FileSystemTestUtil.getUniqueTestString();
        final String uploadFeedName = FileSystemTestUtil.getUniqueTestString();
        final Path zip = exportFeed(exportFeedName, 2);

        dataUploadTaskHandler.uploadData("test.zip", zip, uploadFeedName,
                StreamTypeNames.RAW_EVENTS, null, null, UploadFeedSource.SELECTED_FEED, ANY_FEED);

        assertThat(countStreams(exportFeedName))
                .isEqualTo(2);
        assertThat(countStreams(uploadFeedName))
                .isEqualTo(1);
    }

    /// Uploading a zip exported from one feed into another, letting the zip's feeds win.
    /// Every stream should go back into the feed it was exported from.
    @Test
    void testUploadToDifferentFeed_zipFeeds() throws IOException {
        final String exportFeedName = FileSystemTestUtil.getUniqueTestString();
        final String uploadFeedName = FileSystemTestUtil.getUniqueTestString();
        final Path zip = exportFeed(exportFeedName, 2);

        dataUploadTaskHandler.uploadData("test.zip", zip, uploadFeedName,
                StreamTypeNames.RAW_EVENTS, null, null, UploadFeedSource.ZIP_FEEDS, ANY_FEED);

        assertThat(countStreams(exportFeedName))
                .isEqualTo(3);
        assertThat(countStreams(uploadFeedName))
                .isZero();
    }

    /// The same as [#testUploadToDifferentFeed_selectedFeed()] but going through
    /// [DataService], which checks the feeds exist.
    @Test
    void testUploadThroughDataService_selectedFeed() throws IOException {
        final String exportFeedName = FileSystemTestUtil.getUniqueTestString();
        final String uploadFeedName = FileSystemTestUtil.getUniqueTestString();
        feedStore.createDocument(exportFeedName);
        feedStore.createDocument(uploadFeedName);
        final Path zip = exportFeed(exportFeedName, 2);

        dataService.upload(createUploadRequest(zip, uploadFeedName, UploadFeedSource.SELECTED_FEED));

        assertThat(countStreams(exportFeedName))
                .isEqualTo(2);
        assertThat(countStreams(uploadFeedName))
                .isEqualTo(1);
    }

    /// The same as [#testUploadToDifferentFeed_zipFeeds()] but going through
    /// [DataService], which checks the feeds exist.
    @Test
    void testUploadThroughDataService_zipFeeds() throws IOException {
        final String exportFeedName = FileSystemTestUtil.getUniqueTestString();
        final String uploadFeedName = FileSystemTestUtil.getUniqueTestString();
        feedStore.createDocument(exportFeedName);
        feedStore.createDocument(uploadFeedName);
        final Path zip = exportFeed(exportFeedName, 2);

        final List<Meta> streams = dataService.upload(
                createUploadRequest(zip, uploadFeedName, UploadFeedSource.ZIP_FEEDS));

        assertThat(countStreams(exportFeedName))
                .isEqualTo(3);
        assertThat(countStreams(uploadFeedName))
                .isZero();
        // The streams written are returned so that they can be audited.
        assertThat(streams)
                .extracting(Meta::getFeedName)
                .containsExactly(exportFeedName);
    }

    /// Letting the zip's feeds win, when the zip names a feed that doesn't exist, should
    /// reject the upload without writing anything.
    @Test
    void testUploadThroughDataService_zipFeedMissing() throws IOException {
        // No feed document is created for the export feed.
        final String exportFeedName = FileSystemTestUtil.getUniqueTestString();
        final String uploadFeedName = FileSystemTestUtil.getUniqueTestString();
        feedStore.createDocument(uploadFeedName);
        final Path zip = exportFeed(exportFeedName, 2);
        final UploadDataRequest request = createUploadRequest(zip, uploadFeedName, UploadFeedSource.ZIP_FEEDS);

        assertThatThrownBy(() -> dataService.upload(request))
                .hasMessageContaining("The zip names 1 feed that doesn't exist on this system: '"
                                      + exportFeedName + "'");

        assertThat(countStreams(exportFeedName))
                .isEqualTo(2);
        assertThat(countStreams(uploadFeedName))
                .isZero();
    }

    /// Meta data entered in the dialog must not be able to make a file that isn't named as a zip
    /// be read as one. If it could, the zip's .meta entries would choose the feeds without the
    /// zip's feeds being checked, so streams could be written to feeds that don't exist.
    @Test
    void testUploadThroughDataService_compressionInMetaDataIgnored() throws IOException {
        // No feed document is created for the feed named in the zip.
        final String zipFeedName = FileSystemTestUtil.getUniqueTestString();
        final String uploadFeedName = FileSystemTestUtil.getUniqueTestString();
        feedStore.createDocument(uploadFeedName);
        final Path zip = createZip(
                "001.meta", "Feed:" + zipFeedName + "\nStreamSize:4\n",
                "001.dat", "DATA");
        final UploadDataRequest request = createUploadRequest(
                zip,
                "test.dat",
                uploadFeedName,
                "Compression:ZIP\n",
                UploadFeedSource.ZIP_FEEDS);

        dataService.upload(request);

        // The file is stored as it is, in the selected feed.
        assertThat(countStreams(zipFeedName))
                .isZero();
        assertThat(metaService.getFeeds())
                .doesNotContain(zipFeedName);
        assertThat(countStreams(uploadFeedName))
                .isEqualTo(1);
    }

    /// When the zip's feeds are used, the zip still mustn't be able to set the attributes that
    /// say who uploaded it and how, though its other attributes win over the dialog's.
    @Test
    void testUploadThroughDataService_zipFeedsKeepServerOwnedAttributes() throws IOException {
        final String zipFeedName = FileSystemTestUtil.getUniqueTestString();
        final String uploadFeedName = FileSystemTestUtil.getUniqueTestString();
        feedStore.createDocument(zipFeedName);
        feedStore.createDocument(uploadFeedName);
        final Path zip = createZip(
                "001.meta", "Feed:" + zipFeedName + "\n"
                            + "UploadedBy:someone.else\n"
                            + "User-Agent:STROOM-PROXY\n"
                            + "ReceivedTime:2020-01-01T00:00:00.000Z\n"
                            + "Foo:FromZip\n",
                "001.dat", "DATA");
        final UploadDataRequest request = createUploadRequest(
                zip,
                "test.zip",
                uploadFeedName,
                "Foo:FromDialog\n",
                UploadFeedSource.ZIP_FEEDS);

        final List<Meta> streams = dataService.upload(request);

        assertThat(streams)
                .extracting(Meta::getFeedName)
                .containsExactly(zipFeedName);
        final String storedMeta = readMeta(streams.getFirst());
        assertThat(storedMeta)
                .contains("UploadedBy:admin")
                .contains("user-agent:STROOM-UI")
                .contains("Foo:FromZip")
                .doesNotContain("someone.else")
                .doesNotContain("STROOM-PROXY")
                .doesNotContain("2020-01-01")
                .doesNotContain("FromDialog");
    }

    private String readMeta(final Meta meta) throws IOException {
        try (final Source source = streamStore.openSource(meta.getId());
                final InputStreamProvider inputStreamProvider = source.get(0)) {
            return StreamUtil.streamToString(inputStreamProvider.get(StreamTypeNames.META), false);
        }
    }

    private Path createZip(final String... namesAndContents) throws IOException {
        final Path zip = Files.createTempFile(getCurrentTestDir(), "TestStreamUploadDownloadTaskHandler", ".zip");
        try (final OutputStream outputStream = Files.newOutputStream(zip);
                final ZipOutputStream zipOutputStream = new ZipOutputStream(outputStream)) {
            for (int i = 0; i < namesAndContents.length; i += 2) {
                zipOutputStream.putNextEntry(new ZipEntry(namesAndContents[i]));
                zipOutputStream.write(namesAndContents[i + 1].getBytes(StreamUtil.DEFAULT_CHARSET));
                zipOutputStream.closeEntry();
            }
        }
        return zip;
    }

    /// Creates streams in a feed then exports them all to a zip.
    private Path exportFeed(final String feedName, final int streamCount) throws IOException {
        for (int i = 1; i <= streamCount; i++) {
            commonTestScenarioCreator.createSample2LineRawFile(feedName, StreamTypeNames.RAW_EVENTS);
        }
        assertThat(countStreams(feedName))
                .isEqualTo(streamCount);

        final Path file = Files.createTempFile(getCurrentTestDir(), "TestStreamDownloadTaskHandler", ".zip");
        String format = file.getFileName().toString();
        format = format.substring(0, format.indexOf("."));
        dataDownloadTaskHandler.downloadData(
                createFeedCriteria(feedName),
                getCurrentTestDir(),
                format,
                new DataDownloadSettings());
        return file;
    }

    private UploadDataRequest createUploadRequest(final Path zip,
                                                  final String feedName,
                                                  final UploadFeedSource feedSource) throws IOException {
        return createUploadRequest(zip, "test.zip", feedName, null, feedSource);
    }

    private UploadDataRequest createUploadRequest(final Path file,
                                                  final String fileName,
                                                  final String feedName,
                                                  final String metaData,
                                                  final UploadFeedSource feedSource) throws IOException {
        final ResourceKey resourceKey = resourceStore.createTempFile(fileName);
        Files.copy(file, resourceStore.getTempFile(resourceKey), StandardCopyOption.REPLACE_EXISTING);
        return new UploadDataRequest(
                resourceKey,
                feedName,
                StreamTypeNames.RAW_EVENTS,
                null,
                metaData,
                fileName,
                feedSource);
    }

    private int countStreams(final String feedName) {
        return metaService.find(createFeedCriteria(feedName)).size();
    }

    private FindMetaCriteria createFeedCriteria(final String feedName) {
        final FindMetaCriteria findMetaCriteria = new FindMetaCriteria();
        findMetaCriteria.setExpression(MetaExpressionUtil.createFeedExpression(feedName));
        return findMetaCriteria;
    }

    private void assertContains(final String str, final String... testList) {
        for (final String test : testList) {
            assertThat(str.contains(test)).as("Expecting " + str + " to contain " + test).isTrue();
        }
    }
}
