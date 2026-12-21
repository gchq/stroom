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

package stroom.ai.impl.tools.streams;

import stroom.ai.impl.tools.sample.BinaryText;
import stroom.ai.impl.tools.sample.OpenWebUiParts;
import stroom.ai.impl.tools.sample.PartSampler;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.data.shared.StreamTypeNames;
import stroom.security.shared.AppPermission;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.xml.sax.InputSource;

import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// Tests [StreamReader]. Public for its event XML constants, which other packages' tests use.
public class TestStreamReader {

    static final String PREFIXED = "<?xml version=\"1.1\" encoding=\"UTF-8\"?><evt:Events "
                                   + "xmlns:evt=\"event-logging:3\" Version=\"4.1.0\"><evt:Event><evt:EventDetail>"
                                   + "<evt:TypeId>x</evt:TypeId></evt:EventDetail></evt:Event></Events>";
    public static final String EVENT = "<?xml version=\"1.1\" encoding=\"UTF-8\"?><Events xmlns=\"event-logging:3\">"
                                       + "<Event><EventDetail><TypeId>x</TypeId></EventDetail></Event></Events>";

    private final StreamWorld world = new StreamWorld();
    private final StreamReader reader = world.streamReader();

    @Test
    void aPrefixedRootIsClosedByItsOwnName() {
        // Stroom closes a segmented record's root by its local name, so an XSLT that writes <evt:Events> reads back
        // as <evt:Events>...</Events>, which nothing could parse.
        final String fixed = StreamReader.rootClosed(PREFIXED);

        assertThat(fixed).endsWith("</evt:Events>");
        assertThat(parses(fixed)).isTrue();
        final String plain = "<Events xmlns=\"event-logging:3\"><Event/></Events>";
        assertThat(StreamReader.rootClosed(plain)).isEqualTo(plain);
        assertThat(StreamReader.rootClosed("raw text, not xml")).isEqualTo("raw text, not xml");
    }

    @Test
    void segmentedRecordsAreReadWellFormed() {
        world.addSegmented(7, StreamTypeNames.EVENTS, null, null, List.of(PREFIXED));

        assertThat(reader.readRecords(7, 0, 5, null, 100_000).records())
                .containsExactly(StreamReader.rootClosed(PREFIXED));
    }

    @Test
    void aStreamWhoseChildTypesHoldANullIsRead() {
        // Stroom's data viewer can give a processed Events stream's child types with a null among them, which must not
        // fail check_events on every Events stream.
        world.addSegmented(7, StreamTypeNames.EVENTS, null, null, List.of(EVENT));
        world.childTypes.add(null);

        final StreamReader.Fetched fetched = reader.fetch(7, 0, null);

        assertThat(fetched.availableChildTypes()).containsExactly(StreamTypeNames.META);
        assertThat(reader.readRecords(7, 0, 1, null, 100_000).records()).containsExactly(EVENT);
    }

    @Test
    void rawDataIsReturnedAsItIs() {
        world.addRaw(8, "a,b\n1,2\n</Events>");

        assertThat(reader.readRecords(8, 0, 1, null, 100_000).records()).containsExactly("a,b\n1,2\n</Events>");
    }

    @Test
    void aRecordTheSizeLimitWouldCutIsLeftForTheNextPage() {
        // Otherwise 100 events of a large stream read at once could have the last cut mid-attribute, validated as
        // "attributes construct error". Whole records only.
        world.addSegmented(7, StreamTypeNames.EVENTS, null, null, List.of(EVENT, EVENT, EVENT, EVENT, EVENT));

        final List<String> records = reader.readRecords(7, 0, 5, null, EVENT.length() * 3 - 5).records();

        assertThat(records).hasSize(2).allMatch(TestStreamReader::parses);
        // A single record larger than the limit is still returned (cut).
        assertThat(reader.readRecords(7, 0, 5, null, 40).records()).hasSize(1);
    }

    @Test
    void aStreamStroomCantReadSaysWhy() {
        world.addSegmented(7, StreamTypeNames.EVENTS, 3L, null, List.of(EVENT));
        world.errors.put(7L, List.of("You cannot view locked streams."));

        // A stream still being written says so, and what to do: otherwise an agent may make five calls retrying one
        // its processing hasn't finished writing.
        assertThatThrownBy(() -> reader.readRecords(7, 0, 1, null, 1000))
                .hasMessage("Stroom could not read stream 7: You cannot view locked streams. It is most likely still "
                            + "being written (locked) by the processing that makes it: wait_for_processing for that "
                            + "pipeline and its input streams, then read it again.");
        world.errors.put(7L, List.of("Something else went wrong."));
        assertThatThrownBy(() -> reader.readRecords(7, 0, 1, null, 1000))
                .hasMessage("Stroom could not read stream 7: Something else went wrong.");
    }

    @Test
    void aRawStreamStillBeingReceivedIsReadLaterNotWaitedForAsProcessing() {
        // A raw stream still being received must not be said to wait for "the processing that makes it", which there is
        // none of.
        world.addSegmented(7, StreamTypeNames.RAW_EVENTS, null, null, List.of("a,b"));
        world.errors.put(7L, List.of("Unable to find meta data for id=7 with valid status"));

        assertThatThrownBy(() -> reader.readRecords(7, 0, 1, null, 1000))
                .hasMessage("Stroom could not read stream 7: Unable to find meta data for id=7 with valid status It "
                            + "is still being received (locked): try again later, once it is written.")
                .message().doesNotContain("wait_for_processing");
    }

    @Test
    void aLockedStreamWhoseMetaCantBeFoundIsSaidAsAProcessingOutput() {
        // Nothing tells it was received: the wording it had before.
        world.errors.put(8L, List.of("You cannot view locked streams."));
        world.addSegmented(8, StreamTypeNames.EVENTS, 3L, null, List.of(EVENT));
        world.metas.remove(8L);

        assertThatThrownBy(() -> reader.readRecords(8, 0, 1, null, 1000))
                .hasMessageContaining("wait_for_processing");
    }

    @Test
    void aRawStreamIsReadWholeAsStoredEmojiAndAll() {
        // A survey of tweets would otherwise read a clean stream as records with <data ne="..."> in them, as each page
        // after an emoji starts early by one character per emoji. Read through the bytes, it can't.
        final String tweets = "<tweets>" + IntStream.range(0, 400)
                .mapToObj(n -> "<tweet><data name=\"id\" value=\"" + n + "\" /><data name=\"text\" value=\"look "
                               + "👀".repeat(n % 4) + " ❤️ şike " + n + "\" /></tweet>")
                .collect(Collectors.joining()) + "</tweets>\n";
        world.addRaw(1, tweets);

        final StreamReader.RawText text = reader.rawText(1, 10 * tweets.length());

        assertThat(text.text()).isEqualTo(tweets);
        assertThat(text.truncated()).isFalse();
    }

    @Test
    void aRawStreamReadUpToALimitIsCutAtALineEnd() {
        final String text = IntStream.range(0, 100).mapToObj(n -> "line " + n + "\n").collect(Collectors.joining());
        world.addRaw(7, text);

        final StreamReader.RawText head = reader.rawText(7, 300);

        assertThat(head.truncated()).isTrue();
        assertThat(text).startsWith(head.text());
        assertThat(head.text()).endsWith("\n").hasSizeLessThanOrEqualTo(300);
        assertThat(reader.rawText(7, 10_000)).isEqualTo(new StreamReader.RawText(text, false));
    }

    @Test
    void aChildStreamReadUpToALimitIsCutAtALineEnd() {
        // As a part's head is cut: a context's last line, cut at the limit, must not be read as a whole one.
        final String context = IntStream.range(0, 100).mapToObj(n -> "{\"host\": \"h" + n + "\"}\n")
                .collect(Collectors.joining());
        world.addRaw(7, "line\n");
        world.contexts.put(7L, context);

        final StreamReader.RawText cut = reader.childText(7, 0, StreamTypeNames.CONTEXT, 300).orElseThrow();

        assertThat(cut.truncated()).isTrue();
        assertThat(context).startsWith(cut.text());
        assertThat(cut.text()).endsWith("\n").hasSizeLessThanOrEqualTo(300);
        assertThat(reader.childText(7, 0, StreamTypeNames.CONTEXT, 10_000))
                .contains(new StreamReader.RawText(context, false));
    }

    @Test
    void aSampleWithNoFinalNewlineKeepsItsLastLine() {
        // A JSON array cut back to its last line end would fail to parse.
        final String array = "[{\"a\": 1},\n {\"a\": 2}]";
        world.addRaw(7, array);

        assertThat(reader.rawText(7, 10_000)).isEqualTo(new StreamReader.RawText(array, false));
    }

    @Test
    void aStreamStroomWontShowAsTextIsReadThroughItsBytes() {
        world.addRaw(7, "");
        world.bytes.put(7L, TestStreamCharsets.MIXED);

        final StreamReader.RawText text = reader.rawText(7, 1_000_000);

        assertThat(text.text()).contains("latin1 caf�").contains("cp1252 �q�");
        assertThat(text.truncated()).isFalse();
        assertThat(reader.charsetReport(7).get("undecodable_bytes")).isEqualTo(3);
    }

    @Test
    void theHeadOfAStreamStroomWontShowAsTextIsReadThroughItsBytesAndCut() {
        // Read through its bytes, as Stroom won't show it as text: the head is the start of
        // the stream decoded as a pipeline decodes it, said to be cut, and what was replaced is remembered.
        world.addRaw(9, "");
        final ByteArrayOutputStream lines = new ByteArrayOutputStream();
        for (int i = 0; i < 20; i++) {
            lines.writeBytes(TestStreamCharsets.MIXED);
            lines.write('\n');
        }
        world.bytes.put(9L, lines.toByteArray());

        final StreamReader.RawHead head = reader.readHead(9, 0, 2_000);

        assertThat(head.truncated()).isTrue();
        assertThat(head.text()).hasSizeLessThanOrEqualTo(2_000);
        assertThat(StreamCharsets.decode(lines.toByteArray(), "UTF-8", true).text()).startsWith(head.text());
        assertThat(head.parts()).isEqualTo(1);
        assertThat(reader.charsetReport(9)).isNotNull();
    }

    @Test
    void windowsAreReadSpreadToAPartsEndEachStartingOnALineItsNumberGiven() {
        // Otherwise only a 160 MB part's first 5,000,000 characters are surveyed, so kinds of event further in are
        // found only once the feed is processed.
        final StringBuilder text = new StringBuilder("n,kind\n");
        for (int n = 0; n < 2_000; n++) {
            text.append(n).append(',').append(n == 1_990 ? "rare" : "common").append('\n');
        }
        world.addRaw(12, "");
        world.bytes.put(12L, text.toString().getBytes(StandardCharsets.UTF_8));

        final List<StreamReader.Window> windows = reader.readWindows(12, 0, 2_000, 4, 300);

        assertThat(windows).hasSize(4);
        for (final StreamReader.Window window : windows) {
            assertThat(window.fromByte()).isGreaterThanOrEqualTo(2_000);
            assertThat(window.text()).as("whole lines").endsWith("\n").hasSizeLessThanOrEqualTo(300);
            // The line it starts with is the record its number says (line 0 is the header).
            final String firstLine = window.text().substring(0, window.text().indexOf('\n'));
            assertThat(firstLine).startsWith((window.firstLine() - 1) + ",");
        }
        assertThat(windows.getLast().text()).as("the last is the part's tail").endsWith("1999,common\n")
                .contains("1990,rare");
        assertThat(windows).extracting(StreamReader.Window::fromByte).isSorted();
    }

    @Test
    void windowsCloseTogetherStillReadThePartsTail() {
        // A window must not read as many bytes as its characters could take (four a character), past the next windows'
        // starts, which would be passed over, leaving the part's tail, the last window, never read.
        final StringBuilder text = new StringBuilder("n,kind\n");
        for (int n = 0; n < 400; n++) {
            text.append(n).append(',').append(n == 399 ? "rare" : "common").append('\n');
        }
        world.addRaw(15, "");
        world.bytes.put(15L, text.toString().getBytes(StandardCharsets.UTF_8));

        // Eight windows of 300 characters over the last ~3,000 bytes: closer together than four bytes a character.
        final List<StreamReader.Window> windows = reader.readWindows(15, 0, text.length() - 3_000, 8, 300);

        assertThat(windows).hasSize(8);
        assertThat(windows.getLast().text()).as("the last is the part's tail").endsWith("399,rare\n");
    }

    @Test
    void noWindowsAreReadOfAPartNoLongerThanItsHeadOrWhoseLineEndIsNotOneByte() {
        world.addRaw(13, "");
        world.bytes.put(13L, "a\nb\n".getBytes(StandardCharsets.UTF_8));
        assertThat(reader.readWindows(13, 0, 4, 4, 100)).isEmpty();

        world.addRaw(14, "");
        world.bytes.put(14L, "a,b\n1,2\n".repeat(100).getBytes(StandardCharsets.UTF_16LE));
        world.encodings.put(StreamWorld.FEED, "UTF-16LE");
        assertThat(reader.readWindows(14, 0, 10, 4, 100)).isEmpty();
    }

    @Test
    void aNewlineFreePartIsSampledAsWholeEventsNeverCutInsideAnEscape() {
        // A part one JSON array on one line (e.g. an OpenWebUI audit log) has no line end to cut back to, so its sample
        // would be cut at exactly the limit, inside a \\uXXXX escape, and every sampling tool refuse it as "isn't valid
        // JSON: Invalid \\uXXXX escape at character 99996". Sampled as a stream of events, the event too long to sample
        // is left out whole and the events after it are kept whole.
        final String big = OpenWebUiParts.part(150_000, OpenWebUiParts.ESCAPE_AT);
        final String small = OpenWebUiParts.part(2_000, -1);
        final String part = big.substring(0, big.length() - 1) + "," + small.substring(1, small.length() - 1) + ","
                            + small.substring(1);
        world.addRaw(9, part);

        final PartSampler.Sample sample = reader.samplePart(9, 0, new PartSampler.Limits(100_000,
                OpenWebUiParts.PART_READ));

        assertThat(ToolJson.loads(sample.text())).asList().hasSize(2);
        assertThat(sample.skipped().count()).isEqualTo(1);
        assertThat(sample.skipped().largest()).isEqualTo(big.length() - 2);
        assertThat(sample.skipped().path()).isEqualTo("message");
        assertThat(sample.whole()).isFalse();
    }

    @Test
    void aPartsHeadMayStillBeCutAtItsLimitAndSaysSo() {
        // readHead reads a part's first characters as they are (survey_feed's heads, read in windows further in):
        // a newline-free part is cut at the limit, and said to be, so its readers keep only the whole records
        // before the cut. A sample is read with samplePart, which never cuts an event.
        world.addRaw(9, OpenWebUiParts.part(150_000, OpenWebUiParts.ESCAPE_AT));

        final StreamReader.RawHead head = reader.readHead(9, 0, OpenWebUiParts.PART_READ);

        assertThat(head.truncated()).isTrue();
        assertThat(head.text()).hasSize(OpenWebUiParts.PART_READ);
    }

    @Test
    void aHeadReadsRecordsHoldingBinaryDataWholeWithItShortened() {
        // The first record holds a 3 MB image, past a survey's 2,000,000-character read, so the head holds no line end;
        // its records must still be read.
        final StringBuilder text = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            text.append("{\"chat_id\":\"c-").append(i).append("\",\"url\":\"")
                    .append(i % 2 == 0
                            ? "data:image/png;base64,iVBORw0KGgo" + base64Chars(3_000_000)
                            : "https://example.org/" + i)
                    .append("\"}\n");
        }
        world.addRaw(9, text.toString());

        final StreamReader.RawHead head = reader.readHead(9, 0, 2_000_000);

        assertThat(head.truncated()).isFalse();
        assertThat(head.text().lines().toList()).hasSize(6).first().asString()
                .startsWith("{\"chat_id\":\"c-0\",\"url\":\"data:image/png;base64,«binary:base64:image/png:2.3MB:");
        assertThat(BinaryText.originalLength(head.text())).isEqualTo(text.length());
    }

    @Test
    void aHeadOfBinaryDataPastItsReadingIsSaidToBeCut() {
        // Read no further than HEAD_READ_FACTOR times the characters asked for.
        world.addRaw(9, "{\"a\":\"" + base64Chars(200_000) + "\"}\n{\"b\":1}\n");

        final StreamReader.RawHead head = reader.readHead(9, 0, 10_000);

        // Cut as a newline-free head always was: said to be, its readers keeping only whole records.
        assertThat(head.truncated()).isTrue();
        assertThat(head.text()).startsWith("{\"a\":\"«binary:base64:").doesNotContain("\"b\"");
    }

    @Test
    void aSampleReadThroughItsBytesSaysWhatWasReplaced() {
        world.addRaw(7, "");
        world.bytes.put(7L, TestStreamCharsets.MIXED);

        final PartSampler.Sample sample = reader.samplePart(7, 0, new PartSampler.Limits(100_000, 1_000_000));

        assertThat(sample.text()).contains("latin1 caf�").contains("cp1252 �q�");
        assertThat(reader.charsetReport(7)).isEqualTo(StreamCharsets.decode(TestStreamCharsets.MIXED, "UTF-8",
                true).report());
    }

    @Test
    void aSampleCutShortByTheCallsTimeIsNotKept() {
        // Kept, a later call would be given only what one call had time to read.
        world.addRaw(7, "a=1\n".repeat(100_000));
        final PartSampler.Limits limits = new PartSampler.Limits(100_000, 1_000_000);

        final PartSampler.Sample first = ToolDeadline.run(Duration.ZERO, () -> reader.samplePart(7, 0, limits));

        assertThat(first.timedOut()).isTrue();
        assertThat(first.text().length()).isLessThan(400_000);
        final PartSampler.Sample again = reader.samplePart(7, 0, limits);
        assertThat(again).isNotSameAs(first);
        assertThat(again.timedOut()).isFalse();
        assertThat(again.text()).hasSize(400_000);
        assertThat(reader.samplePart(7, 0, limits)).as("kept, once read whole").isSameAs(again);
    }

    @Test
    void aSampleIsKeptAWhileForTheUser() {
        world.addRaw(7, "a=1\n");
        final PartSampler.Limits limits = new PartSampler.Limits(100_000, 1_000_000);

        final PartSampler.Sample first = reader.samplePart(7, 0, limits);
        world.bytes.put(7L, "a=2\n".getBytes(StandardCharsets.UTF_8));

        assertThat(reader.samplePart(7, 0, limits)).isSameAs(first);
        assertThat(reader.samplePart(7, 0, new PartSampler.Limits(100_000, 900_000)).text())
                .isEqualTo("a=2\n");
    }

    @Test
    void eachPartOfAStreamOfSeveralIsReadAsItsOwnHead() {
        // A stream of several files received at once has a part each: a survey reads each part's head.
        world.addRaw(11, "");
        world.parts.put(11L, List.of("first,part\n1,2\n".getBytes(Charset.forName("UTF-8")),
                "second,part\n3,4\n".getBytes(Charset.forName("UTF-8"))));

        final StreamReader.RawHead second = reader.readHead(11, 1, 1_000);

        assertThat(second).isEqualTo(new StreamReader.RawHead("second,part\n3,4\n", false, 2));
        assertThat(reader.rawText(11, 1_000).text()).isEqualTo("first,part\n1,2\n");
    }

    @Test
    void theFeedsOwnEncodingDecodesTheBytes() {
        final String text = "café “q”\n".repeat(50);
        world.addRaw(10, "");
        world.bytes.put(10L, text.getBytes(Charset.forName("windows-1252")));
        world.encodings.put(StreamWorld.FEED, "windows-1252");

        assertThat(reader.rawText(10, 100_000).text()).isEqualTo(text);
        assertThat(reader.charsetReport(10)).isNull();
    }

    @Test
    void aRawStreamsTextIsKeptAWhileForEachUser() {
        final AtomicLong now = new AtomicLong(1_000);
        final StreamReader cached = new StreamReader(() -> world.metaService, () -> world.dataService,
                () -> world.store, () -> world.feedProperties, () -> world.securityContext, now::get);
        world.addRaw(7, "a\nb\n");

        cached.cachedRawText(7, 100);
        cached.cachedRawText(7, 100);
        // Otherwise a hundred attempts at a mapping would each read the same sample from Stroom again.
        Mockito.verify(world.store, Mockito.times(1)).openSource(7L);

        now.addAndGet(StreamReader.SAMPLE_TTL_MS + 1);
        cached.cachedRawText(7, 100);
        Mockito.verify(world.store, Mockito.times(2)).openSource(7L);
    }

    @Test
    void aTextOverTheCacheCapIsNotKeptAndKeepsTheOthers() {
        // Before, one text over the cap flushed every other and was kept anyway, over the cap.
        final StreamReader cached = new StreamReader(() -> world.metaService, () -> world.dataService,
                () -> world.store, () -> world.feedProperties, () -> world.securityContext, () -> 1_000L, 10);
        world.addRaw(7, "a\nb\n");
        world.addRaw(8, "0123456789abcdef\n");

        cached.cachedRawText(7, 100);
        assertThat(cached.cachedRawText(8, 100).text()).isEqualTo("0123456789abcdef\n");
        cached.cachedRawText(7, 100);
        cached.cachedRawText(8, 100);

        // 7 is still kept, 8 never was.
        Mockito.verify(world.store, Mockito.times(1)).openSource(7L);
        Mockito.verify(world.store, Mockito.times(2)).openSource(8L);
    }

    @Test
    void noStreamsTextIsReadWithoutTheViewDataPermission() throws Exception {
        // The stream store opened directly checks the feed, not View Data, which the data viewer needs, so Error
        // streams and a build's sample head would be read without it.
        world.addRaw(7, "a\nb\n");
        assertThat(reader.cachedRawText(7, 100).text()).isEqualTo("a\nb\n");
        Mockito.when(world.securityContext.hasAppPermission(AppPermission.VIEW_DATA_PERMISSION)).thenReturn(false);

        assertThatThrownBy(() -> reader.readHead(7, 0, 100))
                .isInstanceOf(StreamReader.StreamReadException.class)
                .hasMessage("Stream 7's text can't be read: you don't have permission to view data (View Data), "
                            + "which reading a stream's text needs, as the data viewer does.");
        // Not from the cache either: the permission may have been taken away since.
        assertThatThrownBy(() -> reader.cachedRawText(7, 100)).isInstanceOf(StreamReader.StreamReadException.class);
        assertThatThrownBy(() -> reader.errorStreamText(7, 100)).isInstanceOf(StreamReader.StreamReadException.class);
        assertThatThrownBy(() -> StreamReader.errorStreamText(world.store, () -> false, 7, 100))
                .isInstanceOf(StreamReader.StreamReadException.class);
        Mockito.verify(world.store, Mockito.times(1)).openSource(7L);
    }

    @Test
    void aRawStreamHeldAsOneRecordIsSplitIntoItsRecords() {
        // Reads of records 200, 450, 700 and 950 of a 1,000-fragment sample must not each return its first four, as
        // Stroom holds a raw stream as one record.
        final List<String> lines = IntStream.range(0, 1000)
                .mapToObj(n -> "<Event xmlns=\"urn:win\"><Id>" + n + "</Id></Event>")
                .toList();
        world.addRaw(7, String.join("\n", lines) + "\n");

        final Map<String, Object> read = reader.splitRaw(7, 450, 2, 60_000);

        // As in the stream.
        assertThat(read.get("records")).isEqualTo(lines.subList(450, 452));
        assertThat(read.get("total_records")).isEqualTo(1000);
        assertThat((String) read.get("records_are")).contains("xml fragments");
        final Map<String, Object> past = reader.splitRaw(7, 1000, 2, 60_000);
        assertThat(past.get("records")).isEqualTo(List.of());
        assertThat((String) past.get("hint")).contains("past the end");
    }

    @Test
    void aRecordPastTheTextReadIsReadThroughThePart() {
        final List<String> lines = IntStream.range(0, 30_000)
                .mapToObj(n -> "<Event xmlns=\"urn:win\"><Id>" + n + "</Id></Event>")
                .toList();
        world.addRaw(7, String.join("\n", lines) + "\n");

        final Map<String, Object> deep = reader.splitRaw(7, 29_000, 2, 60_000);

        assertThat(deep.get("records")).isEqualTo(lines.subList(29_000, 29_002));
        // Read only as far as the records wanted: how many there are isn't known.
        assertThat(deep.get("total_records")).isNull();
        assertThat((String) deep.get("records_are")).contains("read through part 0");
        final Map<String, Object> past = reader.splitRaw(7, 31_000, 2, 60_000);
        assertThat(past.get("records")).isEqualTo(List.of());
        assertThat(past.get("total_records")).isEqualTo(30_000L);
        assertThat((String) past.get("hint")).contains("past the end");
    }

    @Test
    void aLeefRecordPastTheTextReadIsReadThroughThePart() {
        // LEEF is a record a line, as CEF is.
        final List<String> lines = IntStream.range(0, 30_000)
                .mapToObj(n -> "LEEF:2.0|Acme|Gateway|1.0|login|^|usrName=user" + n + "^src=10.0.0.1")
                .toList();
        world.addRaw(7, String.join("\n", lines) + "\n");

        final Map<String, Object> deep = reader.splitRaw(7, 29_000, 2, 60_000);

        assertThat(deep.get("records")).isEqualTo(lines.subList(29_000, 29_002));
        assertThat((String) deep.get("records_are")).contains("read through part 0");
    }

    @Test
    void recordsAtSeveralIndexesAreThoseSplitRawGivesEachOfThemTheHeadSplitOnce() {
        // A catalogue's example records must not each split the same part again.
        final List<String> lines = IntStream.range(0, 1000)
                .mapToObj(n -> "<Event xmlns=\"urn:win\"><Id>" + n + "</Id></Event>")
                .toList();
        world.addRaw(7, String.join("\n", lines) + "\n");
        world.addRaw(8, "[{\"a\": 1},\n {\"a\": 2},\n {\"a\": 3}]");
        world.addRaw(9, "time,user\n2026-09-28T10:00:00,alice\n2026-09-28T10:05:00,bob\n");
        world.addRaw(10, "just one line of text");
        final StreamReader spied = Mockito.spy(reader);

        final List<Long> indexes = List.of(0L, 450L, 999L, 1000L);
        final Map<Long, Map<String, Object>> each = spied.splitRawEach(7, 0, indexes, 60_000);

        for (final long index : indexes) {
            assertThat(each.get(index)).as("record %s", index).isEqualTo(reader.splitRaw(7, (int) index, 1, 60_000));
        }
        Mockito.verify(spied, Mockito.times(1)).head(7L, 0);
        assertThat(spied.splitRawEach(8, 0, List.of(2L, 0L), 60_000))
                .containsExactly(Map.entry(0L, reader.splitRaw(8, 0, 1, 60_000)),
                        Map.entry(2L, reader.splitRaw(8, 2, 1, 60_000)));
        assertThat(spied.splitRawEach(9, 0, List.of(1L), 60_000).get(1L))
                .isEqualTo(reader.splitRaw(9, 1, 1, 60_000)).containsEntry("header", "time,user");
        assertThat(reader.splitRawEach(10, 0, List.of(0L), 60_000)).isNull();
    }

    @Test
    void recordsPastTheHeadAtSeveralIndexesAreReadThroughThePartOnce() {
        final List<String> lines = IntStream.range(0, 30_000)
                .mapToObj(n -> "<Event xmlns=\"urn:win\"><Id>" + n + "</Id></Event>")
                .toList();
        world.addRaw(7, String.join("\n", lines) + "\n");
        // The head read, as the probe's parts are, before the records past it.
        reader.cachedRawText(7, 0, StreamReader.MAX_SAMPLE_CHARS);
        Mockito.clearInvocations(world.store);

        final Map<Long, Map<String, Object>> each = reader.splitRawEach(7, 0, List.of(29_500L, 5L, 29_000L,
                31_000L), 60_000);

        assertThat(each.get(5L).get("records")).isEqualTo(List.of(lines.get(5)));
        assertThat(each.get(29_000L).get("records")).isEqualTo(List.of(lines.get(29_000)));
        assertThat(each.get(29_500L).get("records")).isEqualTo(List.of(lines.get(29_500)));
        assertThat(each.get(31_000L).get("records")).isEqualTo(List.of());
        assertThat(each.get(31_000L).get("total_records")).isEqualTo(30_000L);
        assertThat(each.get(29_000L).get("records")).isEqualTo(reader.splitRaw(7, 29_000, 1, 60_000).get(
                "records"));
        // Once through for the three past the head; once more for the single read compared.
        Mockito.verify(world.store, Mockito.times(2)).openSource(7L);
    }

    @Test
    void recordsSplitFromAContainerSayTheContainer() {
        // A JSON array's records read back bare, as JSON lines; the container lets them be written back.
        world.addRaw(7, "[{\"a\": 1},\n {\"a\": 2},\n {\"a\": 3}]");
        world.addRaw(8, "{\"Records\": [{\"a\": 1}, {\"a\": 2}], \"next\": null}");
        world.addRaw(9, "<Events xmlns=\"urn:e\">\n<Event><Id>1</Id></Event>\n<Event><Id>2</Id></Event>\n</Events>");
        world.addRaw(10, "{\"a\": 1}\n{\"a\": 2}\n");

        assertThat(reader.splitRaw(7, 1, 1, 60_000)).containsEntry(StreamReader.CONTAINER, "[{records}]")
                .containsEntry("records", List.of("{\"a\": 2}"));
        assertThat(reader.splitRaw(8, 0, 1, 60_000)).containsEntry(StreamReader.CONTAINER,
                "{\"Records\": [{records}]}");
        assertThat(reader.splitRaw(9, 0, 1, 60_000)).containsEntry(StreamReader.CONTAINER,
                "<Events xmlns=\"urn:e\">\n{records}\n</Events>");
        assertThat(reader.splitRaw(10, 0, 1, 60_000)).doesNotContainKey(StreamReader.CONTAINER);
    }

    @Test
    void aStreamOfOneRecordIsNotSplit() {
        world.addRaw(7, "just one line of text");

        assertThat(reader.splitRaw(7, 0, 5, 60_000)).isNull();
    }

    @Test
    void aDelimitedStreamsHeaderComesBackWithItsRecords() {
        // The header line must not be dropped from the records and given nowhere.
        world.addRaw(1, "time,user,host\n2026-09-28T10:00:00,alice,ws01\n2026-09-28T10:05:00,bob,ws02\n");

        final Map<String, Object> out = reader.splitRaw(1, 0, 5, 10_000);

        assertThat(out.get("header")).isEqualTo("time,user,host");
        assertThat(out.get("records")).isEqualTo(List.of("2026-09-28T10:00:00,alice,ws01",
                "2026-09-28T10:05:00,bob,ws02"));
        assertThat((String) out.get("records_are")).contains("is header");
    }

    @Test
    void theAttributesARawStreamCarriesAreItsReceiptHeaders() {
        world.addRaw(7, "x");
        world.headers.put(7L, "Feed:ACME\nRemoteAddress: 10.0.0.1\nnot a header\n");

        final Map<String, Object> attributes = reader.streamAttributes(7);

        assertThat(attributes.get("attributes")).isEqualTo(Map.of("Feed", "ACME", "RemoteAddress", "10.0.0.1"));
        assertThat(attributes.get("stream_id")).isEqualTo(7L);
    }

    @Test
    void aStreamThatIsntThereIsSaid() {
        assertThatThrownBy(() -> reader.meta(99)).hasMessage("No stream with id 99");
    }

    private static boolean parses(final String xml) {
        try {
            StreamSummaries.documentBuilder().parse(new InputSource(new StringReader(xml)));
            return true;
        } catch (final Exception e) {
            return false;
        }
    }

    // So many characters of base64 of random bytes.
    private static String base64Chars(final int chars) {
        final byte[] bytes = new byte[chars / 4 * 3];
        new Random(1203).nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
