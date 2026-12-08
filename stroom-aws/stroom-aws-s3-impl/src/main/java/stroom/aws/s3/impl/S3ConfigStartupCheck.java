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

import stroom.aws.common.AwsIdentityRules;
import stroom.aws.common.shared.AwsCaller;
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.aws.s3.shared.S3ConfigDoc;
import stroom.docref.DocRef;
import stroom.security.api.SecurityContext;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.List;
import java.util.Optional;

/// Logs, at startup, each S3 Config document that the `aws` configuration refuses, so an
/// administrator learns of it before the pipelines using it fail. For example, a document relying
/// on Stroom's default AWS identity is refused unless `aws.allowDefaultCredentials` is true.
/// Nothing is changed or stopped.
public class S3ConfigStartupCheck implements Runnable {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(S3ConfigStartupCheck.class);

    private final S3ConfigStore s3ConfigStore;
    private final AwsIdentityRules awsIdentityRules;
    private final SecurityContext securityContext;

    /// @param s3ConfigStore    Lists and reads the documents.
    /// @param awsIdentityRules The rules from the `aws` configuration.
    /// @param securityContext  Runs the check as the processing user.
    @Inject
    public S3ConfigStartupCheck(final S3ConfigStore s3ConfigStore,
                                final AwsIdentityRules awsIdentityRules,
                                final SecurityContext securityContext) {
        this.s3ConfigStore = s3ConfigStore;
        this.awsIdentityRules = awsIdentityRules;
        this.securityContext = securityContext;
    }

    /// Checks every S3 Config document, logging an ERROR for each one refused.
    @Override
    public void run() {
        try {
            final List<String> refusals = securityContext.asProcessingUserResult(this::findRefusals);
            refusals.forEach(LOGGER::error);
            LOGGER.debug(() -> LogUtil.message("run() - {} S3 Config documents refused", refusals.size()));
        } catch (final RuntimeException e) {
            LOGGER.error(() -> LogUtil.message(
                    "Unable to check the S3 Config documents against the aws configuration: {}",
                    LogUtil.exceptionMessage(e)), e);
        }
    }

    /// @return One message for each S3 Config document the rules refuse, naming the document and
    ///         why.
    List<String> findRefusals() {
        return s3ConfigStore.list()
                .stream()
                .map(this::findRefusal)
                .flatMap(Optional::stream)
                .toList();
    }

    private Optional<String> findRefusal(final DocRef docRef) {
        final List<String> problems = findProblems(docRef);
        return problems.isEmpty()
                ? Optional.empty()
                : Optional.of(LogUtil.message(
                        "S3 Config document '{}' ({}) cannot be used until this is fixed: {}",
                        docRef.getName(),
                        docRef.getUuid(),
                        String.join(" ", problems)));
    }

    private List<String> findProblems(final DocRef docRef) {
        final S3ConfigDoc doc;
        try {
            doc = s3ConfigStore.readDocument(docRef);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("findProblems() - unable to read {}", docRef), e);
            return List.of("It cannot be read: " + LogUtil.exceptionMessage(e));
        }
        if (doc == null) {
            return List.of();
        }
        final S3ClientConfig config;
        try {
            config = NullSafe.isBlankString(doc.getData())
                    ? null
                    : JsonUtil.readValue(doc.getData(), S3ClientConfig.class);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("findProblems() - unable to read the settings of {}", docRef), e);
            return List.of("Its S3 client settings cannot be read: " + LogUtil.exceptionMessage(e));
        }
        return awsIdentityRules.findS3Problems(config, doc.getIdentity(), AwsCaller.S3);
    }
}
