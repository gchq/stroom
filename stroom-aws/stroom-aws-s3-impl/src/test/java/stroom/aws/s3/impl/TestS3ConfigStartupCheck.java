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
import stroom.aws.common.AwsIdentityRules;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.aws.s3.shared.S3ConfigDoc;
import stroom.docref.DocRef;
import stroom.security.api.SecurityContext;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class TestS3ConfigStartupCheck {

    private static final String SETTINGS = "{\"region\": \"eu-west-2\", \"bucketName\": \"my-bucket\"}";
    private static final AwsIdentity PROFILE = AwsIdentity.builder()
            .source(AwsIdentitySource.PROFILE)
            .profileName("s3-writer")
            .build();

    private final S3ConfigStore store = Mockito.mock(S3ConfigStore.class);
    private final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
    private final List<DocRef> docRefs = new ArrayList<>();

    /// With nothing allowed, a document relying on the default identity or a profile is refused.
    @Test
    void refusedDocumentsAreNamedWithThePropertyToSet() {
        givenDoc("uuid-1", "Default", SETTINGS, null);
        givenDoc("uuid-2", "Profile", SETTINGS, PROFILE);
        givenDoc("uuid-3", "Public", SETTINGS, AwsIdentity.builder().source(AwsIdentitySource.ANONYMOUS).build());

        assertThat(check(new AwsConfig()).findRefusals())
                .satisfiesExactly(
                        refusal -> assertThat(refusal)
                                .startsWith("S3 Config document 'Default' (uuid-1) cannot be used until this is "
                                            + "fixed: ")
                                .contains("aws.allowDefaultCredentials"),
                        refusal -> assertThat(refusal)
                                .startsWith("S3 Config document 'Profile' (uuid-2) cannot be used")
                                .contains("aws.allowedProfiles"));
    }

    @Test
    void allowedDocumentsAreSilent() {
        givenDoc("uuid-1", "Default", SETTINGS, null);
        givenDoc("uuid-2", "Profile", SETTINGS, PROFILE);

        assertThat(check(new AwsConfig(true, List.of("s3-writer"), List.of())).findRefusals()).isEmpty();
    }

    /// A document that cannot be read is reported, and the others still checked.
    @Test
    void unreadableDocumentIsReportedAndTheRestChecked() {
        givenDoc("uuid-1", "Broken", "{not json", PROFILE);
        givenDoc("uuid-2", "Default", SETTINGS, null);

        assertThat(check(new AwsConfig()).findRefusals())
                .satisfiesExactly(
                        refusal -> assertThat(refusal)
                                .startsWith("S3 Config document 'Broken' (uuid-1) cannot be used")
                                .contains("Its S3 client settings cannot be read"),
                        refusal -> assertThat(refusal)
                                .startsWith("S3 Config document 'Default' (uuid-2)"));
    }

    /// The check must never stop Stroom starting.
    @Test
    void failureToListTheDocumentsDoesNotStopStartup() {
        Mockito.when(securityContext.asProcessingUserResult(Mockito.<Supplier<List<String>>>any()))
                .thenThrow(new RuntimeException("No database"));

        assertThatCode(() -> check(new AwsConfig()).run()).doesNotThrowAnyException();
    }

    @Test
    void documentThatCannotBeReadIsReported() {
        givenDoc("uuid-1", "Corrupt", SETTINGS, null);
        Mockito.when(store.readDocument(docRefs.getFirst())).thenThrow(new RuntimeException("Bad document"));

        assertThat(check(new AwsConfig(true, List.of(), List.of())).findRefusals())
                .containsExactly("S3 Config document 'Corrupt' (uuid-1) cannot be used until this is fixed: "
                                 + "It cannot be read: RuntimeException 'Bad document'");
    }

    /// Settings with nothing in them hold no credentials, so the identity decides.
    @Test
    void documentWithoutSettingsIsCheckedByItsIdentity() {
        givenDoc("uuid-1", "Empty", "", PROFILE);
        givenDoc("uuid-2", "EmptyDefault", " ", null);

        assertThat(check(new AwsConfig(false, List.of("s3-writer"), List.of())).findRefusals())
                .singleElement()
                .asString()
                .startsWith("S3 Config document 'EmptyDefault' (uuid-2)")
                .contains("aws.allowDefaultCredentials");
    }

    @Test
    void runChecksAsTheProcessingUser() {
        givenDoc("uuid-1", "Default", SETTINGS, null);
        Mockito.when(securityContext.asProcessingUserResult(Mockito.<Supplier<List<String>>>any()))
                .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(0)).get());

        check(new AwsConfig()).run();

        Mockito.verify(securityContext).asProcessingUserResult(Mockito.<Supplier<List<String>>>any());
        Mockito.verify(store).readDocument(docRefs.getFirst());
    }

    private S3ConfigStartupCheck check(final AwsConfig awsConfig) {
        return new S3ConfigStartupCheck(store, new AwsIdentityRules(() -> awsConfig), securityContext);
    }

    private void givenDoc(final String uuid, final String name, final String data, final AwsIdentity identity) {
        final DocRef docRef = new DocRef(S3ConfigDoc.TYPE, uuid, name);
        docRefs.add(docRef);
        Mockito.when(store.list()).thenReturn(List.copyOf(docRefs));
        Mockito.when(store.readDocument(docRef)).thenReturn(S3ConfigDoc.builder()
                .uuid(uuid)
                .name(name)
                .data(data)
                .identity(identity)
                .build());
    }
}
