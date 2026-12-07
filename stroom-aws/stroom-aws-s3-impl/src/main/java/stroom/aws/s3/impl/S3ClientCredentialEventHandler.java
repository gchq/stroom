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
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

/// Closes pooled S3 clients built from a stored credential when it is changed or deleted, on every
/// node (a delete is sent as an UPDATE, but DELETE is handled too). It also makes the pool refuse
/// identities resolved before the change, so a running task resolves its identity again and uses
/// the credential as it is now, or is refused.
///
/// A task that starts later never gets a client built from an old access key anyway, as the pool's
/// key holds a hash of the access key. A node that misses the event, for example as it was down,
/// frees the old clients when they expire from the pool, but a task already running there goes on
/// with the old key until it ends.
@Singleton
@EntityEventHandler(type = Credential.TYPE, action = {EntityAction.UPDATE, EntityAction.DELETE})
class S3ClientCredentialEventHandler implements EntityEvent.Handler {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(S3ClientCredentialEventHandler.class);

    private final Provider<S3ClientPool> s3ClientPoolProvider;

    /// @param s3ClientPoolProvider Gives the node's pool of S3 clients.
    @Inject
    S3ClientCredentialEventHandler(final Provider<S3ClientPool> s3ClientPoolProvider) {
        this.s3ClientPoolProvider = s3ClientPoolProvider;
    }

    /// Evicts the clients built from the event's credential.
    ///
    /// @param event A credential's update or delete event, or `null`, which is ignored.
    @Override
    public void onChange(final EntityEvent event) {
        final String credentialUuid = NullSafe.get(event, EntityEvent::getDocRef, DocRef::getUuid);
        LOGGER.debug("onChange() - event: {}", event);
        if (credentialUuid != null) {
            s3ClientPoolProvider.get().evictClientsUsingCredential(credentialUuid);
        }
    }
}
