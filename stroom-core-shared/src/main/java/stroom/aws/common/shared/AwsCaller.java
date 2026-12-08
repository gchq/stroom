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

package stroom.aws.common.shared;

/// The kind of Stroom feature making an AWS call, as some identities suit only some features.
public enum AwsCaller {

    /// An Athena Data Connection.
    ATHENA,
    /// An S3 Config document.
    S3,
    /// An S3 volume. Only a user who may manage volumes can change one, so the `aws` properties
    /// that keep the server's identities from document authors do not apply to it.
    S3_VOLUME
}
