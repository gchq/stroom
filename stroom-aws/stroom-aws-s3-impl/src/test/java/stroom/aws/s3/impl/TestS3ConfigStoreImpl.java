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

import stroom.aws.common.AwsIdentityResolver;
import stroom.aws.common.AwsIdentityRules;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.aws.s3.shared.S3ConfigDoc;
import stroom.docstore.api.Store;
import stroom.docstore.api.StoreFactory;
import stroom.importexport.api.ImportExportDocument;
import stroom.importexport.shared.ImportSettings;
import stroom.importexport.shared.ImportState;
import stroom.security.api.SecurityContext;
import stroom.util.shared.Message;
import stroom.util.shared.PermissionException;
import stroom.util.shared.Severity;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestS3ConfigStoreImpl {

    private static final AwsIdentity IDENTITY = AwsIdentity.builder()
            .source(AwsIdentitySource.CREDENTIAL)
            .credentialName("s3-key")
            .build();

    @SuppressWarnings("unchecked")
    private final Store<S3ConfigDoc> store = Mockito.mock(Store.class);
    private final AwsIdentityResolver resolver = Mockito.mock(AwsIdentityResolver.class);
    private final S3ConfigSerialiser serialiser = Mockito.mock(S3ConfigSerialiser.class);
    private S3ConfigStoreImpl configStore;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        final StoreFactory storeFactory = Mockito.mock(StoreFactory.class);
        Mockito.doReturn(store)
                .when(storeFactory)
                .createStore(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.when(store.writeDocument(Mockito.any())).thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(store.getType()).thenReturn(S3ConfigDoc.TYPE);
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        Mockito.when(securityContext.hasDocumentPermission(Mockito.any(), Mockito.any())).thenReturn(true);
        configStore = new S3ConfigStoreImpl(
                storeFactory,
                securityContext,
                S3Config::new,
                serialiser,
                () -> resolver);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            """
            {"credentials": {"type": "default"}}""",
            """
            {"assumeRole": {"request": {"roleArn": "arn:aws:iam::123456789012:role/S3"}}}"""})
    void identityBesideInlineSettingsIsRefused(final String data) {
        assertThatThrownBy(() -> configStore.writeDocument(document(IDENTITY, data)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(AwsIdentityRules.BOTH_FORMS);
        Mockito.verify(store, Mockito.never()).writeDocument(Mockito.any());
    }

    @Test
    void eitherFormAloneIsSaved() {
        final S3ConfigDoc withIdentity = document(IDENTITY, """
                {"region": "eu-west-2"}""");
        final S3ConfigDoc inline = document(null, """
                {"credentials": {"type": "default"}}""");

        assertThat(configStore.writeDocument(withIdentity)).isEqualTo(withIdentity);
        assertThat(configStore.writeDocument(inline)).isEqualTo(inline);
    }

    /// Pipelines run by others send the credential where the settings say, so whoever changes
    /// them must be able to use it.
    @Test
    void changingTheSettingsNeedsUseOnTheCredential() {
        final S3ConfigDoc stored = document(IDENTITY, """
                {"region": "eu-west-2"}""");
        final S3ConfigDoc moved = document(IDENTITY, """
                {"region": "eu-west-2", "endpointOverride": "https://elsewhere.example.com"}""");
        Mockito.when(store.readDocument(stored.asDocRef())).thenReturn(stored);

        configStore.writeDocument(stored);
        Mockito.verify(resolver).checkCurrentUserCanUseIfChanged(IDENTITY, IDENTITY, false);

        Mockito.doThrow(new PermissionException(null, "Unable to use credential 's3-key'."))
                .when(resolver)
                .checkCurrentUserCanUseIfChanged(IDENTITY, IDENTITY, true);
        assertThatThrownBy(() -> configStore.writeDocument(moved))
                .isInstanceOf(PermissionException.class);
        Mockito.verify(store, Mockito.times(1)).writeDocument(Mockito.any());
    }

    /// Importing must not get round the Use check on save, but a content pack is often imported
    /// before its credentials exist, so the credential is left out with a warning.
    @Test
    void importLeavesOutACredentialTheUserCannotUse() throws IOException {
        final S3ConfigDoc doc = document(IDENTITY, """
                {"region": "eu-west-2"}""");
        final AwsIdentity withoutCredential = IDENTITY.copy().credentialName(null).build();
        final ImportExportDocument exported = new ImportExportDocument();
        final ImportExportDocument withoutIt = new ImportExportDocument();
        Mockito.when(serialiser.read(exported)).thenReturn(doc);
        Mockito.when(serialiser.write(doc.copy().identity(withoutCredential).build())).thenReturn(withoutIt);
        Mockito.when(resolver.identityToImport(IDENTITY, null, true)).thenReturn(withoutCredential);
        final ImportState importState = new ImportState(doc.asDocRef(), "My S3");

        // The confirmation and then the import itself, with the same state, warn once.
        configStore.importDocument(doc.asDocRef(), exported, importState, ImportSettings.auto());
        configStore.importDocument(doc.asDocRef(), exported, importState, ImportSettings.auto());

        Mockito.verify(store, Mockito.times(2))
                .importDocument(doc.asDocRef(), withoutIt, importState, ImportSettings.auto());
        assertThat(importState.getMessageList())
                .singleElement()
                .extracting(Message::getSeverity)
                .isEqualTo(Severity.WARNING);
    }

    /// One document that cannot be checked fails alone, as the store does for any document it
    /// cannot import, rather than stopping the whole import.
    @Test
    void documentThatCannotBeCheckedFailsAlone() throws IOException {
        final S3ConfigDoc doc = document(IDENTITY, """
                {"region": "eu-west-2"}""");
        final ImportExportDocument exported = new ImportExportDocument();
        Mockito.when(serialiser.read(exported)).thenReturn(doc);
        Mockito.when(resolver.identityToImport(IDENTITY, null, true))
                .thenThrow(new IllegalStateException("Credentials store unavailable"));
        final ImportState importState = new ImportState(doc.asDocRef(), "My S3");

        assertThat(configStore.importDocument(doc.asDocRef(), exported, importState, ImportSettings.auto()))
                .isEqualTo(doc.asDocRef());

        Mockito.verify(store, Mockito.never()).importDocument(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        assertThat(importState.getMessageList())
                .singleElement()
                .satisfies(message -> {
                    assertThat(message.getSeverity()).isEqualTo(Severity.ERROR);
                    assertThat(message.getMessage()).contains("Credentials store unavailable");
                });
    }

    /// A credential the user can use is imported as it is.
    @Test
    void importOfACredentialTheUserCanUseIsUnchanged() throws IOException {
        final S3ConfigDoc doc = document(IDENTITY, """
                {"region": "eu-west-2"}""");
        final ImportExportDocument exported = new ImportExportDocument();
        Mockito.when(serialiser.read(exported)).thenReturn(doc);
        Mockito.when(resolver.identityToImport(IDENTITY, null, true)).thenReturn(IDENTITY);
        final ImportState importState = new ImportState(doc.asDocRef(), "My S3");

        configStore.importDocument(doc.asDocRef(), exported, importState, ImportSettings.auto());

        Mockito.verify(store).importDocument(doc.asDocRef(), exported, importState, ImportSettings.auto());
        Mockito.verify(serialiser, Mockito.never()).write(Mockito.any());
        assertThat(importState.getMessageList()).isEmpty();
    }

    @Test
    void newDocumentCountsAsChanged() {
        final S3ConfigDoc doc = document(IDENTITY, """
                {"region": "eu-west-2"}""");

        configStore.writeDocument(doc);

        Mockito.verify(resolver).checkCurrentUserCanUseIfChanged(IDENTITY, null, true);
    }

    private static S3ConfigDoc document(final AwsIdentity identity, final String data) {
        return S3ConfigDoc.builder()
                .uuid("s3-config-uuid")
                .name("My S3")
                .identity(identity)
                .data(data)
                .build();
    }
}
