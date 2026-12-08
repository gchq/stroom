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

import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.aws.s3.shared.S3ConfigDoc;
import stroom.cache.impl.CacheManagerImpl;
import stroom.docref.DocRef;
import stroom.security.api.SecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.entityevent.EntityAction;
import stroom.util.entityevent.EntityEvent;
import stroom.util.json.JsonUtil;
import stroom.util.shared.PermissionException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestS3ClientConfigCache {

    private static final DocRef DOC_REF = S3ConfigDoc.buildDocRef()
            .uuid("s3-config-uuid")
            .name("My S3")
            .build();
    private static final S3ClientConfig CONFIG = S3ClientConfig.builder()
            .region("eu-west-2")
            .bucketName("my-bucket")
            .build();
    private static final AwsIdentity IDENTITY = AwsIdentity.builder()
            .source(AwsIdentitySource.CREDENTIAL)
            .credentialName("s3-key")
            .build();

    private final CacheManagerImpl cacheManager = new CacheManagerImpl();
    private final S3ConfigStore store = Mockito.mock(S3ConfigStore.class);
    private final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
    private S3ClientConfigCache cache;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        Mockito.when(securityContext.asProcessingUserResult(Mockito.any()))
                .thenAnswer(invocation -> ((Supplier<Object>) invocation.getArgument(0)).get());
        Mockito.when(securityContext.hasDocumentPermission(DOC_REF, DocumentPermission.USE)).thenReturn(true);
        cache = new S3ClientConfigCache(cacheManager, store, S3Config::new, securityContext);
    }

    @AfterEach
    void tearDown() {
        cacheManager.close();
    }

    @Test
    void settingsAndIdentityAreReturned() {
        Mockito.when(store.readDocument(DOC_REF)).thenReturn(document(IDENTITY));

        assertThat(cache.get(DOC_REF)).contains(new S3ClientSettings(CONFIG, IDENTITY));
    }

    @Test
    void documentWithoutIdentityGivesNone() {
        Mockito.when(store.readDocument(DOC_REF)).thenReturn(document(null));

        assertThat(cache.get(DOC_REF)).contains(new S3ClientSettings(CONFIG, null));
    }

    @Test
    void missingDocumentGivesNothing() {
        assertThat(cache.get(DOC_REF)).isEmpty();
    }

    @Test
    void userWithoutUseIsRefused() {
        Mockito.when(securityContext.hasDocumentPermission(DOC_REF, DocumentPermission.USE)).thenReturn(false);

        assertThatThrownBy(() -> cache.get(DOC_REF)).isInstanceOf(PermissionException.class);
        Mockito.verifyNoInteractions(store);
    }

    @Test
    void updatedDocumentIsReadAgain() {
        Mockito.when(store.readDocument(DOC_REF)).thenReturn(document(null));
        assertThat(cache.get(DOC_REF)).contains(new S3ClientSettings(CONFIG, null));

        Mockito.when(store.readDocument(DOC_REF)).thenReturn(document(IDENTITY));
        cache.onChange(new EntityEvent(DOC_REF, EntityAction.UPDATE));

        assertThat(cache.get(DOC_REF)).contains(new S3ClientSettings(CONFIG, IDENTITY));
    }

    private static S3ConfigDoc document(final AwsIdentity identity) {
        return S3ConfigDoc.builder()
                .uuid(DOC_REF.getUuid())
                .name(DOC_REF.getName())
                .identity(identity)
                .data(JsonUtil.writeValueAsString(CONFIG))
                .build();
    }
}
