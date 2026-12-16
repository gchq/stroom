/*
 * Copyright 2016-2025 Crown Copyright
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

package stroom.index.client.presenter;

import stroom.explorer.client.presenter.DocSelectionBoxPresenter;
import stroom.index.client.presenter.DenseVectorFieldPresenter.DenseVectorFieldView;
import stroom.item.client.SelectionBox;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.DenseVectorFieldConfig.RerankModelType;
import stroom.query.api.datasource.DenseVectorFieldConfig.VectorSimilarityFunctionType;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.NullSafe;
import stroom.widget.popup.client.event.HidePopupRequestEvent;
import stroom.widget.popup.client.event.ShowPopupEvent;
import stroom.widget.popup.client.presenter.PopupSize;
import stroom.widget.popup.client.presenter.PopupType;

import com.google.inject.Inject;
import com.google.web.bindery.event.shared.EventBus;
import com.gwtplatform.mvp.client.MyPresenterWidget;
import com.gwtplatform.mvp.client.View;

import javax.validation.ValidationException;

public class DenseVectorFieldPresenter extends MyPresenterWidget<DenseVectorFieldView> {

    private final DocSelectionBoxPresenter embeddingModelPresenter;
    private final DocSelectionBoxPresenter rerankModelPresenter;

    @Inject
    public DenseVectorFieldPresenter(final EventBus eventBus,
                                     final DenseVectorFieldView view,
                                     final DocSelectionBoxPresenter embeddingModelPresenter,
                                     final DocSelectionBoxPresenter rerankModelPresenter) {
        super(eventBus, view);
        this.embeddingModelPresenter = embeddingModelPresenter;
        this.rerankModelPresenter = rerankModelPresenter;

        embeddingModelPresenter.setIncludedTypes(OpenAIModelDoc.TYPE);
        embeddingModelPresenter.setRequiredPermissions(DocumentPermission.VIEW);
        view.setEmbeddingModelView(embeddingModelPresenter.getView());

        rerankModelPresenter.setIncludedTypes(OpenAIModelDoc.TYPE);
        rerankModelPresenter.setRequiredPermissions(DocumentPermission.VIEW);
        view.setRerankModelView(rerankModelPresenter.getView());
    }

    public void read(final DenseVectorFieldConfig config) {
        embeddingModelPresenter.setSelectedEntityReference(config.getEmbeddingModelRef(), true);
        rerankModelPresenter.setSelectedEntityReference(config.getRerankModelRef(), true);
        getView().getVectorSimilarityFunctionType().setValue(config.getVectorSimilarityFunction());
        getView().setSegmentSize(config.getSegmentSize());
        getView().setOverlapSize(config.getOverlapSize());
        getView().setNearestNeighbourCount(config.getNearestNeighbourCount());
        getView().getRerankModelType().setValue(config.getRerankModelType());
        getView().setRerankBatchSize(config.getRerankBatchSize());
        getView().setRerankScoreMinimum(config.getRerankScoreMinimum());
        getView().setSimilarityThreshold(NullSafe.getOrElse(
                config.getSimilarityThreshold(),
                String::valueOf,
                ""));
    }

    /// Writes the settings shown.
    ///
    /// @param validate `true` to refuse settings that are not valid, as when the field is a vector field.
    ///                 `false` to leave an invalid similarity threshold out instead, as the settings are
    ///                 hidden and not used.
    /// @return The settings.
    /// @throws ValidationException if `validate` is `true` and the similarity threshold is not a number
    ///                             from 0 to 1 or blank, or is set for maximum inner product.
    public DenseVectorFieldConfig write(final boolean validate) {
        Float similarityThreshold = null;
        try {
            similarityThreshold = DenseVectorFieldConfig.parseSimilarityThreshold(getView().getSimilarityThreshold());
        } catch (final IllegalArgumentException e) {
            if (validate) {
                throw new ValidationException(e.getMessage());
            }
        }
        final String problem = DenseVectorFieldConfig.checkSimilarityThreshold(
                similarityThreshold,
                getView().getVectorSimilarityFunctionType().getValue());
        if (problem != null) {
            if (validate) {
                throw new ValidationException(problem);
            }
            similarityThreshold = null;
        }
        return DenseVectorFieldConfig.builder()
                .embeddingModelRef(embeddingModelPresenter.getSelectedEntityReference())
                .vectorSimilarityFunction(getView().getVectorSimilarityFunctionType().getValue())
                .segmentSize(getView().getSegmentSize())
                .overlapSize(getView().getOverlapSize())
                .nearestNeighbourCount(getView().getNearestNeighbourCount())
                .rerankModelRef(rerankModelPresenter.getSelectedEntityReference())
                .rerankModelType(getView().getRerankModelType().getValue())
                .rerankBatchSize(getView().getRerankBatchSize())
                .rerankScoreMinimum(getView().getRerankScoreMinimum())
                .similarityThreshold(similarityThreshold)
                .build();
    }

    public void show(final String caption, final HidePopupRequestEvent.Handler handler) {
        final PopupSize popupSize = null;
        //PopupSize.resizable(300, 400);
        ShowPopupEvent.builder(this)
                .popupType(PopupType.OK_CANCEL_DIALOG)
                .popupSize(popupSize)
                .caption(caption)
                .onShow(e -> embeddingModelPresenter.focus())
                .onHideRequest(handler)
                .fire();
    }

    public interface DenseVectorFieldView extends View {

        void setEmbeddingModelView(View view);

        SelectionBox<VectorSimilarityFunctionType> getVectorSimilarityFunctionType();

        int getSegmentSize();

        void setSegmentSize(int segmentSize);

        int getOverlapSize();

        void setOverlapSize(int overlapSize);

        int getNearestNeighbourCount();

        void setNearestNeighbourCount(int nearestNeighbourCount);

        /// @return The similarity threshold as typed, which may be blank or not a number.
        String getSimilarityThreshold();

        /// @param similarityThreshold The similarity threshold to show, or an empty string for none.
        void setSimilarityThreshold(String similarityThreshold);

        void setRerankModelView(View view);

        SelectionBox<RerankModelType> getRerankModelType();

        int getRerankBatchSize();

        void setRerankBatchSize(int rerankBatchSize);

        float getRerankScoreMinimum();

        void setRerankScoreMinimum(float rerankScoreMinimum);
    }
}
