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

package stroom.data.store.impl;

import stroom.data.shared.DataInfoSection;
import stroom.data.shared.DataInfoSection.Entry;
import stroom.data.shared.UploadDataRequest;
import stroom.data.shared.UploadFeedSource;
import stroom.data.store.api.AttributeMapFactory;
import stroom.data.store.api.DataNotFoundException;
import stroom.data.store.api.DataService;
import stroom.data.store.api.Store;
import stroom.data.store.impl.fs.shared.DataVolume;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.docstore.shared.DocRefUtil;
import stroom.feed.api.FeedProperties;
import stroom.feed.api.FeedStore;
import stroom.feed.shared.FeedDoc;
import stroom.meta.api.AttributeMapUtil;
import stroom.meta.api.MetaService;
import stroom.meta.shared.DataRetentionFields;
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaExpressionUtil;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.MetaRow;
import stroom.pipeline.PipelineStore;
import stroom.pipeline.errorhandler.ErrorReceiverProxy;
import stroom.pipeline.factory.PipelineDataCache;
import stroom.pipeline.factory.PipelineFactory;
import stroom.pipeline.shared.AbstractFetchDataResult;
import stroom.pipeline.shared.FetchDataRequest;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.state.CurrentUserHolder;
import stroom.pipeline.state.FeedHolder;
import stroom.pipeline.state.MetaDataHolder;
import stroom.pipeline.state.MetaHolder;
import stroom.pipeline.state.PipelineHolder;
import stroom.resource.api.ResourceStore;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.task.api.TaskContextFactory;
import stroom.ui.config.shared.SourceConfig;
import stroom.util.date.DateUtil;
import stroom.util.io.FileUtil;
import stroom.util.io.StreamUtil;
import stroom.util.io.TempDirProvider;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.pipeline.scope.PipelineScopeRunnable;
import stroom.util.shared.EntityServiceException;
import stroom.util.shared.Message;
import stroom.util.shared.ModelStringUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PermissionException;
import stroom.util.shared.ResourceGeneration;
import stroom.util.shared.ResourceKey;
import stroom.util.shared.ResultPage;
import stroom.util.shared.StringUtil;
import stroom.util.zip.ZipUtil;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

class DataServiceImpl implements DataService {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(DataServiceImpl.class);

    private final ResourceStore resourceStore;
    private final DataUploadTaskHandler dataUploadTaskHandlerProvider;
    private final DataDownloadTaskHandler dataDownloadTaskHandlerProvider;
    private final MetaService metaService;
    private final AttributeMapFactory attributeMapFactory;
    private final TempDirProvider tempDirProvider;
    private final SecurityContext securityContext;
    private final FeedStore feedStore;
    private final DocFinder docFinder;
    private final DataFetcher dataFetcher;
    private final DataVolumeService dataVolumeService;

    @Inject
    DataServiceImpl(final ResourceStore resourceStore,
                    final DataUploadTaskHandler dataUploadTaskHandler,
                    final DataDownloadTaskHandler dataDownloadTaskHandler,
                    final MetaService metaService,
                    final AttributeMapFactory attributeMapFactory,
                    final SecurityContext securityContext,
                    final FeedStore feedStore,
                    final Store streamStore,
                    final FeedProperties feedProperties,
                    final Provider<FeedHolder> feedHolderProvider,
                    final Provider<MetaDataHolder> metaDataHolderProvider,
                    final Provider<PipelineHolder> pipelineHolderProvider,
                    final Provider<MetaHolder> metaHolderProvider,
                    final Provider<CurrentUserHolder> currentUserHolderProvider,
                    final PipelineStore pipelineStore,
                    final Provider<PipelineFactory> pipelineFactoryProvider,
                    final Provider<ErrorReceiverProxy> errorReceiverProxyProvider,
                    final PipelineDataCache pipelineDataCache,
                    final PipelineScopeRunnable pipelineScopeRunnable,
                    final SourceConfig sourceConfig,
                    final TaskContextFactory taskContextFactory,
                    final TempDirProvider tempDirProvider,
                    final DocFinder docFinder,
                    final DataVolumeService dataVolumeService) {

        this.resourceStore = resourceStore;
        this.dataUploadTaskHandlerProvider = dataUploadTaskHandler;
        this.dataDownloadTaskHandlerProvider = dataDownloadTaskHandler;
        this.metaService = metaService;
        this.attributeMapFactory = attributeMapFactory;
        this.securityContext = securityContext;
        this.feedStore = feedStore;
        this.tempDirProvider = tempDirProvider;
        this.docFinder = docFinder;
        this.dataVolumeService = dataVolumeService;

        this.dataFetcher = new DataFetcher(streamStore,
                feedProperties,
                feedHolderProvider,
                metaDataHolderProvider,
                pipelineHolderProvider,
                metaHolderProvider,
                currentUserHolderProvider,
                pipelineStore,
                pipelineFactoryProvider,
                errorReceiverProxyProvider,
                pipelineDataCache,
                securityContext,
                pipelineScopeRunnable,
                sourceConfig,
                taskContextFactory);
    }

    @Override
    public ResourceGeneration download(final FindMetaCriteria criteria) {
        return securityContext.secureResult(AppPermission.EXPORT_DATA_PERMISSION, () -> {
            // Import file.
            final ResourceKey resourceKey = resourceStore.createTempFile("StroomData.zip");
            final Path tempFile = resourceStore.getTempFile(resourceKey);
            final Path outputDir = tempDirProvider.get().resolve(UUID.randomUUID().toString());
            try {
                final DataDownloadSettings settings = new DataDownloadSettings();
                final DataDownloadResult result = dataDownloadTaskHandlerProvider.downloadData(
                        criteria,
                        outputDir,
                        "data",
                        settings);

                if (result.getRecordsWritten() == 0) {
                    if (result.getMessageList() != null && !result.getMessageList().isEmpty()) {
                        throw new RuntimeException("Download failed with errors: " +
                                                   result.getMessageList().stream()
                                                           .map(Message::getMessage)
                                                           .collect(Collectors.joining(", ")));
                    }
                }

                try {
                    // Find out how many files were written.
                    final List<Path> list;
                    try (final Stream<Path> stream = Files.list(outputDir)) {
                        list = stream.toList();
                    }

                    if (list.size() == 1) {
                        // If we have only 1 file then just move it to the temp file.
                        Files.move(list.getFirst(), tempFile);
                    } else if (list.size() > 1) {
                        // If we have more than 1 file then zip them all.
                        ZipUtil.zip(tempFile, outputDir);
                    } else {
                        throw new RuntimeException("Download failed with no files written");
                    }
                } catch (final IOException e) {
                    throw new RuntimeException("Download failed with errors: " + e.getMessage());
                }

                return new ResourceGeneration(resourceKey, result.getMessageList());
            } finally {
                try {
                    FileUtil.deleteDir(outputDir);
                } catch (final RuntimeException e) {
                    LOGGER.error(e::getMessage, e);
                }
            }
        });
    }

    @Override
    public List<Meta> upload(final UploadDataRequest request) {

        final DocRef feedDocRef = findFeed(request.getFeedName())
                .orElseThrow(() ->
                        new RuntimeException("Unable to find feed document with name " + request.getFeedName()));

        if (!securityContext.hasDocumentPermission(feedDocRef, DocumentPermission.EDIT)) {
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to update feed " + request.getFeedName());
        }

        return securityContext.secureResult(AppPermission.IMPORT_DATA_PERMISSION, () -> {
            try {
                // Import file.
                final Path tempFile = resourceStore.getTempFile(request.getKey());

                // The zip's .meta/.manifest entries decide the feeds, so check all of them
                // before anything is written.
                if (UploadFeedSource.ZIP_FEEDS.equals(request.getFeedSource())
                    && DataUploadTaskHandler.isZipFile(request.getFileName())) {
                    checkZipFeeds(tempFile, request.getFeedName());
                }

                // The checks above cover what the zip says. This one stops anything being written
                // to a feed they didn't cover, whatever decided that feed.
                return dataUploadTaskHandlerProvider.uploadData(
                        request.getFileName(),
                        tempFile,
                        request.getFeedName(),
                        request.getStreamTypeName(),
                        request.getEffectiveMs(),
                        request.getMetaData(),
                        request.getFeedSource(),
                        this::checkCanUploadToFeed);

            } finally {
                // Delete the import if it was successful
                resourceStore.deleteTempFile(request.getKey());
            }
        });
    }

    /// Checks that a feed exists and that the current user can edit it. Feeds the user can't
    /// see are reported as not existing.
    ///
    /// @throws EntityServiceException If the feed doesn't exist.
    /// @throws PermissionException    If the user can't edit the feed.
    private void checkCanUploadToFeed(final String feedName) {
        final DocRef feedDocRef = findFeed(feedName)
                .orElseThrow(() -> new EntityServiceException(
                        "Unable to upload to feed '" + feedName + "' as it doesn't exist on this system"));
        if (!securityContext.hasDocumentPermission(feedDocRef, DocumentPermission.EDIT)) {
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to update feed '" + feedName + "'");
        }
    }

    private Optional<DocRef> findFeed(final String feedName) {
        // Feed names are unique so just get the first
        return docFinder.findByName(FeedDoc.TYPE, feedName)
                .stream()
                .findFirst();
    }

    /// Checks that every feed named in a zip's `.meta`/`.manifest` entries exists and that the
    /// current user can edit it. Feeds the user can't see are reported as not existing.
    ///
    /// @throws EntityServiceException If any of the feeds don't exist. The message lists every
    ///                                missing feed and every feed the user can't edit.
    /// @throws PermissionException    If all the feeds exist but the user can't edit some of them.
    private void checkZipFeeds(final Path zipFile, final String defaultFeedName) {
        final Set<String> feedNames;
        try {
            feedNames = ZipFeedNameReader.readFeedNames(zipFile, defaultFeedName);
        } catch (final IOException e) {
            throw new EntityServiceException("Unable to read the feed names in the zip: " + e.getMessage());
        }

        final List<String> missingFeedNames = new ArrayList<>();
        final List<String> noPermissionFeedNames = new ArrayList<>();
        for (final String feedName : feedNames) {
            final Optional<DocRef> optFeedDocRef = findFeed(feedName);
            if (optFeedDocRef.isEmpty()) {
                missingFeedNames.add(feedName);
            } else if (!securityContext.hasDocumentPermission(optFeedDocRef.get(), DocumentPermission.EDIT)) {
                noPermissionFeedNames.add(feedName);
            }
        }

        final List<String> problems = new ArrayList<>();
        if (!missingFeedNames.isEmpty()) {
            problems.add(LogUtil.message("The zip names {} {} {} exist on this system: {}",
                    missingFeedNames.size(),
                    StringUtil.plural("feed", missingFeedNames),
                    StringUtil.plural("that doesn't", "that don't", missingFeedNames),
                    quoteFeedNames(missingFeedNames)));
        }
        if (!noPermissionFeedNames.isEmpty()) {
            problems.add(LogUtil.message("You do not have permission to update {} {} named in the zip: {}",
                    noPermissionFeedNames.size(),
                    StringUtil.plural("feed", noPermissionFeedNames),
                    quoteFeedNames(noPermissionFeedNames)));
        }

        if (!missingFeedNames.isEmpty()) {
            throw new EntityServiceException(String.join("\n", problems));
        } else if (!noPermissionFeedNames.isEmpty()) {
            throw new PermissionException(securityContext.getUserRef(), String.join("\n", problems));
        }
    }

    private static String quoteFeedNames(final List<String> feedNames) {
        // Quote the names so that a blank feed name in a .meta is still visible in the message.
        return feedNames.stream()
                .map(feedName -> "'" + feedName + "'")
                .collect(Collectors.joining(", "));
    }

    @Override
    public Map<String, String> metaAttributes(final long id) {
        return attributeMapFactory.getAttributes(id);
    }

    @Override
    public List<DataInfoSection> info(final long id) {
        final ResultPage<MetaRow> metaRows = metaService.findDecoratedRows(
                new FindMetaCriteria(MetaExpressionUtil.createDataIdExpression(id)));
        final MetaRow metaRow = metaRows.getFirst();
        final List<DataInfoSection> sections = new ArrayList<>();
        if (metaRow == null) {
            final List<DataInfoSection.Entry> entries = new ArrayList<>(1);
            entries.add(new DataInfoSection.Entry("Deleted Stream Id", String.valueOf(id)));
            sections.add(new DataInfoSection("Stream", entries));

        } else {
            final Meta meta = metaRow.getMeta();
            sections.add(new DataInfoSection("Stream", getStreamEntries(meta)));

            final List<Entry> processorEntries = getProcessorEntries(meta);
            if (NullSafe.hasItems(processorEntries)) {
                sections.add(new DataInfoSection("Processor", processorEntries));
            }

            final List<DataInfoSection.Entry> attributeEntries = new ArrayList<>();

            final Map<String, String> attributeMap = metaRow.getAttributes();
            final Map<String, String> additionalAttributes;
            String files = null;
            try {
                additionalAttributes = attributeMapFactory.getAttributes(meta.getId());
                files = additionalAttributes.remove("Files");
                attributeMap.putAll(additionalAttributes);
            } catch (final DataNotFoundException e) {
                LOGGER.debug(() -> LogUtil.message("Error getting additional attributes for meta {} - {}",
                        meta.getId(), LogUtil.exceptionMessage(e)));
                final String msg = NullSafe.isNonBlankString(e.getMessage())
                        ? " - " + e.getMessage()
                        : "";
                attributeMap.put("ERROR", "Unable to retrieve additional attributes" + msg);
            }

            final List<String> sortedKeys = attributeMap
                    .keySet()
                    .stream()
                    .sorted()
                    .toList();
            sortedKeys.forEach(key -> {
                final String value = attributeMap.get(key);
                if (value != null &&
                    // We are going to add retention entries separately.
                    !DataRetentionFields.RETENTION_AGE.equals(key) &&
                    !DataRetentionFields.RETENTION_UNTIL.equals(key) &&
                    !DataRetentionFields.RETENTION_RULE.equals(key)) {

                    if (MetaFields.DURATION.getFldName().equals(key)) {
                        attributeEntries.add(new DataInfoSection.Entry(key, convertDuration(value)));
                    } else if (key.toLowerCase().contains("time")) {
                        attributeEntries.add(new DataInfoSection.Entry(key, convertTime(value)));
                    } else if (key.toLowerCase().contains("size")) {
                        attributeEntries.add(new DataInfoSection.Entry(key, convertSize(value)));
                    } else if (key.toLowerCase().contains("count")) {
                        attributeEntries.add(new DataInfoSection.Entry(key, convertCount(value)));
                    } else {
                        attributeEntries.add(new DataInfoSection.Entry(key, value));
                    }
                }
            });
            sections.add(new DataInfoSection("Attributes", attributeEntries));

            // Add additional data retention information.
            sections.add(new DataInfoSection("Retention", getDataRetentionEntries(attributeMap)));

            // Files are often very long so change the delimiter to \n
            final List<Entry> fileEntries = AttributeMapUtil.valueAsList(files)
                    .stream()
                    .map(val -> new Entry("", val))
                    .toList();

            if (NullSafe.hasItems(fileEntries)) {
                sections.add(new DataInfoSection("Files", fileEntries));
            }
        }
        return sections;
    }

    @Override
    public AbstractFetchDataResult fetch(final FetchDataRequest request) {
        try {
            final AppPermission appPermission = request.getPipeline() != null
                    ? AppPermission.VIEW_DATA_WITH_PIPELINE_PERMISSION
                    : AppPermission.VIEW_DATA_PERMISSION;

            return securityContext.secureResult(appPermission, () ->
                    dataFetcher.getData(request));
        } catch (final RuntimeException e) {
            LOGGER.debug(LogUtil.message("Error fetching data {}", request), e);
            throw e;
        }
    }

    @Override
    public Set<String> getChildStreamTypes(final long id, final long partNo) {
        try {
            final AppPermission permission = AppPermission.VIEW_DATA_PERMISSION;
            return securityContext.secureResult(permission, () -> {
                final Set<String> childTypes = dataFetcher.getAvailableChildStreamTypes(id, partNo);
                LOGGER.debug(() ->
                        LogUtil.message("childTypes {}",
                                childTypes.stream()
                                        .sorted()
                                        .collect(Collectors.joining(","))));
                return childTypes;
            });
        } catch (final Exception e) {
            LOGGER.error(LogUtil.message("Error fetching child stream types for id {}, part number {}",
                    id, partNo), e);
            throw e;
        }
    }

    private String convertDuration(final String value) {
        try {
            return ModelStringUtil.formatDurationString(Long.parseLong(value));
        } catch (final RuntimeException e) {
            // Ignore.
        }
        return value;
    }

    private String convertTime(final String value) {
        try {
            final long valLong = Long.parseLong(value);
            return DateUtil.createNormalDateTimeString(valLong) + " (" + valLong + ")";
        } catch (final RuntimeException e) {
            // Ignore.
        }
        return value;
    }

    private String convertSize(final String value) {
        try {
            final long valLong = Long.parseLong(value);
            final String iecByteSizeStr = ModelStringUtil.formatIECByteSizeString(valLong);
            if (valLong >= 1024) {
                return iecByteSizeStr + " (" + NumberFormat.getIntegerInstance().format(valLong) + ")";
            } else {
                return iecByteSizeStr;
            }
        } catch (final RuntimeException e) {
            // Ignore.
        }
        return value;
    }

    private String convertCount(final String value) {
        try {
            return ModelStringUtil.formatCsv(Long.parseLong(value));
        } catch (final RuntimeException e) {
            // Ignore.
        }
        return value;
    }


    private List<DataInfoSection.Entry> getStreamEntries(final Meta meta) {
        final List<DataInfoSection.Entry> entries = new ArrayList<>();

        entries.add(new DataInfoSection.Entry("Stream Id", String.valueOf(meta.getId())));
        entries.add(new DataInfoSection.Entry("Status", meta.getStatus().getDisplayValue()));
        entries.add(new DataInfoSection.Entry("Status Ms", getDateTimeString(meta.getStatusMs())));
        addEntryIfPresent(entries, "Parent Stream Id", meta.getParentMetaId());
        entries.add(new DataInfoSection.Entry("Created", getDateTimeString(meta.getCreateMs())));
        entries.add(new DataInfoSection.Entry("Effective", getDateTimeString(meta.getEffectiveMs())));
        entries.add(new DataInfoSection.Entry("Stream Type", meta.getTypeName()));
        entries.add(new DataInfoSection.Entry("Feed", meta.getFeedName()));
        addEncodingInfo(meta, entries);

        final DataVolume dataVolume = dataVolumeService.findDataVolume(meta.getId());
        NullSafe.consume(dataVolume, DataVolume::getVolumeGroupName, grpName ->
                entries.add(new Entry("Volume Group", grpName)));
        NullSafe.consume(dataVolume, DataVolume::getVolumeType, FsVolumeType::getDisplayValue, typeName ->
                entries.add(new Entry("Volume Type", typeName)));
        entries.add(new DataInfoSection.Entry("Read-Only Data",
                (meta.isReadOnly()
                        ? "Yes"
                        : "No")));

        return entries;
    }

    private List<DataInfoSection.Entry> getProcessorEntries(final Meta meta) {
        final List<DataInfoSection.Entry> entries = new ArrayList<>();

        NullSafe.consume(meta.getProcessorUuid(), uuid ->
                entries.add(new DataInfoSection.Entry("Processor", uuid)));

        if (meta.getPipelineUuid() != null) {
            final String pipelineName = getPipelineName(meta);
            final DocRef docRef = PipelineDoc.buildDocRef()
                    .uuid(meta.getPipelineUuid())
                    .name(pipelineName)
                    .build();
            final String pipeline = DocRefUtil.createSimpleDocRefString(docRef);
            entries.add(new DataInfoSection.Entry("Processor Pipeline", pipeline));
        }
        addEntryIfPresent(entries, "Processor Filter Id", meta.getProcessorFilterId());
        addEntryIfPresent(entries, "Processor Task Id", meta.getProcessorTaskId());

        return entries;
    }

    private void addEntryIfPresent(final List<DataInfoSection.Entry> entries,
                                   final String entryName,
                                   final Number value) {
        if (value != null) {
            entries.add(new DataInfoSection.Entry(entryName, String.valueOf(value)));
        }
    }

    private void addEncodingInfo(final Meta meta, final List<Entry> entries) {
        docFinder.findByName(FeedDoc.TYPE, meta.getFeedName())
                .stream()
                .findFirst()
                .map(feedStore::readDocument)
                .ifPresentOrElse(
                        feedDoc -> {
                            // If this is the received stream type then show the encoding
                            if (metaService.isRaw(meta.getTypeName())) {
                                NullSafe.consume(feedDoc.getEncoding(), encoding ->
                                        entries.add(new Entry("Data Encoding", encoding)));
                            } else {
                                entries.add(new DataInfoSection.Entry(
                                        "Data Encoding", StreamUtil.DEFAULT_CHARSET_NAME));
                            }
                        },
                        () -> LOGGER.error("Can't find feed doc with name " + meta.getFeedName()));
    }


    private String getDateTimeString(final Long ms) {
        return NullSafe.getOrElse(
                ms,
                ms2 -> DateUtil.createNormalDateTimeString(ms2) + " (" + ms2 + ")",
                "");
    }

    private List<DataInfoSection.Entry> getDataRetentionEntries(final Map<String, String> attributeMap) {
        final List<DataInfoSection.Entry> entries = new ArrayList<>();

        if (NullSafe.hasEntries(attributeMap)) {
            Stream.of(DataRetentionFields.RETENTION_AGE,
                            DataRetentionFields.RETENTION_UNTIL,
                            DataRetentionFields.RETENTION_RULE)
                    .forEach(field ->
                            entries.add(new Entry(field, attributeMap.get(field))));
        }

        return entries;
    }

    private String getPipelineName(final Meta meta) {
        if (meta.getPipelineUuid() != null) {
            return docFinder
                    .getName(new DocRef("Pipeline", meta.getPipelineUuid()))
                    .orElse(null);
        }
        return null;
    }
}
