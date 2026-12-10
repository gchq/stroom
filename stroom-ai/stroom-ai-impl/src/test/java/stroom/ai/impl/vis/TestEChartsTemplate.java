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

package stroom.ai.impl.vis;

import stroom.dashboard.impl.vis.VisSettings;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class TestEChartsTemplate {

    @Test
    void graphTemplateMapsColumnsAndStyle() {
        final String json = EChartsTemplate.settingsJson(ChartKind.GRAPH,
                Map.of("source", "Sender", "target", "Recipient"),
                Map.of("directed", "true"),
                "{\"color\":[\"#5470c6\"]}");

        final Map<?, ?> settings = JsonUtil.readValue(json, Map.class);
        final List<?> tabs = (List<?>) settings.get("tabs");
        assertThat(tabs.stream().map(tab -> String.valueOf(((Map<?, ?>) tab).get("name"))).toList())
                .containsExactly("Data", "Style", "Limits", "Advanced");

        final Map<String, Map<String, Object>> controls = controls(tabs);
        assertThat(controls.get("source")).containsEntry("type", "field").containsEntry("defaultValue", "Sender");
        assertThat(controls.get("target")).containsEntry("defaultValue", "Recipient");
        assertThat(controls.get("weight")).doesNotContainKey("defaultValue");
        assertThat(controls.get("directed")).containsEntry("type", "boolean").containsEntry("defaultValue", "true");
        assertThat(controls.get("maxNodes")).containsEntry("defaultValue", "300").containsEntry("min", "2");
        assertThat(controls.get("kind")).containsEntry("defaultValue", "graph");
        assertThat(controls.get("fields")).containsEntry("defaultValue",
                "source,target,weight,sourceGroup,targetGroup,level3,level4,level5,level6");
        // Edited in a code editor, under a label that names no charting library.
        assertThat(controls.get("options")).containsEntry("defaultValue", "{\"color\":[\"#5470c6\"]}")
                .containsEntry("type", "json")
                .containsEntry("label", "Chart Options (JSON)");
    }

    @ParameterizedTest
    @EnumSource(ChartKind.class)
    void everyTemplateReadsAsVisSettingsWithEveryReferenceDeclared(final ChartKind kind) {
        final String json = EChartsTemplate.settingsJson(kind, Map.of(), Map.of(), null);

        // Stroom reads it as VisSettings to build the chart's table.
        final VisSettings visSettings = JsonUtil.readValue(json, VisSettings.class);
        assertThat(visSettings.getData().getStructure().getValues().getFields())
                .hasSize(kind.roles().size());
        assertThat(visSettings.getData().getStructure().getNest()).isNull();

        final Map<String, Map<String, Object>> controls = controls(
                (List<?>) JsonUtil.readValue(json, Map.class).get("tabs"));
        final Matcher matcher = Pattern.compile("\\$\\{([^}]+)}").matcher(json);
        final List<String> references = new ArrayList<>();
        while (matcher.find()) {
            references.add(matcher.group(1));
        }
        assertThat(references).isNotEmpty().allSatisfy(reference -> assertThat(controls).containsKey(reference));
    }

    @Test
    void settingsAreBuiltAgainWithTheTemplateAsItIsNowKeepingWhatWasChosen() {
        final String current = EChartsTemplate.settingsJson(ChartKind.GRAPH,
                Map.of("source", "Sender", "target", "Recipient"), Map.of("nodeColours", "cluster"),
                "{\"color\":[\"#5470c6\"]}");
        // Seen in testing: charts generated before a release added a control (e.g. Cluster Links) didn't offer it.
        final String older = current.replace("\"clusterLinks\"", "\"retired\"");

        assertThat(EChartsTemplate.rebuilt(older)).contains(current);
        assertThat(EChartsTemplate.rebuilt(current)).contains(current);
        // No kind it knows: nothing to build.
        assertThat(EChartsTemplate.rebuilt("{}")).isEmpty();
        assertThat(EChartsTemplate.rebuilt(current.replace("\"graph\"", "\"radar\""))).isEmpty();
        assertThat(EChartsTemplate.rebuilt(null)).isEmpty();
    }

    @Test
    void noOptionsAreAnEmptyObject() {
        final Map<String, Object> settings = JsonUtil.readValue(EChartsTemplate.settingsJson(ChartKind.CALENDAR,
                Map.of("date", "Day", "value", "Messages"), Map.of(), "  "), Map.class);
        final Map<String, Map<String, Object>> controls = controls((List<?>) settings.get("tabs"));

        // Seen in testing: an empty editor on the Advanced tab looked like a fault.
        assertThat(controls.get("options")).containsEntry("defaultValue", "{}");
        assertThat(EChartsTemplate.defaults(EChartsTemplate.settingsJson(ChartKind.BAR, Map.of(), Map.of(), null)))
                .containsEntry("options", "{}");
    }

    @Test
    void aThresholdIsATextControlOnTheStyleTab() {
        final Map<String, Object> settings = JsonUtil.readValue(EChartsTemplate.settingsJson(ChartKind.BAR,
                Map.of("category", "C", "value", "V"), Map.of("threshold", "100"), null), Map.class);
        final Map<String, Map<String, Object>> controls = controls((List<?>) settings.get("tabs"));

        assertThat(controls.get("threshold"))
                .containsEntry("type", "text")
                .containsEntry("defaultValue", "100");
        assertThat(controls.get("units")).containsEntry("defaultValue", "none");
        assertThat(((List<?>) settings.get("tabs")).stream()
                .map(tab -> (Map<?, ?>) tab)
                .filter(tab -> "Style".equals(tab.get("name")))
                .flatMap(tab -> ((List<?>) tab.get("controls")).stream())
                .map(control -> String.valueOf(((Map<?, ?>) control).get("id"))))
                .contains("threshold", "units", "logScale", "zoomSlider");
    }

    @Test
    void timelineTemplateMapsItsColumnsWithItsZoomSliderOn() {
        final String json = EChartsTemplate.settingsJson(ChartKind.TIMELINE,
                Map.of("start", "start", "end", "end", "label", "process", "lane", "host"),
                Map.of("maxCategories", "8"), null);

        final Map<?, ?> settings = JsonUtil.readValue(json, Map.class);
        final List<?> tabs = (List<?>) settings.get("tabs");
        final Map<String, Map<String, Object>> controls = controls(tabs);
        assertThat(controls.get("start")).containsEntry("type", "field").containsEntry("label", "Start")
                .containsEntry("defaultValue", "start");
        assertThat(controls.get("end")).containsEntry("label", "End").containsEntry("defaultValue", "end");
        assertThat(controls.get("label")).containsEntry("label", "Label").containsEntry("defaultValue", "process");
        assertThat(controls.get("lane")).containsEntry("label", "Lane (Optional)").containsEntry("defaultValue",
                "host");
        assertThat(controls.get("colour")).containsEntry("label", "Colour (Optional)")
                .doesNotContainKey("defaultValue");
        // Zoomed along its time axis with a slider, unless turned off.
        assertThat(controls.get("zoomSlider")).containsEntry("type", "boolean").containsEntry("defaultValue", "true");
        assertThat(controls.get("maxCategories")).containsEntry("defaultValue", "8");
        assertThat(controls.get("maxValues")).containsEntry("defaultValue", "5000");
        assertThat(controls).containsKeys("xAxisName", "yAxisName", "legend", "legendClick")
                .doesNotContainKeys("units", "trendLine", "autoInterval");
        assertThat(controls.get("kind")).containsEntry("defaultValue", "timeline");
        assertThat(controls.get("fields")).containsEntry("defaultValue",
                "start,end,label,lane,colour,detail,id,parent,level,type,events,active");
        // Each bar's label drawn in it, unless turned off.
        assertThat(controls.get("showLabels")).containsEntry("type", "boolean").containsEntry("defaultValue", "true");
        // Lanes on the period's time unless Time of Day draws each lane over its own day.
        assertThat(controls.get("timeOfDay")).containsEntry("type", "boolean").containsEntry("label", "Time of Day")
                .containsEntry("defaultValue", "false");
        assertThat(controls.get("parent")).containsEntry("type", "field").containsEntry("label",
                "Parent (Optional)");
        // Stroom gives the adapter a row per table row, its values in that order.
        final VisSettings visSettings = JsonUtil.readValue(json, VisSettings.class);
        assertThat(visSettings.getData().getStructure().getValues().getFields())
                .extracting(VisSettings.Field::getId)
                .containsExactly("${start}", "${end}", "${label}", "${lane}", "${colour}", "${detail}", "${id}",
                        "${parent}", "${level}", "${type}", "${events}", "${active}");
        assertThat(EChartsTemplate.rebuilt(json)).contains(json);
        assertThat(ChartKind.find("Gantt chart")).contains(ChartKind.TIMELINE);
        assertThat(ChartKind.find("timeline")).contains(ChartKind.TIMELINE);
    }

    @Test
    void noRoleOrStyleSettingSharesAnIdWithTheTemplatesOwnControls() {
        // The settings are flat, so a role named kind would hide the chart's kind (a timeline's bar kind did).
        for (final ChartKind kind : ChartKind.values()) {
            assertThat(kind.roles()).extracting(ChartRole::id).as(kind.id())
                    .doesNotContainAnyElementsOf(EChartsTemplate.CONTROLS);
            assertThat(kind.styleSettings()).extracting(StyleSetting::id).as(kind.id())
                    .doesNotContainAnyElementsOf(EChartsTemplate.CONTROLS)
                    .doesNotContainAnyElementsOf(kind.roles().stream().map(ChartRole::id).toList());
        }
    }

    @Test
    void fieldOrderFollowsTheRoles() {
        assertThat(EChartsTemplate.fieldOrder(ChartKind.BAR)).isEqualTo("category,value,series");
        assertThat(EChartsTemplate.fieldOrder(ChartKind.SCATTER)).isEqualTo("x,y,size,series");
    }

    @Test
    void adapterReadsTheSameIdsAsTheTemplates() {
        final String adapter = new ChartLibraries(null, null, null, null, null, null).adapterSource();

        assertThat(adapter).contains("visualisations.EChartsGeneric = function");
        for (final ChartKind kind : ChartKind.values()) {
            assertThat(adapter).contains(kind.id() + ": " + kind.id() + "Model");
            for (final StyleSetting setting : kind.styleSettings()) {
                if (setting == StyleSetting.MAX_VALUES) {
                    // Only limits the rows Stroom gives the chart.
                    continue;
                }
                assertThat(adapter).as("setting %s of %s", setting.id(), kind).contains("\"" + setting.id() + "\"");
            }
            for (final ChartRole role : kind.roles()) {
                assertThat(adapter).as("role %s of %s", role.id(), kind).contains("\"" + role.id() + "\"");
            }
        }
        for (final String key : VisualisationPlan.OPTION_KEYS) {
            assertThat(adapter).contains("        " + key + ": true");
        }
    }

    @Test
    void theD3AdapterDrawsEveryKindWithTheTemplatesIds() {
        final String adapter = new ChartLibraries(null, null, null, null, null, null).adapterSource(ChartLibrary.D3);

        assertThat(adapter).contains("visualisations.D3Generic = function");
        for (final ChartKind kind : ChartKind.values()) {
            final String drawn = "draw" + Character.toUpperCase(kind.id().charAt(0)) + kind.id().substring(1);
            assertThat(adapter).contains(kind.id() + ": " + drawn);
            for (final ChartRole role : kind.roles()) {
                assertThat(adapter).as("role %s of %s", role.id(), kind).contains("\"" + role.id() + "\"");
            }
        }
        assertThat(adapter).contains("\"maxCategories\"", "\"zoomSlider\"", "\"timeOfDay\"");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> controls(final List<?> tabs) {
        final Map<String, Map<String, Object>> controls = new LinkedHashMap<>();
        for (final Object tab : tabs) {
            for (final Object control : (List<?>) ((Map<?, ?>) tab).get("controls")) {
                controls.put((String) ((Map<?, ?>) control).get("id"), (Map<String, Object>) control);
            }
        }
        return controls;
    }
}
