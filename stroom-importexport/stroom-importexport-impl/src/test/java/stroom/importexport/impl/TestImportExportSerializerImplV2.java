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

package stroom.importexport.impl;

import stroom.docref.DocRef;
import stroom.docstore.shared.DocDataType;
import stroom.explorer.api.ExplorerNodeService;
import stroom.explorer.api.ExplorerService;
import stroom.explorer.shared.ExplorerConstants;
import stroom.explorer.shared.ExplorerNode;
import stroom.importexport.api.ByteArrayImportExportAsset;
import stroom.importexport.api.ExportSummary;
import stroom.importexport.api.ImportExportActionHandler;
import stroom.importexport.api.ImportExportAsset;
import stroom.importexport.api.ImportExportDocument;
import stroom.importexport.api.ImportExportDocumentEventLog;
import stroom.importexport.api.ImportListener;
import stroom.importexport.api.NonExplorerDocRefProvider;
import stroom.importexport.shared.ImportSettings;
import stroom.processor.api.ProcessorFilterService;
import stroom.processor.shared.ProcessorFilter;
import stroom.security.api.SecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.Message;
import stroom.util.shared.PermissionException;
import stroom.util.shared.Severity;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/// Tests the ExportDocument audit events logged by export (gh-6200), and the listeners told of an import.
@ExtendWith(MockitoExtension.class)
class TestImportExportSerializerImplV2 {

    private static final String DOC_TYPE = "MyDoc";
    private static final String FILTER_NAME = "My filter";

    private static final ExplorerNode FOLDER = ExplorerNode.builder()
            .type(ExplorerConstants.FOLDER_TYPE)
            .uuid("folder-uuid")
            .name("My folder")
            .build();
    private static final ExplorerNode DOC_1 = ExplorerNode.builder()
            .type(DOC_TYPE)
            .uuid("doc1-uuid")
            .name("Doc one")
            .build();
    private static final ExplorerNode DOC_2 = ExplorerNode.builder()
            .type(DOC_TYPE)
            .uuid("doc2-uuid")
            .name("Doc two")
            .build();
    private static final DocRef FILTER_DOC_REF = new DocRef(ProcessorFilter.ENTITY_TYPE, "filter-uuid", null);

    @Mock
    private ImportExportSerializerImpl importExportSerializerV1;
    @Mock
    private ExplorerService explorerService;
    @Mock
    private ExplorerNodeService explorerNodeService;
    @Mock
    private ProcessorFilterService processorFilterService;
    @Mock
    private SecurityContext securityContext;
    @Mock
    private ImportExportDocumentEventLog importExportDocumentEventLog;
    @Mock
    private ImportExportActionHandler folderHandler;
    @Mock
    private ImportExportActionHandler docHandler;

    @TempDir
    private Path exportDir;

    // Children of each node by UUID; nodes not in the map have no children
    private final Map<String, List<ExplorerNode>> children = new HashMap<>();

    // The handlers the serialiser can find
    private final Set<ImportExportActionHandler> handlers = new HashSet<>();

    // The listeners told of imports
    private final Set<ImportListener> listeners = new HashSet<>();

    /// Sets up a folder holding two documents, both viewable, with a handler for each type.
    @BeforeEach
    void setUp() {
        children.put(ExplorerConstants.SYSTEM_NODE.getUuid(), List.of(FOLDER));
        children.put(FOLDER.getUuid(), List.of(DOC_1, DOC_2));
        lenient().when(explorerNodeService.getChildren(any()))
                .thenAnswer(invocation -> {
                    final DocRef parent = invocation.getArgument(0);
                    return children.getOrDefault(parent.getUuid(), Collections.emptyList());
                });

        lenient().when(securityContext.hasDocumentPermission(any(), eq(DocumentPermission.VIEW)))
                .thenReturn(true);

        lenient().when(folderHandler.getType()).thenReturn(ExplorerConstants.FOLDER_TYPE);
        lenient().when(folderHandler.exportDocument(any(), anyBoolean(), any()))
                .thenReturn(new ImportExportDocument());
        lenient().when(docHandler.getType()).thenReturn(DOC_TYPE);
        lenient().when(docHandler.exportDocument(any(), anyBoolean(), any()))
                .thenReturn(new ImportExportDocument());
        handlers.add(folderHandler);
        handlers.add(docHandler);
    }

    /// The folder and each document get one success event.
    @Test
    void testOneSuccessEventPerItem() {
        final ExportSummary summary = createSerializer().write(
                null, exportDir, Set.of(FOLDER.getDocRef()), Set.of(), true);

        verify(importExportDocumentEventLog).exportDocument(FOLDER.getDocRef(), null);
        verify(importExportDocumentEventLog).exportDocument(DOC_1.getDocRef(), null);
        verify(importExportDocumentEventLog).exportDocument(DOC_2.getDocRef(), null);
        Mockito.verifyNoMoreInteractions(importExportDocumentEventLog);
        assertThat(errorMessages(summary)).isEmpty();
    }

    /// A handler ERROR message gives a failure event and goes in the export summary;
    /// a WARNING doesn't.
    @Test
    void testHandlerErrorGivesFailureEventAndMessage() {
        when(docHandler.exportDocument(eq(DOC_1.getDocRef()), anyBoolean(), any()))
                .thenAnswer(invocation -> {
                    final List<Message> messages = invocation.getArgument(2);
                    messages.add(new Message(Severity.WARNING, "Just a warning"));
                    messages.add(new Message(Severity.ERROR, "Broken doc"));
                    return new ImportExportDocument();
                });

        final ExportSummary summary = createSerializer().write(
                null, exportDir, Set.of(FOLDER.getDocRef()), Set.of(), true);

        final ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(importExportDocumentEventLog).exportDocument(eq(DOC_1.getDocRef()), exceptionCaptor.capture());
        assertThat(exceptionCaptor.getValue())
                .isNotNull()
                .hasMessage("ERROR: Broken doc");
        verify(importExportDocumentEventLog).exportDocument(DOC_2.getDocRef(), null);

        assertThat(errorMessages(summary))
                .extracting(Message::getMessage)
                .containsExactly("Broken doc");
    }

    /// A handler that throws fails only its own item: the export carries on.
    @Test
    void testHandlerExceptionGivesFailureEventAndExportCarriesOn() {
        final RuntimeException exception = new RuntimeException("Handler failed");
        when(docHandler.exportDocument(eq(DOC_1.getDocRef()), anyBoolean(), any()))
                .thenThrow(exception);

        final ExportSummary summary = createSerializer().write(
                null, exportDir, Set.of(FOLDER.getDocRef()), Set.of(), true);

        verify(importExportDocumentEventLog).exportDocument(DOC_1.getDocRef(), exception);
        verify(importExportDocumentEventLog).exportDocument(DOC_2.getDocRef(), null);
        assertThat(errorMessages(summary))
                .extracting(Message::getMessage)
                .containsExactly("Failed to export 'Doc one': Handler failed");
    }

    /// A .node file that can't be written gives a failure event.
    @Test
    void testNodeFileWriteFailureGivesFailureEvent() throws IOException {
        // A directory where the .node file should go stops it being written
        final Path folderDir = exportDir.resolve(ImportExportFileNameUtil.createFilePrefix(FOLDER.getDocRef()));
        Files.createDirectories(folderDir.resolve(
                ImportExportFileNameUtil.createFilePrefix(DOC_1.getDocRef()) + ".node"));

        final ExportSummary summary = createSerializer().write(
                null, exportDir, Set.of(FOLDER.getDocRef()), Set.of(), true);

        final ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(importExportDocumentEventLog).exportDocument(eq(DOC_1.getDocRef()), exceptionCaptor.capture());
        assertThat(exceptionCaptor.getValue()).isInstanceOf(IOException.class);
        verify(importExportDocumentEventLog).exportDocument(DOC_2.getDocRef(), null);
        assertThat(errorMessages(summary)).hasSize(1);
    }

    /// A document the user can't view isn't exported, so gets no event.
    @Test
    void testNoEventWithoutViewPermission() {
        when(securityContext.hasDocumentPermission(DOC_2.getDocRef(), DocumentPermission.VIEW))
                .thenReturn(false);

        final ExportSummary summary = createSerializer().write(
                null, exportDir, Set.of(FOLDER.getDocRef()), Set.of(), true);

        verify(importExportDocumentEventLog).exportDocument(FOLDER.getDocRef(), null);
        verify(importExportDocumentEventLog).exportDocument(DOC_1.getDocRef(), null);
        verify(importExportDocumentEventLog, never()).exportDocument(eq(DOC_2.getDocRef()), any());
        // Nor is it reported as exported
        assertThat(summary.getMessages())
                .extracting(Message::getMessage)
                .contains("Exported '" + DOC_1.getName() + "'")
                .doesNotContain("Exported '" + DOC_2.getName() + "'");
        assertThat(summary.getSuccessTotal()).isEqualTo(2);
    }

    /// A document type with no handler gets no event, as in version 1.
    @Test
    void testNoEventWithoutHandler() {
        handlers.remove(docHandler);

        createSerializer().write(null, exportDir, Set.of(FOLDER.getDocRef()), Set.of(), true);

        verify(importExportDocumentEventLog).exportDocument(FOLDER.getDocRef(), null);
        Mockito.verifyNoMoreInteractions(importExportDocumentEventLog);
    }

    /// A processor filter marked for export gets an event, named by its handler.
    @Test
    void testProcessorFilterEventHasItsName() {
        final ImportExportActionHandler filterHandler = Mockito.mock(
                ImportExportActionHandler.class,
                Mockito.withSettings().extraInterfaces(NonExplorerDocRefProvider.class));
        when(filterHandler.getType()).thenReturn(ProcessorFilter.ENTITY_TYPE);
        when(filterHandler.exportDocument(any(), anyBoolean(), any()))
                .thenReturn(new ImportExportDocument());
        when(((NonExplorerDocRefProvider) filterHandler).findNameOfDocRef(FILTER_DOC_REF))
                .thenReturn(FILTER_NAME);
        handlers.add(filterHandler);

        when(docHandler.findAssociatedNonExplorerDocRefs(DOC_1.getDocRef()))
                .thenReturn(Set.of(FILTER_DOC_REF));
        when(processorFilterService.fetchByUuid(FILTER_DOC_REF.getUuid()))
                .thenReturn(Optional.of(ProcessorFilter.builder()
                        .uuid(FILTER_DOC_REF.getUuid())
                        .export(true)
                        .build()));

        createSerializer().write(null, exportDir, Set.of(FOLDER.getDocRef()), Set.of(), true);

        final ArgumentCaptor<DocRef> docRefCaptor = ArgumentCaptor.forClass(DocRef.class);
        verify(importExportDocumentEventLog, Mockito.times(4)).exportDocument(docRefCaptor.capture(), isNull());
        assertThat(docRefCaptor.getAllValues())
                .filteredOn(docRef -> ProcessorFilter.ENTITY_TYPE.equals(docRef.getType()))
                .singleElement()
                .extracting(DocRef::getName)
                .isEqualTo(FILTER_NAME);
    }

    /// An export for a Git push logs no events, but still reports errors.
    @Test
    void testWriteWithoutDocumentEventsLogsNothing() {
        when(docHandler.exportDocument(eq(DOC_1.getDocRef()), anyBoolean(), any()))
                .thenAnswer(invocation -> {
                    final List<Message> messages = invocation.getArgument(2);
                    messages.add(new Message(Severity.ERROR, "Broken doc"));
                    return new ImportExportDocument();
                });

        final ExportSummary summary = createSerializer().writeWithoutDocumentEvents(
                null, exportDir, Set.of(FOLDER.getDocRef()), Set.of(), true);

        Mockito.verifyNoInteractions(importExportDocumentEventLog);
        // The user still sees the handler's errors
        assertThat(errorMessages(summary))
                .extracting(Message::getMessage)
                .containsExactly("Broken doc");
    }

    /// Exporting one document writes the folder above it, but only the chosen
    /// document is audited as exported, as in version 1.
    @Test
    void testFolderAboveChosenDocumentGetsNoEvent() {
        createSerializer().write(null, exportDir, Set.of(DOC_1.getDocRef()), Set.of(), true);

        verify(importExportDocumentEventLog).exportDocument(DOC_1.getDocRef(), null);
        Mockito.verifyNoMoreInteractions(importExportDocumentEventLog);
        // The folder's .node file is still written to give the document a place
        assertThat(exportDir.resolve(ImportExportFileNameUtil.createFilePrefix(FOLDER.getDocRef()) + ".node"))
                .exists();
    }

    /// A processor filter that fails is reported as failed itself; the
    /// pipeline it belongs to is still exported.
    @Test
    void testFailedProcessorFilterIsReportedAgainstItself() {
        final ImportExportActionHandler filterHandler = Mockito.mock(
                ImportExportActionHandler.class,
                Mockito.withSettings().extraInterfaces(NonExplorerDocRefProvider.class));
        when(filterHandler.getType()).thenReturn(ProcessorFilter.ENTITY_TYPE);
        final RuntimeException exception = new RuntimeException("Unable to create meta file");
        when(filterHandler.exportDocument(any(), anyBoolean(), any())).thenThrow(exception);
        when(((NonExplorerDocRefProvider) filterHandler).findNameOfDocRef(FILTER_DOC_REF))
                .thenReturn(FILTER_NAME);
        handlers.add(filterHandler);

        when(docHandler.findAssociatedNonExplorerDocRefs(DOC_1.getDocRef()))
                .thenReturn(Set.of(FILTER_DOC_REF));
        when(processorFilterService.fetchByUuid(FILTER_DOC_REF.getUuid()))
                .thenReturn(Optional.of(ProcessorFilter.builder()
                        .uuid(FILTER_DOC_REF.getUuid())
                        .export(true)
                        .build()));

        final ExportSummary summary = createSerializer().write(
                null, exportDir, Set.of(FOLDER.getDocRef()), Set.of(), true);

        verify(importExportDocumentEventLog).exportDocument(DOC_1.getDocRef(), null);
        verify(importExportDocumentEventLog).exportDocument(
                new DocRef(ProcessorFilter.ENTITY_TYPE, FILTER_DOC_REF.getUuid(), FILTER_NAME), exception);
        assertThat(errorMessages(summary))
                .extracting(Message::getMessage)
                .containsExactly("Failed to export '" + FILTER_NAME + "': Unable to create meta file");
    }

    /// A processor filter that can't be found fails before it is written, but
    /// still gets a failure event.
    @Test
    void testMissingProcessorFilterLogsFailure() {
        final ImportExportActionHandler filterHandler = Mockito.mock(
                ImportExportActionHandler.class,
                Mockito.withSettings().extraInterfaces(NonExplorerDocRefProvider.class));
        when(filterHandler.getType()).thenReturn(ProcessorFilter.ENTITY_TYPE);
        handlers.add(filterHandler);
        when(docHandler.findAssociatedNonExplorerDocRefs(DOC_1.getDocRef()))
                .thenReturn(Set.of(FILTER_DOC_REF));
        when(processorFilterService.fetchByUuid(FILTER_DOC_REF.getUuid())).thenReturn(Optional.empty());

        final ExportSummary summary = createSerializer().write(
                null, exportDir, Set.of(FOLDER.getDocRef()), Set.of(), true);

        final ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(importExportDocumentEventLog).exportDocument(eq(FILTER_DOC_REF), exceptionCaptor.capture());
        assertThat(exceptionCaptor.getValue())
                .hasMessageStartingWith("No Processor Filter found for document reference");
        assertThat(errorMessages(summary)).hasSize(1);
    }

    /// An export for a Git push reports a processor filter the user can't VIEW
    /// as an error, naming it only by type and UUID, as leaving it out would
    /// delete it from the remote.
    @Test
    void testHiddenFilterIsAnErrorInGitExport() {
        givenExportedFilter();
        when(securityContext.hasDocumentPermission(FILTER_DOC_REF, DocumentPermission.VIEW)).thenReturn(false);

        final ExportSummary summary = createSerializer().writeWithoutDocumentEvents(
                null, exportDir, Set.of(FOLDER.getDocRef()), Set.of(), true);

        assertThat(errorMessages(summary))
                .extracting(Message::getMessage)
                .containsExactly("You can't view the " + ProcessorFilter.ENTITY_TYPE + " 'filter-uuid', "
                                 + "so it can't be exported");
    }

    /// An ordinary export still skips a hidden processor filter quietly.
    @Test
    void testHiddenFilterIsSkippedInOrdinaryExport() {
        givenExportedFilter();
        when(securityContext.hasDocumentPermission(FILTER_DOC_REF, DocumentPermission.VIEW)).thenReturn(false);

        final ExportSummary summary = createSerializer().write(
                null, exportDir, Set.of(FOLDER.getDocRef()), Set.of(), true);

        assertThat(errorMessages(summary)).isEmpty();
    }

    /// A user without Manage Processors is told that is why processor filters
    /// can't be exported.
    @Test
    void testFilterRefusalSaysWhichPermission() {
        when(docHandler.findAssociatedNonExplorerDocRefs(DOC_1.getDocRef()))
                .thenReturn(Set.of(FILTER_DOC_REF));
        when(processorFilterService.fetchByUuid(FILTER_DOC_REF.getUuid()))
                .thenThrow(new PermissionException(null, "User does not have the required permission"));

        final ExportSummary summary = createSerializer().writeWithoutDocumentEvents(
                null, exportDir, Set.of(FOLDER.getDocRef()), Set.of(), true);

        assertThat(errorMessages(summary))
                .extracting(Message::getMessage)
                .singleElement(InstanceOfAssertFactories.STRING)
                .endsWith(": You need the Manage Processors permission to export processor filters");
    }

    /// A user who can't read a document's associated docs, e.g. a pipeline's
    /// processor filters without Manage Processors, still gets the document,
    /// with a warning that its associated docs were skipped (gh-5938).
    @Test
    void testNoPermissionForAssociatedDocs() {
        when(docHandler.findAssociatedNonExplorerDocRefs(DOC_1.getDocRef()))
                .thenThrow(new PermissionException(null, "No permission to read processor filters"));

        final ExportSummary summary = createSerializer().write(
                null, exportDir, Set.of(FOLDER.getDocRef()), Set.of(), true);

        assertThat(summary.getSuccessCountsByType())
                .containsEntry(DOC_TYPE, 2);
        assertThat(summary.getFailedTotal())
                .isZero();
        assertThat(summary.getMessages())
                .filteredOn(message -> message.getSeverity() == Severity.WARNING)
                .extracting(Message::getMessage)
                .containsExactly("Skipped documents associated with '" + DOC_1.getName() + "': "
                                 + "No permission to read processor filters");
        final Path folderDir = exportDir.resolve(ImportExportFileNameUtil.createFilePrefix(FOLDER.getDocRef()));
        assertThat(folderDir.resolve(ImportExportFileNameUtil.createFilePrefix(DOC_1.getDocRef()) + ".node"))
                .exists();
    }

    /// A document with no associated docs gives no warnings or errors.
    @Test
    void testNoAssociatedDocs() {
        when(docHandler.findAssociatedNonExplorerDocRefs(DOC_1.getDocRef()))
                .thenReturn(Collections.emptySet());

        final ExportSummary summary = createSerializer().write(
                null, exportDir, Set.of(FOLDER.getDocRef()), Set.of(), true);

        assertThat(summary.getSuccessCountsByType())
                .containsEntry(DOC_TYPE, 2);
        assertThat(summary.getMessages())
                .extracting(Message::getSeverity)
                .doesNotContain(Severity.WARNING, Severity.ERROR);
    }

    /// The listeners are told of what an import read, once it has written it.
    @Test
    void testListenersToldOfImport() {
        final Set<DocRef> read = Set.of(DOC_1.getDocRef());
        when(importExportSerializerV1.read(any(), any(), any())).thenReturn(read);
        final List<Set<DocRef>> told = new ArrayList<>();
        listeners.add(told::add);

        createSerializer().read(exportDir, null, ImportSettings.auto());

        assertThat(told).containsExactly(read);
    }

    /// An import that only lists what it would write tells no listener.
    @Test
    void testListenersNotToldOfConfirmation() {
        when(importExportSerializerV1.read(any(), any(), any())).thenReturn(Set.of(DOC_1.getDocRef()));
        final List<Set<DocRef>> told = new ArrayList<>();
        listeners.add(told::add);

        createSerializer().read(exportDir, new ArrayList<>(), ImportSettings.createConfirmation());

        assertThat(told).isEmpty();
    }

    /// A listener that fails doesn't fail the import, nor stop the others being told.
    @Test
    void testFailingListenerDoesNotFailImport() {
        final Set<DocRef> read = Set.of(DOC_1.getDocRef());
        when(importExportSerializerV1.read(any(), any(), any())).thenReturn(read);
        final List<Set<DocRef>> told = new ArrayList<>();
        listeners.add(docRefs -> {
            throw new IllegalStateException("Listener broken");
        });
        listeners.add(told::add);

        assertThat(createSerializer().read(exportDir, null, ImportSettings.auto())).isEqualTo(read);
        assertThat(told).containsExactly(read);
    }

    /// Path assets are written under the document's own asset directory.
    @Test
    void testPathAssetsAreWritten() {
        givenPathAssets(
                createAsset("/index.html", "index"),
                createAsset("/css/main.css", "css"),
                createAsset("/odd\\name..txt", "odd"),
                createAsset("/empty/", null),
                createAsset("/", null));

        final ExportSummary summary = exportFolder();

        assertThat(errorMessages(summary)).isEmpty();
        verify(importExportDocumentEventLog).exportDocument(DOC_1.getDocRef(), null);
        final Path assetDir = getAssetDir();
        assertThat(assetDir.resolve("index.html")).hasContent("index");
        assertThat(assetDir.resolve("css/main.css")).hasContent("css");
        assertThat(assetDir.resolve("odd\\name..txt")).hasContent("odd");
        assertThat(assetDir.resolve("empty/.gitkeep")).exists();
        assertThat(assetDir.resolve(".gitkeep")).exists();
    }

    /// An asset that would be written outside the asset directory is skipped
    /// and reported, and the document's other assets are still exported.
    @ParameterizedTest
    @ValueSource(strings = {
            "/../target.txt",
            "../target.txt",
            "/css/../../target.txt",
            "/missing/../../target.txt"})
    void testPathAssetOutsideAssetDirIsSkipped(final String key) throws IOException {
        final Path target = getAssetDir().resolveSibling("target.txt");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "original");

        assertAssetIsSkipped(key, "replaced");

        assertThat(target).hasContent("original");
        assertThat(getAssetDir().resolve("missing")).doesNotExist();
    }

    /// Only one leading slash is removed from an asset's path, so a path with
    /// two is absolute.
    @Test
    void testAbsolutePathAssetIsSkipped() {
        final Path target = exportDir.resolve("absolute/target.txt").toAbsolutePath();

        assertAssetIsSkipped("/" + target, "content");

        assertThat(target.getParent()).doesNotExist();
    }

    /// A folder asset can't be created outside the asset directory either.
    @Test
    void testFolderAssetOutsideAssetDirIsSkipped() {
        assertAssetIsSkipped("/../folder/", null);

        assertThat(getAssetDir().resolveSibling("folder")).doesNotExist();
    }

    /// A path that can't be used for a file only loses that one asset.
    @ParameterizedTest
    @ValueSource(strings = {"/", "/css/..", "/nul\0name"})
    void testUnusablePathAssetIsSkipped(final String key) {
        assertAssetIsSkipped(key, "content");
    }

    /// A path that clashes with another asset, or has too long a name, only loses that one asset.
    @ParameterizedTest
    @ValueSource(strings = {"/first.txt/a.txt", "/folder", "/folder/first.txt/a/b.txt"})
    void testClashingPathAssetIsSkipped(final String key) {
        givenPathAssets(
                createAsset("/first.txt", "first"),
                createAsset("/folder/first.txt", "first"),
                createAsset(key, "content"),
                createAsset("/last.txt", "last"));

        assertThat(errorMessages(exportFolder()))
                .extracting(Message::getMessage)
                .singleElement(InstanceOfAssertFactories.STRING)
                .contains(key);
        assertThat(getAssetDir().resolve("first.txt")).hasContent("first");
        assertThat(getAssetDir().resolve("folder/first.txt")).hasContent("first");
        assertThat(getAssetDir().resolve("last.txt")).hasContent("last");
    }

    /// A folder can't be written where there is already a file.
    @Test
    void testFolderAssetClashingWithFileIsSkipped() {
        assertAssetIsSkipped("/first.txt/", null);
    }

    /// File systems limit names to 255 bytes, which can be fewer than 255 characters.
    @ParameterizedTest
    @ValueSource(strings = {"a", "é"})
    void testPathAssetWithLongNameIsSkipped(final String character) {
        final int bytes = character.getBytes(StandardCharsets.UTF_8).length;
        assertAssetIsSkipped("/css/" + character.repeat(256 / bytes) + "/a.txt", "content");
    }

    /// An empty .gitkeep file only marks a folder, but one with content is an asset.
    @Test
    void testImportGitKeep(@TempDir final Path assetDir) throws IOException {
        Files.createDirectories(assetDir.resolve("empty"));
        Files.createFile(assetDir.resolve("empty/.gitkeep"));
        Files.createDirectories(assetDir.resolve("full"));
        Files.writeString(assetDir.resolve("full/.gitkeep"), "content");

        final ImportExportDocument document = new ImportExportDocument();
        createSerializer().importPathAssetsFromDisk(document, assetDir, "");

        final Map<String, String> contents = new HashMap<>();
        for (final ImportExportAsset asset : document.getPathAssets()) {
            final byte[] data = asset.getInputData();
            contents.put(asset.getKey(), data == null
                    ? null
                    : new String(data, StandardCharsets.UTF_8));
        }
        assertThat(contents)
                .hasSize(2)
                .containsEntry("/empty", null)
                .containsEntry("/full/.gitkeep", "content");
    }

    private void assertAssetIsSkipped(final String key, final String content) {
        givenPathAssets(
                createAsset("/first.txt", "first"),
                createAsset(key, content),
                createAsset("/last.txt", "last"));

        final ExportSummary summary = exportFolder();

        assertThat(errorMessages(summary))
                .extracting(Message::getMessage)
                .singleElement(InstanceOfAssertFactories.STRING)
                .contains(DOC_1.getName())
                .contains(key);
        final ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(importExportDocumentEventLog).exportDocument(eq(DOC_1.getDocRef()), exceptionCaptor.capture());
        assertThat(exceptionCaptor.getValue()).isNotNull();
        verify(importExportDocumentEventLog).exportDocument(DOC_2.getDocRef(), null);
        assertThat(getAssetDir().resolve("first.txt")).hasContent("first");
        assertThat(getAssetDir().resolve("last.txt")).hasContent("last");
    }

    private void givenPathAssets(final ImportExportAsset... assets) {
        final ImportExportDocument document = new ImportExportDocument();
        for (final ImportExportAsset asset : assets) {
            document.addPathAsset(asset);
        }
        when(docHandler.exportDocument(eq(DOC_1.getDocRef()), anyBoolean(), any()))
                .thenReturn(document);
    }

    private static ImportExportAsset createAsset(final String key, final String content) {
        final byte[] data = content == null
                ? null
                : content.getBytes(StandardCharsets.UTF_8);
        return new ByteArrayImportExportAsset(key, DocDataType.BINARY, data);
    }

    private ExportSummary exportFolder() {
        return createSerializer().write(
                null, exportDir, Set.of(FOLDER.getDocRef()), Set.of(), true);
    }

    private Path getAssetDir() {
        return exportDir
                .resolve(ImportExportFileNameUtil.createFilePrefix(FOLDER.getDocRef()))
                .resolve(ImportExportFileNameUtil.createFilePrefix(DOC_1.getDocRef())
                         + ImportExportSerializerImplV2.PATH_ASSETS_DIRECTORY_SUFFIX);
    }

    private void givenExportedFilter() {
        final ImportExportActionHandler filterHandler = Mockito.mock(
                ImportExportActionHandler.class,
                Mockito.withSettings().extraInterfaces(NonExplorerDocRefProvider.class));
        lenient().when(filterHandler.getType()).thenReturn(ProcessorFilter.ENTITY_TYPE);
        handlers.add(filterHandler);
        when(docHandler.findAssociatedNonExplorerDocRefs(DOC_1.getDocRef()))
                .thenReturn(Set.of(FILTER_DOC_REF));
        when(processorFilterService.fetchByUuid(FILTER_DOC_REF.getUuid()))
                .thenReturn(Optional.of(ProcessorFilter.builder()
                        .uuid(FILTER_DOC_REF.getUuid())
                        .export(true)
                        .build()));
    }

    private ImportExportSerializerImplV2 createSerializer() {
        return new ImportExportSerializerImplV2(
                importExportSerializerV1,
                explorerService,
                explorerNodeService,
                new ImportExportActionHandlersImpl(() -> handlers),
                processorFilterService,
                securityContext,
                importExportDocumentEventLog,
                () -> listeners);
    }

    private static List<Message> errorMessages(final ExportSummary summary) {
        return summary.getMessages()
                .stream()
                .filter(message -> Severity.ERROR.equals(message.getSeverity())
                                   || Severity.FATAL_ERROR.equals(message.getSeverity()))
                .toList();
    }
}
