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

package stroom.credentials.impl;

import stroom.ai.shared.KeyStoreType;
import stroom.credentials.api.StoredSecret;
import stroom.credentials.shared.AccessTokenSecret;
import stroom.credentials.shared.AwsKeySecret;
import stroom.credentials.shared.Credential;
import stroom.credentials.shared.CredentialType;
import stroom.credentials.shared.CredentialWithPerms;
import stroom.credentials.shared.FindCredentialRequest;
import stroom.credentials.shared.KeyStoreFileSecret;
import stroom.credentials.shared.KeyStoreSecret;
import stroom.credentials.shared.PutCredentialRequest;
import stroom.credentials.shared.ReplaceSecretRequest;
import stroom.credentials.shared.UsernamePasswordSecret;
import stroom.docref.DocRef;
import stroom.resource.api.ResourceStore;
import stroom.security.api.DocumentPermissionService;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.util.entityevent.EntityAction;
import stroom.util.entityevent.EntityEvent;
import stroom.util.entityevent.EntityEventBatch;
import stroom.util.entityevent.EntityEventBus;
import stroom.util.io.PathCreator;
import stroom.util.shared.PageRequest;
import stroom.util.shared.PermissionException;
import stroom.util.shared.ResourceKey;
import stroom.util.shared.ResultPage;
import stroom.util.shared.UserRef;

import jakarta.inject.Provider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import javax.crypto.spec.SecretKeySpec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TestCredentialsService {

    private static final String UUID = "6f3c8a52-1d47-4b8e-9f0a-2c5d7e9b1a34";

    @Mock
    private CredentialsDao credentialsDao;
    @Mock
    private SecurityContext securityContext;
    @Mock
    private DocumentPermissionService documentPermissionService;
    @Mock
    private ResourceStore resourceStore;
    @Mock
    private PathCreator pathCreator;

    private CredentialsService credentialsService;
    private CredentialsConfig credentialsConfig = new CredentialsConfig();
    private final List<EntityEvent> events = new ArrayList<>();

    @BeforeEach
    void setUp() {
        final Provider<CredentialsConfig> credentialsConfigProvider = () -> credentialsConfig;
        credentialsService = new CredentialsService(
                credentialsDao,
                securityContext,
                () -> documentPermissionService,
                () -> resourceStore,
                pathCreator,
                credentialsConfigProvider,
                new KeyStoreFilePathChecker(pathCreator, credentialsConfigProvider),
                new CredentialExpiryChecker(credentialsConfigProvider),
                new KeyStoreCertificateExpiryReader(
                        new KeyStoreFilePathChecker(pathCreator, credentialsConfigProvider)),
                () -> new RecordingEntityEventBus(events));
        // Lenient as getKeyStore() is used internally so doesn't check the app permission
        lenient().when(securityContext.hasAppPermission(AppPermission.CREDENTIALS)).thenReturn(true);
    }

    @Test
    void testDeleteRemovesTheCredentialsPermissions() {
        when(securityContext.hasDocumentPermission(any(DocRef.class), eq(DocumentPermission.DELETE)))
                .thenReturn(true);

        credentialsService.deleteCredentialsAndSecret(UUID);

        verify(credentialsDao).deleteCredentialsAndSecret(UUID);
        // Creating it made its creator the owner, so a delete that left that row behind would leave
        // a permission on a credential that no longer exists.
        final ArgumentCaptor<DocRef> removed = ArgumentCaptor.forClass(DocRef.class);
        verify(documentPermissionService).removeAllDocumentPermissions(removed.capture());
        assertThat(removed.getValue().getType())
                .isEqualTo(Credential.TYPE);
        assertThat(removed.getValue().getUuid())
                .isEqualTo(UUID);
    }

    @Test
    void testDeleteWithoutPermissionRemovesNothing() {
        assertThatThrownBy(() -> credentialsService.deleteCredentialsAndSecret(UUID))
                .isInstanceOf(PermissionException.class);

        verify(credentialsDao, never()).deleteCredentialsAndSecret(any());
        verify(documentPermissionService, never()).removeAllDocumentPermissions(any(DocRef.class));
    }

    @Test
    void testFailedDeleteKeepsThePermissions() {
        when(securityContext.hasDocumentPermission(any(DocRef.class), eq(DocumentPermission.DELETE)))
                .thenReturn(true);
        doThrow(new RuntimeException("database unavailable"))
                .when(credentialsDao).deleteCredentialsAndSecret(UUID);

        assertThatThrownBy(() -> credentialsService.deleteCredentialsAndSecret(UUID))
                .hasMessage("database unavailable");

        verify(documentPermissionService, never()).removeAllDocumentPermissions(any(DocRef.class));
    }

    @Test
    void testStoringANewCredentialMakesItsCreatorTheOwner() {
        final UserRef creator = UserRef.builder().uuid("creator-uuid").subjectId("creator").build();
        when(securityContext.getUserRef()).thenReturn(creator);
        final Credential credential = new Credential(UUID,
                "a credential",
                null,
                null,
                null,
                null,
                CredentialType.USERNAME_PASSWORD,
                null,
                null);

        credentialsService.storeCredentials(new PutCredentialRequest(credential,
                new UsernamePasswordSecret("user", "password")));

        verify(credentialsDao).putStoredSecret(any(), anyBoolean());
        verify(documentPermissionService).setPermission(credential.asDocRef(), creator, DocumentPermission.OWNER);
    }

    @Test
    void testStoringANewCredentialWithoutASecretIsRejected() {
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(null);

        assertThatThrownBy(() -> credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("a credential", CredentialType.USERNAME_PASSWORD, null),
                null)))
                .isInstanceOf(IllegalArgumentException.class);

        verify(credentialsDao, never()).putStoredSecret(any(), anyBoolean());
        assertThat(events).isEmpty();
    }

    /// Nothing can have been built from a new credential, and a CREATE would make every node
    /// rebuild its explorer tree.
    @Test
    void testCreatingACredentialFiresNoEvent() {
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(null);
        when(securityContext.getUserIdentityForAudit()).thenReturn("creator");

        credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("aws", CredentialType.AWS_KEY, null),
                new AwsKeySecret("AKIAEXAMPLE", "secret")));

        verify(credentialsDao).putStoredSecret(any(), anyBoolean());
        assertThat(events).isEmpty();
    }

    /// Documents name the credential they use, so a rename must tell listeners the old name.
    @Test
    void testRenamingACredentialFiresAnUpdateEventWithTheOldName() {
        allowEdit();
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(createStoredCredential());
        when(credentialsDao.updateCredential(any())).thenReturn(true);

        credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("new name", CredentialType.USERNAME_PASSWORD, null),
                null));

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.getAction()).isEqualTo(EntityAction.UPDATE);
            assertThat(event.getDocRef().getName()).isEqualTo("new name");
            assertThat(DocRef.equalsAll(
                    event.getDocRef(), new DocRef(Credential.TYPE, UUID, "new name"))).isTrue();
            assertThat(DocRef.equalsAll(
                    event.getOldDocRef(), new DocRef(Credential.TYPE, UUID, "a credential"))).isTrue();
        });
    }

    /// An update that keeps the name still gives the old doc ref, so a listener compares the names.
    @Test
    void testUpdatingTheExpiryFiresAnUpdateEventWithTheSameName() {
        allowEdit();
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(createStoredCredential());
        when(credentialsDao.updateCredential(any())).thenReturn(true);

        credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("a credential", CredentialType.USERNAME_PASSWORD, 5_000L),
                null));

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.getAction()).isEqualTo(EntityAction.UPDATE);
            assertThat(event.getDocRef().getName()).isEqualTo("a credential");
            assertThat(event.getOldDocRef().getName()).isEqualTo("a credential");
        });
    }

    @Test
    void testDeletingACredentialFiresAnUpdateEventWithItsName() {
        when(securityContext.hasDocumentPermission(any(DocRef.class), eq(DocumentPermission.DELETE)))
                .thenReturn(true);
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(createStoredCredential());

        credentialsService.deleteCredentialsAndSecret(UUID);

        verify(credentialsDao).deleteCredentialsAndSecret(UUID);
        assertThat(events).singleElement().satisfies(event -> {
            // Not DELETE, which would rebuild the explorer tree on every node.
            assertThat(event.getAction()).isEqualTo(EntityAction.UPDATE);
            assertThat(DocRef.equalsAll(
                    event.getDocRef(), new DocRef(Credential.TYPE, UUID, "a credential"))).isTrue();
            assertThat(event.getOldDocRef()).isNull();
        });
    }

    /// The event goes as soon as the credential is deleted, so a failure clearing up its
    /// permissions afterwards still tells every node to drop what was built from it.
    @Test
    void testDeletingACredentialFiresItsEventBeforeClearingUp() {
        when(securityContext.hasDocumentPermission(any(DocRef.class), eq(DocumentPermission.DELETE)))
                .thenReturn(true);
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(createStoredCredential());
        doThrow(new RuntimeException("database down"))
                .when(documentPermissionService).removeAllDocumentPermissions(any(DocRef.class));

        assertThatThrownBy(() -> credentialsService.deleteCredentialsAndSecret(UUID))
                .hasMessage("database down");

        assertThat(events).singleElement()
                .satisfies(event -> assertThat(event.getAction()).isEqualTo(EntityAction.UPDATE));
    }

    @Test
    void testDeletingAMissingCredentialFiresNoEvent() {
        when(securityContext.hasDocumentPermission(any(DocRef.class), eq(DocumentPermission.DELETE)))
                .thenReturn(true);
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(null);

        credentialsService.deleteCredentialsAndSecret(UUID);

        assertThat(events).isEmpty();
    }

    @Test
    void testDeleteWithoutPermissionFiresNoEvent() {
        assertThatThrownBy(() -> credentialsService.deleteCredentialsAndSecret(UUID))
                .isInstanceOf(PermissionException.class);

        verify(credentialsDao, never()).deleteCredentialsAndSecret(any());
        assertThat(events).isEmpty();
    }

    @Test
    void testStoringANewCredentialWithTheWrongSecretTypeIsRejected() {
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(null);

        assertThatThrownBy(() -> credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("a credential", CredentialType.ACCESS_TOKEN, null),
                new UsernamePasswordSecret("user", "password"))))
                .isInstanceOf(IllegalArgumentException.class);

        verify(credentialsDao, never()).putStoredSecret(any(), anyBoolean());
        assertThat(events).isEmpty();
    }

    @Test
    void testAwsKeySecretMustBeStoredAsAnAwsKeyCredential() {
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(null);

        assertThatThrownBy(() -> credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("a credential", CredentialType.USERNAME_PASSWORD, null),
                new AwsKeySecret("AKIAEXAMPLE", "secret"))))
                .isInstanceOf(IllegalArgumentException.class);

        verify(credentialsDao, never()).putStoredSecret(any(), anyBoolean());
    }

    @Test
    void testAwsKeyCredentialIsStored() {
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(null);
        when(securityContext.getUserIdentityForAudit()).thenReturn("creator");

        credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("aws", CredentialType.AWS_KEY, null),
                new AwsKeySecret("AKIAEXAMPLE", "secret")));

        verify(credentialsDao).putStoredSecret(any(), anyBoolean());
    }

    /// gh-5815: changing the name or expiry of existing credentials must not need the secret
    /// re-entered, and must not overwrite the stored secret.
    @Test
    void testUpdatingAnExistingCredentialKeepsItsSecret() {
        allowEdit();
        when(securityContext.getUserIdentityForAudit()).thenReturn("editor");
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(createStoredCredential());
        when(credentialsDao.updateCredential(any())).thenReturn(true);

        credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("new name", CredentialType.USERNAME_PASSWORD, 2_000L),
                null));

        verify(credentialsDao, never()).putStoredSecret(any(), anyBoolean());
        verify(credentialsDao, never()).updateSecret(any());
        final ArgumentCaptor<Credential> updated = ArgumentCaptor.forClass(Credential.class);
        verify(credentialsDao).updateCredential(updated.capture());
        assertThat(updated.getValue().getName())
                .isEqualTo("new name");
        assertThat(updated.getValue().getExpiryTimeMs())
                .isEqualTo(2_000L);
        assertThat(updated.getValue().getCreateUser())
                .isEqualTo("creator");
        assertThat(updated.getValue().getUpdateUser())
                .isEqualTo("editor");
        verify(documentPermissionService, never()).setPermission(any(), any(), any());
    }

    @Test
    void testUpdatingAnExistingCredentialIgnoresAnySecretSent() {
        allowEdit();
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(createStoredCredential());
        when(credentialsDao.updateCredential(any())).thenReturn(true);

        credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("a credential", CredentialType.USERNAME_PASSWORD, null),
                new UsernamePasswordSecret("user", "not stored")));

        verify(credentialsDao, never()).putStoredSecret(any(), anyBoolean());
        verify(credentialsDao, never()).updateSecret(any());
        verify(credentialsDao).updateCredential(any());
    }

    @Test
    void testUpdatingACredentialDeletedMeanwhileIsRejected() {
        allowEdit();
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(createStoredCredential());
        when(credentialsDao.updateCredential(any())).thenReturn(false);

        assertThatThrownBy(() -> credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("a credential", CredentialType.USERNAME_PASSWORD, null),
                null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not found");
        assertThat(events).isEmpty();
    }

    @Test
    void testChangingTheTypeOfAnExistingCredentialIsRejected() {
        allowEdit();
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(createStoredCredential());

        assertThatThrownBy(() -> credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("a credential", CredentialType.ACCESS_TOKEN, null),
                null)))
                .isInstanceOf(IllegalArgumentException.class);

        verify(credentialsDao, never()).updateCredential(any());
        assertThat(events).isEmpty();
    }

    @Test
    void testUpdatingWithoutEditPermissionIsRejected() {
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(createStoredCredential());

        assertThatThrownBy(() -> credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("new name", CredentialType.USERNAME_PASSWORD, null),
                null)))
                .isInstanceOf(PermissionException.class);

        verify(credentialsDao, never()).updateCredential(any());
        assertThat(events).isEmpty();
    }

    /// A new credential with the name of an existing one must be rejected, not stored over the
    /// existing one (which would hand its secret to the new owner).
    @Test
    void testCreatingACredentialWithATakenNameIsRejected() {
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(null);
        when(credentialsDao.getCredentialByName("taken")).thenReturn(createOtherCredential("taken"));

        assertThatThrownBy(() -> credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("taken", CredentialType.USERNAME_PASSWORD, null),
                new UsernamePasswordSecret("user", "password"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("already exist");

        verify(credentialsDao, never()).putStoredSecret(any(), anyBoolean());
        verify(documentPermissionService, never()).setPermission(any(), any(), any());
        assertThat(events).isEmpty();
    }

    @Test
    void testRenamingToATakenNameIsRejected() {
        allowEdit();
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(createStoredCredential());
        when(credentialsDao.getCredentialByName("taken")).thenReturn(createOtherCredential("taken"));

        assertThatThrownBy(() -> credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("taken", CredentialType.USERNAME_PASSWORD, null),
                null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("already exist");

        verify(credentialsDao, never()).updateCredential(any());
        assertThat(events).isEmpty();
    }

    @Test
    void testKeepingTheSameNameIsAllowed() {
        allowEdit();
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(createStoredCredential());
        when(credentialsDao.getCredentialByName("a credential")).thenReturn(createStoredCredential());
        when(credentialsDao.updateCredential(any())).thenReturn(true);

        credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("a credential", CredentialType.USERNAME_PASSWORD, 5_000L),
                null));

        verify(credentialsDao).updateCredential(any());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  "})
    void testBlankNameIsRejected(final String name) {

        assertThatThrownBy(() -> credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential(name, CredentialType.USERNAME_PASSWORD, null),
                new UsernamePasswordSecret("user", "password"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("name");

        verify(credentialsDao, never())
                .putStoredSecret(any(), anyBoolean());
    }

    @Test
    void testReplaceSecret() {
        allowEdit();
        final StoredSecret storedSecret = createStoredSecret();
        when(securityContext.getUserIdentityForAudit()).thenReturn("editor");
        when(credentialsDao.getStoredSecretByUuid(storedSecret.uuid())).thenReturn(storedSecret);
        when(credentialsDao.updateSecret(any())).thenReturn(true);
        final Credential afterUpdate = createStoredCredential();
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(afterUpdate);
        final UsernamePasswordSecret newSecret = new UsernamePasswordSecret("user", "new password");

        final Credential result = credentialsService.replaceSecret(
                new ReplaceSecretRequest(storedSecret.credential(), newSecret, 3_000L));

        final ArgumentCaptor<StoredSecret> stored = ArgumentCaptor.forClass(StoredSecret.class);
        verify(credentialsDao).updateSecret(stored.capture());
        verify(credentialsDao, never()).putStoredSecret(any(), anyBoolean());
        verify(credentialsDao, never()).updateCredential(any());
        assertThat(stored.getValue().secret())
                .isEqualTo(newSecret);
        // The credential keeps its identity so everything that refers to it carries on working
        assertThat(stored.getValue().credential().getUuid())
                .isEqualTo(UUID);
        assertThat(stored.getValue().credential().getUpdateUser())
                .isEqualTo("editor");
        // The expiry belongs to the new secret
        assertThat(stored.getValue().credential().getExpiryTimeMs())
                .isEqualTo(3_000L);
        assertThat(result)
                .isSameAs(afterUpdate);
        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.getAction()).isEqualTo(EntityAction.UPDATE);
            assertThat(DocRef.equalsAll(event.getDocRef(), afterUpdate.asDocRef())).isTrue();
            assertThat(event.getOldDocRef()).isNull();
        });
    }

    @Test
    void testReplaceSecretWithoutASecretIsRejected() {
        final StoredSecret storedSecret = createStoredSecret();
        assertThatThrownBy(() -> credentialsService.replaceSecret(
                new ReplaceSecretRequest(
                        storedSecret.credential(),
                        null,
                        null)))
                .isInstanceOf(NullPointerException.class);

        verify(credentialsDao, never()).updateSecret(any());
        assertThat(events).isEmpty();
    }

    @Test
    void testReplaceSecretWithTheWrongSecretTypeIsRejected() {
        allowEdit();
        final StoredSecret storedSecret = createStoredSecret();
        when(credentialsDao.getStoredSecretByUuid(storedSecret.uuid()))
                .thenReturn(storedSecret);

        assertThatThrownBy(() -> credentialsService.replaceSecret(new ReplaceSecretRequest(
                storedSecret.credential(),
                new AccessTokenSecret("token"),
                null)))
                .isInstanceOf(IllegalArgumentException.class);

        verify(credentialsDao, never())
                .updateSecret(any());
        assertThat(events).isEmpty();
    }

    @Test
    void testReplaceSecretOfMissingCredentialIsRejected() {
        allowEdit();
        final StoredSecret storedSecret = createStoredSecret();
        when(credentialsDao.getStoredSecretByUuid(storedSecret.uuid()))
                .thenReturn(null);

        assertThatThrownBy(() -> credentialsService.replaceSecret(new ReplaceSecretRequest(
                storedSecret.credential(),
                new UsernamePasswordSecret("user", "password"),
                null)))
                .isInstanceOf(IllegalArgumentException.class);

        verify(credentialsDao, never()).updateSecret(any());
        assertThat(events).isEmpty();
    }

    @Test
    void testReplaceSecretOfACredentialDeletedMeanwhileIsRejected() {
        allowEdit();
        final StoredSecret storedSecret = createStoredSecret();
        when(credentialsDao.getStoredSecretByUuid(storedSecret.uuid()))
                .thenReturn(storedSecret);
        when(credentialsDao.updateSecret(any())).thenReturn(false);

        assertThatThrownBy(() -> credentialsService.replaceSecret(new ReplaceSecretRequest(
                storedSecret.credential(),
                new UsernamePasswordSecret("user", "password"),
                null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not found");
        assertThat(events).isEmpty();
    }

    /// Without permission the same error must be given whether or not the credential exists,
    /// so it can't be used to find out which credentials exist.
    @Test
    void testReplaceSecretWithoutEditPermissionIsRejectedBeforeLookup() {
        final StoredSecret storedSecret = createStoredSecret();
        assertThatThrownBy(() -> credentialsService.replaceSecret(new ReplaceSecretRequest(
                storedSecret.credential(),
                new UsernamePasswordSecret("user", "password"),
                null)))
                .isInstanceOf(PermissionException.class);

        verify(credentialsDao, never()).getStoredSecretByUuid(any());
        verify(credentialsDao, never()).getCredentialByUuid(any());
        verify(credentialsDao, never()).updateSecret(any());
        assertThat(events).isEmpty();
    }

    /// The replaced key store must not stay in the key store cache.
    @Test
    void testReplacingAKeyStoreDeletesTheCachedCopy(@TempDir final Path tempDir) throws Exception {
        allowEdit();
        final Path cacheDir = Files.createDirectories(tempDir.resolve("cache"));
        when(pathCreator.toAppPath(any())).thenReturn(cacheDir);
        final String password = "changeit";

        // The old key store, as cached by getKeyStore()
        final KeyStoreSecret oldSecret = new KeyStoreSecret("old-uuid", KeyStoreType.PKCS12, password, null);
        final Path oldCachedFile = cacheDir.resolve("old-uuid.p12");
        writeKeyStore(oldCachedFile, password);
        // An unrelated cached key store that must be left alone
        final Path otherCachedFile = cacheDir.resolve("other-uuid.p12");
        writeKeyStore(otherCachedFile, password);

        final StoredSecret storedSecret = new StoredSecret(
                createStoredCredential(CredentialType.KEY_STORE, KeyStoreType.PKCS12),
                oldSecret,
                Files.readAllBytes(oldCachedFile));
        when(credentialsDao.getStoredSecretByUuid(storedSecret.uuid()))
                .thenReturn(storedSecret);
        when(credentialsDao.updateSecret(any()))
                .thenReturn(true);

        // The new key store, as uploaded
        final ResourceKey resourceKey = new ResourceKey("upload-key", "new.p12");
        final Path upload = tempDir.resolve("upload.p12");
        writeKeyStore(upload, password);
        when(resourceStore.getTempFile(resourceKey)).thenReturn(upload);

        credentialsService.replaceSecret(new ReplaceSecretRequest(
                storedSecret.credential(),
                new KeyStoreSecret("new-uuid", KeyStoreType.PKCS12, password, resourceKey),
                null));

        assertThat(oldCachedFile).doesNotExist();
        assertThat(otherCachedFile).exists();
        final ArgumentCaptor<StoredSecret> stored = ArgumentCaptor.forClass(StoredSecret.class);
        verify(credentialsDao).updateSecret(stored.capture());
        assertThat(stored.getValue().keyStore())
                .isEqualTo(Files.readAllBytes(upload));
        assertThat(stored.getValue().credential().getKeyStoreType())
                .isEqualTo(KeyStoreType.PKCS12);
    }

    /// gh-5796: a key store file credential stores only the path and password, and the path
    /// is kept where it can be shown.
    @Test
    void testCreatingAKeyStoreFileCredential(@TempDir final Path tempDir) throws Exception {
        final Path keyStoreFile = createAllowedKeyStoreFile(tempDir, "changeit");
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(null);

        credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("file creds",
                        CredentialType.KEY_STORE_FILE,
                        null),
                new KeyStoreFileSecret(KeyStoreType.PKCS12, keyStoreFile.toString(), "changeit")));

        final ArgumentCaptor<StoredSecret> stored = ArgumentCaptor.forClass(StoredSecret.class);
        verify(credentialsDao).putStoredSecret(stored.capture(), eq(false));
        assertThat(stored.getValue().keyStore())
                .isNull();
        assertThat(stored.getValue().credential().getKeyStorePath())
                .isEqualTo(keyStoreFile.toString());
        assertThat(stored.getValue().credential().getKeyStoreType())
                .isEqualTo(KeyStoreType.PKCS12);
    }

    @Test
    void testCreatingAKeyStoreFileCredentialWithTheWrongPasswordIsRejected(@TempDir final Path tempDir)
            throws Exception {
        final Path keyStoreFile = createAllowedKeyStoreFile(tempDir, "changeit");
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(null);

        assertThatThrownBy(() -> credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("file creds", CredentialType.KEY_STORE_FILE, null),
                new KeyStoreFileSecret(KeyStoreType.PKCS12, keyStoreFile.toString(), "wrong"))))
                .isInstanceOf(RuntimeException.class);

        verify(credentialsDao, never()).putStoredSecret(any(), anyBoolean());
    }

    @Test
    void testCreatingAKeyStoreFileCredentialOutsideTheAllowedDirsIsRejected(@TempDir final Path tempDir)
            throws Exception {
        createAllowedKeyStoreFile(tempDir, "changeit");
        final Path outside = tempDir.resolve("server.p12");
        writeKeyStore(outside, "changeit");
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(null);

        assertThatThrownBy(() -> credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("file creds", CredentialType.KEY_STORE_FILE, null),
                new KeyStoreFileSecret(KeyStoreType.PKCS12, outside.toString(), "changeit"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not in a directory allowed");

        verify(credentialsDao, never()).putStoredSecret(any(), anyBoolean());
    }

    @Test
    void testCreatingAKeyStoreFileCredentialWhenNotEnabledIsRejected() {
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(null);

        assertThatThrownBy(() -> credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("file creds", CredentialType.KEY_STORE_FILE, null),
                new KeyStoreFileSecret(KeyStoreType.PKCS12, "/etc/certs/client.p12", "changeit"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not enabled");

        verify(credentialsDao, never()).putStoredSecret(any(), anyBoolean());
    }

    @Test
    void testReplacingTheSecretOfAKeyStoreFileCredentialChangesThePath(@TempDir final Path tempDir)
            throws Exception {
        final Path keyStoreFile = createAllowedKeyStoreFile(tempDir, "changeit");
        final Path newKeyStoreFile = keyStoreFile.resolveSibling("new.p12");
        writeKeyStore(newKeyStoreFile, "changeit2");
        allowEdit();
        final StoredSecret storedSecret = new StoredSecret(
                createStoredCredential(CredentialType.KEY_STORE_FILE, KeyStoreType.PKCS12),
                new KeyStoreFileSecret(KeyStoreType.PKCS12, keyStoreFile.toString(), "changeit"),
                null);
        when(credentialsDao.getStoredSecretByUuid(storedSecret.uuid()))
                .thenReturn(storedSecret);
        when(credentialsDao.updateSecret(any())).thenReturn(true);

        credentialsService.replaceSecret(new ReplaceSecretRequest(
                storedSecret.credential(),
                new KeyStoreFileSecret(KeyStoreType.PKCS12, newKeyStoreFile.toString(), "changeit2"),
                null));

        final ArgumentCaptor<StoredSecret> stored = ArgumentCaptor.forClass(StoredSecret.class);
        verify(credentialsDao).updateSecret(stored.capture());
        assertThat(stored.getValue().credential().getKeyStorePath())
                .isEqualTo(newKeyStoreFile.toString());
        // Nothing was cached for a file, but the file itself must never be deleted
        assertThat(keyStoreFile).exists();
    }

    /// A PKCS12 file loads without a password, skipping its encrypted parts, so the check must
    /// also read what is in it or the credentials would save and then fail on every handshake.
    @Test
    void testCreatingAKeyStoreFileCredentialWithoutTheNeededPasswordIsRejected(@TempDir final Path tempDir)
            throws Exception {
        final Path keyStoreFile = createAllowedKeyStoreFile(tempDir, "changeit");
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(null);

        assertThatThrownBy(() -> credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("file creds", CredentialType.KEY_STORE_FILE, null),
                new KeyStoreFileSecret(KeyStoreType.PKCS12, keyStoreFile.toString(), null))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("pass phrase");

        verify(credentialsDao, never()).putStoredSecret(any(), anyBoolean());
    }

    @Test
    void testCreatingAKeyStoreFileCredentialForAnEmptyKeyStoreIsRejected(@TempDir final Path tempDir)
            throws Exception {
        final Path keyStoreFile = createAllowedKeyStoreFile(tempDir, "changeit");
        final java.security.KeyStore empty = java.security.KeyStore.getInstance("PKCS12");
        empty.load(null, "changeit".toCharArray());
        try (final OutputStream outputStream = Files.newOutputStream(keyStoreFile)) {
            empty.store(outputStream, "changeit".toCharArray());
        }
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(null);

        assertThatThrownBy(() -> credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("file creds", CredentialType.KEY_STORE_FILE, null),
                new KeyStoreFileSecret(KeyStoreType.PKCS12, keyStoreFile.toString(), "changeit"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no keys or certificates");
    }

    /// Otherwise anyone able to create credentials could make their own for the file, getting
    /// around the permissions on the existing credentials. The other credentials, which the user
    /// may not be able to see, must not be named.
    @Test
    void testCreatingAKeyStoreFileCredentialForAFileAlreadyUsedIsRejected(@TempDir final Path tempDir)
            throws Exception {
        final Path keyStoreFile = createAllowedKeyStoreFile(tempDir, "changeit");
        // The other credentials refer to the same file through a link
        final Path link = Files.createSymbolicLink(keyStoreFile.resolveSibling("link.p12"), keyStoreFile);
        when(credentialsDao.getCredentialByUuid(UUID)).thenReturn(null);
        when(credentialsDao.findCredentials(any(), any())).thenReturn(ResultPage.createUnboundedList(List.of(
                createOtherKeyStoreFileCredential("secret team creds", link.toString()))));

        assertThatThrownBy(() -> credentialsService.storeCredentials(new PutCredentialRequest(
                createCredential("file creds", CredentialType.KEY_STORE_FILE, null),
                new KeyStoreFileSecret(KeyStoreType.PKCS12, keyStoreFile.toString(), "changeit"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("already used by other credentials")
                .hasMessageNotContaining("secret team creds");

        verify(credentialsDao, never()).putStoredSecret(any(), anyBoolean());
    }

    @Test
    void testReplacingTheSecretOfAKeyStoreFileCredentialWithTheSameFileIsAllowed(@TempDir final Path tempDir)
            throws Exception {
        final Path keyStoreFile = createAllowedKeyStoreFile(tempDir, "changeit");
        allowEdit();
        final Credential existing = createStoredCredential(CredentialType.KEY_STORE_FILE, KeyStoreType.PKCS12);
        final StoredSecret storedSecret = new StoredSecret(
                existing,
                new KeyStoreFileSecret(KeyStoreType.PKCS12, keyStoreFile.toString(), "old"),
                null);
        when(credentialsDao.getStoredSecretByUuid(storedSecret.uuid()))
                .thenReturn(storedSecret);

        // The file is already used, but by these credentials
        when(credentialsDao.findCredentials(any(), any()))
                .thenReturn(ResultPage.createUnboundedList(List.of(
                        new Credential(storedSecret.uuid(),
                                existing.getName(),
                                null,
                                null,
                                null,
                                null,
                                CredentialType.KEY_STORE_FILE,
                                KeyStoreType.PKCS12,
                                keyStoreFile.toString(),
                                null))));
        when(credentialsDao.updateSecret(any()))
                .thenReturn(true);

        credentialsService.replaceSecret(new ReplaceSecretRequest(
                storedSecret.credential(),
                new KeyStoreFileSecret(KeyStoreType.PKCS12, keyStoreFile.toString(), "changeit"),
                null));

        verify(credentialsDao).updateSecret(any());
    }

    @Test
    void testGetExpiredCredentialIsRefusedWhenConfigured() {
        credentialsConfig = new CredentialsConfig(null, null, null, null, null, null, true, null);
        when(securityContext.hasDocumentPermission(any(DocRef.class), eq(DocumentPermission.USE)))
                .thenReturn(true);
        when(credentialsDao.getStoredSecretByName("a credential")).thenReturn(createExpiredStoredSecret());

        assertThatThrownBy(() -> credentialsService.get("a credential"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("expired");
    }

    @Test
    void testGetKeyStoreOfExpiredCredentialIsRefusedWhenConfigured() {
        credentialsConfig = new CredentialsConfig(null, null, null, null, null, null, true, null);
        when(securityContext.hasDocumentPermission(any(DocRef.class), eq(DocumentPermission.USE)))
                .thenReturn(true);
        when(credentialsDao.getStoredSecretByName("a credential")).thenReturn(createExpiredStoredSecret());

        assertThatThrownBy(() -> credentialsService.getKeyStore("a credential"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("expired");
    }

    @Test
    void testGetExpiredCredentialIsAllowedByDefault() {
        when(securityContext.hasDocumentPermission(any(DocRef.class), eq(DocumentPermission.USE)))
                .thenReturn(true);
        final StoredSecret expired = createExpiredStoredSecret();
        when(credentialsDao.getStoredSecretByName("a credential")).thenReturn(expired);

        assertThat(credentialsService.get("a credential"))
                .isSameAs(expired);
    }

    @Test
    void testGetKeyStoreWithAnExpiredCertificateIsRefusedWhenConfigured(@TempDir final Path tempDir)
            throws Exception {
        final Path keyStoreFile = createAllowedKeyStoreFile(tempDir, "changeit");
        Files.delete(keyStoreFile);
        TestKeyStoreCertificateExpiryReader.generateKey(keyStoreFile, "key", "-100d", 10);
        credentialsConfig = new CredentialsConfig(null,
                null,
                credentialsConfig.getAllowedKeyStoreFileDirs(),
                null,
                null,
                null,
                true,
                null);
        when(securityContext.hasDocumentPermission(any(DocRef.class), eq(DocumentPermission.USE)))
                .thenReturn(true);
        final Credential credential = new Credential(UUID,
                "file creds",
                1_000L,
                1_000L,
                "creator",
                "creator",
                CredentialType.KEY_STORE_FILE,
                KeyStoreType.PKCS12,
                keyStoreFile.toString(),
                null);
        when(credentialsDao.getStoredSecretByName("file creds")).thenReturn(new StoredSecret(
                credential,
                new KeyStoreFileSecret(KeyStoreType.PKCS12, keyStoreFile.toString(), "changeit"),
                null));

        assertThatThrownBy(() -> credentialsService.getKeyStore("file creds"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("The certificate in credential 'file creds'");
        // Only the key store's own use checks its certificates
        assertThat(credentialsService.get("file creds"))
                .isNotNull();
    }

    /// A key store whose secret can't be loaded is listed without a certificate expiry, rather than
    /// failing the whole list.
    @Test
    void testListingWithAKeyStoreThatCantBeReadStillWorks() {
        givenTheDaoListsWithPaging(List.of(
                createListedCredential("uuid-1", "a key store", CredentialType.KEY_STORE),
                createListedCredential("uuid-2", "a password", CredentialType.USERNAME_PASSWORD)));
        when(credentialsDao.getStoredSecretByUuid("uuid-1"))
                .thenThrow(new RuntimeException("Unable to read the secret JSON"));

        final ResultPage<CredentialWithPerms> resultPage = credentialsService.findCredentialsWithPermissions(
                new FindCredentialRequest(new PageRequest(0, 10), null, null, null, DocumentPermission.USE));

        assertThat(resultPage.getValues())
                .extracting(credentialWithPerms -> credentialWithPerms.getCredential().getName())
                .containsExactly("a key store", "a password");
        assertThat(resultPage.getValues())
                .allSatisfy(credentialWithPerms -> {
                    assertThat(credentialWithPerms.getCertificateExpiryTimeMs())
                            .isNull();
                    assertThat(credentialWithPerms.getExpiryWarningPeriodMs())
                            .isEqualTo(Duration.ofDays(14).toMillis());
                });
    }

    /// Reading a key store means loading its secret, so it is only done for the page returned.
    @Test
    void testListingOnlyReadsTheKeyStoresOnThePageReturned() {
        givenTheDaoListsWithPaging(List.of(
                createListedCredential("uuid-1", "key store 1", CredentialType.KEY_STORE),
                createListedCredential("uuid-2", "key store 2", CredentialType.KEY_STORE),
                createListedCredential("uuid-3", "key store 3", CredentialType.KEY_STORE)));

        final ResultPage<CredentialWithPerms> resultPage = credentialsService.findCredentialsWithPermissions(
                new FindCredentialRequest(new PageRequest(1, 1), null, null, null, DocumentPermission.USE));

        assertThat(resultPage.getValues())
                .extracting(credentialWithPerms -> credentialWithPerms.getCredential().getName())
                .containsExactly("key store 2");
        assertThat(resultPage.getPageResponse().getTotal())
                .isEqualTo(3L);
        verify(credentialsDao).getStoredSecretByUuid("uuid-2");
        verify(credentialsDao, never()).getStoredSecretByUuid("uuid-1");
        verify(credentialsDao, never()).getStoredSecretByUuid("uuid-3");
    }

    /// The file is used where it is, so a key store replaced on disk (e.g. by cert-manager) is
    /// picked up without changing the credential.
    @Test
    void testGetKeyStoreOfAKeyStoreFileCredentialUsesTheFileWhereItIs(@TempDir final Path tempDir)
            throws Exception {
        final Path keyStoreFile = createAllowedKeyStoreFile(tempDir, "changeit");
        when(securityContext.hasDocumentPermission(any(DocRef.class), eq(DocumentPermission.USE)))
                .thenReturn(true);
        when(credentialsDao.getStoredSecretByName("file creds")).thenReturn(new StoredSecret(
                createStoredCredential(CredentialType.KEY_STORE_FILE, KeyStoreType.PKCS12),
                new KeyStoreFileSecret(KeyStoreType.PKCS12, keyStoreFile.toString(), "changeit"),
                null));

        final stroom.credentials.api.KeyStore keyStore = credentialsService.getKeyStore("file creds");

        // The real path is given, so what gets opened is the file that was checked
        assertThat(keyStore.keyStorePath())
                .isEqualTo(keyStoreFile.toRealPath().toString());
        assertThat(keyStore.keyStorePassword())
                .isEqualTo("changeit");
        assertThat(keyStore.keyStoreType())
                .isEqualTo("PKCS12");
    }

    /// The allowed dirs are checked on use too, as they may have changed since the credential
    /// was saved.
    @Test
    void testGetKeyStoreOfAKeyStoreFileCredentialNoLongerAllowedIsRejected(@TempDir final Path tempDir)
            throws Exception {
        final Path keyStoreFile = createAllowedKeyStoreFile(tempDir, "changeit");
        credentialsConfig = new CredentialsConfig();
        when(securityContext.hasDocumentPermission(any(DocRef.class), eq(DocumentPermission.USE)))
                .thenReturn(true);
        when(credentialsDao.getStoredSecretByName("file creds")).thenReturn(new StoredSecret(
                createStoredCredential(CredentialType.KEY_STORE_FILE, KeyStoreType.PKCS12),
                new KeyStoreFileSecret(KeyStoreType.PKCS12, keyStoreFile.toString(), "changeit"),
                null));

        assertThatThrownBy(() -> credentialsService.getKeyStore("file creds"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not enabled");
    }

    /// Creates a key store in an allowed dir and allows that dir in the config.
    private Path createAllowedKeyStoreFile(final Path tempDir, final String password) throws Exception {
        final Path allowedDir = Files.createDirectories(tempDir.resolve("certs"));
        credentialsConfig = new CredentialsConfig(
                null, null, List.of(allowedDir.toString()), null, null, null, null, null);
        // Lenient as not every test gets as far as checking the allowed dirs
        lenient().when(pathCreator.toAppPath(allowedDir.toString())).thenReturn(allowedDir);
        lenient().when(credentialsDao.findCredentials(any(), any()))
                .thenReturn(ResultPage.createUnboundedList(List.of()));
        final Path keyStoreFile = allowedDir.resolve("client.p12");
        writeKeyStore(keyStoreFile, password);
        return keyStoreFile;
    }

    /// Writes a PKCS12 key store holding one key, so there is something that needs the password.
    private static void writeKeyStore(final Path path, final String password) throws Exception {
        final java.security.KeyStore keyStore = java.security.KeyStore.getInstance("PKCS12");
        keyStore.load(null, password.toCharArray());
        keyStore.setEntry("key",
                new java.security.KeyStore.SecretKeyEntry(new SecretKeySpec(new byte[16], "AES")),
                new java.security.KeyStore.PasswordProtection(password.toCharArray()));
        try (final OutputStream outputStream = Files.newOutputStream(path)) {
            keyStore.store(outputStream, password.toCharArray());
        }
    }

    private Credential createOtherKeyStoreFileCredential(final String name, final String keyStorePath) {
        return new Credential("another-uuid",
                name,
                1_000L,
                1_000L,
                "someone else",
                "someone else",
                CredentialType.KEY_STORE_FILE,
                KeyStoreType.PKCS12,
                keyStorePath,
                null);
    }

    private void allowEdit() {
        when(securityContext.hasDocumentPermission(any(DocRef.class), eq(DocumentPermission.EDIT)))
                .thenReturn(true);
    }

    private Credential createCredential(final String name,
                                        final CredentialType credentialType,
                                        final Long expiryTimeMs) {
        return new Credential(UUID,
                name,
                null,
                null,
                null,
                null,
                credentialType,
                null,
                expiryTimeMs);
    }

    // The DAO decorates the credentials found and then cuts them to the page asked for
    private void givenTheDaoListsWithPaging(final List<Credential> credentials) {
        when(securityContext.hasDocumentPermission(any(DocRef.class), any(DocumentPermission.class)))
                .thenReturn(true);
        when(credentialsDao.findCredentialsWithPermissions(any(), any())).thenAnswer(invocation -> {
            final FindCredentialRequest request = invocation.getArgument(0);
            final Function<Credential, CredentialWithPerms> decorator = invocation.getArgument(1);
            return ResultPage.createPageLimitedList(
                    credentials.stream().map(decorator).toList(),
                    request.getPageRequest());
        });
    }

    private static Credential createListedCredential(final String uuid,
                                                     final String name,
                                                     final CredentialType credentialType) {
        return new Credential(uuid,
                name,
                1_000L,
                1_000L,
                "creator",
                "creator",
                credentialType,
                credentialType == CredentialType.KEY_STORE
                        ? KeyStoreType.PKCS12
                        : null,
                null);
    }

    private Credential createStoredCredential() {
        return createStoredCredential(CredentialType.USERNAME_PASSWORD, null);
    }

    private Credential createStoredCredential(final CredentialType credentialType,
                                              final KeyStoreType keyStoreType) {
        return new Credential(
                UUID,
                "a credential",
                1_000L,
                1_000L,
                "creator",
                "creator",
                credentialType,
                keyStoreType,
                null);
    }

    private StoredSecret createStoredSecret() {
        return new StoredSecret(createStoredCredential(),
                new UsernamePasswordSecret("user", "old password"),
                null);
    }

    private StoredSecret createExpiredStoredSecret() {
        return new StoredSecret(createCredential("a credential", CredentialType.USERNAME_PASSWORD, 1_000L),
                new UsernamePasswordSecret("user", "password"),
                null);
    }

    private Credential createOtherCredential(final String name) {
        return new Credential(
                "another-uuid",
                name,
                1_000L,
                1_000L,
                "someone else",
                "someone else",
                CredentialType.USERNAME_PASSWORD,
                null,
                null);
    }


    // --------------------------------------------------------------------------------


    // Records the events fired.
    private record RecordingEntityEventBus(List<EntityEvent> events) implements EntityEventBus {

        @Override
        public void fire(final EntityEvent event) {
            events.add(event);
        }

        @Override
        public void fire(final EntityEventBatch eventBatch) {
            events.addAll(eventBatch.getEntityEvents());
        }
    }
}
