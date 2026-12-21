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

package stroom.pipeline.stepping.client.component;

import stroom.alert.client.event.AlertEvent;
import stroom.alert.client.event.ConfirmEvent;
import stroom.data.client.ExpressionValidator;
import stroom.data.client.component.FilterExpressionController;
import stroom.data.client.component.MetaList;
import stroom.data.client.component.SourceViewerController;
import stroom.data.client.component.SteppingMetaListController;
import stroom.dispatch.client.RestFactory;
import stroom.docref.DocRef;
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaExpressionUtil;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.MetaRow;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.PipelineModelException;
import stroom.pipeline.shared.SharedElementData;
import stroom.pipeline.shared.SourceLocation;
import stroom.pipeline.shared.data.PipelineData;
import stroom.pipeline.shared.data.PipelineElement;
import stroom.pipeline.shared.data.PipelineElementType;
import stroom.pipeline.shared.data.PipelineProperty;
import stroom.pipeline.shared.stepping.PipelineStepRequest;
import stroom.pipeline.shared.stepping.SharedStepData;
import stroom.pipeline.shared.stepping.StepLocation;
import stroom.pipeline.shared.stepping.StepType;
import stroom.pipeline.shared.stepping.SteppingFilterSettings;
import stroom.pipeline.shared.stepping.SteppingResource;
import stroom.pipeline.shared.stepping.SteppingResult;
import stroom.pipeline.structure.client.DefaultPipelineTreeBuilder;
import stroom.pipeline.structure.client.PipelineElementTypesFactory;
import stroom.pipeline.structure.client.PipelineModel;
import stroom.query.api.ExpressionOperator;
import stroom.svg.shared.SvgImage;
import stroom.util.shared.DataRange;
import stroom.util.shared.ElementId;
import stroom.util.shared.Indicators;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResultPage;
import stroom.util.shared.Severity;
import stroom.util.shared.StoredError;
import stroom.widget.button.client.IsButton;
import stroom.widget.component.client.Controller;
import stroom.widget.component.client.ControllerLayer;
import stroom.widget.component.client.Layer;
import stroom.widget.menu.client.IconMenuItem;
import stroom.widget.menu.client.Item;
import stroom.widget.menu.client.ShowMenuEvent;
import stroom.widget.popup.client.PopupPosition;
import stroom.widget.popup.client.PopupSize;
import stroom.widget.task.client.SimpleTask;
import stroom.widget.task.client.Task;
import stroom.widget.task.client.TaskMonitor;
import stroom.widget.util.client.SelectionType;

import com.google.gwt.core.client.GWT;
import com.google.gwt.core.client.Scheduler;
import com.google.inject.Inject;
import com.google.inject.Provider;
import com.google.web.bindery.event.shared.EventBus;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/// The stepping screen ([SteppingScreen]): steps a pipeline through a stream chosen from a list, a
/// record at a time or to the next record a filter matches, and shows each element's input,
/// output, code and log for the step; edits to the elements' code are saved with the pipeline.
public class SteppingScreenController extends Controller {

    private static final SteppingResource STEPPING_RESOURCE = GWT.create(SteppingResource.class);
    private static final String LOG_PANE_TITLE = "Log Pane";
    // Shown in an element's input and output panes when its IO was never produced for the record, so the
    // gap is not mistaken for an element that ran and produced nothing (which shows blank panes).
    private static final String NOT_PRODUCED_MESSAGE = "Not produced for this record: this element's data has "
                                                       + "not been materialised. Step again or refresh to retry.";

    private final PipelineStepRequest.Builder requestBuilder = PipelineStepRequest.builder();
    private final SteppingScreen view;
    private final PipelinePathBar pipelinePathBar;
    private final SourceViewerController sourceController;
    // The source as a layer, kept, as the container tells its layers apart by identity
    private final ControllerLayer sourceLayer;
    private final Provider<SteppingElementController> elementProvider;
    private final StepLocationLinkController stepLocationLink;
    private final StepControlController stepControl;
    private final SteppingFilterEditorController steppingFilterEditor;
    private final PipelineElementTypesFactory pipelineElementTypesFactory;
    private final RestFactory restFactory;
    private final SteppingMetaListController steppingMetaList;
    private final Provider<FilterExpressionController> filterDialogProvider;
    private final ExpressionValidator expressionValidator;
    // elementId => SteppingElementController
    private final Map<ElementId, SteppingElementController> elementMap = new HashMap<>();
    // elementId => the layer showing its controller
    private final Map<ElementId, ControllerLayer> elementLayerMap = new HashMap<>();
    private PipelineModel pipelineModel;
    private boolean foundRecord;
    private boolean busyTranslating;
    // Incremented by every step and by terminate, so responses to an earlier step, still in flight, can be told
    // apart from the current step's and ignored.
    private int stepSequence;
    // Whether the in-flight step is answering an applied step filter. A filtered step is a scan - the
    // server materialises and tests records until one matches - so the progress message says "Searching"
    // rather than "Stepping" to set the expectation of a wait proportional to where the next match is.
    private boolean searching;
    private SteppingResult lastFoundResult;
    private SteppingResult currentResult;
    private boolean runStepping = true;

    final IsButton streamListFilter;

    private Meta meta;
    private String childStreamType;
    private PipelineDoc pipelineDoc;
    private String classification;
    private String logPaneTitle = LOG_PANE_TITLE;
    private SteppingElementController currentElement = null;

    private Runnable onChange = () -> {
    };

    /// Made by GIN, with its content and its parts.
    ///
    /// @param eventBus                    The application's event bus.
    /// @param view                        Its component.
    /// @param pathBarControllerProvider   Makes the path bar controller.
    /// @param restFactory                 Makes REST requests.
    /// @param sourceController            The source controller.
    /// @param elementProvider             Makes the element.
    /// @param stepLocationLink            The step location link.
    /// @param stepControl                 The step control.
    /// @param steppingFilterEditor        The stepping filter editor.
    /// @param pipelineElementTypesFactory The pipeline element types factory.
    /// @param metaListControllerProvider  Makes the meta list controller.
    /// @param filterDialogProvider        Makes the filter dialog.
    /// @param expressionValidator         The expression validator.
    @Inject
    public SteppingScreenController(final EventBus eventBus,
                                    final SteppingScreen view,
                                    final Provider<PipelinePathBarController> pathBarControllerProvider,
                                    final RestFactory restFactory,
                                    final SourceViewerController sourceController,
                                    final Provider<SteppingElementController> elementProvider,
                                    final StepLocationLinkController stepLocationLink,
                                    final StepControlController stepControl,
                                    final SteppingFilterEditorController steppingFilterEditor,
                                    final PipelineElementTypesFactory pipelineElementTypesFactory,
                                    final Provider<SteppingMetaListController> metaListControllerProvider,
                                    final Provider<FilterExpressionController> filterDialogProvider,
                                    final ExpressionValidator expressionValidator) {
        super(eventBus);
        this.view = view;
        initWidget(view);
        own(sourceController);
        own(steppingFilterEditor);
        this.restFactory = restFactory;

        this.pipelinePathBar = view.getPipelinePathBar();
        make(pathBarControllerProvider).attach(pipelinePathBar);
        this.sourceController = sourceController;
        this.sourceLayer = new ControllerLayer(sourceController);
        this.elementProvider = elementProvider;
        this.stepLocationLink = own(stepLocationLink).attach(view.getStepLocationLink());
        this.stepControl = own(stepControl).attach(view.getStepControl());
        this.steppingFilterEditor = steppingFilterEditor;
        this.pipelineElementTypesFactory = pipelineElementTypesFactory;
        // Shown in the source viewer while stepping, so made here rather than declared
        this.steppingMetaList = make(metaListControllerProvider).attach(new MetaList());
        this.filterDialogProvider = filterDialogProvider;
        this.expressionValidator = expressionValidator;

        view.setOnTerminate(this::terminate);

        sourceController.asWidget().addStyleName("overflow-hidden");
        sourceController.setSteppingSource(true);

        pipelinePathBar.setPipelineTreeBuilder(new DefaultPipelineTreeBuilder());
        pipelinePathBar.setAllowNullSelection(false);

        // Nothing can be stepped until a stream has been chosen (see beginStepping).
        stepControl.initButtons();
        stepLocationLink.setEnabled(false);

        view.setOnToggleLogPane(this::onToggleLogPane);

        sourceController.setOnClassification(this::setClassification);

        steppingMetaList.getToolbar().setName("Stream actions");
        streamListFilter = steppingMetaList.getToolbar().button(SvgImage.FILTER, "Filter Streams",
                this::onStreamListFilter);

        sourceController.setMetaList(steppingMetaList);

        own(
                pipelinePathBar.getSelectionModel().addSelectionChangeHandler(event -> {
                    final PipelineElement selectedElement = getSelectedPipeElement();
                    onSelect(selectedElement);
                }));
        stepLocationLink.setOnStepLocation(stepLocation -> {
            step(StepType.REFRESH, stepLocation);
            final Meta meta = Meta.builder().id(stepLocation.getMetaId()).build();
            steppingMetaList.getSelectionModel().setSelected(new MetaRow(meta, null, null));
        });
        // The step controls step from the current location
        stepControl.setOnStep(stepType -> step(stepType, null));
        stepControl.setOnFilter(this::showChangeFiltersDialog);

        own(steppingMetaList.getSelectionModel().addSelectionHandler(event -> {
            if (runStepping) {
                final MetaRow selectedRow = steppingMetaList.getSelected();
                if (selectedRow != null) {

                    final Meta selectedMeta = selectedRow.getMeta();
                    beginStepping(StepType.REFRESH, new StepLocation(selectedMeta.getId(), 0L, 0L),
                            selectedMeta, null);
                }
            } else {
                runStepping = true;
            }
        }));

        steppingMetaList.setOnResult(resultPage -> {
            if (resultPage.size() == 1) {
                final MetaRow metaRow = resultPage.getFirst();
                steppingMetaList.getSelectionModel().setSelected(metaRow, new SelectionType(), false);
                stepLocationLink.setStepLocation(new StepLocation(metaRow.getMeta().getId(), 0L, 0L));
                // Begin stepping if not already stepping on this stream. This handles the case where the user
                // changes the filter expression and a single result is auto-selected
                if (!busyTranslating && (meta == null || meta.getId() != metaRow.getMeta().getId())) {
                    beginStepping(StepType.REFRESH,
                            new StepLocation(metaRow.getMeta().getId(), 0L, 0L),
                            metaRow.getMeta(),
                            null);
                }
            }
            // Update button state in case the meta list loaded after the last step result arrived
            updateStepControlButtons();
        });

        own(pipelinePathBar.addContextMenuHandler(event -> {
            final PipelineElement selectedPipeElement = getSelectedPipeElement();
            if (!PipelineModel.SOURCE_ELEMENT.getId().equals(selectedPipeElement.getId())) {
                final List<Item> menuItems = buildContextMenu();
                if (NullSafe.hasItems(menuItems)) {
                    showMenu("Step filters for element '" + selectedPipeElement.getDisplayName() + "'",
                            menuItems,
                            event.getPopupPosition());
                }
            }
        }));
    }

    private void setClassification(final String classification) {
        this.classification = classification;
        for (final SteppingElementController steppingElement : elementMap.values()) {
            steppingElement.setClassification(classification);
        }
    }

    private void onToggleLogPane(final boolean visible) {
        final SteppingElementController steppingElement = getCurrentElement();
        if (steppingElement != null) {
            steppingElement.setDesiredLogPanVisibility(visible);
            steppingElement.setLogPaneVisibility(visible);
        }
    }

    private void onStreamListFilter() {
        filterDialogProvider.get().show(this,
                "Filter Streams",
                PopupSize.resizable(1_000, 600),
                getCriteria().getExpression(),
                MetaFields.STREAM_STORE_DOC_REF,
                MetaFields.getAllFields(),
                (expression, e) -> {
                    expressionValidator.validateExpression(
                            SteppingScreenController.this,
                            MetaFields.getAllFields(),
                            expression, expression2 -> {
                                if (!expression2.equals(getCriteria().getExpression())) {
                                    if (MetaExpressionUtil.hasAdvancedCriteria(expression2)) {
                                        ConfirmEvent.fire(SteppingScreenController.this,
                                                "You are setting advanced filters!  It is recommended you constrain " +
                                                "your filter (e.g. by 'Created') to avoid an expensive query.  "
                                                + "Are you sure you want to apply this advanced filter?",
                                                confirm -> {
                                                    if (confirm) {
                                                        setExpression(expression2);
                                                        e.hide();
                                                    } else {
                                                        // Don't hide
                                                        e.reset();
                                                    }
                                                });
                                    } else {
                                        setExpression(expression2);
                                        e.hide();
                                    }
                                } else {
                                    // Nothing changed!
                                    e.hide();
                                }
                            },
                            // If it isn't valid, let the user change it or cancel
                            e::reset,
                            taskMonitor());
                });
    }

    public void setExpression(final ExpressionOperator expression) {
        // Copy new filter settings back.
        getCriteria().setExpression(expression);
        // Reset the page offset.
        getCriteria().obtainPageRequest().setOffset(0);

        // Clear the current selection and get a new list of streams.
        steppingMetaList.getSelectionModel().clear();
        refreshMetaList();
    }

    public void setMetaListExpression(final ExpressionOperator expressionOperator, final Runnable afterSet) {
        steppingMetaList.setExpression(expressionOperator, () -> {
            refreshMetaList();
            NullSafe.run(afterSet);
        });
    }

    private FindMetaCriteria getCriteria() {
        return steppingMetaList.getCriteria();
    }

    private SteppingElementController getCurrentElement() {
        return currentElement;
    }

    private void showChangeFiltersDialog() {
        pipelineElementTypesFactory.get(taskMonitor(), elementTypes -> {
            final List<PipelineElement> elements = new ArrayList<>();
            getDescendantFilters(PipelineModel.SOURCE_ELEMENT, pipelineModel.getChildMap(), elements);

            // Make a note of the selected element as it is lost on refresh
            final PipelineElement selectedObject = pipelinePathBar.getSelectionModel()
                    .getSelectedObject();
            steppingFilterEditor.show(
                    elements,
                    getSelectedPipeElement(),
                    pipelineModel.getStepFilterMap(),
                    stepFilterMap -> {
                        pipelineModel.setStepFilterMap(stepFilterMap);
                        // Need to refresh the view in case any elements need to reflect active filters
                        pipelinePathBar.redraw();
                        pipelinePathBar.getSelectionModel().setSelected(selectedObject, true);
                    });
        });
    }

    private boolean hasActiveFilters(final PipelineElement element) {
        return NullSafe.getOrElse(pipelineModel, pm -> pm.hasActiveFilters(element), false);
    }

    private List<Item> buildContextMenu() {
        final List<Item> menuItems = new ArrayList<>();

        final boolean isClearFiltersOnSelectedEnabled = hasActiveFilters(getSelectedPipeElement());

        final List<PipelineElement> elements = new ArrayList<>();
        getDescendantFilters(PipelineModel.SOURCE_ELEMENT, pipelineModel.getChildMap(), elements);
        final boolean isClearAllFiltersEnabled = elements.stream()
                .anyMatch(this::hasActiveFilters);

        menuItems.add(new IconMenuItem.Builder()
                .priority(0)
                .icon(SvgImage.EDIT)
                .text("Manage step filters")
                .enabled(true)
                .command(this::showChangeFiltersDialog)
                .build());
        menuItems.add(new IconMenuItem.Builder()
                .priority(0)
                .icon(SvgImage.DELETE)
                .text("Clear step filters on this element")
                .enabled(isClearFiltersOnSelectedEnabled)
                .command(this::clearFiltersOnSelected)
                .build());
        menuItems.add(new IconMenuItem.Builder()
                .priority(0)
                .icon(SvgImage.DELETE)
                .text("Clear step filters on all elements")
                .enabled(isClearAllFiltersEnabled)
                .command(this::clearAllFilters)
                .build());

        return menuItems;
    }

    private void clearAllFilters() {
        pipelineModel.setStepFilterMap(null);
        pipelinePathBar.redraw();
    }

    private void clearFiltersOnSelected() {
        final PipelineElement selectedPipeElement = getSelectedPipeElement();
        final Map<String, SteppingFilterSettings> stepFilterMap = pipelineModel.getStepFilterMap();
        if (selectedPipeElement != null && stepFilterMap != null) {
            final SteppingFilterSettings steppingFilterSettings = stepFilterMap.get(selectedPipeElement.getId());
            if (steppingFilterSettings != null) {
                final Map<String, SteppingFilterSettings> newMap = new HashMap<>(stepFilterMap);
                newMap.remove(selectedPipeElement.getId());

                // Update the model so the filter icon in the pipe elements is updated
                pipelineModel.setStepFilterMap(newMap);
            }
        }
        pipelinePathBar.redraw();
    }

    private void showMenu(final String name,
                          final List<Item> menuItems,
                          final PopupPosition popupPosition) {
        ShowMenuEvent
                .builder()
                .name(name)
                .items(menuItems)
                .popupPosition(popupPosition)
                .fire(this);
    }

    private PipelineElement getSelectedPipeElement() {
        return pipelinePathBar.getSelectionModel().getSelectedObject();
    }

    private void getDescendantFilters(final PipelineElement parent,
                                      final Map<PipelineElement, List<PipelineElement>> childMap,
                                      final List<PipelineElement> descendants) {
        final List<PipelineElement> children = childMap.get(parent);
        if (NullSafe.hasItems(children)) {
            for (final PipelineElement child : children) {
                if (pipelineModel.hasRole(child, PipelineElementType.VISABILITY_STEPPING)) {
                    descendants.add(child);
                }
                getDescendantFilters(child, childMap, descendants);
            }
        }
    }

    private Layer getContent(final PipelineElement element) {
        if (PipelineModel.SOURCE_ELEMENT.getType().equals(element.getType())) {
            setCurrentElement(null);
            updateToggleConsoleBtn(null);
            return sourceLayer;
        } else {
            final ElementId elementId = element.getElementId();
            SteppingElementController steppingElement = elementMap.get(elementId);
            if (steppingElement == null) {
                // Editing element code (e.g. XSLT) calls the element's change callback ("something
                // changed"), which we relay up as our own so the enclosing pipeline controller re-evaluates Save
                // via onChange(). The authoritative dirty verdict is recomputed there by comparison, so a
                // reverted edit correctly returns to clean. It must NOT rebuild the pipeline model/tree -
                // the code content is not part of the pipeline structure, and doing so on every keypress
                // caused the tree to flash and the UI to lag on large documents.
                final Runnable changeEditorHandler = () -> onChange.run();

                final List<PipelineProperty> properties = pipelineModel.getProperties(element);

                final SteppingElementController newElement = make(elementProvider);
                newElement.setPipelineModel(pipelineModel);
                newElement.setElement(element);
                newElement.setProperties(properties);
                newElement.setFeedName(meta == null
                        ? ""
                        : meta.getFeedName());
                newElement.setPipelineName(pipelineDoc.getName());
                newElement.setClassification(classification);
                elementMap.put(elementId, newElement);
                elementLayerMap.put(elementId, new ControllerLayer(newElement));
                newElement.setOnChange(changeEditorHandler);

                // Allow step refresh to be called from the editor
                newElement.setStepRequestHandler(stepType -> {
                    if (stepControl.isEnabled(stepType)) {
                        stepControl.step(stepType);
                    }
                });

                steppingElement = newElement;
            }
            setCurrentElement(steppingElement);

            // Refresh this editor if it needs it.
            refreshEditor(steppingElement, elementId);

            return elementLayerMap.get(elementId);
        }
    }

    // Shows an element's panes in place of the current one's, releasing the current one if it was
    // dropped while it was shown
    private void setCurrentElement(final SteppingElementController steppingElement) {
        if (currentElement != null
            && currentElement != steppingElement
            && !elementMap.containsValue(currentElement)) {
            release(currentElement);
        }
        currentElement = steppingElement;
    }

    private void refreshEditor(final SteppingElementController steppingElement,
                               final ElementId elementId) {
        steppingElement.load(result -> {
            final SharedStepData stepData = getEffectiveStepData();
            if (stepData != null) {
                final SharedElementData elementData = stepData.getElementData(elementId.getId());
                if (elementData != null) {
                    final Indicators indicators = displayIndicators(elementId, elementData);

                    // Update the error indicators for all panes
                    steppingElement.setIndicators(indicators);

                    // Update IO data, or say it was never produced rather than show blank panes.
                    if (elementData.isProduced()) {
                        refreshEditorIO(steppingElement, elementData);
                    } else {
                        showNotProducedIO(steppingElement);
                    }

                    updateToggleConsoleBtnVisibility(indicators, elementId);
                } else {
                    // The step has data, but no entry at all for this element (a server marks an element it
                    // has no IO for as not produced, so this is e.g. a response from an older server). Don't
                    // leave the previous record's input/output on show as if it were this one's.
                    clearIndicators(steppingElement, elementId);
                    clearEditorIO(steppingElement);
                }
            } else {
                // No step data, e.g. stepped past the last record, so keep showing the last record's IO.
                clearIndicators(steppingElement, elementId);
            }
        });
    }

    /**
     * The indicators to display for an element's panes: the ones its run raised, plus a note when the
     * served record's counts are indicative - the record was produced on its own, so counting elements
     * never saw the records before it (see {@link SharedElementData#isIndicativeCounts()}). The note has no
     * location, so it appears in the element's console rather than as an editor gutter marker.
     */
    private Indicators displayIndicators(final ElementId elementId, final SharedElementData elementData) {
        final Indicators indicators = elementData.getIndicators();
        if (!elementData.isIndicativeCounts()) {
            return indicators;
        }
        final Indicators combined = new Indicators();
        if (indicators != null) {
            combined.addAll(indicators);
        }
        combined.add(new StoredError(Severity.INFO, null, elementId,
                "Counts are indicative: this record was produced on its own, so counting elements "
                + "(e.g. the EventId added by IdEnrichmentFilter) did not see the records before it. "
                + "Stepping from the start of the stream gives exact counts."));
        return combined;
    }

    private void clearIndicators(final SteppingElementController steppingElement,
                                 final ElementId elementId) {
        steppingElement.clearAllIndicators();
        updateToggleConsoleBtnVisibility(null, elementId);
    }

    private void updateToggleConsoleBtn(final ElementId elementId) {
        final SharedStepData stepData = getEffectiveStepData();

        // Only update the code indicators if we have a current result.
        if (stepData != null) {
            final SharedElementData elementData = NullSafe.get(elementId, ElementId::getId, stepData::getElementData);
            if (elementData != null) {
                final Indicators indicators = displayIndicators(elementId, elementData);
                updateToggleConsoleBtnVisibility(indicators, elementId);
            } else {
                updateToggleConsoleBtnVisibility(null, elementId);
            }
        } else {
            updateToggleConsoleBtnVisibility(null, elementId);
        }
    }

    private void updateToggleConsoleBtnVisibility(final Indicators indicators, final ElementId elementId) {
        final Severity maxSeverity = NullSafe.get(indicators, Indicators::getMaxSeverity);
        final boolean isButtonVisible = maxSeverity != null;

        final SteppingElementController steppingElement = NullSafe.get(elementId, elementMap::get);
        final boolean isLogPaneVisible = isButtonVisible
                                         && steppingElement != null
                                         && steppingElement.getDesiredLogPanVisibility();

        setLogPaneVisibility(isLogPaneVisible);

        if (maxSeverity != null) {
            final int count = NullSafe.getOrElse(
                    indicators,
                    indicators2 -> indicators2.getCount(maxSeverity),
                    0);
            final String plural = count > 1
                    ? "s"
                    : "";
            final String type;
            if (Severity.INFO.equals(maxSeverity)) {
                type = "Information Message";
            } else if (Severity.WARNING.equals(maxSeverity)) {
                type = "Warning";
            } else if (Severity.ERROR.equals(maxSeverity)) {
                type = "Error";
            } else if (Severity.FATAL_ERROR.equals(maxSeverity)) {
                type = "Fatal Error";
            } else {
                type = "Message";
            }
            final String msg = LOG_PANE_TITLE + " ("
                               + count + " " + type + plural + ")";
            logPaneTitle = msg;
        }

        // Now set the button state based on the desired state from the controller
        view.setLogPaneToggle(isButtonVisible, isLogPaneVisible, logPaneTitle);
    }

    private void clearEditorIO(final SteppingElementController steppingElement) {
        steppingElement.setInput("", 1, false);
        steppingElement.setOutput("", 1, false);
    }

    private void showNotProducedIO(final SteppingElementController steppingElement) {
        steppingElement.setInput(NOT_PRODUCED_MESSAGE, 1, false);
        steppingElement.setOutput(NOT_PRODUCED_MESSAGE, 1, false);
    }

    private void refreshEditorIO(final SteppingElementController steppingElement, final SharedElementData elementData) {

        final String input = NullSafe.string(elementData.getInput());
        final String output = NullSafe.string(elementData.getOutput());

        steppingElement.setInput(
                input,
                1,
                elementData.isFormatInput());

        steppingElement.setOutput(
                output,
                1,
                elementData.isFormatOutput());
    }

    public void setPipelineDoc(final PipelineDoc pipelineDoc) {
        this.pipelineDoc = pipelineDoc;
    }

    public PipelineDoc getPipelineDoc() {
        return pipelineDoc;
    }

    public void refreshMetaList() {
        steppingMetaList.refresh();
    }

    public void beginStepping() {
        if (this.meta == null) {
            if (steppingMetaList.getSelected() == null) {
                sourceController.clear();

                if (steppingMetaList.getResultPage() == null) {
                    refreshMetaList();
                }

                return;
            }
            this.meta = steppingMetaList.getSelected().getMeta();
        }

        beginStepping(StepType.REFRESH,
                Objects.requireNonNullElse(requestBuilder.build().getStepLocation(),
                        new StepLocation(meta.getId(), 0L, 0L)),
                meta, childStreamType);
    }

    public void beginStepping(final StepType stepType,
                              final StepLocation stepLocation,
                              final Meta meta,
                              final String childStreamType) {
        Objects.requireNonNull(meta);
        Objects.requireNonNull(stepLocation);

        this.meta = meta;
        this.childStreamType = childStreamType;

        // Load the stream.
        final SourceLocation sourceLocation = SourceLocation.builder(this.meta.getId())
                .withChildStreamType(childStreamType)
                .withPartIndex(stepLocation.getPartIndex())
                .withRecordIndex(Math.max(stepLocation.getRecordIndex(), 0))
                .build();
        sourceController.setSourceLocation(sourceLocation);

        // Set the pipeline on the stepping action.
        requestBuilder.pipelineDoc(pipelineDoc);

        // Set the stream id on the stepping action.
        final FindMetaCriteria findMetaCriteria = FindMetaCriteria.createFromMeta(this.meta);
        findMetaCriteria.setSortList(steppingMetaList.getCriteria().getSortList());
        findMetaCriteria.setExpression(steppingMetaList.getCriteria().getExpression());
        requestBuilder.criteria(findMetaCriteria);
        // A step request needs the criteria, so a refresh or new location is only possible from now.
        stepControl.setRefreshEnabled(true);
        stepLocationLink.setEnabled(true);

        requestBuilder.childStreamType(childStreamType);

        // A stepping session is scoped to the stream selection it was created with, so this starts a new
        // one. Dropping the id also lets the server release the old session's captured data rather than
        // holding it until the idle reap.
        terminate();
        requestBuilder.sessionUuid(null);

        if (stepType != null) {
            step(stepType, new StepLocation(
                    meta.getId(),
                    stepLocation.getPartIndex(),
                    stepLocation.getRecordIndex()));
        }
    }

    public void setPipelineModel(final PipelineModel model) {
        try {
            final PipelineElement selectedElement = pipelinePathBar.getSelectionModel().getSelectedObject();

            pipelineModel = model;
            pipelinePathBar.setModel(pipelineModel);

            // Remove elements from the elementMap if they no longer exist or the doc ref has changed
            // stops dirty elements being used in stepping when they are out of date
            final List<ElementId> elementsToRemove = elementMap.entrySet()
                    .stream()
                    .filter(entry -> {
                        final SteppingElementController steppingElement = entry.getValue();
                        if (!pipelineModel.hasElement(steppingElement.getElement())) {
                            return true;
                        }

                        final List<PipelineProperty> newProperties = pipelineModel
                                .getProperties(steppingElement.getElement())
                                .stream()
                                .filter(p -> p.getValue().getEntity() != null)
                                .collect(Collectors.toList());

                        final List<PipelineProperty> currentProperties = steppingElement.getProperties()
                                .stream()
                                .filter(p -> p.getValue().getEntity() != null)
                                .collect(Collectors.toList());

                        return !compareProperties(currentProperties, newProperties);
                    })
                    .map(Entry::getKey)
                    .collect(Collectors.toList());

            elementsToRemove.forEach(elementId -> {
                final SteppingElementController removed = elementMap.remove(elementId);
                elementLayerMap.remove(elementId);
                // The one shown is released once another is shown in its place
                if (removed != currentElement) {
                    release(removed);
                }
            });

            if (selectedElement == null || !pipelineModel.hasElement(selectedElement)) {
                pipelinePathBar.getSelectionModel().setSelected(PipelineModel.SOURCE_ELEMENT, true);
            } else {
                pipelinePathBar.getSelectionModel().setSelected(selectedElement, true);
            }

            final List<PipelineElement> disabledElements = pipelineModel.getPipelineElements(e ->
                    !PipelineModel.SOURCE_ELEMENT.equals(e) &&
                    !pipelineModel.hasRole(e, PipelineElementType.VISABILITY_STEPPING));
            pipelinePathBar.setDisabledElements(disabledElements);

        } catch (final PipelineModelException e) {
            AlertEvent.fireError(SteppingScreenController.this, e.getMessage(), null);
        }
    }

    private boolean compareProperties(final List<PipelineProperty> properties,
                                      final List<PipelineProperty> otherProperties) {
        final ArrayList<PipelineProperty> someProperties = new ArrayList<>(properties);
        for (final PipelineProperty otherProperty : otherProperties) {

            final Optional<PipelineProperty> someProperty = getProperty(someProperties, otherProperty.getName());
            if (someProperty.isPresent()) {

                if (!otherProperty.getValue().equals(someProperty.get().getValue())) {
                    return false;
                }
                someProperties.remove(otherProperty);
            } else {
                return false;
            }
        }
        return someProperties.isEmpty();
    }

    public Optional<PipelineProperty> getProperty(final List<PipelineProperty> properties, final String propertyName) {
        return properties.stream().filter(p -> p.getName().equals(propertyName)).findAny();
    }

    public void save(final List<DocRef> docsToSave, final Runnable onComplete) {
        // Tell editors to save if they are in the list.
        elementMap.values().stream()
                .filter(steppingElement -> docsToSave.contains(steppingElement.getDocRef()))
                .forEach(steppingElement -> steppingElement.save(onComplete));
    }

    public List<DocRef> getDirtyDocs() {
        return elementMap.values().stream()
                .filter(SteppingElementController::isDirty)
                .map(SteppingElementController::getDocRef)
                .collect(Collectors.toList());
    }

    private void step(final StepType stepType,
                      final StepLocation stepLocation) {
        if (!busyTranslating) {
            Objects.requireNonNull(pipelineModel);

            busyTranslating = true;
            setStepMessage("Stepping...");
            announceStep("Stepping");
            view.setStepMessageVisible(true);
            view.setTerminateEnabled(true);

            // Keep the session UUID from previous steps. The server holds the stepping session - the data it
            // has already captured for this stream selection - against that id, so preserving it across
            // FIRST/FORWARD/BACKWARD/LAST/REFRESH is what lets each step be served from what was captured
            // instead of running the pipeline again. It is cleared only when the selection changes (see
            // beginStepping/setExpression); the server issues a new id if it no longer knows this one.

            final PipelineData pipelineData = pipelineModel.diff();
            pipelineDoc = pipelineDoc.copy().pipelineData(pipelineData).build();
            requestBuilder.pipelineDoc(pipelineDoc);

            // If we are stepping to the first or last record then clear all
            // current state from the action.
            if (StepType.FIRST.equals(stepType) || StepType.LAST.equals(stepType)) {
                requestBuilder.stepLocation(null);
                requestBuilder.stepType(null);

                final Map<String, SteppingFilterSettings> stepFilterMap = pipelineModel.getStepFilterMap();
                if (stepFilterMap != null) {
                    stepFilterMap.values().forEach(SteppingFilterSettings::clearUniqueValues);
                }
            }

            // Is the event telling us to jump to a specific location?
            if (stepLocation != null) {
                requestBuilder.stepLocation(stepLocation);
            }

            // Set dirty code on action.
            final Map<String, String> codeMap = new HashMap<>();
            for (final SteppingElementController steppingElement : elementMap.values()) {
                if (steppingElement.isDirty()) {
                    final String elementId = steppingElement.getElement().getId();
                    final String code = steppingElement.getCode();
                    codeMap.put(elementId, code);
                }
            }
            requestBuilder.timeout(40L);
            requestBuilder.code(codeMap);
            requestBuilder.stepType(stepType);
            final Map<String, SteppingFilterSettings> stepFilterMap = pipelineModel.getStepFilterMap();
            requestBuilder.stepFilterMap(stepFilterMap);
            searching = stepFilterMap != null && stepFilterMap.values().stream()
                    .anyMatch(settings -> settings != null && settings.isFilterApplied());

            if (StepType.REFRESH.equals(stepType)) {
                elementMap.values().stream()
                        .filter(Predicate.not(SteppingElementController::isDirty))
                        .forEach(e -> e.setLoaded(false));
            }

            stepSequence++;
            poll(stepSequence);
        }
    }

    private void poll(final int sequence) {
        restFactory
                .create(STEPPING_RESOURCE)
                .method(res -> res.step(requestBuilder.build()))
                .onSuccess(response -> {
                    if (sequence != stepSequence) {
                        // A response to an earlier step, superseded or terminated since. Applying it would show
                        // the wrong result, adopt the wrong session id or stop the current step's polling.
                        return;
                    }
                    // Adopt the session id whether or not this step finished. A step that resolves on its
                    // first poll would otherwise leave us with no id, so the next press would start a new
                    // server session and re-capture the stream from scratch.
                    requestBuilder.sessionUuid(response.getSessionUuid());

                    if (!response.isComplete()) {
                        if (busyTranslating) {
                            final StepLocation progressLocation = response.getProgressLocation();
                            setStepMessage((searching
                                                    ? "Searching... "
                                                    : "Stepping... ")
                                           + getStepLocationText(progressLocation));
                            poll(sequence);
                        } else {
                            stop();
                        }
                    } else {
                        readResult(response);
                        stop();
                    }
                })
                .onFailure(restError -> {
                    if (sequence != stepSequence) {
                        return;
                    }
                    AlertEvent.fireErrorFromException(SteppingScreenController.this, restError.getException(), null);
                    busyTranslating = false;
                })
                .owner(this)
                .taskMonitorFactory(taskMonitor())
                .exec();
    }

    private String getStepLocationText(final StepLocation stepLocation) {
        if (stepLocation == null) {
            return "";
        }

        return "[" +
               stepLocation.getMetaId() + ":" +
               (stepLocation.getPartIndex() + 1) + ":" +
               (stepLocation.getRecordIndex() + 1) +
               "]";
    }

    public void terminate() {
        if (busyTranslating) {
            announceStep("Stepping terminated");
        }
        // Ignore any response to the step being terminated.
        stepSequence++;
        stop();
        final PipelineStepRequest request = requestBuilder.build();
        if (request.getSessionUuid() != null) {
            restFactory
                    .create(STEPPING_RESOURCE)
                    .method(res -> res.terminateStepping(request))
                    .onSuccess(response -> {
                        // Ignore response, we will assume we have stopped.
                    })
                    .owner(this)
                    .taskMonitorFactory(taskMonitor())
                    .exec();
        }
    }

    private void stop() {
        busyTranslating = false;
        setStepMessage("");
        view.setTerminateEnabled(false);
    }

    // Shows the step's progress, in full in its hover tip if its slot cuts it short
    private void setStepMessage(final String message) {
        view.setStepMessage(message);
    }

    // Tells screen reader users about a step, emptying the announcement first so that the same one
    // (e.g. "Stepping" for each step) is announced again
    private void announceStep(final String message) {
        view.announce(message);
    }

    // A step's location in words, e.g. "Stream 1, part 1, record 3", as "[1:1:3]" would be read as
    // punctuation
    private static String describeStepLocation(final StepLocation stepLocation) {
        return "Stream " + stepLocation.getMetaId()
               + ", part " + (stepLocation.getPartIndex() + 1)
               + ", record " + (stepLocation.getRecordIndex() + 1);
    }

    private SharedStepData getEffectiveStepData() {
        final SteppingResult steppingResult;
        if (currentResult == null) {
            steppingResult = null;
        } else {
            if (currentResult.isFoundRecord()) {
                steppingResult = currentResult;
            } else {
                if (lastFoundResult != null
                    && Objects.equals(currentResult.getFoundLocation(), lastFoundResult.getFoundLocation())
                    && NullSafe.isEmptyCollection(currentResult.getGeneralErrors())
                    && !NullSafe.test(currentResult.getStepData(), SharedStepData::hasIndicators)) {
                    // Same location as last time and no errors/indicators in the curr result, so just display
                    // the last one.
                    steppingResult = lastFoundResult;
                } else {
                    steppingResult = currentResult;
                }
            }
        }
        return NullSafe.get(steppingResult, SteppingResult::getStepData);
    }

    private void updateElementSeverities() {
        // If we have not found a record then we have hit the end or run out of filter matches
        // so are still on the last result, thus show the messages based on what it was before.
        final SharedStepData stepData = getEffectiveStepData();

        if (stepData != null && stepData.getElementMap() != null) {
            final Map<String, Severity> elementIdToSeveritiesMap = stepData.getElementMap()
                    .entrySet()
                    .stream()
                    .map(entry -> {
                        final SharedElementData elementData = entry.getValue();
                        final Severity maxSeverity = elementData == null || elementData.getIndicators() == null
                                ? null
                                : elementData.getIndicators().getMaxSeverity();
                        return new AbstractMap.SimpleEntry<>(
                                entry.getKey(),
                                maxSeverity);
                    })
                    .filter(entry -> entry.getValue() != null)
                    .collect(Collectors.toMap(
                            Entry::getKey,
                            Entry::getValue));
            pipelinePathBar.setElementSeverities(elementIdToSeveritiesMap);
        } else {
            // No data so clear them all
            pipelinePathBar.setElementSeverities(null);
        }
    }

    private void readResult(final SteppingResult result) {
        try {
            currentResult = result;
            foundRecord = result.isFoundRecord();
            if (foundRecord) {
                lastFoundResult = result;
            }

            updateElementSeverities();

            // Tell all editors that a refresh is required.
            for (final Entry<ElementId, SteppingElementController> entry : elementMap.entrySet()) {
                entry.getValue().setRefreshRequired(true);
            }

            // Refresh the currently selected editor.
            final PipelineElement selectedElement = getSelectedPipeElement();
            if (selectedElement != null) {
                final ElementId elementId = selectedElement.getElementId();
                final SteppingElementController steppingElement = elementMap.get(elementId);
                if (steppingElement != null) {
                    refreshEditor(steppingElement, elementId);
                } else {
                    updateToggleConsoleBtn(elementId);
                }
            }

            if (foundRecord) {
                // What we display depends on whether it is segmented (cooked) or not (raw)
                // Segmented shows one event segment on the screen with no highlighting
                // Non-segmented shows the record/event highlighted amongst a load of context.
                if (result.isSegmentedData()) {
                    // Strip any highlighting
                    final SourceLocation newSourceLocation = result.getStepData()
                            .getSourceLocation()
                            .copy()
                            .withHighlight((DataRange) null)
                            .build();
                    sourceController.setSourceLocation(newSourceLocation);
                } else {
                    sourceController.setSourceLocationUsingHighlight(result.getStepData().getSourceLocation());
                }
            }

            announceStep(foundRecord && result.getFoundLocation() != null
                    ? describeStepLocation(result.getFoundLocation())
                    : "No record found");

            if (result.getFoundLocation() != null) {
                // We found a record so update the display to indicate the
                // record that was found and update the request with the new
                // position ready for the next step.
                requestBuilder.stepLocation(result.getFoundLocation());
                stepLocationLink.setStepLocation(result.getFoundLocation());

                final Meta meta = Meta.builder().id(result.getFoundLocation().getMetaId()).build();
                // If the returned meta doesnt match the current selected meta then make sure the stepping doesnt run
                // again when we change the selected meta list row
                final MetaRow selectedMetaRow = steppingMetaList.getSelectionModel().getSelected();
                if (selectedMetaRow != null && !selectedMetaRow.getMeta().equals(meta)) {
                    runStepping = false;
                }
                steppingMetaList.getSelectionModel().setSelected(
                        new MetaRow(meta, null, null));
            }

            // Sync step filters.
            pipelineModel.setStepFilterMap(result.getStepFilterMap());

            // Errors raised by an element are shown in that element's log pane and on the pipeline tree.
            // General errors belong to no element (e.g. the stream could not be captured), so they have
            // nowhere else to be seen.
            if (NullSafe.hasItems(result.getGeneralErrors())) {
                AlertEvent.fireError(
                        this,
                        "Some errors occurred during stepping",
                        String.join("\n", result.getGeneralErrors()),
                        null);
            }
        } finally {
            updateStepControlButtons();
            busyTranslating = false;
        }
    }

    private void updateStepControlButtons() {
        if (currentResult == null || pipelineModel == null) {
            return;
        }
        if (pipelineModel.getCombinedData().getElements().size() > 1) {
            final MetaRow selectedRow = steppingMetaList.getSelected();
            final ResultPage<MetaRow> metaResultPage = steppingMetaList.getResultPage();
            final boolean isFirstStream = metaResultPage != null && metaResultPage.isFirst(selectedRow);
            final boolean isLastStream = metaResultPage != null && metaResultPage.isLast(selectedRow);
            stepControl.setEnabledButtons(
                    requestBuilder.build().getStepType(),
                    foundRecord,
                    currentResult.hasActiveFilter(),
                    currentResult.getFoundLocation(),
                    isFirstStream,
                    isLastStream);
        }
    }

    private void onSelect(final PipelineElement element) {
        if (element != null) {
            final TaskMonitor taskMonitor = taskMonitor().createTaskMonitor();
            final Task task = new SimpleTask("Stepping");
            taskMonitor.onStart(task);
            Scheduler.get().scheduleDeferred(() ->
                    pipelineElementTypesFactory.get(taskMonitor(), elementTypes -> {
                        final Layer content = getContent(element);
                        if (content != null) {
                            // Set the content.
                            view.showContent(content);

                            updateElementSeverities();
                        }
                        taskMonitor.onEnd(task);
                    }));
        }
    }

    private void setLogPaneVisibility(final boolean isVisible) {
        final PipelineElement selectedElement = getSelectedPipeElement();
        if (selectedElement != null) {
            final ElementId elementId = selectedElement.getElementId();
            final SteppingElementController steppingElement = elementMap.get(elementId);
            if (steppingElement != null) {
                steppingElement.setLogPaneVisibility(isVisible);
            }
        }
    }


    /// @param onChange What to run when the user changes an element while stepping.
    public void setOnChange(final Runnable onChange) {
        this.onChange = onChange;
    }
}
