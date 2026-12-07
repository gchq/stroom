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

package stroom.aws.s3.client;

/// Thrown when an S3 client is asked for with an identity resolved before its stored credential
/// was changed or deleted. The caller should resolve the identity again, so it uses the
/// credential as it is now, or is refused if it is gone or may no longer be used.
public class StaleAwsIdentityException extends RuntimeException {

    /// @param key The key whose identity is out of date.
    public StaleAwsIdentityException(final S3ClientKey key) {
        super("The AWS credential '" + key.getIdentity().identity().getCredentialName()
              + "' has changed since it was looked up");
    }
}
