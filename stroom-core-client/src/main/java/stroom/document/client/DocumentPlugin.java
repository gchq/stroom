/*
 * Copyright 2017 Crown Copyright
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

package stroom.document.client;

import stroom.alert.client.event.AlertEvent;
import stroom.alert.client.event.ConfirmEvent;
import stroom.content.client.event.SelectContentTabEvent;
import stroom.core.client.ContentManager;
import stroom.core.client.HasSave;
import stroom.core.client.TabPlugin;
import stroom.core.client.event.CloseContentEvent;
import stroom.core.client.event.CloseContentEvent.Callback;
import stroom.core.client.event.CloseContentEvent.DirtyMode;
import stroom.core.client.event.CloseContentEvent.Handler;
import stroom.core.client.event.ShowFullScreenEvent;
import stroom.dispatch.client.RestErrorHandler;
import stroom.docref.DocRef;
import stroom.docstore.shared.DocRefUtil;
import stroom.document.client.editor.DocumentEditorHost;
import stroom.document.client.editor.HasCommonTabs;
import stroom.document.client.editor.PostSave;
import stroom.document.client.editor.SaveQueue;
import stroom.document.client.event.OpenDocumentEvent.CommonDocLinkTab;
import stroom.document.client.event.ShowCreateDocumentDialogEvent;
import stroom.explorer.shared.ExplorerNode;
import stroom.security.client.api.ClientSecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.NullSafe;
import stroom.widget.component.client.Controller;
import stroom.widget.form.client.PendingInputs;
import stroom.widget.task.client.SimpleTask;
import stroom.widget.task.client.Task;
import stroom.widget.task.client.TaskMonitor;
import stroom.widget.task.client.TaskMonitorFactory;

import com.google.web.bindery.event.shared.EventBus;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public abstract class DocumentPlugin<D> extends TabPlugin implements HasSave {

    private final DocumentTabManager documentTabManager = new DocumentTabManager();
    private final ContentManager contentManager;
    private final ClientSecurityContext securityContext;

    public DocumentPlugin(final EventBus eventBus,
                          final ContentManager contentManager,
                          final DocumentPluginEventManager documentPluginEventManager,
                          final ClientSecurityContext securityContext) {
        super(eventBus);
        this.contentManager = contentManager;
        this.securityContext = securityContext;

        // Register this plugin.
        final String type = getType();
        if (null != type) {
            documentPluginEventManager.registerPlugin(type, this);
        }
    }

    /**
     * 4. This method will open a document and show it in the content pane.
     */
    public final DocumentEditorHost<?> open(final DocRef docRef,
                                     final boolean forceOpen,
                                     final boolean fullScreen,
                                     final TaskMonitorFactory taskMonitorFactory) {
        return open(docRef, forceOpen, fullScreen, true, null, null, null, false, taskMonitorFactory);
    }

    public final DocumentEditorHost<?> open(final DocRef docRef,
                                     final boolean forceOpen,
                                     final boolean fullScreen,
                                     final boolean selectDefaultTab,
                                     final Consumer<Controller> callbackOnOpen,
                                     final TaskMonitorFactory taskMonitorFactory) {
        return open(docRef, forceOpen, fullScreen, selectDefaultTab, null, callbackOnOpen, null, false,
                taskMonitorFactory);
    }

    public final DocumentEditorHost<?> open(final DocRef docRef,
                                     final boolean forceOpen,
                                     final boolean fullScreen,
                                     final CommonDocLinkTab selectedLinkTab,
                                     final Consumer<Controller> callbackOnOpen,
                                     final Runnable callbackOnFailure,
                                     final boolean duplicate,
                                     final TaskMonitorFactory taskMonitorFactory) {
        return open(docRef, forceOpen, fullScreen, true, selectedLinkTab, callbackOnOpen, callbackOnFailure,
                duplicate, taskMonitorFactory);
    }

    /**
     * 4. This method will open a document and show it in the content pane with the desired
     * selectedTab. If the document can't be loaded, or its permissions checked, callbackOnFailure
     * is run (if given), e.g. so that a tab session carries on with its next tab.
     */
    public DocumentEditorHost<?> open(final DocRef docRef,
                                     final boolean forceOpen,
                                     final boolean fullScreen,
                                     final boolean selectDefaultTab,
                                     final CommonDocLinkTab selectedLinkTab,
                                     final Consumer<Controller> callbackOnOpen,
                                     final Runnable callbackOnFailure,
                                     final boolean duplicate,
                                     final TaskMonitorFactory taskMonitorFactory) {
        DocumentEditorHost<?> host = null;
        final TaskMonitor taskMonitor = taskMonitorFactory.createTaskMonitor();
        final Task task = new SimpleTask("Opening: " + docRef);
        try {
            // Start spinning.
            taskMonitor.onStart(task);

            final List<DocumentTabData> existing = documentTabManager.get(docRef);
            // If we already have a tab item for this document then make sure it is
            // visible.
            if (!existing.isEmpty() && !duplicate) {
                @SuppressWarnings("SequencedCollectionMethodCanBeUsed") // Not in GWT
                final DocumentTabData existingTab = existing.get(0);
                // Tell the content controller to select this existing tab.
                SelectContentTabEvent.fire(this, existingTab);

                if (existingTab instanceof DocumentEditorHost) {
                    host = (DocumentEditorHost<D>) existingTab;

                    if (callbackOnOpen != null) {
                        callbackOnOpen.accept(host);
                    }
                }

                if (selectedLinkTab != null) {
                    if (existingTab instanceof final HasCommonTabs hasCommonTabs) {
                        hasCommonTabs.selectCommonTab(selectedLinkTab);
                    }
                }
            } else if (forceOpen) {
                // If the item isn't already open but we are forcing it open then, create a new
                // editor and register it as open.
                // The editor owns everything made for it; the content manager owns it while its tab
                // is open, and releases it when the tab is closed
                host = createEditor();

                if (host instanceof final HasMultipleInstances hasMultipleInstances) {
                    final List<DocumentTabData> tabs = documentTabManager.get(docRef);
                    if (!tabs.isEmpty()) {
                        final Optional<Integer> maxInstance = tabs.stream()
                                .filter(t -> t instanceof HasMultipleInstances)
                                .map(t -> (HasMultipleInstances) t)
                                .map(HasMultipleInstances::getInstance)
                                .max(Integer::compare);
                        if (maxInstance.isPresent()) {
                            hasMultipleInstances.setInstance(maxInstance.get() + 1);
                        }
                    }
                }

                // Register the tab as being open.
                documentTabManager.put(docRef, host);

                // Load the document and show the tab.
                final CloseContentEvent.Handler closeHandler = new EntityCloseHandler(host);
                showDocument(
                        docRef,
                        host,
                        closeHandler,
                        host,
                        fullScreen,
                        selectDefaultTab,
                        selectedLinkTab,
                        callbackOnOpen,
                        callbackOnFailure,
                        taskMonitorFactory);
            }

        } finally {
            // Stop spinning.
            taskMonitor.onEnd(task);
        }

        return host;
    }

    protected final void showDocument(final DocRef docRef,
                                final DocumentEditorHost<?> host,
                                final Handler closeHandler,
                                final DocumentTabData tabData,
                                final TaskMonitorFactory taskMonitorFactory) {
        showDocument(
                docRef,
                host,
                closeHandler,
                tabData,
                false,
                true,
                null,
                null,
                null,
                taskMonitorFactory);
    }

    @SuppressWarnings("unchecked")
    protected void showDocument(final DocRef docRef,
                                final DocumentEditorHost<?> host,
                                final Handler closeHandler,
                                final DocumentTabData tabData,
                                final boolean fullScreen,
                                final boolean selectDefaultTab,
                                final CommonDocLinkTab selectedCommonTab,
                                final Consumer<Controller> callbackOnOpen,
                                final Runnable callbackOnFailure,
                                final TaskMonitorFactory taskMonitorFactory) {
        // The tab is never shown: forget it (so that opening the document again doesn't select a tab
        // that doesn't exist), release its editor, and tell the opener, e.g. a tab session, which
        // carries on with its next tab
        final Runnable onFailure = () -> {
            documentTabManager.remove(docRef, tabData);
            host.dispose();
            if (callbackOnFailure != null) {
                callbackOnFailure.run();
            }
        };
        final RestErrorHandler errorHandler = caught -> {
            AlertEvent.fireError(
                    DocumentPlugin.this,
                    "Unable to load document " + DocRefUtil.createTypedDocRefString(docRef), caught.getMessage(),
                    null);
            onFailure.run();
        };

        final Consumer<D> loadConsumer = doc -> {
            if (doc == null) {
                AlertEvent.fireError(DocumentPlugin.this,
                        "Unable to load document " + DocRefUtil.createTypedDocRefString(docRef),
                        null);
                onFailure.run();
            } else {
                if (selectedCommonTab != null) {
                    host.selectCommonTab(selectedCommonTab);
                }
                // Check document permissions, then read the newly loaded document
                securityContext
                        .hasDocumentPermission(
                                docRef,
                                DocumentPermission.EDIT,
                                allowUpdate -> {
                                    host.setReadOnly(!allowUpdate);
                                    ((DocumentEditorHost<D>) host).read(getDocRef(doc), doc);
                                    // Open the tab.
                                    if (fullScreen) {
                                        showFullScreen(docRef, tabData, host);
                                    } else {
                                        contentManager.open(closeHandler,
                                                tabData,
                                                host,
                                                host,
                                                callbackOnOpen);
                                    }
                                },
                                throwable -> {
                                    AlertEvent.fireErrorFromException(this, throwable, null);
                                    onFailure.run();
                                },
                                taskMonitorFactory);
            }
        };

        // Load the document and show the tab.
        load(docRef, loadConsumer, errorHandler, taskMonitorFactory);
    }

    private void showFullScreen(final DocRef docRef,
                                final DocumentTabData tabData,
                                final DocumentEditorHost<?> host) {
        // No tab is closed for a document shown full screen, so it is forgotten once its editor is
        // disposed, else opening it again would select a tab that doesn't exist
        host.getControllerNode().add(() -> documentTabManager.remove(docRef, tabData));
        ShowFullScreenEvent.fire(this, host);
    }

    /**
     * 5. This method will save a document.
     */
    public void save(final DocumentTabData tabData) {
        save(tabData, () -> {
        });
    }

    public void save(final DocumentTabData tabData, final Runnable onComplete) {
        // Input the server is still checking, as a condition just typed, is checked first
        if (PendingInputs.defer(() -> save(tabData, onComplete))) {
            return;
        }
        if (tabData instanceof DocumentEditorHost<?>) {
            final DocumentEditorHost<D> controller = (DocumentEditorHost<D>) tabData;
            // Nothing is saved once its tab is closed, e.g. by a save that was waiting, as the user has
            // agreed to lose it. Not saved while a field holds input that can't be kept, which the field
            // says
            if (!controller.isDisposed() && controller.isDirty() && !controller.refuseInvalidInput()) {
                final D document = controller.write(controller.getEntity());
                if (document != null) {
                    final String validationError = getPreSaveError(document);
                    if (validationError != null) {
                        AlertEvent.fireWarn(this, validationError, onComplete::run);
                        return;
                    }
                    final SaveQueue saveQueue = controller.getSaveQueue();
                    // Saved once a save in progress has finished, if there is anything to save
                    if (saveQueue.start(() -> save(tabData, onComplete), onComplete)) {
                        saveQueue.guard(() -> save(controller, document, onComplete));
                    }
                    return;
                }
            }
        }
        onComplete.run();
    }

    // Saves a document, as it was written, once its save has been started in the host's queue
    private void save(final DocumentEditorHost<D> controller, final D document, final Runnable onComplete) {
        final SaveQueue saveQueue = controller.getSaveQueue();
        final PostSave<D> postSave = controller.getPostSaveCallback();
        // What is typed while the document is being saved is kept
        final AtomicBoolean changed = new AtomicBoolean();
        final AtomicReference<D> writtenSince = new AtomicReference<>(document);
        save(getDocRef(document),
                document,
                postSave == null
                        ? null
                        : (doc, next) -> saveQueue.guard(() -> {
                            // It may take a while too
                            changed.set(controller.hasChangedSince(document));
                            writtenSince.set(controller.write(controller.getEntity()));
                            postSave.run(doc, next, () -> {
                                // The user has been told, and can save again
                                saveQueue.guard(() -> {
                                    if (!controller.isDisposed()) {
                                        controller.setSaved(getDocRef(doc), document, doc);
                                    }
                                });
                                saveQueue.failed();
                                onComplete.run();
                            });
                        }),
                doc -> saveQueue.succeeded(() -> {
                    if (!controller.isDisposed()) {
                        controller.readSaved(getDocRef(doc), document, doc,
                                changed.get() || controller.hasChangedSince(writtenSince.get()));
                    }
                    onComplete.run();
                }),
                throwable -> {
                    AlertEvent.fireError(
                            this,
                            "Unable to save document "
                            + DocRefUtil.createTypedDocRefString(getDocRef(document)),
                            throwable.getMessage(), null);
                    saveQueue.failed();
                    onComplete.run();
                },
                controller);
    }

    /**
     * Called after {@link DocumentEditorHost#write} but before the document is sent to the server.
     * Subclasses may override to block the save when the document is in an invalid state.
     *
     * @param doc The document as produced by the controller's write step.
     * @return A user-facing validation error message to display, or {@code null} if the
     *         document is valid and the save should proceed.
     */
    protected String getPreSaveError(final D doc) {
        return null;
    }

    @SuppressWarnings("unchecked")
    public void saveAs(final DocumentTabData tabData,
                       final ExplorerNode explorerNode) {
        final DocRef docRef = explorerNode.getDocRef();
        if (tabData instanceof DocumentEditorHost<?>) {
            final DocumentEditorHost<D> controller = (DocumentEditorHost<D>) tabData;
            // Not saved while a field holds input that can't be kept, which the field says
            if (controller.refuseInvalidInput()) {
                return;
            }

            final Consumer<ExplorerNode> newDocumentConsumer = newNode ->
                    saveAs(tabData, controller, docRef, newNode.getDocRef());

            // Ask the user to create a new document.
            ShowCreateDocumentDialogEvent.fire(
                    DocumentPlugin.this,
                    "Save '" + docRef.getName() + "' as",
                    explorerNode,
                    docRef.getType(),
                    docRef.getName(),
                    true,
                    newDocumentConsumer);
        }
    }

    // Saves what a document's editor shows as a copy, which the editor then shows, once any save of the
    // document in progress has finished (however it ended), as its reply would show the original again
    private void saveAs(final DocumentTabData tabData,
                        final DocumentEditorHost<D> controller,
                        final DocRef docRef,
                        final DocRef newDocRef) {
        final SaveQueue saveQueue = controller.getSaveQueue();
        final Runnable again = () -> saveAs(tabData, controller, docRef, newDocRef);
        if (controller.isDisposed() || !saveQueue.start(again, again)) {
            return;
        }

        final RestErrorHandler errorHandler = throwable -> {
            AlertEvent.fireError(
                    this,
                    "Unable to save document " + DocRefUtil.createTypedDocRefString(newDocRef),
                    throwable.getMessage(), null);
            saveQueue.failed();
        };

        final Consumer<D> saveConsumer = saved -> saveQueue.succeeded(() -> {
            if (!controller.isDisposed()) {
                // Read the new document into this controller.
                controller.setReadOnly(false);
                controller.read(newDocRef, saved);
                // Record that the open document has been switched.
                documentTabManager.remove(docRef, tabData);
                documentTabManager.put(newDocRef, tabData);
            }
        });

        final Consumer<D> loadConsumer = loaded -> saveQueue.guard(() -> {
            // Write to the newly created document.
            final D document = controller.write(loaded);
            final PostSave<D> postSaveAs = controller.getPostSaveAsCallback();
            // Save the new document and read it back into the controller.
            save(newDocRef,
                    document,
                    postSaveAs == null
                            ? null
                            : (doc, next) -> saveQueue.guard(() ->
                                    postSaveAs.run(doc, next, saveQueue::failed)),
                    saveConsumer,
                    errorHandler,
                    controller);
        });

        // If the user has created a new document then load it.
        saveQueue.guard(() -> load(newDocRef, loadConsumer, errorHandler, controller));
    }

    @Override
    public void save() {
        for (final DocumentTabData tabData : documentTabManager.getAll()) {
            save(tabData);
        }
    }

    @Override
    public boolean isDirty() {
        for (final DocumentTabData tabData : documentTabManager.getAll()) {
            if (tabData instanceof final DocumentEditorHost<?> controller) {
                if (controller.isDirty()) {
                    return true;
                }
            }
        }
        return false;
    }

    public boolean isDirty(final DocRef docRef) {
        final List<DocumentTabData> tabDataList = documentTabManager.get(docRef);
        for (final DocumentTabData tabData : tabDataList) {
            if (tabData instanceof final DocumentEditorHost<?> controller) {
                if (controller.isDirty()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 11. This method will reload a document.
     */
    @SuppressWarnings("unchecked")
    public void reload(final DocRef docRef) {
        // Get the existing tab data for this document.
        final List<DocumentTabData> tabDataList = documentTabManager.get(docRef);
        // If we have an document edit controller then reload the document.
        for (final DocumentTabData tabData : tabDataList) {
            if (tabData instanceof DocumentEditorHost<?>) {
                final DocumentEditorHost<D> controller = (DocumentEditorHost<D>) tabData;

                // Reload the document.
                load(docRef,
                        doc -> {
                            // Read the reloaded document.
                            controller.read(getDocRef(doc), doc);
                        },
                        throwable -> {
                        },
                        controller);
            }
        }
    }

    public List<DocumentTabData> getOpenDocuments(final List<DocRef> docRefs) {
        return NullSafe.stream(docRefs)
                .map(documentTabManager::get)
                .filter(Objects::nonNull)
                .flatMap(List::stream)
                .collect(Collectors.toList());
    }

    private void removeTabData(final DocumentTabData tabData) {
        documentTabManager.remove(tabData.getDocRef(), tabData);
    }

    protected abstract DocumentEditorHost<?> createEditor();

    public abstract void load(final DocRef docRef,
                              final Consumer<D> resultConsumer,
                              final RestErrorHandler errorHandler,
                              final TaskMonitorFactory taskMonitorFactory);

    public abstract void save(final DocRef docRef,
                              final D document,
                              final Consumer<D> resultConsumer,
                              final RestErrorHandler errorHandler,
                              final TaskMonitorFactory taskMonitorFactory);

    /**
     * Extension to the class API to handle a callback after save completes.
     * Default is to call the old save() method for back compatibility.
     * Override if you return non-null from DocumentEditorHost.getPostSaveCallback()
     * otherwise you'll get an IllegalStateException from this method.
     */
    public void save(final DocRef docRef,
                     final D document,
                     final BiConsumer<D, Consumer<D>> postSaveCallback,
                     final Consumer<D> resultConsumer,
                     final RestErrorHandler errorHandler,
                     final TaskMonitorFactory taskMonitorFactory) {
        if (postSaveCallback != null) {
            throw new IllegalStateException("PostSaveCallback is defined but "
                                            + "DocumentPlugin.save() is not reimplemented");
        } else {
            save(docRef, document, resultConsumer, errorHandler, taskMonitorFactory);
        }
    }

    protected abstract DocRef getDocRef(D document);

    public abstract String getType();

    /**
     * Returns the initialisation handler for this document type.
     *
     * <p>The default implementation returns a no-op handler that immediately
     * signals completion, meaning the document editor opens without any
     * additional user interaction. Override this method to provide a custom
     * dialog that collects required configuration before the editor opens.</p>
     *
     * @return a non-null {@link DocInitialisationHandler}; the default is a
     *         no-op that calls {@code onComplete.accept(true)} immediately
     */
    public DocInitialisationHandler getInitialisationHandler() {
        return (docRef, onComplete, tmf) -> onComplete.accept(true);
    }

    public void create(final String documentName,
                       final Consumer<D> resultConsumer,
                       final RestErrorHandler errorHandler,
                       final TaskMonitorFactory taskMonitorFactory) {
        throw new RuntimeException("Not yet implemented");
    }

    // --------------------------------------------------------------------------------


    private class EntityCloseHandler implements CloseContentEvent.Handler {

        private final DocumentTabData tabData;

        EntityCloseHandler(final DocumentTabData tabData) {
            this.tabData = tabData;
        }

        @Override
        @SuppressWarnings("unchecked")
        public void onCloseRequest(final CloseContentEvent event) {
            if (tabData != null) {
                if (tabData instanceof DocumentEditorHost<?>) {
                    final DocumentEditorHost<D> controller = (DocumentEditorHost<D>) tabData;
                    final DirtyMode dirtyMode = event.getDirtyMode();
                    if (controller.isDirty() && DirtyMode.FORCE != dirtyMode) {
                        if (DirtyMode.CONFIRM_DIRTY == dirtyMode) {
                            final DocRef docRef = getDocRef(controller.getEntity());
                            ConfirmEvent.fire(DocumentPlugin.this,
                                    docRef.getType() + " '" + docRef.getName()
                                    + "' has unsaved changes. Are you sure you want to close this item?",
                                    result ->
                                            actuallyClose(tabData, event.getCallback(), controller, result));
                        } else if (DirtyMode.SKIP_DIRTY == dirtyMode) {
                            // Do nothing
                        } else {
                            throw new RuntimeException("Unexpected DirtyMode: " + dirtyMode);
                        }
                    } else {
                        actuallyClose(tabData, event.getCallback(), controller, true);
                    }
                } else {
                    // Cleanup reference to this tab data.
                    removeTabData(tabData);
                    // Tell the callback to close the tab.
                    event.getCallback().closeTab(true);
                }
            }
        }

        private void actuallyClose(final DocumentTabData tabData,
                                   final Callback callback,
                                   final DocumentEditorHost<D> controller,
                                   final boolean ok) {
            if (ok) {
                // Tell the controller we are closing.
                controller.onClose();
                // Cleanup reference to this tab data.
                removeTabData(tabData);
            }
            // Tell the callback to close the tab if ok.
            // Closing the tab releases the editor and all its controllers
            callback.closeTab(ok);
        }
    }
}
