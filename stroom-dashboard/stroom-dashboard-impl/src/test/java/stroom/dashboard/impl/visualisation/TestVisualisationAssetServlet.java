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

package stroom.dashboard.impl.visualisation;

import stroom.docref.DocRef;
import stroom.security.api.SecurityContext;
import stroom.util.entityevent.EntityAction;
import stroom.util.entityevent.EntityEvent;
import stroom.util.io.PathCreator;
import stroom.visualisation.shared.VisualisationDoc;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/// Tests that assets are cached, and that the cache is cleared when a visualisation changes.
@ExtendWith(MockitoExtension.class)
class TestVisualisationAssetServlet {

    private static final Instant MODIFIED = Instant.ofEpochMilli(1000);

    @Mock
    private VisualisationAssetService service;
    @Mock
    private SecurityContext securityContext;
    @Mock
    private PathCreator pathCreator;

    @TempDir
    private Path cacheDir;

    // The live assets, by document and path
    private final Map<String, String> liveAssets = new HashMap<>();

    private VisualisationAssetServlet servlet;

    @BeforeEach
    void setUp() throws IOException {
        when(pathCreator.toAppPath(any())).thenReturn(cacheDir);
        lenient().when(securityContext.hasDocumentPermission(any(), any())).thenReturn(true);
        lenient().when(service.writeLiveToServletCache(any(), any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    final String key = invocation.getArgument(2, String.class) + invocation.getArgument(3);
                    final Instant cached = invocation.getArgument(4);
                    if (!liveAssets.containsKey(key) || !MODIFIED.isAfter(cached)) {
                        return null;
                    }
                    final Path path = invocation.getArgument(5);
                    Files.createDirectories(path.getParent());
                    Files.writeString(path, liveAssets.get(key));
                    return MODIFIED;
                });
        servlet = new VisualisationAssetServlet(
                service, securityContext, VisualisationAssetConfig::new, pathCreator);
        liveAssets.put("doc1/css/a.css", "one");
        liveAssets.put("doc2/a.css", "two");
        assertStatus("/doc1/css/a.css", null, HttpServletResponse.SC_OK);
        assertStatus("/doc2/a.css", null, HttpServletResponse.SC_OK);
    }

    /// A deleted asset is no longer served once the event has arrived, but other documents stay cached.
    @ParameterizedTest
    @EnumSource(value = EntityAction.class, names = {"UPDATE", "DELETE"})
    void testChangeClearsCacheForDoc(final EntityAction action) throws IOException {
        liveAssets.clear();

        servlet.onChange(new EntityEvent(new DocRef(VisualisationDoc.TYPE, "doc1"), action));

        assertStatus("/doc1/css/a.css", null, HttpServletResponse.SC_NOT_FOUND);
        assertStatus("/doc1/css/a.css", "\"1000\"", HttpServletResponse.SC_NOT_FOUND);
        assertStatus("/doc2/a.css", null, HttpServletResponse.SC_OK);
    }

    @Test
    void testClearCache() throws IOException {
        liveAssets.clear();

        servlet.onChange(new EntityEvent(new DocRef(VisualisationDoc.TYPE, ""), EntityAction.CLEAR_CACHE));

        assertStatus("/doc1/css/a.css", null, HttpServletResponse.SC_NOT_FOUND);
        assertStatus("/doc2/a.css", null, HttpServletResponse.SC_NOT_FOUND);
    }

    /// A bad document ID must not clear anything else.
    @Test
    void testBadDocIdClearsNothing() throws IOException {
        for (final String docId : new String[]{"", ".", "..", "../" + cacheDir.getFileName(), "doc1/.."}) {
            servlet.onChange(new EntityEvent(new DocRef(VisualisationDoc.TYPE, docId), EntityAction.DELETE));
        }

        assertThat(cacheDir.resolve("doc1/css/a.css")).hasContent("one");
        assertThat(cacheDir.resolve("doc2/a.css")).hasContent("two");
    }

    /// A clear waits for a request that is updating the cache, so that request can't leave old files behind.
    @Test
    void testClearWaitsForRequest() throws Exception {
        final CountDownLatch requestStarted = new CountDownLatch(1);
        final CountDownLatch requestCanFinish = new CountDownLatch(1);
        Mockito.doAnswer(invocation -> {
            requestStarted.countDown();
            assertThat(requestCanFinish.await(10, TimeUnit.SECONDS)).isTrue();
            final Path path = invocation.getArgument(5);
            Files.createDirectories(path.getParent());
            Files.writeString(path, "old");
            return MODIFIED;
        }).when(service).writeLiveToServletCache(any(), any(), any(), any(), any(), any());

        try (final ExecutorService executor = Executors.newFixedThreadPool(2)) {
            final Future<?> request = executor.submit(() -> {
                assertStatus("/doc1/b.css", null, HttpServletResponse.SC_OK);
                return null;
            });
            assertThat(requestStarted.await(10, TimeUnit.SECONDS)).isTrue();
            final Future<?> clear = executor.submit(() -> servlet.onChange(
                    new EntityEvent(new DocRef(VisualisationDoc.TYPE, "doc1"), EntityAction.UPDATE)));

            assertThatThrownBy(() -> clear.get(200, TimeUnit.MILLISECONDS))
                    .isInstanceOf(TimeoutException.class);
            assertThat(cacheDir.resolve("doc1/css/a.css")).exists();

            requestCanFinish.countDown();
            request.get(10, TimeUnit.SECONDS);
            clear.get(10, TimeUnit.SECONDS);
        }
        assertThat(cacheDir.resolve("doc1")).doesNotExist();
    }

    @Test
    void testNotModified() throws IOException {
        assertStatus("/doc1/css/a.css", "\"1000\"", HttpServletResponse.SC_NOT_MODIFIED);
        assertStatus("/doc1/css/a.css", "\"999\"", HttpServletResponse.SC_OK);
    }

    private void assertStatus(final String path, final String eTag, final int status) throws IOException {
        final HttpServletRequest request = Mockito.mock(HttpServletRequest.class);
        final HttpServletResponse response = Mockito.mock(HttpServletResponse.class);
        when(request.getPathInfo()).thenReturn(path);
        lenient().when(request.getHeader("If-None-Match")).thenReturn(eTag);
        lenient().when(response.getOutputStream()).thenReturn(Mockito.mock(ServletOutputStream.class));

        servlet.doGet(request, response);

        verify(response).setStatus(status);
    }
}
