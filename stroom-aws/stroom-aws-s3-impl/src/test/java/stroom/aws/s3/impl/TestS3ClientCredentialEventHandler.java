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

import stroom.aws.s3.client.S3ClientPool;
import stroom.credentials.shared.Credential;
import stroom.docref.DocRef;
import stroom.util.entityevent.EntityAction;
import stroom.util.entityevent.EntityEvent;
import stroom.util.entityevent.EntityEventHandler;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;

class TestS3ClientCredentialEventHandler {

    private final S3ClientPool pool = Mockito.mock(S3ClientPool.class);
    private final S3ClientCredentialEventHandler handler = new S3ClientCredentialEventHandler(() -> pool);

    @Test
    void changedOrDeletedCredentialEvictsItsClients() {
        handler.onChange(new EntityEvent(new DocRef(Credential.TYPE, "cred-uuid", "s3-key"), EntityAction.UPDATE));
        handler.onChange(new EntityEvent(new DocRef(Credential.TYPE, "other-uuid", "old"), EntityAction.DELETE));

        Mockito.verify(pool).evictClientsUsingCredential("cred-uuid");
        Mockito.verify(pool).evictClientsUsingCredential("other-uuid");
    }

    @Test
    void noEventIsIgnored() {
        handler.onChange(null);

        Mockito.verifyNoInteractions(pool);
    }

    /// The event bus only sends an event on, to this node or any other, if a handler is registered
    /// for its type on the node that fires it.
    @Test
    void handlesCredentialUpdatesAndDeletes() {
        final EntityEventHandler annotation = S3ClientCredentialEventHandler.class
                .getAnnotation(EntityEventHandler.class);

        assertThat(annotation.type()).isEqualTo(Credential.TYPE);
        assertThat(annotation.action()).containsExactlyInAnyOrder(EntityAction.UPDATE, EntityAction.DELETE);
    }
}
