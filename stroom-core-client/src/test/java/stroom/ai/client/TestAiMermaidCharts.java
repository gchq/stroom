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
                .contains(">R&amp;D (times in UTC)</text>")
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
        // Reset zoom hidden until the chart is zoomed; Maximise in the chat.
        assertThat(chart).contains("<button type=\"button\" class=\"ai-gantt-button ai-gantt-reset\" "
                                   + "title=\"Show the whole period again\" aria-label=\"Show the whole period again\" "
                                   + "hidden>")
                .contains("<span>Reset zoom</span>")
                .contains("class=\"ai-gantt-button ai-gantt-maximise\"")
                .contains("<span>Maximise</span>");
        assertThat(AiMermaidCharts.unescape("gantt&#10;    title R&amp;D")).isEqualTo("gantt\n    title R&D");
    }

    @Test
    void aChartWithLevelsIsDrawnALevelAtATimeWithItsDetailButtonsAndOneWithoutHasNone() {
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
        assertThat(broadest).contains("data-gantt-level=\"1\"")
                .contains("class=\"ai-gantt-button ai-gantt-less\" title=\"Show broader spans\" aria-label=\"Show "
                          + "broader spans\" disabled>")
                .contains("class=\"ai-gantt-button ai-gantt-more\" title=\"Show finer spans\" aria-label=\"Show "
                          + "finer spans\"><")
                .contains("<span>Less detail</span>", "<span>More detail</span>");
        // The plot has the broadest level only (the source keeps every level, to draw again).
        assertThat(plot(broadest)).contains("Finance proposal").doesNotContain("Real-estate sites",
                "realestate.example");

        final String finest = AiMermaidCharts.chart(text, gantt, null, AiGanttChart.WIDTH, true, 7);
        assertThat(plot(finest)).contains("Real-estate sites", "realestate.example");
        assertThat(finest).contains("data-gantt-level=\"3\"")
                .contains("ai-gantt-more\" title=\"Show finer spans\" aria-label=\"Show finer spans\" disabled>");

        // A toggle for every link, off at first, and a hint that says what pointing at and clicking a bar do.
        assertThat(broadest).contains("<button type=\"button\" aria-pressed=\"false\" class=\"ai-gantt-button "
                                      + AiMermaidCharts.LINKS_CLASS + "\"", "<span>Show links</span>",
                "point at a bar to see what it holds, click it to keep that");

        assertThat(AiMermaidCharts.chart("gantt\n    t :2026-11-23, 1d\n"))
                .doesNotContain("ai-gantt-less", "ai-gantt-more", "data-gantt-level", AiMermaidCharts.LINKS_CLASS)
                .contains("click a bar or a name to pick it out");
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
                .contains("class=\"ai-gantt-button ai-gantt-reset\" title=\"Show the whole period again\" "
                          + "aria-label=\"Show the whole period again\">")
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
                .contains(">R&amp;D (times in UTC)</text>")
                .endsWith("<p><em>(Chart not available.)</em></p>");
        assertThat(AiMermaidCharts.chart(fenced)).isEqualTo(AiMermaidCharts.chart(chart)).isNotNull();
    }

    // The chart's plot: its SVG, after its source and buttons.
    private static String plot(final String chart) {
        return chart.substring(chart.indexOf("class=\"ai-gantt-plot\""));
    }
}
