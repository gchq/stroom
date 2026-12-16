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

package stroom.search.extraction;

import stroom.pipeline.LocationFactoryProxy;
import stroom.pipeline.errorhandler.ErrorReceiverProxy;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.DenseVectorFieldConfig.VectorSimilarityFunctionType;
import stroom.util.shared.Severity;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.xml.sax.InputSource;
import org.xml.sax.XMLReader;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.SAXParserFactory;

import static org.assertj.core.api.Assertions.assertThat;

class TestAbstractFieldFilter {

    @Test
    void testDenseVectorSettingsAreRead() throws Exception {
        final List<FieldValue> fieldValues = parse("""
                <records>
                  <document>
                    <field>
                      <name>text</name>
                      <type>DenseVector</type>
                      <indexed>true</indexed>
                      <denseVector>
                        <vectorSimilarityFunction>DOT_PRODUCT</vectorSimilarityFunction>
                        <nearestNeighbourCount>7</nearestNeighbourCount>
                        <similarityThreshold>0.75</similarityThreshold>
                      </denseVector>
                      <value>some text</value>
                    </field>
                  </document>
                </records>""");

        assertThat(fieldValues)
                .singleElement()
                .satisfies(fieldValue -> {
                    final DenseVectorFieldConfig config = fieldValue.field().getDenseVectorFieldConfig();
                    assertThat(config.getVectorSimilarityFunction())
                            .isEqualTo(VectorSimilarityFunctionType.DOT_PRODUCT);
                    assertThat(config.getNearestNeighbourCount())
                            .isEqualTo(7);
                    assertThat(config.getSimilarityThreshold())
                            .isEqualTo(0.75F);
                });
    }

    @Test
    void testMissingSimilarityThresholdIsNone() throws Exception {
        final List<FieldValue> fieldValues = parse("""
                <records>
                  <document>
                    <field>
                      <name>text</name>
                      <type>DenseVector</type>
                      <denseVector>
                        <vectorSimilarityFunction>COSINE</vectorSimilarityFunction>
                      </denseVector>
                      <value>some text</value>
                    </field>
                  </document>
                </records>""");

        assertThat(fieldValues)
                .singleElement()
                .satisfies(fieldValue -> assertThat(fieldValue.field()
                        .getDenseVectorFieldConfig()
                        .getSimilarityThreshold())
                        .isNull());
    }

    @Test
    void testBlankAndPaddedSettingsAreRead() throws Exception {
        final ErrorReceiverProxy errorReceiver = Mockito.mock(ErrorReceiverProxy.class);
        final List<FieldValue> fieldValues = parse("""
                <records>
                  <document>
                    <field>
                      <name>text</name>
                      <type>DenseVector</type>
                      <denseVector>
                        <vectorSimilarityFunction>
                          dot_product
                        </vectorSimilarityFunction>
                        <segmentSize>
                          50
                        </segmentSize>
                        <nearestNeighbourCount> 7 </nearestNeighbourCount>
                        <similarityThreshold></similarityThreshold>
                        <rerankScoreMinimum>  </rerankScoreMinimum>
                      </denseVector>
                      <value>some text</value>
                    </field>
                  </document>
                </records>""", errorReceiver);

        assertThat(fieldValues)
                .singleElement()
                .satisfies(fieldValue -> {
                    final DenseVectorFieldConfig config = fieldValue.field().getDenseVectorFieldConfig();
                    assertThat(config.getVectorSimilarityFunction())
                            .isEqualTo(VectorSimilarityFunctionType.DOT_PRODUCT);
                    assertThat(config.getSegmentSize())
                            .isEqualTo(50);
                    assertThat(config.getNearestNeighbourCount())
                            .isEqualTo(7);
                    assertThat(config.getSimilarityThreshold())
                            .isNull();
                    // Left blank, so it keeps its default.
                    assertThat(config.getRerankScoreMinimum())
                            .isEqualTo(DenseVectorFieldConfig.builder().build().getRerankScoreMinimum());
                });
        Mockito.verifyNoInteractions(errorReceiver);
    }

    @Test
    void testInvalidSettingIsReportedAndLeftUnset() throws Exception {
        final ErrorReceiverProxy errorReceiver = Mockito.mock(ErrorReceiverProxy.class);
        final List<FieldValue> fieldValues = parse("""
                <records>
                  <document>
                    <field>
                      <name>text</name>
                      <type>DenseVector</type>
                      <denseVector>
                        <similarityThreshold>high</similarityThreshold>
                      </denseVector>
                      <value>some text</value>
                    </field>
                  </document>
                </records>""", errorReceiver);

        assertThat(fieldValues)
                .singleElement()
                .satisfies(fieldValue -> assertThat(fieldValue.field()
                        .getDenseVectorFieldConfig()
                        .getSimilarityThreshold())
                        .isNull());
        Mockito.verify(errorReceiver).log(
                Mockito.eq(Severity.ERROR),
                Mockito.any(),
                Mockito.any(),
                Mockito.eq("Invalid dense vector setting similarityThreshold 'high'"),
                Mockito.any(NumberFormatException.class));
    }

    private static List<FieldValue> parse(final String xml) throws Exception {
        return parse(xml, Mockito.mock(ErrorReceiverProxy.class));
    }

    private static List<FieldValue> parse(final String xml,
                                          final ErrorReceiverProxy errorReceiver) throws Exception {
        final List<FieldValue> fieldValues = new ArrayList<>();
        final AbstractFieldFilter filter = new AbstractFieldFilter(
                Mockito.mock(LocationFactoryProxy.class),
                errorReceiver) {
            @Override
            protected void processFields(final List<FieldValue> values) {
                fieldValues.addAll(values);
            }
        };
        final SAXParserFactory factory = SAXParserFactory.newInstance();
        factory.setNamespaceAware(true);
        final XMLReader reader = factory.newSAXParser().getXMLReader();
        reader.setContentHandler(filter);
        reader.parse(new InputSource(new StringReader(xml)));
        return fieldValues;
    }
}
