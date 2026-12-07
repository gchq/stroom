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

package stroom.aws.s3.impl;

import stroom.aws.common.AwsConfig;
import stroom.aws.common.AwsIdentityResolver;
import stroom.aws.common.AwsIdentityRules;
import stroom.aws.common.ResolvedAwsIdentity;
import stroom.aws.common.shared.AwsBasicCredentials;
import stroom.aws.common.shared.AwsCaller;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.aws.common.shared.AwsProfileCredentials;
import stroom.aws.s3.client.S3ClientKey;
import stroom.aws.s3.client.StaleAwsIdentityException;
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.aws.s3.shared.S3ConfigDoc;
import stroom.credentials.shared.AwsKeySecret;
import stroom.docref.DocRef;
import stroom.meta.api.AttributeMap;
import stroom.pipeline.errorhandler.ErrorReceiver;
import stroom.pipeline.errorhandler.ErrorReceiverProxy;
import stroom.pipeline.errorhandler.ProcessException;
import stroom.pipeline.state.MetaDataHolder;
import stroom.pipeline.state.MetaHolder;
import stroom.pipeline.writer.Output;
import stroom.util.shared.PermissionException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;

class TestS3Appender {

    private static final DocRef S3_CONFIG = S3ConfigDoc.buildDocRef()
            .uuid("s3-config-uuid")
            .name("My S3")
            .build();
    private static final AwsIdentity CREDENTIAL = AwsIdentity.builder()
            .source(AwsIdentitySource.CREDENTIAL)
            .credentialName("s3-key")
            .build();
    private static final S3ClientConfig CONFIG = S3ClientConfig.builder()
            .region("eu-west-2")
            .build();

    private final S3ClientConfigCache cache = Mockito.mock(S3ClientConfigCache.class);
    private final S3ManagerFactory managerFactory = Mockito.mock(S3ManagerFactory.class);
    private final AwsIdentityResolver resolver = Mockito.mock(AwsIdentityResolver.class);
    private final S3AppenderTempDir tempDir = Mockito.mock(S3AppenderTempDir.class);

    @TempDir
    private Path dir;

    @Test
    void identityIsResolvedAsTheRunAsUser() {
        final ResolvedAwsIdentity resolved = new ResolvedAwsIdentity(
                CREDENTIAL, new AwsKeySecret("AKIA", "secret"), "cred-uuid", "stroom-node1a", "node1a");
        Mockito.when(resolver.resolveAsCurrentUserForNode(CREDENTIAL, AwsCaller.S3)).thenReturn(resolved);

        start(nothingAllowed(), new S3ClientSettings(CONFIG, CREDENTIAL));

        Mockito.verify(managerFactory).createS3Manager(CONFIG, resolved);
    }

    @Test
    void runAsUserWithoutUseOnTheCredentialIsRefused() {
        Mockito.when(resolver.resolveAsCurrentUserForNode(CREDENTIAL, AwsCaller.S3))
                .thenThrow(new PermissionException(null, "Unable to use credential 's3-key'."));

        assertThatThrownBy(() -> start(nothingAllowed(), new S3ClientSettings(CONFIG, CREDENTIAL)))
                .isInstanceOf(ProcessException.class)
                .hasMessageContaining("Unable to use credential 's3-key'");
        Mockito.verifyNoInteractions(managerFactory);
    }

    @Test
    void inlineDefaultChainIsRefusedUnlessAllowed() {
        assertThatThrownBy(() -> start(nothingAllowed(), new S3ClientSettings(CONFIG, null)))
                .isInstanceOf(ProcessException.class)
                .hasMessageContaining("aws.allowDefaultCredentials");
        Mockito.verifyNoInteractions(managerFactory, resolver);
    }

    @Test
    void inlineDefaultChainIsUsedWhenAllowed() {
        start(new AwsIdentityRules(() -> new AwsConfig(true, List.of(), List.of())),
                new S3ClientSettings(CONFIG, null));

        Mockito.verify(managerFactory).createS3Manager(CONFIG, null);
        Mockito.verifyNoInteractions(resolver);
    }

    @Test
    void inlineKeyIsUsed() {
        final S3ClientConfig withKey = CONFIG.copy()
                .credentials(new AwsBasicCredentials("AKIA", "secret"))
                .build();

        start(nothingAllowed(), new S3ClientSettings(withKey, null));

        Mockito.verify(managerFactory).createS3Manager(withKey, null);
    }

    @Test
    void inlineProfileFilePathIsRefused() {
        final S3ClientConfig withFile = CONFIG.copy()
                .credentials(new AwsProfileCredentials("p", "/etc/aws/credentials"))
                .build();

        assertThatThrownBy(() -> start(nothingAllowed(), new S3ClientSettings(withFile, null)))
                .isInstanceOf(ProcessException.class)
                .hasMessageContaining("profileFilePath");
        Mockito.verifyNoInteractions(managerFactory);
    }

    @Test
    void identityBesideInlineCredentialsIsRefused() {
        final S3ClientConfig withKey = CONFIG.copy()
                .credentials(new AwsBasicCredentials("AKIA", "secret"))
                .build();

        assertThatThrownBy(() -> start(nothingAllowed(), new S3ClientSettings(withKey, CREDENTIAL)))
                .isInstanceOf(ProcessException.class)
                .hasMessageContaining("may not set credentials or assumeRole");
        Mockito.verifyNoInteractions(managerFactory, resolver);
    }

    @Test
    void endpointOverrideWithTheServersIdentityIsRefused() {
        final AwsIdentity defaultIdentity = AwsIdentity.builder()
                .source(AwsIdentitySource.DEFAULT)
                .build();
        final S3ClientConfig withEndpoint = CONFIG.copy()
                .endpointOverride("https://minio.example.org")
                .build();

        assertThatThrownBy(() -> start(
                new AwsIdentityRules(() -> new AwsConfig(true, List.of(), List.of())),
                new S3ClientSettings(withEndpoint, defaultIdentity)))
                .isInstanceOf(ProcessException.class)
                .hasMessageContaining("endpointOverride");
        Mockito.verifyNoInteractions(managerFactory, resolver);
    }

    @Test
    void runAsUserWithoutUseOnTheDocumentIsRefused() {
        Mockito.when(cache.get(S3_CONFIG)).thenThrow(new PermissionException(null, "No Use on My S3"));

        assertThatThrownBy(() -> appender(nothingAllowed()).startProcessing())
                .isInstanceOf(PermissionException.class);
        Mockito.verifyNoInteractions(managerFactory, resolver);
    }

    /// A credential changed while the task runs: the pool refuses the identity resolved before, so
    /// the appender resolves it again and uploads with the credential as it is now.
    @Test
    void credentialChangedDuringProcessingIsResolvedAgain() throws IOException {
        final ResolvedAwsIdentity before = resolved("AKIA-OLD");
        final ResolvedAwsIdentity after = resolved("AKIA-NEW");
        Mockito.when(resolver.resolveAsCurrentUserForNode(CREDENTIAL, AwsCaller.S3)).thenReturn(before, after);
        final S3Manager stale = manager();
        final S3Manager current = manager();
        Mockito.when(managerFactory.createS3Manager(CONFIG, before)).thenReturn(stale);
        Mockito.when(managerFactory.createS3Manager(CONFIG, after)).thenReturn(current);
        Mockito.doThrow(new RuntimeException("Upload failed",
                        new StaleAwsIdentityException(new S3ClientKey(CONFIG, before))))
                .when(stale)
                .upload(any(), any(), any(), Mockito.<AttributeMap>any(), any(), any(), anyBoolean());
        final S3Appender appender = startWith(new S3ClientSettings(CONFIG, CREDENTIAL));

        appender.createOutput().close();

        Mockito.verify(current).upload(any(), any(), any(), Mockito.<AttributeMap>any(), any(), any(), anyBoolean());
        Mockito.verify(resolver, Mockito.times(2)).resolveAsCurrentUserForNode(CREDENTIAL, AwsCaller.S3);
    }

    /// A credential deleted, or no longer usable by the run-as user, while the task runs fails the
    /// task rather than going on with the old key.
    @Test
    void credentialRemovedDuringProcessingFailsTheTask() throws IOException {
        final ResolvedAwsIdentity before = resolved("AKIA-OLD");
        Mockito.when(resolver.resolveAsCurrentUserForNode(CREDENTIAL, AwsCaller.S3))
                .thenReturn(before)
                .thenThrow(new PermissionException(null, "Unable to use credential 's3-key'."));
        final S3Manager stale = manager();
        Mockito.when(managerFactory.createS3Manager(CONFIG, before)).thenReturn(stale);
        Mockito.doThrow(new StaleAwsIdentityException(new S3ClientKey(CONFIG, before)))
                .when(stale)
                .upload(any(), any(), any(), Mockito.<AttributeMap>any(), any(), any(), anyBoolean());
        final S3Appender appender = startWith(new S3ClientSettings(CONFIG, CREDENTIAL));
        final Output output = appender.createOutput();

        assertThatThrownBy(output::close)
                .isInstanceOf(ProcessException.class)
                .hasMessageContaining("Unable to use credential 's3-key'");
        Mockito.verify(stale).upload(any(), any(), any(), Mockito.<AttributeMap>any(), any(), any(), anyBoolean());
    }

    /// Other upload failures are not retried.
    @Test
    void otherUploadFailuresAreNotRetried() throws IOException {
        final ResolvedAwsIdentity before = resolved("AKIA-OLD");
        Mockito.when(resolver.resolveAsCurrentUserForNode(CREDENTIAL, AwsCaller.S3)).thenReturn(before);
        final S3Manager manager = manager();
        Mockito.when(managerFactory.createS3Manager(CONFIG, before)).thenReturn(manager);
        Mockito.doThrow(new RuntimeException("Bucket gone"))
                .when(manager)
                .upload(any(), any(), any(), Mockito.<AttributeMap>any(), any(), any(), anyBoolean());
        final S3Appender appender = startWith(new S3ClientSettings(CONFIG, CREDENTIAL));
        final Output output = appender.createOutput();

        assertThatThrownBy(output::close)
                .isInstanceOf(ProcessException.class)
                .hasMessageContaining("Bucket gone");
        Mockito.verify(resolver).resolveAsCurrentUserForNode(CREDENTIAL, AwsCaller.S3);
    }

    @Test
    void missingDocumentIsRefused() {
        Mockito.when(cache.get(S3_CONFIG)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> appender(nothingAllowed()).startProcessing())
                .isInstanceOf(ProcessException.class)
                .hasMessageContaining("Unable to load S3 client config");
    }

    private S3Appender startWith(final S3ClientSettings settings) {
        Mockito.when(tempDir.createTempFile()).thenReturn(dir.resolve("output.tmp"));
        Mockito.when(cache.get(S3_CONFIG)).thenReturn(Optional.of(settings));
        final S3Appender appender = appender(nothingAllowed());
        appender.startProcessing();
        return appender;
    }

    private S3Manager manager() {
        final S3Manager manager = Mockito.mock(S3Manager.class);
        Mockito.when(manager.createBucketName(any(), any(), any())).thenReturn("bucket");
        Mockito.when(manager.createKey(any(), any(), any(), any())).thenReturn("key");
        return manager;
    }

    private static ResolvedAwsIdentity resolved(final String accessKeyId) {
        return new ResolvedAwsIdentity(
                CREDENTIAL, new AwsKeySecret(accessKeyId, "secret"), "cred-uuid", "stroom-node1a", "node1a");
    }

    private void start(final AwsIdentityRules rules, final S3ClientSettings settings) {
        Mockito.when(cache.get(S3_CONFIG)).thenReturn(Optional.of(settings));
        appender(rules).startProcessing();
    }

    private S3Appender appender(final AwsIdentityRules rules) {
        final S3Appender appender = new S3Appender(
                new ErrorReceiverProxy(Mockito.mock(ErrorReceiver.class)),
                Mockito.mock(MetaDataHolder.class),
                Mockito.mock(MetaHolder.class),
                tempDir,
                cache,
                managerFactory,
                rules,
                resolver);
        appender.setS3Config(S3_CONFIG);
        return appender;
    }

    private static AwsIdentityRules nothingAllowed() {
        return new AwsIdentityRules(AwsConfig::new);
    }
}
