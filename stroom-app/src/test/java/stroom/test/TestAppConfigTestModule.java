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

package stroom.test;

import stroom.docref.DocRef;
import stroom.docstore.api.ContentIndex;
import stroom.explorer.shared.DocContentMatch;
import stroom.explorer.shared.FindInContentRequest;
import stroom.explorer.shared.StringMatch;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.xslt.XsltStore;
import stroom.security.api.SecurityContext;
import stroom.test.common.util.db.DbTestModule;
import stroom.util.concurrent.ThreadUtil;
import stroom.util.shared.PageRequest;
import stroom.util.shared.ResultPage;

import com.google.inject.Guice;
import com.google.inject.Injector;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/// The content index (the explorer's content search) a test class's injector makes must hold only the documents in
/// the database it was given: each test class's injector makes its own, and the database is cleared after each
/// class, but the index's files were in the test JVM's home directory, so the next class's index started from the
/// last one's and found documents that no longer existed (seen as class-order effects in the e2e suites).
class TestAppConfigTestModule extends AbstractAiIntegrationTest {

    private static final Duration WAIT = Duration.ofSeconds(60);

    @Inject
    private XsltStore xsltStore;
    @Inject
    private ContentIndex contentIndex;
    @Inject
    private SecurityContext securityContext;
    @Inject
    private CommonTestControl commonTestControl;

    @Test
    void theNextTestClassesContentIndexHoldsNoDocumentOfThisOne() {
        final String marker = "contentIndexMarker" + UUID.randomUUID().toString().replace("-", "");
        final DocRef docRef = securityContext.asProcessingUserResult(() -> {
            final DocRef created = xsltStore.createDocument("Content index marker");
            xsltStore.writeDocument(xsltStore.readDocument(created).copy().data("<!-- " + marker + " -->").build());
            return created;
        });
        assertThat(waitForMatches(securityContext, contentIndex, marker, true))
                .as("this class's content index finds the document it was given")
                .extracting(DocContentMatch::getDocRef)
                .extracting(DocRef::getUuid)
                .contains(docRef.getUuid());

        // As the harness does once a test class is done.
        securityContext.asProcessingUser(commonTestControl::clear);

        // As the next test class gets its own.
        final Injector next = Guice.createInjector(new DbTestModule(), new AiCoreTestModule());
        assertThat(waitForMatches(next.getInstance(SecurityContext.class),
                next.getInstance(ContentIndex.class),
                marker,
                false))
                .as("the next class's content index finds no document from this class")
                .isEmpty();
    }

    /// Searches a content index for some text until it has been built, and, if asked, until it finds a match (it
    /// takes a change in a moment after the change is saved).
    ///
    /// @param security    The security context of the injector the index came from.
    /// @param index       The content index.
    /// @param text        The text to look for.
    /// @param untilFound  True to keep looking until there is a match.
    /// @return The matches, once the index could be searched (and had a match, if asked).
    private static List<DocContentMatch> waitForMatches(final SecurityContext security,
                                                        final ContentIndex index,
                                                        final String text,
                                                        final boolean untilFound) {
        final Instant end = Instant.now().plus(WAIT);
        Optional<List<DocContentMatch>> last = Optional.empty();
        while (Instant.now().isBefore(end)) {
            last = search(security, index, text);
            if (last.isPresent() && (!untilFound || !last.get().isEmpty())) {
                return last.get();
            }
            ThreadUtil.sleepIgnoringInterrupts(200);
        }
        return last.orElseThrow(() -> new AssertionError("The content index was not built within " + WAIT));
    }

    private static Optional<List<DocContentMatch>> search(final SecurityContext security,
                                                          final ContentIndex index,
                                                          final String text) {
        try {
            final ResultPage<DocContentMatch> page = security.asProcessingUserResult(() -> index.findInContent(
                    new FindInContentRequest(new PageRequest(0, 100), null, StringMatch.contains(text))));
            return Optional.of(page.getValues().stream()
                    .filter(match -> XsltDoc.TYPE.equals(match.getDocRef().getType()))
                    .toList());
        } catch (final RuntimeException e) {
            // Still being built.
            return Optional.empty();
        }
    }
}
