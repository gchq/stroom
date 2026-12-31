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

package stroom.data.store.impl;

import stroom.data.shared.UploadFeedSource;
import stroom.meta.api.AttributeMap;
import stroom.meta.api.AttributeMapUtil;
import stroom.meta.api.StandardHeaderArguments;
import stroom.meta.shared.Meta;
import stroom.receive.common.ReceiptIdGenerator;
import stroom.receive.common.StreamTargetStreamHandlers;
import stroom.receive.common.StroomStreamProcessor;
import stroom.security.api.SecurityContext;
import stroom.task.api.TaskContext;
import stroom.task.api.TaskContextFactory;
import stroom.task.api.TaskProgressHandler;
import stroom.util.EntityServiceExceptionUtil;
import stroom.util.concurrent.UniqueId;
import stroom.util.io.StreamUtil;
import stroom.util.shared.EntityServiceException;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

public class DataUploadTaskHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(DataUploadTaskHandler.class);

    private static final String FILE_SEPARATOR = ".";
    private static final String GZ = "GZ";
    private static final String UPLOADED_BY = "UploadedBy";

    // Attributes that the server sets on every upload. They always replace the values in the
    // zip's .meta/.manifest entries, even when the zip's feeds are used, so that the zip can't
    // claim to come from another user or another source.
    private static final Set<String> SERVER_OWNED_KEYS = Set.of(
            UPLOADED_BY,
            StandardHeaderArguments.USER_AGENT,
            StandardHeaderArguments.REMOTE_FILE,
            StandardHeaderArguments.RECEIPT_ID,
            StandardHeaderArguments.RECEIPT_ID_PATH,
            StandardHeaderArguments.RECEIVED_TIME,
            StandardHeaderArguments.RECEIVED_TIME_HISTORY,
            StandardHeaderArguments.RECEIVED_PATH);

    private final TaskContextFactory taskContextFactory;
    private final SecurityContext securityContext;
    private final StreamTargetStreamHandlers streamHandlers;
    private final ReceiptIdGenerator receiptIdGenerator;

    @Inject
    DataUploadTaskHandler(final TaskContextFactory taskContextFactory,
                          final SecurityContext securityContext,
                          final StreamTargetStreamHandlers streamHandlers,
                          final ReceiptIdGenerator receiptIdGenerator) {
        this.taskContextFactory = taskContextFactory;
        this.securityContext = securityContext;
        this.streamHandlers = streamHandlers;
        this.receiptIdGenerator = receiptIdGenerator;
    }

    /// Uploads a data file into the stream store.
    ///
    /// @param fileName       The name of the uploaded file. Used to decide whether the file is a zip,
    ///                       a gzip or a flat file.
    /// @param file           The uploaded file.
    /// @param feedName       The feed selected in the upload dialog.
    /// @param streamTypeName The stream type selected in the upload dialog.
    /// @param effectiveMs    The effective time to set on the streams, or null.
    /// @param metaData       Extra meta data entered in the upload dialog, or null.
    /// @param feedSource     Whether every stream goes into `feedName` or into the feed named in its
    ///                       own `.meta`/`.manifest` entry.
    /// @param feedValidator  Called with the name of each feed before anything is written to it.
    ///                       It throws to reject the feed, which stops the upload.
    /// @return The streams that were written, in ID order.
    public List<Meta> uploadData(final String fileName,
                                 final Path file,
                                 final String feedName,
                                 final String streamTypeName,
                                 final Long effectiveMs,
                                 final String metaData,
                                 final UploadFeedSource feedSource,
                                 final Consumer<String> feedValidator) {
        return taskContextFactory.contextResult("Upload Data", taskContext ->
                uploadData(taskContext,
                        fileName,
                        file,
                        feedName,
                        streamTypeName,
                        effectiveMs,
                        metaData,
                        feedSource,
                        feedValidator)).get();
    }

    /// @param fileName The name of an uploaded file.
    /// @return True if the file will be uploaded as a zip, i.e. its name ends in `.zip`
    /// (ignoring case).
    static boolean isZipFile(final String fileName) {
        return fileName != null
               && fileName.toUpperCase().endsWith(FILE_SEPARATOR + StandardHeaderArguments.COMPRESSION_ZIP);
    }

    private List<Meta> uploadData(final TaskContext taskContext,
                                  final String fileName,
                                  final Path file,
                                  final String feedName,
                                  final String typeName,
                                  final Long effectiveMs,
                                  final String metaData,
                                  final UploadFeedSource feedSource,
                                  final Consumer<String> feedValidator) {
        return securityContext.secureResult(() -> {
            taskContext.info(() -> fileName);
            if (feedName == null) {
                throw new EntityServiceException("Feed not set!");
            }
            if (typeName == null) {
                throw new EntityServiceException("Stream Type not set!");
            }
            if (fileName == null) {
                throw new EntityServiceException("File not set!");
            }

            final String name = fileName.toUpperCase();
            final Instant receivedTime = Instant.now();

            // When the selected feed wins, create an attribute map that will override all
            // other attributes. Otherwise, the values in the zip's .meta/.manifest entries win
            // and the values here are only used where the zip doesn't set them, apart from
            // SERVER_OWNED_KEYS, which always win.
            final boolean overrideEmbeddedMeta = feedSource != UploadFeedSource.ZIP_FEEDS;
            final AttributeMap attributeMap = new AttributeMap(overrideEmbeddedMeta);
            if (NullSafe.isNonBlankString(metaData)) {
                try {
                    AttributeMapUtil.read(metaData.getBytes(StreamUtil.DEFAULT_CHARSET), attributeMap);
                } catch (final IOException e) {
                    LOGGER.error("uploadData()", e);
                }
                // Only the file name decides how the file is read. Otherwise, a file that
                // isn't named as a zip could be read as one, so its .meta entries would choose
                // the feeds without the zip's feeds being checked first.
                attributeMap.remove(StandardHeaderArguments.COMPRESSION);
            }

            if (effectiveMs != null) {
                attributeMap.putDateTime(StandardHeaderArguments.EFFECTIVE_TIME, effectiveMs);
            }
            attributeMap.put(StandardHeaderArguments.REMOTE_FILE, fileName);
            attributeMap.put(StandardHeaderArguments.FEED, feedName);
            attributeMap.put(StandardHeaderArguments.TYPE, typeName);
            attributeMap.put(StandardHeaderArguments.USER_AGENT, "STROOM-UI");
            attributeMap.put(UPLOADED_BY, securityContext.getUserIdentityForAudit());
            // Create a new receiptId for the request, so we can track progress and report back the
            // receiptId to the sender
            final UniqueId receiptId = receiptIdGenerator.generateId();
            AttributeMapUtil.addReceiptInfo(attributeMap, receivedTime, receiptId);

            final Consumer<Long> progressHandler = new TaskProgressHandler(taskContext, "Uploading");

            final Set<Meta> streams;
            if (isZipFile(fileName)) {
                attributeMap.put(StandardHeaderArguments.COMPRESSION, StandardHeaderArguments.COMPRESSION_ZIP);
                streams = uploadZipFile(file, feedName, typeName, attributeMap, feedValidator, progressHandler);

            } else if (name.endsWith(FILE_SEPARATOR + StandardHeaderArguments.COMPRESSION_GZIP) ||
                       name.endsWith(FILE_SEPARATOR + GZ)) {
                attributeMap.put(StandardHeaderArguments.COMPRESSION, StandardHeaderArguments.COMPRESSION_GZIP);
                streams = uploadStreamFile(file, feedName, typeName, attributeMap, feedValidator, progressHandler);

            } else {
                streams = uploadStreamFile(file, feedName, typeName, attributeMap, feedValidator, progressHandler);
            }

            return streams.stream()
                    .sorted(Comparator.comparingLong(Meta::getId))
                    .toList();
        });
    }

    private Set<Meta> uploadZipFile(final Path zipFile,
                                    final String feedName,
                                    final String typeName,
                                    final AttributeMap attributeMap,
                                    final Consumer<String> feedValidator,
                                    final Consumer<Long> progressHandler) {
        return streamHandlers.handle(feedName, typeName, attributeMap, feedValidator, SERVER_OWNED_KEYS,
                handler -> {
                    final StroomStreamProcessor stroomStreamProcessor = new StroomStreamProcessor(
                            attributeMap,
                            handler,
                            progressHandler);
                    stroomStreamProcessor.processZipFile(zipFile);
                });
    }

    private Set<Meta> uploadStreamFile(final Path file,
                                       final String feedName,
                                       final String typeName,
                                       final AttributeMap attributeMap,
                                       final Consumer<String> feedValidator,
                                       final Consumer<Long> progressHandler) {
        try (final InputStream inputStream = Files.newInputStream(file)) {
            return streamHandlers.handle(feedName, typeName, attributeMap, feedValidator, SERVER_OWNED_KEYS,
                    handler -> {
                        final StroomStreamProcessor stroomStreamProcessor = new StroomStreamProcessor(
                                attributeMap,
                                handler,
                                progressHandler);
                        stroomStreamProcessor.processInputStream(inputStream, "Upload");
                    });
        } catch (final RuntimeException | IOException e) {
            throw EntityServiceExceptionUtil.create(e);
        }
    }
}
