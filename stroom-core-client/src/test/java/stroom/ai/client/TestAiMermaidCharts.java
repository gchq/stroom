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

package stroom.ai.client;

import stroom.ai.shared.AiChartMarkers;
import stroom.ai.shared.MermaidGantt;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// An answer's Mermaid code blocks, as the shared Markdown converter renders them: a gantt chart of the subset
/// drawn as the chat's own SVG, anything else left as code.
class TestAiMermaidCharts {

    // As showdown renders a ```mermaid block, and the sanitiser keeps it: its text escaped, its classes kept.
    private static final String GANTT_BLOCK = "<pre><code class=\"mermaid language-mermaid\">gantt\n"
                                              + "    title R&amp;D (times in UTC)\n"
                                              + "    dateFormat YYYY-MM-DD HH:mm:ss\n"
                                              + "    section host-1\n"
                                              + "    Chrome :2026-11-23 09:00:00, 2026-11-23 09:30:00\n"
                                              + "</code></pre>";

    @Test
    void aGanttBlockOfTheSubsetIsDrawnAndTheRestOfTheAnswerKept() {
        final String html = "<p>Alice's morning:</p>\n" + GANTT_BLOCK + "\n<p>Folded: nothing.</p>";

        final String drawn = AiMermaidCharts.drawCharts(html);

        assertThat(drawn)
                .startsWith("<p>Alice's morning:</p>\n<div class=\"ai-gantt\" data-gantt=\"gantt&#10;")
                .contains(">R&amp;D</text>", ">Times in UTC</text>")
                .contains("<div class=\"ai-gantt-plot\"><svg ")
                .endsWith("</svg></div></div>\n<p>Folded: nothing.</p>")
                .doesNotContain("<pre>", "language-mermaid");
    }

    @Test
    void aChartKeepsItsTextEscapedAndHasItsButtons() {
        final String text = "gantt\n    title R&D (times in UTC)\n    t :2026-11-23, 1d\n";

        final String chart = AiMermaidCharts.chart(text);

        // The text, escaped, its line breaks as references, read back by the browser as written.
        assertThat(chart).contains("data-gantt=\"gantt&#10;    title R&amp;D (times in UTC)&#10;    t :2026-11-23, "
                                   + "1d&#10;\"")
                .doesNotContain("data-gantt-view", "data-gantt-width");
        // Reset zoom hidden until the chart is zoomed (its time, or a lane shown alone); Maximise in the chat.
        assertThat(chart).contains("<button type=\"button\" class=\"ai-gantt-button ai-gantt-reset\" "
                                   + "title=\"Show the whole period and every lane again\" "
                                   + "aria-label=\"Show the whole period and every lane again\" hidden>")
                .contains("<span>Reset zoom</span>")
                .contains("class=\"ai-gantt-button ai-gantt-maximise\"")
                .contains("<span>Maximise</span>");
        assertThat(AiMermaidCharts.unescape("gantt&#10;    title R&amp;D")).isEqualTo("gantt\n    title R&D");
    }

    @Test
    void aChartWithLevelsIsDrawnALevelAtATimeWithItsDetailAndColourDropDownsAndOneWithoutHasNone() {
        final String text = """
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section Finance proposal
                    Finance proposal :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                    %% level 1 |
                    Real-estate sites :m1, 2026-11-23 09:10:00, 2026-11-23 09:40:00
                    %% level 2 | a1
                    realestate.example :s3, 2026-11-23 09:10:00, 2026-11-23 09:20:00
                    %% level 3 | m1
                """;
        final MermaidGantt gantt = AiMermaidCharts.parse(text);

        final String broadest = AiMermaidCharts.chart(text);
        // A labelled drop-down of its levels, the one drawn chosen, in place of Less and More detail buttons.
        assertThat(broadest).contains("data-gantt-level=\"1\"")
                .contains("<span>Detail</span><select class=\"ai-gantt-select " + AiMermaidCharts.DETAIL_CLASS
                          + "\" aria-label=\"Detail\"><option value=\"1\" selected>Themes</option>"
                          + "<option value=\"2\">Tasks</option><option value=\"3\">Activities</option></select>")
                .doesNotContain("ai-gantt-less", "ai-gantt-more", "Less detail", "More detail");
        // The colour scheme's, by relation first.
        assertThat(broadest).contains("<span>Colours</span><select class=\"ai-gantt-select "
                                      + AiMermaidCharts.COLOUR_CLASS + "\" aria-label=\"Colours\"><option "
                                      + "value=\"relation\" selected>By relation</option><option value=\"kind\">By "
                                      + "kind</option></select>")
                .doesNotContain(AiMermaidCharts.COLOUR_ATTRIBUTE);
        // The plot has the broadest level only (the source keeps every level, to draw again).
        assertThat(plot(broadest)).contains("Finance proposal").doesNotContain("Real-estate sites",
                "realestate.example");

        final String finest = AiMermaidCharts.chart(text, gantt, null, AiGanttChart.WIDTH, true, 7,
                AiGanttChart.BY_KIND);
        assertThat(plot(finest)).contains("data-task-id=\"m1\"", "data-task-id=\"s3\"");
        assertThat(finest).contains("data-gantt-level=\"3\"", "<option value=\"3\" selected>Activities</option>",
                AiMermaidCharts.COLOUR_ATTRIBUTE + "=\"kind\"", "<option value=\"kind\" selected>By kind</option>");

        // A toggle for every link, off at first; the help button last, its text no longer inline.
        assertThat(broadest).contains("<button type=\"button\" aria-pressed=\"false\" class=\"ai-gantt-button "
                                      + AiMermaidCharts.LINKS_CLASS + "\"", "<span>Show links</span>")
                .doesNotContain("ai-gantt-hint", "Drag across the times");
        final String tools = broadest.substring(0, broadest.indexOf(AiMermaidCharts.PLOT_CLASS));
        assertThat(tools.substring(tools.lastIndexOf("<button"))).contains(AiMermaidCharts.HELP_CLASS,
                "aria-label=\"How to use this chart\"", "aria-expanded=\"false\"");

        // Two levels: Themes and Activities.
        assertThat(AiMermaidCharts.detailSelect(2, 2)).contains(">Themes</option>",
                "<option value=\"2\" selected>Activities</option>").doesNotContain("Tasks");
        assertThat(AiMermaidCharts.chart("gantt\n    t :2026-11-23, 1d\n"))
                .doesNotContain(AiMermaidCharts.DETAIL_CLASS, AiMermaidCharts.COLOUR_CLASS, "data-gantt-level",
                        AiMermaidCharts.LINKS_CLASS)
                .contains(AiMermaidCharts.HELP_CLASS);
    }

    @Test
    void aChartWhoseSpansSayWhatWasDoneOffersByActionAndAnOlderOneDoesNot() {
        final String text = """
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Finance :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                    %% level 1 | | theme
                    %% action View
                """;
        final String old = """
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Finance :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                    %% level 1 | | theme
                """;

        assertThat(AiMermaidCharts.chart(text)).contains("<option value=\"relation\" selected>By relation</option>"
                                                         + "<option value=\"kind\">By kind</option><option "
                                                         + "value=\"action\">By action</option></select>");
        final String byAction = AiMermaidCharts.chart(text, AiMermaidCharts.parse(text), null, AiGanttChart.WIDTH,
                true, 1, AiGanttChart.BY_ACTION);
        assertThat(byAction).contains(AiMermaidCharts.COLOUR_ATTRIBUTE + "=\"action\"",
                "<option value=\"action\" selected>By action</option>");
        assertThat(AiMermaidCharts.chart(old)).doesNotContain("By action");
        // Asked for by action, an older block is drawn by relation.
        assertThat(AiMermaidCharts.chart(old, AiMermaidCharts.parse(old), null, AiGanttChart.WIDTH, true, 1,
                AiGanttChart.BY_ACTION)).doesNotContain(AiMermaidCharts.COLOUR_ATTRIBUTE, "By action")
                .contains("<option value=\"relation\" selected>By relation</option>");
    }

    @Test
    void aChartLeftWithoutItsActivitiesNamesItsSecondLevelTasks() {
        // The user's chat 202 (2026-11-30): too many bars, its activities left out, its tasks kept; named by place,
        // its second level read "Activities".
        final String text = """
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section 2026-10-01
                    Review mail archive :a1, 2026-10-01 09:00:00, 2026-10-01 12:00:00
                    %% level 1 | | theme
                    Read mail.pst :t1, 2026-10-01 09:10:00, 2026-10-01 10:40:00
                    %% level 2 | a1 | task
                """;
        final MermaidGantt gantt = AiMermaidCharts.parse(text);

        assertThat(AiMermaidCharts.chart(text)).contains("<option value=\"1\" selected>Themes</option>"
                                                         + "<option value=\"2\">Tasks</option></select>")
                .doesNotContain(">Activities</option>");
        assertThat(AiGanttTooltips.helpLines(gantt.maxLevel(), gantt)).filteredOn(line -> "Detail".equals(line.label()))
                .singleElement().satisfies(line -> assertThat(line.value())
                        .startsWith("Themes or Tasks (thematic groups and runs): the spans at that level"));
        // A level whose bars say no kind is named by its place, as before.
        assertThat(AiGanttChart.levelName(2, 2, null)).isEqualTo("Activities");
    }

    @Test
    void aChartOfTwoLevelsOffersThemesAndActivitiesAndItsHelpSaysSo() {
        // A timeline with no tasks, as gantt_chart writes it (its levels 1 and 3 written 1 and 2): never seen live.
        final String text = """
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section 2026-11-23
                    Finance proposal :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                    %% level 1 | | theme
                    Word :s1, 2026-11-23 09:10:00, 2026-11-23 09:40:00
                    %% level 2 | a1 | focus session
                    Excel :s2, 2026-11-23 10:00:00, 2026-11-23 10:30:00
                    %% level 2 | a1 | focus session
                """;
        final MermaidGantt gantt = AiMermaidCharts.parse(text);
        assertThat(gantt.maxLevel()).isEqualTo(2);

        final String broadest = AiMermaidCharts.chart(text);
        assertThat(broadest).contains("<option value=\"1\" selected>Themes</option>"
                                      + "<option value=\"2\">Activities</option></select>")
                .doesNotContain(">Tasks</option>");
        final String finest = AiMermaidCharts.chart(text, gantt, null, AiGanttChart.WIDTH, true, 2,
                AiGanttChart.BY_RELATION);
        assertThat(finest).contains("data-gantt-level=\"2\"", "<option value=\"2\" selected>Activities</option>");
        assertThat(plot(finest)).contains("data-task-id=\"s1\"", "data-task-id=\"s2\"");

        // The help names the two levels the drop-down offers.
        assertThat(AiGanttTooltips.helpLines(gantt.maxLevel())).filteredOn(line -> "Detail".equals(line.label()))
                .singleElement().satisfies(line -> assertThat(line.value())
                        .startsWith("Themes or Activities (the finest spans, each with a start and end)")
                        .doesNotContain("Tasks"));
        assertThat(AiGanttTooltips.help(gantt.maxLevel()).asString()).contains("Themes or Activities");
    }

    @Test
    void theHelpSaysHowToUseTheChartsControls() {
        assertThat(AiGanttTooltips.helpLines(3)).extracting(AiGanttTooltips.Line::label)
                .containsExactly("Zoom", "Lanes", "Time", "Spans", "Events", "Detail", "Colours", "Links", "Legend",
                        "Period");
        assertThat(AiGanttTooltips.helpLines(3)).extracting(AiGanttTooltips.Line::value)
                .anySatisfy(value -> assertThat(value).contains("times at the band's edges"))
                .anySatisfy(value -> assertThat(value).contains("time under the pointer"))
                .anySatisfy(value -> assertThat(value).contains("Themes, Tasks (thematic groups and runs) or "
                                                                + "Activities (the finest spans, each with a start "
                                                                + "and end)",
                        "A marker is one event in Stroom, as is each row of a bar's events"))
                .anySatisfy(value -> assertThat(value).contains("By relation", "By kind", "By action"))
                .anySatisfy(value -> assertThat(value).contains("Show links"))
                .anySatisfy(value -> assertThat(value).contains("open its event"))
                .anySatisfy(value -> assertThat(value).contains("next or previous period"));
        // Without levels: no drop-downs or links to explain.
        assertThat(AiGanttTooltips.helpLines(0)).extracting(AiGanttTooltips.Line::label)
                .containsExactly("Zoom", "Lanes", "Time", "Bars", "Events", "Period");
        assertThat(AiGanttTooltips.help(0).asString()).contains("How to use this chart")
                .doesNotContain("ai-gantt-tooltip-swatch");
    }

    @Test
    void aChartInTheDialogIsDrawnAtItsWidthZoomedAndWithoutMaximise() {
        final String text = "gantt\n    dateFormat YYYY-MM-DD HH:mm:ss\n"
                            + "    t :2026-11-23 09:00:00, 2026-11-23 12:00:00\n";
        final long nine = MermaidGantt.wallClock(2026, 11, 23, 9, 0, 0, 0);
        final long[] view = {nine + 3_600_000L, nine + 7_200_000L};

        final String chart = AiMermaidCharts.chart(text, AiMermaidCharts.parse(text), view, 1000, false);

        assertThat(chart).contains("data-gantt-view=\"" + view[0] + "," + view[1] + "\"")
                .contains("data-gantt-width=\"1000\"")
                .contains("viewBox=\"0 0 1000 ")
                .contains("class=\"ai-gantt-button ai-gantt-reset\" title=\"Show the whole period and every lane "
                          + "again\" aria-label=\"Show the whole period and every lane again\">")
                .doesNotContain("ai-gantt-maximise");
        assertThat(AiMermaidCharts.parse("gantt\n    click t call alert(1)")).isNull();
        assertThat(AiMermaidCharts.parse(null)).isNull();
    }

    @Test
    void aBlockOutsideTheSubsetOrOfAnotherLanguageStaysAsCode() {
        final String injected = "<pre><code class=\"mermaid language-mermaid\">gantt\n"
                                + "    click t1 call alert(1)\n</code></pre>";
        final String pie = "<pre><code class=\"mermaid language-mermaid\">pie\n  \"a\" : 1\n</code></pre>";
        final String init = "<pre><code class=\"language-mermaid\">%%{init: {}}%%\ngantt\n</code></pre>";
        final String javaBlock = "<pre><code class=\"java language-java\">gantt\n</code></pre>";
        final String plain = "<pre><code>gantt\n    t :2026-11-23, 1d\n</code></pre>";

        for (final String html : new String[]{injected, pie, init, javaBlock, plain}) {
            assertThat(AiMermaidCharts.drawCharts(html)).isEqualTo(html);
        }
    }

    @Test
    void aBlockWithMarkupInItIsntOneTheConverterMadeSoStaysAsItIs() {
        final String html = "<pre><code class=\"language-mermaid\">gantt\n<b>t</b> :2026-11-23, 1d\n</code></pre>";

        assertThat(AiMermaidCharts.drawCharts(html)).isEqualTo(html);
    }

    @Test
    void severalBlocksAreEachDrawnOrLeft() {
        final String bad = "<pre><code class=\"language-mermaid\">gantt\n    excludes weekends\n</code></pre>";
        final String html = GANTT_BLOCK + "<p>and</p>" + bad + "<pre class=\"x\">text</pre>" + GANTT_BLOCK;

        final String drawn = AiMermaidCharts.drawCharts(html);

        assertThat(drawn).containsSubsequence("<div class=\"ai-gantt\" ", "<p>and</p>", bad,
                "<pre class=\"x\">text</pre>", "<div class=\"ai-gantt\" ");
        assertThat(drawn.split("class=\"ai-gantt-svg\"", -1)).hasSize(3);
    }

    @Test
    void characterReferencesAreReadAsTheTextTheyShow() {
        assertThat(AiMermaidCharts.unescape("a &amp; b &lt;c&gt; &quot;d&quot; &#39;e&#39; &#x23; &nbsp;f"))
                .isEqualTo("a & b <c> \"d\" 'e' #  f");
        // Not references: left as they are.
        assertThat(AiMermaidCharts.unescape("&unknown; & &#xZZ; &")).isEqualTo("&unknown; & &#xZZ; &");
        // A reference to a syntax character is read, so the parser refuses it as it would the character.
        assertThat(AiMermaidCharts.chart("gantt\n" + AiMermaidCharts.unescape("t &#35;35; :2026-11-23, 1d")))
                .isNull();
        assertThat(AiMermaidCharts.drawCharts(null)).isNull();
    }

    @Test
    void aChartPutBackAtItsMarkerIsDrawnAsABlockTheModelWroteIs() {
        // Chat 197: the model is given a marker of gantt_chart's block, not the block; the chat puts the block the
        // result kept back at the marker, as a Mermaid code block, before the converter renders the answer.
        // GANTT_BLOCK's text.
        final String chart = """
                gantt
                    title R&D (times in UTC)
                    dateFormat YYYY-MM-DD HH:mm:ss
                    section host-1
                    Chrome :2026-11-23 09:00:00, 2026-11-23 09:30:00
                """;
        final String markdown = AiChartMarkers.expand("Alice's morning:\n\n[chart:ab12]\n\n[chart:gone]",
                Map.of("ab12", chart)::get);
        final String fenced = markdown.substring(markdown.indexOf("```mermaid\n") + 11,
                markdown.lastIndexOf("```"));
        assertThat(fenced).isEqualTo(chart);
        assertThat(markdown).endsWith(AiChartMarkers.NOT_AVAILABLE).doesNotContain("[chart:");

        // As showdown renders the block put back: drawn as the block the model wrote is.
        final String drawn = AiMermaidCharts.drawCharts("<p>Alice's morning:</p>\n" + GANTT_BLOCK
                                                        + "\n<p><em>(Chart not available.)</em></p>");
        assertThat(drawn).contains("<div class=\"ai-gantt\" data-gantt=\"gantt&#10;")
                .contains(">R&amp;D</text>", ">Times in UTC</text>")
                .endsWith("<p><em>(Chart not available.)</em></p>");
        assertThat(AiMermaidCharts.chart(fenced)).isEqualTo(AiMermaidCharts.chart(chart)).isNotNull();
    }

    // The chart's plot: its SVG, after its source and buttons.
    private static String plot(final String chart) {
        return chart.substring(chart.indexOf("class=\"ai-gantt-plot\""));
    }
}
