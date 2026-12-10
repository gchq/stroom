package stroom.config.global.impl;

import com.google.inject.AbstractModule;
import com.google.inject.Provides;

import javax.annotation.processing.Generated;

/**
 * IMPORTANT - This whole file is generated using
 * {@link stroom.config.global.impl.GenerateConfigProvidersModule}
 * DO NOT edit it directly
 */
@Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
public class ConfigProvidersModule extends AbstractModule {

    // ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.activity.impl.dao.ActivityConfig getActivityConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.activity.impl.dao.ActivityConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ai.impl.AiBuildsConfig getAiBuildsConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ai.impl.AiBuildsConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ai.impl.AiCompactionConfig getAiCompactionConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ai.impl.AiCompactionConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ai.impl.AiConfig getAiConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ai.impl.AiConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ai.impl.AiInstructionSuggestionsConfig getAiInstructionSuggestionsConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ai.impl.AiInstructionSuggestionsConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ai.impl.AiPipelineStagesConfig getAiPipelineStagesConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ai.impl.AiPipelineStagesConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ai.impl.AiSampleUploadsConfig getAiSampleUploadsConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ai.impl.AiSampleUploadsConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ai.impl.AiSamplingConfig getAiSamplingConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ai.impl.AiSamplingConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ai.impl.AiSideCallsConfig getAiSideCallsConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ai.impl.AiSideCallsConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ai.impl.AiSteppingConfig getAiSteppingConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ai.impl.AiSteppingConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ai.impl.AiWorkspaceConfig getAiWorkspaceConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ai.impl.AiWorkspaceConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ai.impl.ErrorTriageConfig getErrorTriageConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ai.impl.ErrorTriageConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ai.impl.McpEndpointConfig getMcpEndpointConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ai.impl.McpEndpointConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ai.shared.AskStroomAiConfig getAskStroomAiConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ai.shared.AskStroomAiConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ai.shared.TableAnalysisConfig getTableAnalysisConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ai.shared.TableAnalysisConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.analytics.impl.AnalyticsConfig getAnalyticsConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.analytics.impl.AnalyticsConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.analytics.impl.EmailConfig getEmailConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.analytics.impl.EmailConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.annotation.impl.AnnotationConfig getAnnotationConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.annotation.impl.AnnotationConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.aws.common.AwsConfig getAwsConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.aws.common.AwsConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.aws.s3.impl.S3Config getS3Config(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.aws.s3.impl.S3Config.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.bytebuffer.ByteBufferPoolConfig getByteBufferPoolConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.bytebuffer.ByteBufferPoolConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.cluster.api.ClusterConfig getClusterConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.cluster.api.ClusterConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.cluster.lock.impl.dao.ClusterLockConfig getClusterLockConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.cluster.lock.impl.dao.ClusterLockConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.config.app.AppConfig getAppConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.config.app.AppConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.config.app.CrossModuleConfig getCrossModuleConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.config.app.CrossModuleConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.config.app.DataConfig getDataConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.config.app.DataConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.config.app.PropertyServiceConfig getPropertyServiceConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.config.app.PropertyServiceConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.config.app.SecurityConfig getSecurityConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.config.app.SecurityConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.config.app.SessionConfig getSessionConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.config.app.SessionConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.config.app.SessionCookieConfig getSessionCookieConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.config.app.SessionCookieConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.config.app.StatisticsConfig getStatisticsConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.config.app.StatisticsConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.config.common.NodeUriConfig getNodeUriConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.config.common.NodeUriConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.config.common.PublicUriConfig getPublicUriConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.config.common.PublicUriConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.config.common.UiUriConfig getUiUriConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.config.common.UiUriConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.contentindex.ContentIndexConfig getContentIndexConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.contentindex.ContentIndexConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.contentstore.impl.ContentStoreConfig getContentStoreConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.contentstore.impl.ContentStoreConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.core.receive.AutoContentCreationConfig getAutoContentCreationConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.core.receive.AutoContentCreationConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.credentials.impl.CredentialsConfig getCredentialsConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.credentials.impl.CredentialsConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.dashboard.impl.DashboardConfig getDashboardConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.dashboard.impl.DashboardConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.data.retention.api.DataRetentionConfig getDataRetentionConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.data.retention.api.DataRetentionConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.data.store.impl.fs.DataStoreServiceConfig getDataStoreServiceConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.data.store.impl.fs.DataStoreServiceConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.data.store.impl.fs.FsVolumeConfig getFsVolumeConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.data.store.impl.fs.FsVolumeConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.dataconnection.impl.DataConnectionConfig getDataConnectionConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.dataconnection.impl.DataConnectionConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.docstore.impl.DocStoreConfig getDocStoreConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.docstore.impl.DocStoreConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.document.asset.impl.DocumentAssetConfig getDocumentAssetConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.document.asset.impl.DocumentAssetConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.event.logging.impl.LoggingConfig getLoggingConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.event.logging.impl.LoggingConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.explorer.impl.ExplorerConfig getExplorerConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.explorer.impl.ExplorerConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.feed.impl.FeedConfig getFeedConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.feed.impl.FeedConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.gitrepo.impl.GitRepoConfig getGitRepoConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.gitrepo.impl.GitRepoConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.importexport.impl.ContentPackImportConfig getContentPackImportConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.importexport.impl.ContentPackImportConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.importexport.impl.ExportConfig getExportConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.importexport.impl.ExportConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.index.impl.IndexConfig getIndexConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.index.impl.IndexConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.index.impl.IndexShardSearchConfig getIndexShardSearchConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.index.impl.IndexShardSearchConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.index.impl.IndexShardWriterCacheConfig getIndexShardWriterCacheConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.index.impl.IndexShardWriterCacheConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.index.impl.IndexWriterConfig getIndexWriterConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.index.impl.IndexWriterConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.index.impl.db.IndexFieldDbConfig getIndexFieldDbConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.index.impl.db.IndexFieldDbConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.index.impl.selection.VolumeConfig getVolumeConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.index.impl.selection.VolumeConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.job.impl.JobSystemConfig getJobSystemConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.job.impl.JobSystemConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.kafka.impl.KafkaConfig getKafkaConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.kafka.impl.KafkaConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.lifecycle.impl.LifecycleConfig getLifecycleConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.lifecycle.impl.LifecycleConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.lmdb.LmdbLibraryConfig getLmdbLibraryConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.lmdb.LmdbLibraryConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.meta.impl.MetaServiceConfig getMetaServiceConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.meta.impl.MetaServiceConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.meta.impl.MetaValueConfig getMetaValueConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.meta.impl.MetaValueConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.node.impl.HeapHistogramConfig getHeapHistogramConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.node.impl.HeapHistogramConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.node.impl.NodeConfig getNodeConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.node.impl.NodeConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.node.impl.StatusConfig getStatusConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.node.impl.StatusConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.pipeline.PipelineConfig getPipelineConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.pipeline.PipelineConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.pipeline.destination.AppenderConfig getAppenderConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.pipeline.destination.AppenderConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.pipeline.filter.XmlSchemaConfig getXmlSchemaConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.pipeline.filter.XmlSchemaConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.pipeline.filter.XsltConfig getXsltConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.pipeline.filter.XsltConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.pipeline.refdata.ReferenceDataConfig getReferenceDataConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.pipeline.refdata.ReferenceDataConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.pipeline.refdata.ReferenceDataLmdbConfig getReferenceDataLmdbConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.pipeline.refdata.ReferenceDataLmdbConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.pipeline.refdata.ReferenceDataStagingLmdbConfig getReferenceDataStagingLmdbConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.pipeline.refdata.ReferenceDataStagingLmdbConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.pipeline.stepping.store.SteppingConfig getSteppingConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.pipeline.stepping.store.SteppingConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.planb.impl.PlanBConfig getPlanBConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.planb.impl.PlanBConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.processor.impl.ProcessorConfig getProcessorConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.processor.impl.ProcessorConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.query.common.v2.AnalyticResultStoreConfig getAnalyticResultStoreConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.query.common.v2.AnalyticResultStoreConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.query.common.v2.DuplicateCheckStoreConfig getDuplicateCheckStoreConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.query.common.v2.DuplicateCheckStoreConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.query.common.v2.SearchResultStoreConfig getSearchResultStoreConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.query.common.v2.SearchResultStoreConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.receive.common.ReceiveDataConfig getReceiveDataConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.receive.common.ReceiveDataConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.receive.common.S3EventConfig getS3EventConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.receive.common.S3EventConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.receive.rules.impl.StroomReceiptPolicyConfig getStroomReceiptPolicyConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.receive.rules.impl.StroomReceiptPolicyConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.search.elastic.CryptoConfig getCryptoConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.search.elastic.CryptoConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.search.elastic.ElasticClientConfig getElasticClientConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.search.elastic.ElasticClientConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.search.elastic.ElasticConfig getElasticConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.search.elastic.ElasticConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.search.elastic.indexing.ElasticIndexingConfig getElasticIndexingConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.search.elastic.indexing.ElasticIndexingConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.search.elastic.search.ElasticSearchConfig getElasticSearchConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.search.elastic.search.ElasticSearchConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.search.elastic.suggest.ElasticSuggestConfig getElasticSuggestConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.search.elastic.suggest.ElasticSuggestConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.search.extraction.ExtractionConfig getExtractionConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.search.extraction.ExtractionConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.search.impl.SearchConfig getSearchConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.search.impl.SearchConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.search.solr.SolrConfig getSolrConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.search.solr.SolrConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.search.solr.search.SolrSearchConfig getSolrSearchConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.search.solr.search.SolrSearchConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.security.common.impl.ContentSecurityConfig getContentSecurityConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.security.common.impl.ContentSecurityConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.security.identity.config.EmailConfig getEmailConfig2(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.security.identity.config.EmailConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.security.identity.config.IdentityConfig getIdentityConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.security.identity.config.IdentityConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.security.identity.config.OpenIdConfig getOpenIdConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.security.identity.config.OpenIdConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.security.identity.config.PasswordPolicyConfig getPasswordPolicyConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.security.identity.config.PasswordPolicyConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.security.identity.config.TokenConfig getTokenConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.security.identity.config.TokenConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.security.impl.AuthenticationConfig getAuthenticationConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.security.impl.AuthenticationConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.security.impl.AuthorisationConfig getAuthorisationConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.security.impl.AuthorisationConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.security.impl.CsrfConfig getCsrfConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.security.impl.CsrfConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.security.impl.EdgeAuthenticationConfig getEdgeAuthenticationConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.security.impl.EdgeAuthenticationConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.security.impl.EdgeLogoutConfig getEdgeLogoutConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.security.impl.EdgeLogoutConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.security.impl.StroomOpenIdConfig getStroomOpenIdConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.security.impl.StroomOpenIdConfig.class);
    }

    // Binding StroomOpenIdConfig to additional interface AbstractOpenIdConfig
    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.security.openid.api.AbstractOpenIdConfig getAbstractOpenIdConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.security.impl.StroomOpenIdConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.sqlstore.impl.SqlStoreConfig getSqlStoreConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.sqlstore.impl.SqlStoreConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.statistics.impl.InternalStatisticsConfig getInternalStatisticsConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.statistics.impl.InternalStatisticsConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.statistics.impl.sql.SQLStatisticsConfig getSQLStatisticsConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.statistics.impl.sql.SQLStatisticsConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.statistics.impl.sql.search.SearchConfig getSearchConfig2(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.statistics.impl.sql.search.SearchConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.storedquery.impl.StoredQueryConfig getStoredQueryConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.storedquery.impl.StoredQueryConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ui.config.shared.ActivityConfig getActivityConfig2(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ui.config.shared.ActivityConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ui.config.shared.AnalyticUiDefaultConfig getAnalyticUiDefaultConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ui.config.shared.AnalyticUiDefaultConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ui.config.shared.InfoPopupConfig getInfoPopupConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ui.config.shared.InfoPopupConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ui.config.shared.NodeMonitoringConfig getNodeMonitoringConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ui.config.shared.NodeMonitoringConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ui.config.shared.ProcessConfig getProcessConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ui.config.shared.ProcessConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ui.config.shared.QueryConfig getQueryConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ui.config.shared.QueryConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ui.config.shared.ReportUiDefaultConfig getReportUiDefaultConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ui.config.shared.ReportUiDefaultConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ui.config.shared.SourceConfig getSourceConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ui.config.shared.SourceConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ui.config.shared.SplashConfig getSplashConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ui.config.shared.SplashConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ui.config.shared.ThemeConfig getThemeConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ui.config.shared.ThemeConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ui.config.shared.UiConfig getUiConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.ui.config.shared.UiConfig.class);
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.util.xml.ParserConfig getParserConfig(
            final ConfigMapper configMapper) {
        return configMapper.getConfigObject(
                stroom.util.xml.ParserConfig.class);
    }

    // ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.ai.impl.AiPipelineStageConfig getAiPipelineStageConfigButThrow(
            final ConfigMapper configMapper) {
        throw new UnsupportedOperationException(
                "stroom.ai.impl.AiPipelineStageConfig cannot be injected directly. "
                        + "Inject a config class that uses it or one of its sub-class instead.");
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.analytics.impl.SmtpConfig getSmtpConfigButThrow(
            final ConfigMapper configMapper) {
        throw new UnsupportedOperationException(
                "stroom.analytics.impl.SmtpConfig cannot be injected directly. "
                        + "Inject a config class that uses it or one of its sub-class instead.");
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.aws.sqs.SqsConfig getSqsConfigButThrow(
            final ConfigMapper configMapper) {
        throw new UnsupportedOperationException(
                "stroom.aws.sqs.SqsConfig cannot be injected directly. "
                        + "Inject a config class that uses it or one of its sub-class instead.");
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.config.common.AbstractDbConfig getAbstractDbConfigButThrow(
            final ConfigMapper configMapper) {
        throw new UnsupportedOperationException(
                "stroom.config.common.AbstractDbConfig cannot be injected directly. "
                        + "Inject a config class that uses it or one of its sub-class instead.");
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.config.common.ConnectionConfig getConnectionConfigButThrow(
            final ConfigMapper configMapper) {
        throw new UnsupportedOperationException(
                "stroom.config.common.ConnectionConfig cannot be injected directly. "
                        + "Inject a config class that uses it or one of its sub-class instead.");
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.config.common.ConnectionPoolConfig getConnectionPoolConfigButThrow(
            final ConfigMapper configMapper) {
        throw new UnsupportedOperationException(
                "stroom.config.common.ConnectionPoolConfig cannot be injected directly. "
                        + "Inject a config class that uses it or one of its sub-class instead.");
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.query.common.v2.ResultStoreLmdbConfig getResultStoreLmdbConfigButThrow(
            final ConfigMapper configMapper) {
        throw new UnsupportedOperationException(
                "stroom.query.common.v2.ResultStoreLmdbConfig cannot be injected directly. "
                        + "Inject a config class that uses it or one of its sub-class instead.");
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.query.common.v2.ResultStoreMapConfig getResultStoreMapConfigButThrow(
            final ConfigMapper configMapper) {
        throw new UnsupportedOperationException(
                "stroom.query.common.v2.ResultStoreMapConfig cannot be injected directly. "
                        + "Inject a config class that uses it or one of its sub-class instead.");
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.security.identity.config.SmtpConfig getSmtpConfig2ButThrow(
            final ConfigMapper configMapper) {
        throw new UnsupportedOperationException(
                "stroom.security.identity.config.SmtpConfig cannot be injected directly. "
                        + "Inject a config class that uses it or one of its sub-class instead.");
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.util.cache.CacheConfig getCacheConfigButThrow(
            final ConfigMapper configMapper) {
        throw new UnsupportedOperationException(
                "stroom.util.cache.CacheConfig cannot be injected directly. "
                        + "Inject a config class that uses it or one of its sub-class instead.");
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.util.http.HttpAuthConfiguration getHttpAuthConfigurationButThrow(
            final ConfigMapper configMapper) {
        throw new UnsupportedOperationException(
                "stroom.util.http.HttpAuthConfiguration cannot be injected directly. "
                        + "Inject a config class that uses it or one of its sub-class instead.");
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.util.http.HttpClientConfiguration getHttpClientConfigurationButThrow(
            final ConfigMapper configMapper) {
        throw new UnsupportedOperationException(
                "stroom.util.http.HttpClientConfiguration cannot be injected directly. "
                        + "Inject a config class that uses it or one of its sub-class instead.");
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.util.http.HttpProxyConfiguration getHttpProxyConfigurationButThrow(
            final ConfigMapper configMapper) {
        throw new UnsupportedOperationException(
                "stroom.util.http.HttpProxyConfiguration cannot be injected directly. "
                        + "Inject a config class that uses it or one of its sub-class instead.");
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.util.http.HttpTlsConfiguration getHttpTlsConfigurationButThrow(
            final ConfigMapper configMapper) {
        throw new UnsupportedOperationException(
                "stroom.util.http.HttpTlsConfiguration cannot be injected directly. "
                        + "Inject a config class that uses it or one of its sub-class instead.");
    }

    @Generated("stroom.config.global.impl.GenerateConfigProvidersModule")
    @Provides
    @SuppressWarnings("unused")
    stroom.util.net.UriConfig getUriConfigButThrow(
            final ConfigMapper configMapper) {
        throw new UnsupportedOperationException(
                "stroom.util.net.UriConfig cannot be injected directly. "
                        + "Inject a config class that uses it or one of its sub-class instead.");
    }

}
