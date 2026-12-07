/*
 * Copyright 2024 Crown Copyright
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

package stroom.aws.s3.impl;

import stroom.aws.common.AwsIdentityErrors;
import stroom.aws.common.AwsIdentityException;
import stroom.aws.common.AwsIdentityResolver;
import stroom.aws.common.AwsIdentityRules;
import stroom.aws.common.ResolvedAwsIdentity;
import stroom.aws.common.shared.AwsCaller;
import stroom.aws.s3.client.S3UploadProperties;
import stroom.aws.s3.client.StaleAwsIdentityException;
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.aws.s3.shared.S3ConfigDoc;
import stroom.docref.DocRef;
import stroom.meta.api.AttributeMap;
import stroom.meta.shared.Meta;
import stroom.pipeline.errorhandler.ErrorReceiverProxy;
import stroom.pipeline.factory.ConfigurableElement;
import stroom.pipeline.factory.PipelineProperty;
import stroom.pipeline.factory.PipelinePropertyDocRef;
import stroom.pipeline.shared.data.PipelineElementType;
import stroom.pipeline.shared.data.PipelineElementType.Category;
import stroom.pipeline.state.MetaDataHolder;
import stroom.pipeline.state.MetaHolder;
import stroom.pipeline.writer.AbstractAppender;
import stroom.pipeline.writer.Output;
import stroom.pipeline.writer.OutputFactory;
import stroom.pipeline.writer.OutputProxy;
import stroom.svg.shared.SvgImage;
import stroom.util.io.CompressionUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.PermissionException;
import stroom.util.time.TimeBasis;

import jakarta.inject.Inject;
import org.apache.commons.compress.compressors.CompressorStreamFactory;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * A destination used to write an output stream to an S3 bucket.
 */
@ConfigurableElement(
        type = "S3Appender",
        description = """
                A destination used to write an output stream to an S3 bucket.
                """,
        category = Category.DESTINATION,
        roles = {
                PipelineElementType.ROLE_TARGET,
                PipelineElementType.ROLE_DESTINATION,
                PipelineElementType.VISABILITY_STEPPING},
        icon = SvgImage.DOCUMENT_S3)
public class S3Appender extends AbstractAppender {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(S3Appender.class);
    private static final String DEFAULT_USE_COMPRESSION_PROP_VALUE = "true";
    @SuppressWarnings("ConstantValue")
    private static final boolean DEFAULT_USE_COMPRESSION_PROP_VALUE_BOOLEAN = Boolean.parseBoolean(
            DEFAULT_USE_COMPRESSION_PROP_VALUE);

    private static final String DEFAULT_COMPRESSION_METHOD_PROP_VALUE = CompressorStreamFactory.GZIP;

    public static final String DEFAULT_ALLOW_OVERWRITE = "true";
    @SuppressWarnings("ConstantValue")
    public static final boolean DEFAULT_ALLOW_OVERWRITE_BOOLEAN = Boolean.parseBoolean(DEFAULT_ALLOW_OVERWRITE);

    private final S3AppenderTempDir s3AppenderTempDir;
    private final OutputFactory outputFactory;
    private final S3ClientConfigCache s3ClientConfigCache;
    private final MetaDataHolder metaDataHolder;
    private final MetaHolder metaHolder;
    private final S3ManagerFactory s3ManagerFactory;
    private final AwsIdentityRules awsIdentityRules;
    private final AwsIdentityResolver awsIdentityResolver;
    private DocRef s3ConfigRef;
    // The identity the S3 client acts as, or null for the settings' own credentials.
    private ResolvedAwsIdentity resolvedIdentity;
    private String bucketNamePattern;
    private String keyNamePattern;
    private S3Manager s3Manager;
    private String cacheControl;
    private String contentDisposition;
    private String contentEncoding;
    private String contentType;
    private boolean allowOverwrite = DEFAULT_ALLOW_OVERWRITE_BOOLEAN;

    @Inject
    public S3Appender(final ErrorReceiverProxy errorReceiverProxy,
                      final MetaDataHolder metaDataHolder,
                      final MetaHolder metaHolder,
                      final S3AppenderTempDir s3AppenderTempDir,
                      final S3ClientConfigCache s3ClientConfigCache,
                      final S3ManagerFactory s3ManagerFactory,
                      final AwsIdentityRules awsIdentityRules,
                      final AwsIdentityResolver awsIdentityResolver) {
        super(errorReceiverProxy);
        this.awsIdentityRules = awsIdentityRules;
        this.awsIdentityResolver = awsIdentityResolver;
        this.s3AppenderTempDir = s3AppenderTempDir;
        this.s3ClientConfigCache = s3ClientConfigCache;
        this.metaDataHolder = metaDataHolder;
        this.metaHolder = metaHolder;
        this.outputFactory = new OutputFactory(metaDataHolder);
        this.s3ManagerFactory = s3ManagerFactory;

        // Ensure outputStreamSupport has the defaults for S3Appender
        setUseCompression(DEFAULT_USE_COMPRESSION_PROP_VALUE_BOOLEAN);
        setCompressionMethod(DEFAULT_COMPRESSION_METHOD_PROP_VALUE);
    }

    @Override
    public void startProcessing() {
        if (s3ConfigRef == null) {
            fatal("No S3 config has been provided for S3 appender.");
        }
        loadSettings();

        super.startProcessing();
    }

    // Loads the document's settings, checks them and resolves its identity, and makes the S3
    // manager from them. Fails the task if refused.
    private void loadSettings() {
        final Optional<S3ClientSettings> optional = s3ClientConfigCache.get(s3ConfigRef);
        if (optional.isEmpty()) {
            fatal("Unable to load S3 client config from " + s3ConfigRef);
        } else {
            final S3ClientSettings settings = optional.get();
            final S3ClientConfig s3ClientConfig = settings.config();
            LOGGER.debug(() -> LogUtil.message("loadSettings() - s3ClientConfig: {}, identity: {}",
                    s3ClientConfig, settings.identity()));
            resolvedIdentity = resolveIdentity(settings);
            s3Manager = s3ManagerFactory.createS3Manager(s3ClientConfig, resolvedIdentity);
        }
    }

    // Uploads a file. If the identity's stored credential changed since it was resolved, loads the
    // settings again, so the upload uses the credential as it is now, or the task fails if it is
    // gone or may no longer be used.
    private void upload(final String bucketName,
                        final String key,
                        final Meta meta,
                        final AttributeMap attributeMap,
                        final S3UploadProperties uploadProperties,
                        final Path file) {
        try {
            s3Manager.upload(bucketName, key, meta, attributeMap, uploadProperties, file, allowOverwrite);
        } catch (final RuntimeException e) {
            if (!isStaleIdentity(e)) {
                throw e;
            }
            LOGGER.info(() -> LogUtil.message(
                    "The AWS credential of S3 config {} changed during processing, loading it again",
                    s3ConfigRef));
            loadSettings();
            s3Manager.upload(bucketName, key, meta, attributeMap, uploadProperties, file, allowOverwrite);
        }
    }

    // The S3 code may wrap the pool's exception.
    private static boolean isStaleIdentity(final Throwable e) {
        Throwable cause = e;
        while (cause != null) {
            if (cause instanceof StaleAwsIdentityException) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    // Checks the document's settings against the administrator's rules and, if it has an AWS
    // identity, resolves it as the task's run-as user, who must be able to use any stored
    // credential. Fails the task if refused.
    private ResolvedAwsIdentity resolveIdentity(final S3ClientSettings settings) {
        final List<String> problems = awsIdentityRules.findS3Problems(settings.config(), settings.identity());
        if (!problems.isEmpty()) {
            fatal("The S3 config " + s3ConfigRef + " cannot be used: " + String.join(" ", problems));
        }
        if (settings.identity() == null) {
            return null;
        }
        try {
            return awsIdentityResolver.resolveAsCurrentUserForNode(settings.identity(), AwsCaller.S3);
        } catch (final AwsIdentityException | PermissionException e) {
            fatal("The S3 config " + s3ConfigRef + " cannot be used: " + e.getMessage(), e);
            // fatal() always throws.
            throw e;
        }
    }

    @Override
    protected Output createOutput() throws IOException {
        try {
            final Path tempFile = s3AppenderTempDir.createTempFile();
            LOGGER.trace("Using temp file {}", tempFile);

            // Get a writer for the new lock file.
            final Output output = outputFactory
                    .create(new BufferedOutputStream(Files.newOutputStream(tempFile)));

            return new OutputProxy(output) {
                @Override
                public void close() throws IOException {
                    super.close();

                    try {
                        // Upload to S3
                        // Upload the zip to S3.
                        final Meta meta = metaHolder.getMeta();
                        final AttributeMap attributeMap = metaDataHolder.getMetaData();

                        final S3UploadProperties uploadProperties = new S3UploadProperties(
                                cacheControl,
                                contentDisposition,
                                contentEncoding,
                                contentType);

                        final TimeBasis timeBasis = TimeBasis.CURRENT_TIME;
                        final String bucketName = s3Manager.createBucketName(bucketNamePattern, meta, timeBasis);
                        final String key = s3Manager.createKey(keyNamePattern, meta, sequenceNumber, timeBasis);
                        LOGGER.debug(
                                "close() - Uploading file for meta: {}, bucketName: {}, key: {}, " +
                                "tempFile: {}, attributeMap: {}",
                                meta, bucketName, key, tempFile, attributeMap);
                        // The appender is potentially creating multiple files so use current time for
                        // time var replacement in s3 keys. This is consistent with FileAppender.
                        upload(bucketName, key, meta, attributeMap, uploadProperties, tempFile);

                        LOGGER.debug(
                                "createOutput() - Uploaded tempFile '{}' to S3, meta: {}, bucketNamePattern: '{}', " +
                                "keyNamePattern: '{}'",
                                tempFile, meta, bucketNamePattern, keyNamePattern);
                    } catch (final RuntimeException e) {
                        // Explains AWS identity failures, such as a role that cannot be assumed.
                        final RuntimeException explained = resolvedIdentity != null
                                ? AwsIdentityErrors.translate(resolvedIdentity, e)
                                : e;
                        fatal(explained.getMessage(), explained);
                    } finally {
                        Files.deleteIfExists(tempFile);
                    }
                }
            };

        } catch (final RuntimeException e) {
            error(e.getMessage(), e);
            throw new IOException(e.getMessage(), e);
        }
    }

    @PipelineProperty(description = "The S3 bucket config to use.", displayPriority = 1)
    @PipelinePropertyDocRef(types = S3ConfigDoc.TYPE)
    public void setS3Config(final DocRef s3ConfigRef) {
        this.s3ConfigRef = s3ConfigRef;
    }

    @PipelineProperty(
            description = "Set the bucket name pattern if you want to override the one provided by the S3 config.",
            defaultValue = "",
            displayPriority = 2)
    public void setBucketNamePattern(final String bucketNamePattern) {
        this.bucketNamePattern = bucketNamePattern;
    }

    @PipelineProperty(
            description = "Set the key name pattern if you want to override the one provided by the S3 config.",
            defaultValue = "${type}/${year}/${month}/${day}/${idPath}/${feed}/${idPadded}.gz",
            displayPriority = 3)
    public void setKeyNamePattern(final String keyNamePattern) {
        this.keyNamePattern = keyNamePattern;
    }

    @SuppressWarnings("unused")
    @PipelineProperty(
            description = "When the current output object exceeds this size it will be closed and a new one created.",
            displayPriority = 4)
    public void setRollSize(final String size) {
        super.setRollSize(size);
    }

    @PipelineProperty(
            description = "Choose if you want to split aggregated streams into separate output objects.",
            defaultValue = "false",
            displayPriority = 5)
    public void setSplitAggregatedStreams(final boolean splitAggregatedStreams) {
        super.setSplitAggregatedStreams(splitAggregatedStreams);
    }

    @PipelineProperty(
            description = "Choose if you want to split individual records into separate output objects.",
            defaultValue = "false",
            displayPriority = 6)
    public void setSplitRecords(final boolean splitRecords) {
        super.setSplitRecords(splitRecords);
    }

    @PipelineProperty(
            description = "Apply compression to output objects.",
            defaultValue = DEFAULT_USE_COMPRESSION_PROP_VALUE,
            displayPriority = 7)
    public void setUseCompression(final boolean useCompression) {
        outputFactory.setUseCompression(useCompression);
    }

    @PipelineProperty(
            description = "Compression method to apply, if compression is enabled. Supported values: " +
                          CompressionUtil.SUPPORTED_COMPRESSORS + ".",
            defaultValue = DEFAULT_COMPRESSION_METHOD_PROP_VALUE,
            displayPriority = 8)
    public void setCompressionMethod(final String compressionMethod) {
        try {
            outputFactory.setCompressionMethod(compressionMethod);
        } catch (final RuntimeException e) {
            error(e.getMessage(), e);
            throw e;
        }
    }

    @PipelineProperty(
            description = "A general header field used to specify caching policies.",
            displayPriority = 9)
    public void setCacheControl(final String cacheControl) {
        this.cacheControl = cacheControl;
    }

    @PipelineProperty(
            description = "Object presentational information.",
            displayPriority = 10)
    public void setContentDisposition(final String contentDisposition) {
        this.contentDisposition = contentDisposition;
    }

    @PipelineProperty(
            description = "The content encodings (like compression) that have been applied to the object's data.",
            displayPriority = 11)
    public void setContentEncoding(final String contentEncoding) {
        this.contentEncoding = contentEncoding;
    }

    @PipelineProperty(
            description = "The object type.",
            displayPriority = 12)
    public void setContentType(final String contentType) {
        this.contentType = contentType;
    }

    @PipelineProperty(
            description = "Whether to allow overwriting of existing objects.",
            defaultValue = DEFAULT_ALLOW_OVERWRITE,
            displayPriority = 13)
    public void setAllowOverwrite(final boolean allowOverwrite) {
        this.allowOverwrite = allowOverwrite;
    }
}
