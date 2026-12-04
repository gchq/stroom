/*
 * Copyright 2016 Crown Copyright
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

package stroom.dictionary.client.presenter;

import stroom.ai.shared.AiTabSearch;
import stroom.ai.shared.AiTabSnapshotPart;
import stroom.alert.client.event.AlertEvent;
import stroom.core.client.LocationManager;
import stroom.dictionary.client.event.DictionaryWordsChangeEvent;
import stroom.dictionary.shared.DictionaryDoc;
import stroom.dictionary.shared.DictionaryResource;
import stroom.dispatch.client.ExportFileCompleteUtil;
import stroom.dispatch.client.RestFactory;
import stroom.docref.DocRef;
import stroom.editor.client.presenter.EditorPresenter;
import stroom.entity.client.presenter.AbstractTabProvider;
import stroom.entity.client.presenter.DocTabPresenter;
import stroom.entity.client.presenter.DocTabProvider;
import stroom.entity.client.presenter.LinkTabPanelView;
import stroom.entity.client.presenter.MarkdownEditPresenter;
import stroom.entity.client.presenter.MarkdownTabProvider;
import stroom.pipeline.stepping.client.presenter.ApplyCodeChangeResult;
import stroom.pipeline.stepping.client.presenter.CodeChangeApplier;
import stroom.security.client.presenter.DocumentUserPermissionsTabProvider;
import stroom.svg.client.SvgPresets;
import stroom.util.shared.diff.LineReplacement;
import stroom.widget.button.client.ButtonView;
import stroom.widget.button.client.SvgButton;
import stroom.widget.tab.client.presenter.TabData;
import stroom.widget.tab.client.presenter.TabDataImpl;

import com.google.gwt.core.client.GWT;
import com.google.inject.Inject;
import com.google.web.bindery.event.shared.EventBus;
import edu.ycp.cs.dh.acegwt.client.ace.AceEditorMode;

import java.util.List;
import java.util.Objects;
import javax.inject.Provider;

public class DictionaryPresenter extends DocTabPresenter<LinkTabPanelView, DictionaryDoc> {

    private static final DictionaryResource DICTIONARY_RESOURCE = GWT.create(DictionaryResource.class);
    /// Said when the Words editor no longer holds the words a change was proposed against.
    static final String WORDS_CHANGED = "The dictionary's words have changed since this was proposed. Ask again for "
                                        + "new words for the current dictionary.";
    /// Said when the Dictionary can't be edited here.
    static final String NOT_EDITABLE = "This Dictionary is read only, so the words can't be applied.";

    private static final TabData WORDS = TabDataImpl.builder()
            .withLabel("Words")
            .withTooltip("List of 'words' held in this Dictionary.")
            .build();
    private static final TabData IMPORTS = TabDataImpl.builder()
            .withLabel("Imports")
            .withTooltip("Other dictionaries from which words will be imported.")
            .build();
    private static final TabData EFFECTIVE_WORDS = TabDataImpl.builder()
            .withLabel("Effective Words")
            .withTooltip("The combined list of 'words' held in this Dictionary and its imports.")
            .build();
    private static final TabData DOCUMENTATION = TabDataImpl.builder()
            .withLabel("Documentation")
            .withTooltip(TabData.createDocumentationTooltip(DictionaryDoc.TYPE))
            .build();
    private static final TabData PERMISSIONS = new TabDataImpl("Permissions");

    private final ButtonView downloadButton;
    private final RestFactory restFactory;
    private final LocationManager locationManager;

    private DocRef docRef;
    // What applies the words proposed in the AI chat to the Words tab's editor, once the editor is made.
    private CodeChangeApplier wordsChangeApplier;

    @Inject
    public DictionaryPresenter(final EventBus eventBus,
                               final LinkTabPanelView view,
                               final Provider<DictionarySettingsPresenter> dictionarySettingsPresenterProvider,
                               final Provider<EditorPresenter> editorPresenterProvider,
                               final Provider<MarkdownEditPresenter> markdownEditPresenterProvider,
                               final DocumentUserPermissionsTabProvider<DictionaryDoc>
                                       documentUserPermissionsTabProvider,
                               final Provider<WordListPresenter> wordListPresenterProvider,
                               final RestFactory restFactory,
                               final LocationManager locationManager) {
        super(eventBus, view);
        this.restFactory = restFactory;
        this.locationManager = locationManager;

        downloadButton = SvgButton.create(SvgPresets.DOWNLOAD.title("Download Dictionary words"));

        toolbar.addButton(downloadButton);

        addTab(WORDS, new AbstractTabProvider<DictionaryDoc, EditorPresenter>(eventBus) {
            @Override
            protected EditorPresenter createPresenter() {
                final EditorPresenter editorPresenter = editorPresenterProvider.get();
                editorPresenter.setMode(AceEditorMode.TEXT);
                // Text only, no styling or formatting
                editorPresenter.getStylesOption().setUnavailable();
                editorPresenter.getFormatAction().setUnavailable();

                registerHandler(editorPresenter.addValueChangeHandler(event -> onChange()));
                registerHandler(editorPresenter.addFormatHandler(event -> onChange()));
                wordsChangeApplier = new CodeChangeApplier(createWordsEditorAdapter(editorPresenter));
                return editorPresenter;
            }

            @Override
            public void onRead(final EditorPresenter presenter,
                               final DocRef docRef,
                               final DictionaryDoc document,
                               final boolean readOnly) {
                presenter.setText(document.getData());
                presenter.setReadOnly(readOnly);
            }

            @Override
            public DictionaryDoc onWrite(final EditorPresenter presenter, final DictionaryDoc document) {
                return document.copy().data(presenter.getText()).build();
            }
        });
        addTab(IMPORTS, new DocTabProvider<>(dictionarySettingsPresenterProvider::get));
        addTab(EFFECTIVE_WORDS, createEffectiveWordsTabProvider(eventBus, wordListPresenterProvider));
        addTab(DOCUMENTATION, new MarkdownTabProvider<DictionaryDoc>(eventBus, markdownEditPresenterProvider) {
            @Override
            public void onRead(final MarkdownEditPresenter presenter,
                               final DocRef docRef,
                               final DictionaryDoc document,
                               final boolean readOnly) {
                presenter.setText(document.getDescription());
                presenter.setReadOnly(readOnly);
            }

            @Override
            public DictionaryDoc onWrite(final MarkdownEditPresenter presenter,
                                         final DictionaryDoc document) {
                return document.copy().description(presenter.getText()).build();
            }
        });
        addTab(PERMISSIONS, documentUserPermissionsTabProvider);
        selectTab(WORDS);
    }

    private static AbstractTabProvider<DictionaryDoc, WordListPresenter> createEffectiveWordsTabProvider(
            final EventBus eventBus,
            final Provider<WordListPresenter> wordListPresenterProvider) {

        return new AbstractTabProvider<DictionaryDoc, WordListPresenter>(eventBus) {

            @Override
            protected WordListPresenter createPresenter() {
                return wordListPresenterProvider.get();
            }

            @Override
            public void onRead(final WordListPresenter wordListPresenter,
                               final DocRef docRef,
                               final DictionaryDoc document,
                               final boolean readOnly) {
                wordListPresenter.setDocRef(docRef);
            }
        };
    }

    @Override
    protected void onBind() {
        super.onBind();
        registerHandler(downloadButton.addClickHandler(clickEvent -> {
            restFactory
                    .create(DICTIONARY_RESOURCE)
                    .method(res -> res.download(docRef))
                    .onSuccess(result -> ExportFileCompleteUtil.onSuccess(locationManager, this, result))
                    .taskMonitorFactory(this)
                    .exec();
        }));
        registerHandler(getEventBus().addHandler(DictionaryWordsChangeEvent.getType(), this::onWordsChange));
    }

    // New words proposed in the AI chat, for this Dictionary: put in the Words editor in place of its own words
    // (unsaved) once the server has checked and recorded it, or undone. Its imports are left as they are.
    private void onWordsChange(final DictionaryWordsChangeEvent event) {
        if (docRef == null || event.getDictionary() == null
            || !Objects.equals(docRef.getUuid(), event.getDictionary().getUuid())) {
            return;
        }
        switch (event.getOperation()) {
            case APPLY -> applyWords(event);
            case CAN_UNDO -> {
                event.setCanUndo(wordsChangeApplier != null && wordsChangeApplier.canUndo());
                event.setHandled(null);
            }
            case UNDO -> {
                selectTab(WORDS);
                event.setUndone(wordsChangeApplier != null && wordsChangeApplier.undo());
                event.setHandled(null);
            }
        }
    }

    private void applyWords(final DictionaryWordsChangeEvent event) {
        if (isReadOnly()) {
            event.setHandled(NOT_EDITABLE);
            return;
        }
        // The Words tab is shown, so its editor has started and can be changed.
        selectTab(WORDS);
        if (wordsChangeApplier == null) {
            event.setHandled("The dictionary's Words editor isn't ready. Select its Words tab and try again.");
            return;
        }
        if (wordsChangeApplier.rebase(event.getBaseWords(), event.getProposedWords()) == null) {
            event.setHandled(WORDS_CHANGED);
            return;
        }
        event.setHandled(null);
        final Runnable apply = () -> {
            final ApplyCodeChangeResult result = wordsChangeApplier.apply(event.getBaseWords(),
                    event.getProposedWords());
            if (result == ApplyCodeChangeResult.APPLIED) {
                if (event.getOnApplied() != null) {
                    event.getOnApplied().run();
                }
            } else {
                AlertEvent.fireWarn(this, result == ApplyCodeChangeResult.CODE_CHANGED
                        ? WORDS_CHANGED
                        : "The dictionary's Words editor isn't ready. Select its Words tab and try again.", null);
            }
        };
        if (event.getApprover() == null) {
            apply.run();
        } else {
            event.getApprover().approve(false, List.of(), refusal -> {
                if (refusal != null) {
                    AlertEvent.fireWarn(this, refusal, null);
                } else {
                    apply.run();
                }
            });
        }
    }

    // Lets the code change applier work on the Words editor, without marking the lines it changes.
    private static CodeChangeApplier.CodeEditor createWordsEditorAdapter(final EditorPresenter editor) {
        return new CodeChangeApplier.CodeEditor() {
            @Override
            public String getCode() {
                return editor.getText();
            }

            @Override
            public boolean applyLineReplacements(final List<LineReplacement> replacements) {
                return editor.applyLineReplacements(replacements);
            }

            @Override
            public void setChangedLineMarkers(final List<int[]> ranges) {
                // Not marked: a dictionary's words are plain lines.
            }
        };
    }

    @Override
    public void onRead(final DocRef docRef, final DictionaryDoc doc, final boolean readOnly) {
        super.onRead(docRef, doc, readOnly);
        this.docRef = docRef;
        downloadButton.setEnabled(true);
    }

    @Override
    public String getType() {
        return DictionaryDoc.TYPE;
    }

    @Override
    protected TabData getPermissionsTab() {
        return PERMISSIONS;
    }

    @Override
    protected TabData getDocumentationTab() {
        return DOCUMENTATION;
    }

    /// Shares a dictionary's own words and its imports, as edited. The words of the dictionaries it imports are
    /// read as saved by the agent's tools.
    @Override
    protected String addAiSnapshotParts(final DictionaryDoc edited,
                                        final List<AiTabSnapshotPart> parts,
                                        final List<AiTabSearch> searches) {
        parts.add(new AiTabSnapshotPart(AiTabSnapshotPart.DATA, "text/plain", edited.getData()));
        final StringBuilder imports = new StringBuilder();
        if (edited.getImports() != null) {
            for (final DocRef importRef : edited.getImports()) {
                if (importRef != null) {
                    imports.append(importRef.getType()).append(" '").append(importRef.getName()).append("' (")
                            .append(importRef.getUuid()).append(")\n");
                }
            }
        }
        parts.add(new AiTabSnapshotPart(AiTabSnapshotPart.IMPORTS, "text/plain", imports.toString()));
        return null;
    }
}
