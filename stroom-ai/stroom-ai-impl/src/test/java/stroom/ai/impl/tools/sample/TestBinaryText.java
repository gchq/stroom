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

package stroom.ai.impl.tools.sample;

import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// The detector of binary data written as text, as the tools read records for analysis (decided by the user
/// 2026-12-03): each format, its thresholds, near misses, and what is never touched.
class TestBinaryText {

    private static final byte[] PNG = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0};
    private static final byte[] GIF = "GIF89a".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] PDF = "%PDF-1.7".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ZIP = {0x50, 0x4B, 0x03, 0x04};
    private static final byte[] GZIP = {0x1F, (byte) 0x8B, 0x08, 0x00};
    private static final byte[] ZLIB = {0x78, (byte) 0x9C};
    private static final byte[] EXE = {0x4D, 0x5A, (byte) 0x90, 0x00};
    private static final Pattern PLACEHOLDER = Pattern.compile("«binary:([^:»]+):([^:»]+):([^:»]+):(\\d+)chars»");

    @Test
    void aDataUriIsShortenedWhateverItsLengthItsHeaderKept() {
        final String big = "data:image/png;base64," + base64(PNG, 3_000_000);
        final String shortened = BinaryText.shorten(big);
        assertThat(shortened).startsWith("data:image/png;base64,«binary:base64:image/png:3.0MB:")
                .endsWith("chars»").hasSizeLessThan(100);
        assertThat(BinaryText.originalLength(shortened)).isEqualTo(big.length());

        // Short, and not base64: still shortened, its media type as the header says.
        assertThat(BinaryText.shorten("{\"icon\": \"data:image/svg+xml,%3Csvg%3E%3C/svg%3E\"}"))
                .isEqualTo("{\"icon\": \"data:image/svg+xml,«binary:data-uri:image/svg+xml:19B:19chars»\"}");
        assertThat(BinaryText.shorten("x data:;base64,iVBORw0KGgo= y"))
                .isEqualTo("x data:;base64,«binary:base64:image/png:8B:12chars» y");
    }

    @Test
    void eachFileSignatureIsTold() {
        final Map<byte[], String> media = Map.of(PNG, "image/png", JPEG, "image/jpeg", GIF, "image/gif", PDF,
                "application/pdf", ZIP, "application/zip", GZIP, "application/gzip", ZLIB, "application/zlib", EXE,
                "application/x-msdownload");
        media.forEach((start, type) -> {
            assertThat(said(BinaryText.shorten(" " + base64(start, 3000) + " "))).as(type).containsEntry(2, type);
            assertThat(said(BinaryText.shorten(" " + hex(start, 3000) + " "))).as(type).containsEntry(2, type);
        });
        // The base64 starts the XSLT's leave-out label reads are the signatures encoded.
        BinaryText.BASE64_STARTS.forEach((start, type) -> assertThat(media.entrySet().stream()
                .filter(entry -> entry.getValue().equals(type))
                .map(entry -> base64(entry.getKey(), 3000))
                .findFirst()).as(type).hasValueSatisfying(encoded -> assertThat(encoded).startsWith(start)));
        assertThat(said(BinaryText.shorten(" " + base64(new byte[]{1, 2, 3}, 3000) + " "))).containsEntry(2,
                "unknown");
    }

    @Test
    void base64AndBase64UrlRunsFromTheThresholdAreShortened() {
        final String atThreshold = base64Chars(BinaryText.MIN_RUN);
        final String under = base64Chars(BinaryText.MIN_RUN - 4);
        assertThat(BinaryText.shorten("a " + atThreshold + " b")).matches("a «binary:base64:unknown:768B:1024chars» b");
        assertThat(BinaryText.shorten("a " + under + " b")).isEqualTo("a " + under + " b");

        final String url = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes(3000));
        assertThat(said(BinaryText.shorten("t=" + url + "&x=1"))).containsEntry(1, "base64url");
        // Padded, and a run's padding valid only at its end.
        final String padded = Base64.getEncoder().encodeToString(bytes(2000));
        assertThat(padded).endsWith("=");
        assertThat(BinaryText.shorten("\"" + padded + "\"")).matches("\"«binary:base64:[^»]+»\"");
        assertThat(BinaryText.shorten("\"" + padded + "==\"")).isEqualTo("\"" + padded + "==\"");
    }

    @Test
    void aUrlEncodedBase64RunInAFormBodyIsShortened() {
        final String body = "name=Alice+Smith&file=" + Base64.getEncoder().encodeToString(bytes(3000))
                .replace("+", "%2B").replace("/", "%2F").replace("=", "%3D") + "&note=x";
        final String shortened = BinaryText.shorten(body);
        assertThat(shortened).startsWith("name=Alice+Smith&file=«binary:base64-urlencoded:unknown:3.0KB:")
                .endsWith("chars»&note=x");
        assertThat(BinaryText.originalLength(shortened)).isEqualTo(body.length());
    }

    @Test
    void mimeWrappedBase64IsShortenedWhetherItsLineEndsAreRealOrEscaped() {
        final String wrapped = Base64.getMimeEncoder().encodeToString(withStart(PDF, 3000));
        assertThat(said(BinaryText.shorten("Content:\r\n" + wrapped + "\r\n--end"))).containsEntry(1, "base64-mime")
                .containsEntry(2, "application/pdf");
        final String escaped = wrapped.replace("\r\n", "\\r\\n");
        final String json = "{\"att\":\"" + escaped + "\"}";
        assertThat(BinaryText.shorten(json)).startsWith("{\"att\":\"«binary:base64-mime:application/pdf:")
                .endsWith("»\"}");
        final String lf64 = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(withStart(PNG, 3000));
        assertThat(said(BinaryText.shorten(lf64))).containsEntry(1, "base64-mime").containsEntry(2, "image/png");
    }

    @Test
    void hexRunsPlainPrefixedAndPairedAreShortened() {
        assertThat(said(BinaryText.shorten("blob " + hex(GZIP, 2000) + " end"))).containsEntry(1, "hex")
                .containsEntry(2, "application/gzip").containsEntry(3, "2.0KB");
        assertThat(BinaryText.shorten("v=0x" + hex(PNG, 2000) + ";"))
                .startsWith("v=«binary:hex:image/png:2.0KB:4002chars»;");
        final String paired = String.join(":", HexFormat.of().formatHex(withStart(JPEG, 600)).split("(?<=\\G..)"));
        assertThat(said(BinaryText.shorten("[" + paired + "]"))).containsEntry(1, "hex")
                .containsEntry(2, "image/jpeg").containsEntry(3, "600B");
        final String spaced = String.join(" ", HexFormat.of().formatHex(bytes(600)).split("(?<=\\G..)"));
        assertThat(said(BinaryText.shorten(spaced))).containsEntry(1, "hex");
        // A separator that changes is no run of pairs.
        final String[] pairs = HexFormat.of().formatHex(bytes(600)).split("(?<=\\G..)");
        final StringBuilder mixed = new StringBuilder(pairs[0]);
        for (int i = 1; i < pairs.length; i++) {
            mixed.append(i % 2 == 0
                    ? ' '
                    : ':').append(pairs[i]);
        }
        assertThat(BinaryText.shorten(mixed.toString())).doesNotContain("«");
    }

    @Test
    void escapedByteRunsAreShortened() {
        final StringBuilder x = new StringBuilder();
        final StringBuilder octal = new StringBuilder();
        final StringBuilder u = new StringBuilder();
        for (final byte b : withStart(PNG, 400)) {
            x.append(String.format("\\x%02x", b & 0xFF));
            octal.append(String.format("\\%03o", b & 0xFF));
            u.append(String.format("\\u%04x", b & 0xFF));
        }
        assertThat(said(BinaryText.shorten("b'" + x + "'"))).containsEntry(1, "escaped-bytes")
                .containsEntry(2, "image/png").containsEntry(3, "400B");
        assertThat(said(BinaryText.shorten(octal.toString()))).containsEntry(2, "image/png");
        assertThat(said(BinaryText.shorten(u.toString()))).containsEntry(2, "image/png");
        // As JSON escapes them, the backslash doubled.
        assertThat(said(BinaryText.shorten(x.toString().replace("\\", "\\\\")))).containsEntry(2, "image/png");
        // Too few.
        final String few = x.substring(0, 4 * 200);
        assertThat(BinaryText.shorten(few)).isEqualTo(few);
        // Escaped text whose characters are past a byte is no byte run: escaped non-Latin text is left alone.
        final String cjk = "\\u4e2d\\u6587".repeat(200);
        assertThat(BinaryText.shorten(cjk)).isEqualTo(cjk);
    }

    @Test
    void aJsonByteArrayIsShortenedToAStringSoTheJsonStillReads() throws IOException {
        final StringBuilder array = new StringBuilder("[");
        for (final byte b : withStart(PNG, 400)) {
            array.append(array.length() > 1
                    ? ","
                    : "").append(b & 0xFF);
        }
        array.append(']');
        final String buffer = "{\"type\":\"Buffer\",\"data\":" + array + "}";
        final String shortened = BinaryText.shorten(buffer);
        assertThat(shortened).startsWith("{\"type\":\"Buffer\",\"data\":\"«binary:byte-array:image/png:400B:")
                .endsWith("chars»\"}");
        assertThat(JsonUtil.readValue(shortened, Map.class)).containsKey("data");
        // Inside a JSON string (JSON written as a string's text): its quotes escaped.
        final String held = "{\"body\":\"{\\\"data\\\":" + array + "}\"}";
        final String heldShort = BinaryText.shorten(held);
        assertThat(heldShort).startsWith("{\"body\":\"{\\\"data\\\":\\\"«binary:byte-array");
        final Map<?, ?> outer = JsonUtil.readValue(heldShort, Map.class);
        assertThat(JsonUtil.readValue((String) outer.get("body"), Map.class)).containsKey("data");
        // Numbers past a byte, or too few: no byte array.
        final String big = "[" + "1000,".repeat(400) + "1]";
        assertThat(BinaryText.shorten(big)).isEqualTo(big);
        final String few = "[" + "1,".repeat(30) + "2]";
        assertThat(BinaryText.shorten(few)).isEqualTo(few);
    }

    @Test
    void pemBlocksAreShortenedAndAPrivateKeyAlwaysWhateverItsLength() {
        final String cert = "-----BEGIN CERTIFICATE-----\nMIIB" + "A".repeat(60) + "\n-----END CERTIFICATE-----";
        assertThat(BinaryText.shorten("cert=" + cert)).isEqualTo("cert=«pem:CERTIFICATE:" + cert.length()
                                                                  + "chars»");
        final String key = "-----BEGIN RSA PRIVATE KEY-----\\nMIIEow\\n-----END RSA PRIVATE KEY-----";
        assertThat(BinaryText.shorten("{\"k\":\"" + key + "\"}")).isEqualTo("{\"k\":\"«private-key:PEM»\"}");
        assertThat(BinaryText.shorten("-----BEGIN PRIVATE KEY-----x-----END PRIVATE KEY-----"))
                .isEqualTo(BinaryText.PRIVATE_KEY_PLACEHOLDER);
        // An unclosed block is left alone.
        final String open = "-----BEGIN CERTIFICATE-----\nMIIB";
        assertThat(BinaryText.shorten(open)).isEqualTo(open);
    }

    @Test
    void aMultipartBodysBinaryPartsAreShortenedItsHeadersAndTextPartsKept() {
        final String png = new String(withStart(PNG, 2000), StandardCharsets.ISO_8859_1);
        final String body = "--XyZ\r\nContent-Disposition: form-data; name=\"comment\"\r\n\r\nhello there\r\n"
                            + "--XyZ\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.png\"\r\n"
                            + "Content-Type: image/png\r\n\r\n" + png + "\r\n"
                            + "--XyZ\r\nContent-Disposition: form-data; name=\"doc\"\r\nContent-Type: "
                            + "application/octet-stream\r\nContent-Transfer-Encoding: base64\r\n\r\n"
                            + Base64.getEncoder().encodeToString(withStart(PDF, 300)) + "\r\n--XyZ--\r\n";
        final String shortened = BinaryText.shorten(body);
        assertThat(shortened).contains("name=\"comment\"\r\n\r\nhello there\r\n--XyZ")
                .contains("filename=\"a.png\"\r\nContent-Type: image/png\r\n\r\n«binary:part:image/png:2.0KB:2000chars»"
                          + "\r\n--XyZ")
                .contains("Content-Transfer-Encoding: base64\r\n\r\n«binary:base64:application/pdf:300B:")
                .endsWith("\r\n--XyZ--\r\n");
        // As a JSON value holds it, its line ends escaped.
        final String json = JsonUtil.writeValueAsString(Map.of("body", body.replace(png, "text")), false);
        assertThat(BinaryText.shorten(json)).contains("«binary:base64:application/pdf:300B:")
                .contains("hello there");
    }

    @Test
    void hashesGuidsIdsJwtsProseAndUrlsAreNeverTouched() {
        final List<String> kept = new ArrayList<>(List.of(
                "sha512=" + "ab12".repeat(32),
                "id=" + UUID.randomUUID(),
                "token=" + jwt(),
                "token=" + jwt().substring(0, 40) + Base64.getUrlEncoder().withoutPadding()
                        .encodeToString(("{\"sub\":\"" + "x".repeat(2000) + "\"}").getBytes(StandardCharsets.UTF_8)),
                "The quick brown fox jumps over the lazy dog. ".repeat(100),
                "url=https://example.org/a/b?" + "q=1&".repeat(400),
                "-".repeat(3000),
                "0".repeat(3000),
                "aaaa".repeat(800),
                "Ab1".repeat(800),
                "\\u00e9" + "x".repeat(5000),
                "0123456789".repeat(200),
                "metadata:abc,def ghi",
                "data: something, else"));
        // base64 of JSON (eyJ...), and base64 and base64url characters mixed.
        kept.add(Base64.getEncoder().encodeToString(("{\"a\":\"" + "y".repeat(3000) + "\"}")
                .getBytes(StandardCharsets.UTF_8)));
        kept.add(base64Chars(800) + "+-_/" + base64Chars(800));
        for (final String text : kept) {
            assertThat(BinaryText.shorten(text)).as(text.substring(0, Math.min(60, text.length()))).isEqualTo(text);
        }
        assertThat(BinaryText.shorten(null)).isNull();
        assertThat(BinaryText.shorten("")).isEmpty();
    }

    @Test
    void aValueIsBinaryWhenMostOfItIsSaidWithItsMediaTypeAndSize() {
        assertThat(BinaryText.binarySaid("data:image/png;base64," + base64(PNG, 4_600_000)))
                .hasValue("image/png, 4.6 MB");
        assertThat(BinaryText.binarySaid(BinaryText.shorten("data:image/png;base64," + base64(PNG, 4_600_000))))
                .hasValue("image/png, 4.6 MB");
        assertThat(BinaryText.binarySaid(base64(new byte[]{1, 2}, 2000))).hasValue("binary, 2.0 KB");
        // Mostly prose, a small image in it: not binary.
        assertThat(BinaryText.binarySaid("words ".repeat(2000) + base64(PNG, 1000))).isEmpty();
        assertThat(BinaryText.binarySaid("just text")).isEmpty();
        assertThat(BinaryText.binarySaid(null)).isEmpty();
    }

    @Test
    void theOriginalLengthCountsEachPlaceholderAsWhatItStandsFor() {
        final String text = "a " + base64(PNG, 5000) + " b " + hex(PDF, 3000) + " -----BEGIN X-----y-----END X-----";
        final String shortened = BinaryText.shorten(text);
        assertThat(BinaryText.isShortened(shortened)).isTrue();
        assertThat(BinaryText.isShortened(text)).isFalse();
        assertThat(BinaryText.originalLength(shortened)).isEqualTo(text.length());
        assertThat(BinaryText.originalLength("plain")).isEqualTo(5);
        assertThat(BinaryText.originalLength(null)).isZero();
    }

    @Test
    void readingRunsAsTheyGoByGivesTheirPlaceholdersAndKeepsTheRest() throws IOException {
        final String uri = "data:image/png;base64," + base64(PNG, 3_000_000);
        final String text = "{\"a\":1,\"url\":\"" + uri + "\"}\n{\"a\":2,\"hex\":\"" + hex(ZIP, 5000) + "\"}\n"
                            + "{\"a\":3,\"short\":\"" + base64Chars(100) + "\",\"jwt\":\"" + jwt() + "\"}\n";
        final String read = readAll(BinaryText.shortenRuns(new StringReader(text)));
        assertThat(read).hasSizeLessThan(600);
        // As shortening the whole text gives.
        assertThat(read).isEqualTo(BinaryText.shorten(text));
        assertThat(said(read)).containsEntry(2, "image/png");
        assertThat(read).contains("«binary:hex:application/zip:5.0KB:10000chars»", jwt(), base64Chars(100));
        // A text without runs reads as it is.
        final String plain = "a=1 b=2\nwords and words\n";
        assertThat(readAll(BinaryText.shortenRuns(new StringReader(plain)))).isEqualTo(plain);
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    void shorteningIsLinearOnLargeTexts() {
        final StringBuilder text = new StringBuilder();
        for (int i = 0; i < 2000; i++) {
            text.append("{\"n\":").append(i).append(",\"v\":\"").append(base64Chars(900)).append("\",\"a\":[1,2,3],")
                    .append("\"h\":\"").append("ab".repeat(400)).append("\"}\n");
        }
        text.append("[").append("12,".repeat(500_000)).append("1]");
        final String shortened = BinaryText.shorten(text.toString());
        assertThat(shortened).contains("«binary:byte-array");
        assertThat(BinaryText.shorten(base64(PNG, 20_000_000))).startsWith("«binary:base64:image/png:20.0MB:");
    }

    // The groups of the first binary placeholder: 1 its encoding, 2 its media type, 3 its size, 4 its characters.
    private static Map<Integer, String> said(final String text) {
        final Matcher found = PLACEHOLDER.matcher(text);
        assertThat(found.find()).as("a placeholder in %s", text.substring(0, Math.min(200, text.length()))).isTrue();
        return Map.of(1, found.group(1), 2, found.group(2), 3, found.group(3), 4, found.group(4));
    }

    private static String base64(final byte[] start, final int size) {
        return Base64.getEncoder().encodeToString(withStart(start, size));
    }

    private static String hex(final byte[] start, final int size) {
        return HexFormat.of().formatHex(withStart(start, size));
    }

    private static byte[] withStart(final byte[] start, final int size) {
        final byte[] out = bytes(size);
        System.arraycopy(start, 0, out, 0, Math.min(start.length, size));
        return out;
    }

    private static byte[] bytes(final int size) {
        final byte[] out = new byte[size];
        new Random(1203).nextBytes(out);
        return out;
    }

    // So many base64 characters (a multiple of four), unpadded.
    private static String base64Chars(final int chars) {
        return Base64.getEncoder().encodeToString(bytes(chars / 4 * 3)).substring(0, chars);
    }

    private static String jwt() {
        final Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        return encoder.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8)) + "."
               + encoder.encodeToString("{\"sub\":\"alice\",\"iat\":1764750000}".getBytes(StandardCharsets.UTF_8))
               + "." + encoder.encodeToString(bytes(32));
    }

    private static String readAll(final Reader reader) throws IOException {
        final StringWriter out = new StringWriter();
        reader.transferTo(out);
        return out.toString();
    }
}
