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

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Binary data written as text in a record (a data URI, a base64 or hex run, escaped bytes, a JSON byte array, a PEM
/// block, a multipart body's file), as Stroom AI reads records for analysis (decided by the user 2026-12-03): each is
/// replaced by a placeholder that keeps what it is and how long it was, so a record holding a multi-megabyte image
/// is read (its other fields seen) rather than left out whole, and no conversation holds the bytes. The pipeline's
/// data is never changed: only what the tools read.
///
/// Detected by format, never by source, each where it is written:
///
/// * a **data URI** (`data:<media>[;…],<payload>`), any length: its payload replaced, its header kept;
/// * a run of **base64** or **base64url** (a URL-encoded one too, `%2B`, `%2F`, `%3D`) of [#MIN_RUN] characters or
///   more, of two kinds of character at least, its length and padding valid; one starting `eyJ` (JSON in base64, a
///   JWT) is left alone;
/// * **MIME-wrapped base64**: equal lines of 64 or 76 characters, [#MIN_RUN] characters in all;
/// * a run of **hex**, plain or `0x`, of [#MIN_RUN] characters or more (letters and digits both), or byte pairs
///   parted by one repeated separator (`89 50 4e`, `89:50:4e`);
/// * **escaped bytes** (a backslash then `xNN`, `uNNNN` or `NNN`, the backslash doubled or not), [#MIN_RUN]
///   characters or more;
/// * a **JSON byte array** of numbers 0 to 255 (a Node `{"type":"Buffer","data":[...]}` too), [#MIN_RUN] characters
///   or more, replaced by a string so the JSON still reads;
/// * a **PEM block** (`-----BEGIN X-----` to `-----END X-----`), any length; a private key always, as
///   [#PRIVATE_KEY_PLACEHOLDER], whatever else is asked;
/// * a **multipart/form-data** body's binary parts: the content of a part that is not text (by its Content-Type,
///   Content-Transfer-Encoding or characters), its part headers and field names kept.
///
/// A placeholder reads `«binary:<encoding>:<media type>:<decoded size>:<characters>chars»` (`«binary:base64:image/png:
/// 4.6MB:6370048chars»`), `«pem:<label>:<characters>chars»` or `«private-key:PEM»`: no white space or separator a
/// format parts its values by, no quote or backslash, so a JSON string, an XML text, a CSV field or a key=value
/// value still reads as one value. The media type is the data URI's own, else told by the decoded bytes' file
/// signature (PNG, JPEG, GIF, PDF, zip and Office, gzip, zlib, Windows executable), else `unknown`. Hashes, GUIDs
/// and ids are shorter than [#MIN_RUN]; prose has white space between its words; neither is ever touched.
public final class BinaryText {

    /// The fewest characters of a run of encoded bytes that is shortened.
    public static final int MIN_RUN = 1024;
    /// The most characters of one record a sample holds, its runs replaced as they go by ([Runs]), to shorten the
    /// rest of its binary data once it ends: a record still longer is read through and left out, as one too long to
    /// sample always was.
    public static final int HELD_MOST = 8_000_000;
    /// What a private key, PEM, is always replaced by.
    public static final String PRIVATE_KEY_PLACEHOLDER = "«private-key:PEM»";
    /// The base64 text a value of each media type starts with (its file signature, encoded), for what reads a
    /// value's start without decoding it: the order they are tried.
    public static final Map<String, String> BASE64_STARTS = base64Starts();

    private static final String DATA = "data:";
    // A data URI's media type, read from its start; a data URI naming none is text/plain (RFC 2397).
    private static final Pattern DATA_MEDIA = Pattern.compile("^data:([^;,]+)[;,]");
    private static final String DATA_DEFAULT_MEDIA = "text/plain";
    private static final int MEDIA_READ = 200;
    private static final char OPEN = '«';
    private static final char CLOSE = '»';
    private static final String UNKNOWN = "unknown";
    // A placeholder, its characters (group 1 or 2) where it keeps them.
    private static final Pattern PLACEHOLDER = Pattern.compile(
            "«(?:binary:[^«»:]+:[^«»:]+:[^«»:]+:(\\d+)chars|pem:[^«»:]+:(\\d+)chars|private-key:PEM)»");
    private static final Pattern BINARY_PLACEHOLDER = Pattern.compile(
            "«binary:([^«»:]+):([^«»:]+):([^«»:]+):(\\d+)chars»");
    private static final Pattern PEM = Pattern.compile(
            "-----BEGIN ([A-Z0-9][A-Z0-9 ]{0,60}?)-----([\\s\\S]*?)-----END \\1-----");
    private static final Pattern DATA_URI = Pattern.compile(
            "(?<![A-Za-z0-9])data:([A-Za-z0-9.+-]+/[A-Za-z0-9.+-]+)?((?:;[A-Za-z0-9.+_=-]+)*),");
    // A multipart body's first boundary, then the line end and its first part's Content-Disposition.
    private static final Pattern MULTIPART = Pattern.compile(
            "--([A-Za-z0-9'()+_,./:=?-]{1,70})(\\r\\n|\\n|\\\\r\\\\n|\\\\n)Content-Disposition:\\s*form-data",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CONTENT_TYPE = Pattern.compile("(?im)^\\s*Content-Type:\\s*([^;\\s]+)");
    private static final Pattern TRANSFER_ENCODING = Pattern.compile(
            "(?im)^\\s*Content-Transfer-Encoding:\\s*(base64|binary)");
    // The media types a multipart part holding text has.
    private static final Pattern TEXT_MEDIA = Pattern.compile(
            "text/.*|application/(json|xml|javascript|x-www-form-urlencoded|.*\\+json|.*\\+xml)",
            Pattern.CASE_INSENSITIVE);
    private static final int[][] SIGNATURES = {
            {0x89, 0x50, 0x4E, 0x47}, {0xFF, 0xD8, 0xFF}, {0x47, 0x49, 0x46, 0x38}, {0x25, 0x50, 0x44, 0x46},
            {0x50, 0x4B, 0x03, 0x04}, {0x1F, 0x8B, 0x08}, {0x78, 0x9C}, {0x4D, 0x5A, 0x90}};
    private static final String[] SIGNATURE_MEDIA = {"image/png", "image/jpeg", "image/gif", "application/pdf",
            "application/zip", "application/gzip", "application/zlib", "application/x-msdownload"};
    // The fewest byte pairs parted by a separator, and the fewest numbers of a byte array, read as bytes.
    private static final int MIN_PAIRS = 256;
    // The characters of a run read for its file signature.
    private static final int HEAD = 24;
    // The most bytes of a JSON array's start read for its signature.
    private static final int SIGNATURE_BYTES = 8;
    // Lines of MIME-wrapped base64.
    private static final List<Integer> MIME_LINES = List.of(76, 64);
    // A share of a value's characters binary data must be for the value to be binary.
    private static final double MOSTLY = 0.5;
    private static final double KILO = 1000.0;
    // The fewest distinct characters a run of hex, or of base64, holds: random bytes give all of them.
    private static final int HEX_DISTINCT = 10;
    private static final int BASE64_DISTINCT = 24;

    private BinaryText() {
        // Static only.
    }

    private static Map<String, String> base64Starts() {
        final Map<String, String> starts = new LinkedHashMap<>();
        starts.put("iVBOR", "image/png");
        starts.put("/9j/", "image/jpeg");
        starts.put("R0lGOD", "image/gif");
        starts.put("JVBER", "application/pdf");
        starts.put("UEsDB", "application/zip");
        starts.put("H4sI", "application/gzip");
        starts.put("eJ", "application/zlib");
        starts.put("TVqQ", "application/x-msdownload");
        return Collections.unmodifiableMap(starts);
    }

    /// @param text A text, or null.
    /// @return It with each run of binary data replaced by its placeholder (the same text where none is found);
    /// null for null.
    public static String shorten(final String text) {
        if (text == null || text.length() < "data:,x".length()) {
            return text;
        }
        final Claims claims = new Claims(text);
        pem(claims);
        multipart(claims);
        dataUris(claims);
        escapedBytes(claims);
        byteArrays(claims);
        mimeBase64(claims);
        hexPairs(claims);
        runs(claims);
        return claims.apply();
    }

    /// @param text A text, perhaps holding placeholders, or null.
    /// @return Its length before it was shortened: each placeholder counted as the characters it stands for (a
    /// private key's as its own); 0 for null.
    public static long originalLength(final String text) {
        if (text == null) {
            return 0;
        }
        if (text.indexOf(OPEN) < 0) {
            return text.length();
        }
        long length = text.length();
        final Matcher found = PLACEHOLDER.matcher(text);
        while (found.find()) {
            final String chars = found.group(1) != null
                    ? found.group(1)
                    : found.group(2);
            if (chars != null) {
                length += Long.parseLong(chars) - (found.end() - found.start());
            }
        }
        return length;
    }

    /// @param text A text, or null.
    /// @return True if it holds a placeholder.
    public static boolean isShortened(final String text) {
        return text != null && text.indexOf(OPEN) >= 0 && PLACEHOLDER.matcher(text).find();
    }

    /// Whether a value is binary data: the binary runs in it (shortened already or not) are at least half its
    /// characters, as they were written.
    ///
    /// @param value A value, or null.
    /// @return What the largest run is, said for a person (`image/png, 4.6 MB`, or `binary, 2.0 KB` where its media
    /// type is unknown); empty when the value is not mostly binary.
    public static Optional<String> binarySaid(final String value) {
        if (value == null || value.isEmpty()) {
            return Optional.empty();
        }
        final String shortened = shorten(value);
        final long original = originalLength(shortened);
        long binary = 0;
        long largestChars = -1;
        String media = null;
        String size = null;
        final Matcher found = BINARY_PLACEHOLDER.matcher(shortened);
        while (found.find()) {
            final long chars = Long.parseLong(found.group(4));
            binary += chars;
            if (chars > largestChars) {
                largestChars = chars;
                media = found.group(2);
                size = found.group(3);
            }
        }
        if (media == null || binary < original * MOSTLY) {
            return Optional.empty();
        }
        return Optional.of((UNKNOWN.equals(media)
                ? "binary"
                : media) + ", " + size.replaceAll("([0-9.])([KMGT]?B)$", "$1 $2"));
    }

    /// A long value of binary data as a mapping entry's `leave_out` transform writes it (decided by the user
    /// 2026-12-03, the `long_values` choice to leave binary data out): a data URI, or any value longer than Stroom's
    /// JSON parser keeps by default ([JsonStringValues#DEFAULT_TRUNCATE_LENGTH]), as its media type and length
    /// (`[left out: image/png, 6370070 characters]`); any other value as it is. The XSLT writes the same
    /// ([#leftOutExpression]).
    ///
    /// @param value A value, or null; one this class shortened counts as long as it was written.
    /// @return It, or what stands for it; null for null.
    public static String leftOut(final String value) {
        if (value == null) {
            return null;
        }
        final long length = isShortened(value)
                ? originalLength(value)
                : value.codePointCount(0, value.length());
        if (!value.startsWith(DATA) && length <= JsonStringValues.DEFAULT_TRUNCATE_LENGTH) {
            return value;
        }
        final String media;
        if (value.startsWith(DATA)) {
            final Matcher header = DATA_MEDIA.matcher(value.substring(0, Math.min(value.length(), MEDIA_READ)));
            media = header.lookingAt()
                    ? header.group(1)
                    : DATA_DEFAULT_MEDIA;
        } else {
            media = BASE64_STARTS.entrySet().stream()
                    .filter(start -> value.startsWith(start.getKey()))
                    .map(Map.Entry::getValue)
                    .findFirst()
                    .orElse("binary");
        }
        return "[left out: " + media + ", " + length + " characters]";
    }

    /// @param one The value's expression, in XPath.
    /// @return What [#leftOut] gives of it, in XPath: each value of the sequence, so an empty one gives none.
    public static String leftOutExpression(final String one) {
        final StringBuilder media = new StringBuilder("if (starts-with($v, 'data:')) then (if (matches(substring($v, "
                                                      + "1, " + MEDIA_READ + "), '" + DATA_MEDIA.pattern()
                                                      + "')) then replace(substring($v, 1, " + MEDIA_READ + "), '"
                                                      + DATA_MEDIA.pattern() + ".*$', '$1', 's') else '"
                                                      + DATA_DEFAULT_MEDIA + "')");
        BASE64_STARTS.forEach((start, type) -> media.append(" else if (starts-with($v, '").append(start)
                .append("')) then '").append(type).append("'"));
        media.append(" else 'binary'");
        return "(for $v in " + one + " return if (starts-with($v, '" + DATA + "') or string-length($v) gt "
               + JsonStringValues.DEFAULT_TRUNCATE_LENGTH + ") then concat('[left out: ', " + media
               + ", ', ', string-length($v), ' characters]') else string($v))";
    }

    /// @param reader A text.
    /// @return It as [#shortenRuns] reads it, character by character: each long run of base64 or hex (a data URI's
    /// payload too) replaced as it goes by, never held whole, so a record holding megabytes of one is read whole
    /// within a short budget. What else [#shorten] replaces is left for it.
    public static Reader shortenRuns(final Reader reader) {
        return new RunsReader(reader);
    }

    /// @param encoding    How the bytes are written (`base64`, `hex`...).
    /// @param media       Their media type, or null for unknown.
    /// @param decodedSize How many bytes they are.
    /// @param chars       How many characters they took.
    /// @return The placeholder standing for them.
    static String placeholder(final String encoding, final String media, final long decodedSize, final long chars) {
        return OPEN + "binary:" + encoding + ":" + (media == null
                ? UNKNOWN
                : media) + ":" + size(decodedSize) + ":" + chars + "chars" + CLOSE;
    }

    /// @param bytes A number of bytes.
    /// @return It as a placeholder writes it: `512B`, `2.0KB`, `4.6MB`, `1.2GB`.
    static String size(final long bytes) {
        if (bytes < KILO) {
            return bytes + "B";
        }
        if (bytes < KILO * KILO) {
            return String.format(Locale.ROOT, "%.1fKB", bytes / KILO);
        }
        if (bytes < KILO * KILO * KILO) {
            return String.format(Locale.ROOT, "%.1fMB", bytes / KILO / KILO);
        }
        return String.format(Locale.ROOT, "%.1fGB", bytes / KILO / KILO / KILO);
    }

    /// @param bytes The start of some decoded bytes.
    /// @return The media type their file signature says, or null.
    static String mediaOf(final byte[] bytes) {
        for (int s = 0; s < SIGNATURES.length; s++) {
            final int[] signature = SIGNATURES[s];
            if (bytes.length < signature.length) {
                continue;
            }
            boolean same = true;
            for (int i = 0; i < signature.length && same; i++) {
                same = (bytes[i] & 0xFF) == signature[i];
            }
            if (same) {
                return SIGNATURE_MEDIA[s];
            }
        }
        return null;
    }

    // --- PEM ---

    private static void pem(final Claims claims) {
        final Matcher found = PEM.matcher(claims.text);
        while (found.find()) {
            final String label = found.group(1).strip();
            claims.claim(found.start(), found.end(), label.contains("PRIVATE KEY")
                    ? PRIVATE_KEY_PLACEHOLDER
                    : OPEN + "pem:" + label.replace(' ', '_') + ":" + (found.end() - found.start()) + "chars" + CLOSE);
        }
    }

    // --- multipart/form-data ---

    private static void multipart(final Claims claims) {
        final String text = claims.text;
        final Matcher found = MULTIPART.matcher(text);
        int from = 0;
        while (found.find(from)) {
            final String delimiter = "--" + found.group(1);
            final String lineEnd = found.group(2);
            int part = found.start();
            int end = text.length();
            while (part >= 0 && part < text.length()) {
                final int headersFrom = part + delimiter.length() + lineEnd.length();
                if (text.startsWith("--", part + delimiter.length()) || headersFrom > text.length()) {
                    // The closing delimiter.
                    end = part + delimiter.length() + 2;
                    break;
                }
                final int blank = text.indexOf(lineEnd + lineEnd, headersFrom);
                final int next = text.indexOf(lineEnd + delimiter, headersFrom);
                if (blank < 0 || next < 0 || blank > next) {
                    end = next < 0
                            ? text.length()
                            : next + lineEnd.length();
                    break;
                }
                final String headers = text.substring(headersFrom, blank).replace(lineEnd, "\n");
                final int contentFrom = blank + 2 * lineEnd.length();
                binaryPart(claims, headers, contentFrom, next);
                part = next + lineEnd.length();
            }
            from = Math.max(end, found.end());
        }
    }

    // A part's content replaced where it is binary: by its headers (a Content-Type that isn't text, a base64 or
    // binary Content-Transfer-Encoding), or by its characters (controls or replacement characters).
    private static void binaryPart(final Claims claims, final String headers, final int from, final int to) {
        if (to <= from) {
            return;
        }
        final String content = claims.text.substring(from, to);
        final Matcher type = CONTENT_TYPE.matcher(headers);
        final String media = type.find()
                ? type.group(1).toLowerCase(Locale.ROOT)
                : null;
        final Matcher encoded = TRANSFER_ENCODING.matcher(headers);
        final boolean base64 = encoded.find() && "base64".equalsIgnoreCase(encoded.group(1));
        final boolean binary = media != null && !TEXT_MEDIA.matcher(media).matches()
                               || encoded.reset().find()
                               || unreadable(content);
        if (!binary) {
            return;
        }
        final String compact = base64
                ? content.replaceAll("\\s|\\\\[rn]", "")
                : content;
        final long size = base64
                ? decodedBase64Size(compact)
                : content.length();
        final String told = media != null && !"application/octet-stream".equals(media)
                ? media
                : mediaOf(base64
                        ? decodeBase64Head(compact)
                        : latin1Head(content));
        claims.claim(from, to, placeholder(base64
                ? "base64"
                : "part", told, size, content.length()));
    }

    // True if a tenth of a text's characters are control characters (not white space) or replacement characters.
    private static boolean unreadable(final String content) {
        long odd = 0;
        for (int i = 0; i < content.length(); i++) {
            final char c = content.charAt(i);
            if (c == '�' || (Character.isISOControl(c) && !Character.isWhitespace(c))) {
                odd++;
            }
        }
        return odd * 10 >= content.length();
    }

    // --- data URIs ---

    private static void dataUris(final Claims claims) {
        final String text = claims.text;
        final Matcher found = DATA_URI.matcher(text);
        while (found.find()) {
            final boolean base64 = found.group(2) != null
                                   && found.group(2).toLowerCase(Locale.ROOT).contains(";base64");
            final int from = found.end();
            int to = from;
            if (base64) {
                while (to < text.length()) {
                    final int width = base64Width(text, to);
                    if (width == 0) {
                        break;
                    }
                    to += width;
                }
                while (to < text.length() && (text.charAt(to) == '=' || text.startsWith("%3D", to)
                                              || text.startsWith("%3d", to))) {
                    to += text.charAt(to) == '='
                            ? 1
                            : 3;
                }
            } else {
                while (to < text.length() && "\"' \t\r\n<>\\)]}".indexOf(text.charAt(to)) < 0) {
                    to++;
                }
            }
            if (to == from || claims.claimed(from, to)) {
                continue;
            }
            final String payload = text.substring(from, to);
            final String compact = payload.replaceAll("%2[Bb]", "+").replaceAll("%2[Ff]", "/")
                    .replaceAll("%3[Dd]", "=");
            final String media = found.group(1) != null
                    ? found.group(1).toLowerCase(Locale.ROOT)
                    : base64
                            ? mediaOf(decodeBase64Head(compact))
                            : null;
            claims.claim(from, to, placeholder(base64
                    ? "base64"
                    : "data-uri", media, base64
                    ? decodedBase64Size(compact)
                    : payload.length(), payload.length()));
        }
    }

    // The width of the base64 character at a place (a URL-encoded + / = three characters), 0 for none.
    private static int base64Width(final String text, final int at) {
        final char c = text.charAt(at);
        if (isBase64(c) || c == '-' || c == '_') {
            return 1;
        }
        if (c == '%' && at + 2 < text.length() && text.charAt(at + 1) == '2'
            && "BbFf".indexOf(text.charAt(at + 2)) >= 0) {
            return 3;
        }
        return 0;
    }

    // --- escaped bytes ---

    private static void escapedBytes(final Claims claims) {
        final String text = claims.text;
        int i = text.indexOf('\\');
        while (i >= 0 && i < text.length()) {
            final int start = i;
            int units = 0;
            char kind = 0;
            final List<Integer> head = new ArrayList<>();
            while (i < text.length() && text.charAt(i) == '\\') {
                int at = i + 1;
                if (at < text.length() && text.charAt(at) == '\\') {
                    at++;
                }
                final int unit = escapeUnit(text, at, kind);
                if (unit < 0) {
                    break;
                }
                if (kind == 0) {
                    kind = escapeKind(text.charAt(at));
                }
                if (head.size() < SIGNATURE_BYTES) {
                    head.add(unit);
                }
                units++;
                i = at + escapeLength(kind);
            }
            if (units > 0 && i - start >= MIN_RUN && !claims.claimed(start, i)) {
                claims.claim(start, i, placeholder("escaped-bytes", mediaOf(bytes(head)), units, i - start));
            }
            i = text.indexOf('\\', Math.max(i, start + 1));
        }
    }

    // The kind of escape at a place: x, u or a digit for octal.
    private static char escapeKind(final char c) {
        return c == 'x' || c == 'u'
                ? c
                : '0';
    }

    private static int escapeLength(final char kind) {
        return switch (kind) {
            case 'x' -> 3;
            case 'u' -> 5;
            default -> 3;
        };
    }

    // The byte an escape of the kind (any, where 0) gives at a place, or -1 where none is (a u escape above 0xFF is no
    // byte).
    private static int escapeUnit(final String text, final int at, final char kind) {
        if (at >= text.length()) {
            return -1;
        }
        final char c = text.charAt(at);
        final char found = escapeKind(c);
        if (kind != 0 && found != kind) {
            return -1;
        }
        final int length = escapeLength(found);
        if (at + length > text.length()) {
            return -1;
        }
        final String digits = found == '0'
                ? text.substring(at, at + length)
                : text.substring(at + 1, at + length);
        final int radix = found == '0'
                ? 8
                : 16;
        for (int i = 0; i < digits.length(); i++) {
            if (Character.digit(digits.charAt(i), radix) < 0) {
                return -1;
            }
        }
        final int value = Integer.parseInt(digits, radix);
        return value > 0xFF
                ? -1
                : value;
    }

    // --- JSON byte arrays ---

    private static void byteArrays(final Claims claims) {
        final String text = claims.text;
        int open = text.indexOf('[');
        while (open >= 0) {
            int i = open + 1;
            int count = 0;
            final List<Integer> head = new ArrayList<>();
            boolean closed = false;
            while (i < text.length()) {
                i = skipSpaces(text, i);
                int value = -1;
                final int digits = i;
                while (i < text.length() && i - digits < 4 && Character.isDigit(text.charAt(i))) {
                    i++;
                }
                if (i > digits && i - digits <= 3) {
                    value = Integer.parseInt(text.substring(digits, i));
                }
                if (value < 0 || value > 0xFF || (i < text.length() && Character.isDigit(text.charAt(i)))) {
                    break;
                }
                count++;
                if (head.size() < SIGNATURE_BYTES) {
                    head.add(value);
                }
                i = skipSpaces(text, i);
                if (i < text.length() && text.charAt(i) == ']') {
                    closed = true;
                    i++;
                    break;
                }
                if (i >= text.length() || text.charAt(i) != ',') {
                    break;
                }
                i++;
            }
            if (closed && count >= MIN_PAIRS / 4 && i - open >= MIN_RUN && !claims.claimed(open, i)) {
                final String said = placeholder("byte-array", mediaOf(bytes(head)), count, i - open);
                claims.claim(open, i, quotedFor(text, open, said));
                open = text.indexOf('[', i);
            } else {
                open = text.indexOf('[', open + 1);
            }
        }
    }

    // A placeholder in place of a JSON value, a string so the JSON still reads: quoted, its quotes escaped where the
    // array is inside a JSON string (JSON written in a string's text); as it is where no JSON value is expected.
    private static String quotedFor(final String text, final int at, final String said) {
        int before = at - 1;
        while (before >= 0 && Character.isWhitespace(text.charAt(before))) {
            before--;
        }
        if (before < 0 || ":,[".indexOf(text.charAt(before)) < 0) {
            return said;
        }
        return insideString(text, at)
                ? "\\\"" + said + "\\\""
                : "\"" + said + "\"";
    }

    // True if a place is inside a JSON string on its line: an odd number of unescaped quotes before it.
    private static boolean insideString(final String text, final int at) {
        final int lineStart = text.lastIndexOf('\n', at - 1) + 1;
        boolean inside = false;
        for (int i = lineStart; i < at; i++) {
            final char c = text.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '"') {
                inside = !inside;
            }
        }
        return inside;
    }

    private static int skipSpaces(final String text, final int from) {
        int i = from;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
    }

    // --- MIME-wrapped base64 ---

    private static void mimeBase64(final Claims claims) {
        final String text = claims.text;
        int i = 0;
        while (i < text.length()) {
            if (!isBase64(text.charAt(i)) || (i > 0 && isBase64(text.charAt(i - 1))
                                                 && !text.startsWith("\\n", i - 2))) {
                i++;
                continue;
            }
            final int start = i;
            final int first = runOfBase64(text, i);
            if (!MIME_LINES.contains(first)) {
                i += Math.max(1, first);
                continue;
            }
            int at = i + first;
            int chars = first;
            int lines = 1;
            int lastEnd = at;
            while (true) {
                final int lineEnd = lineEndAt(text, at);
                if (lineEnd == 0) {
                    break;
                }
                final int line = runOfBase64(text, at + lineEnd);
                if (line == 0 || line > first) {
                    break;
                }
                int to = at + lineEnd + line;
                while (to < text.length() && text.charAt(to) == '=') {
                    to++;
                }
                chars += to - (at + lineEnd);
                lines++;
                lastEnd = to;
                at = to;
                if (line < first) {
                    break;
                }
            }
            if (lines > 1 && chars >= MIN_RUN && !claims.claimed(start, lastEnd)) {
                final String compact = text.substring(start, lastEnd).replaceAll("\\s|\\\\[rn]", "");
                claims.claim(start, lastEnd, placeholder("base64-mime", mediaOf(decodeBase64Head(compact)),
                        decodedBase64Size(compact), lastEnd - start));
            }
            i = Math.max(lastEnd, start + 1);
        }
    }

    private static int runOfBase64(final String text, final int from) {
        int i = from;
        while (i < text.length() && isBase64(text.charAt(i))) {
            i++;
        }
        return i - from;
    }

    // The length of the line end at a place (\r\n, \n, or their escapes as JSON writes them), 0 for none.
    private static int lineEndAt(final String text, final int at) {
        for (final String end : List.of("\r\n", "\n", "\\r\\n", "\\n")) {
            if (text.startsWith(end, at)) {
                return end.length();
            }
        }
        return 0;
    }

    // --- hex byte pairs parted by a separator ---

    private static void hexPairs(final Claims claims) {
        final String text = claims.text;
        int i = 0;
        while (i + 2 < text.length()) {
            if (!isHexPair(text, i) || (i > 0 && Character.isLetterOrDigit(text.charAt(i - 1)))) {
                i++;
                continue;
            }
            final char separator = text.charAt(i + 2);
            if (" :,-".indexOf(separator) < 0) {
                i++;
                continue;
            }
            final int start = i;
            int pairs = 1;
            int at = i + 2;
            while (at + 2 < text.length() && text.charAt(at) == separator && isHexPair(text, at + 1)) {
                pairs++;
                at += 3;
            }
            final boolean ends = at >= text.length() || !Character.isLetterOrDigit(text.charAt(at));
            if (ends && pairs >= MIN_PAIRS && at - start >= MIN_RUN && !claims.claimed(start, at)) {
                final byte[] head = new byte[Math.min(SIGNATURE_BYTES, pairs)];
                for (int b = 0; b < head.length; b++) {
                    head[b] = (byte) Integer.parseInt(text.substring(start + 3 * b, start + 3 * b + 2), 16);
                }
                claims.claim(start, at, placeholder("hex", mediaOf(head), pairs, at - start));
                i = at;
            } else {
                i = Math.max(at, i + 1);
            }
        }
    }

    private static boolean isHexPair(final String text, final int at) {
        return at + 1 < text.length() && Character.digit(text.charAt(at), 16) >= 0
               && Character.digit(text.charAt(at + 1), 16) >= 0;
    }

    // --- runs of base64, base64url and hex ---

    private static void runs(final Claims claims) {
        final String text = claims.text;
        int i = 0;
        while (i < text.length()) {
            if (base64Width(text, i) == 0 || (i > 0 && base64Width(text, i - 1) > 0)) {
                i++;
                continue;
            }
            final int start = i;
            final Run run = new Run();
            while (i < text.length()) {
                final int width = base64Width(text, i);
                if (width == 0) {
                    break;
                }
                run.accept(text, i, width);
                i += width;
            }
            int padding = 0;
            while (i < text.length() && padding < 2) {
                if (text.charAt(i) == '=') {
                    i++;
                    padding++;
                } else if (text.startsWith("%3D", i) || text.startsWith("%3d", i)) {
                    i += 3;
                    padding++;
                } else {
                    break;
                }
            }
            final boolean ends = i >= text.length() || (base64Width(text, i) == 0 && text.charAt(i) != '=');
            if (ends && i - start >= MIN_RUN && !claims.claimed(start, i)) {
                final int end = i;
                hexAfterPrefix(text, start, end).orElse(run).placeholder(padding, end - start, null)
                        .ifPresent(said -> claims.claim(start, end, said));
            }
        }
    }

    // The run after a 0x it starts with, where that is hex: `0x89504e47...`.
    private static Optional<Run> hexAfterPrefix(final String text, final int start, final int end) {
        if (!text.startsWith("0x", start) && !text.startsWith("0X", start)) {
            return Optional.empty();
        }
        final Run hex = new Run();
        for (int i = start + 2; i < end; i++) {
            hex.add(text.charAt(i), 1);
        }
        return hex.isHex()
                ? Optional.of(hex)
                : Optional.empty();
    }

    private static boolean isBase64(final char c) {
        return c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '+' || c == '/';
    }

    // --- decoding a start ---

    // The first bytes of base64 (or base64url), as far as they decode.
    private static byte[] decodeBase64Head(final String base64) {
        final int usable = Math.min(HEAD, base64.length()) / 4 * 4;
        if (usable == 0) {
            return new byte[0];
        }
        final String head = base64.substring(0, usable).replace('-', '+').replace('_', '/');
        try {
            return Base64.getDecoder().decode(head);
        } catch (final IllegalArgumentException e) {
            return new byte[0];
        }
    }

    // How many bytes base64 of so many characters decodes to (its padding and line ends not counted).
    private static long decodedBase64Size(final String base64) {
        long chars = 0;
        for (int i = 0; i < base64.length(); i++) {
            if (base64.charAt(i) != '=') {
                chars++;
            }
        }
        return chars * 3 / 4;
    }

    private static byte[] latin1Head(final String text) {
        final byte[] head = new byte[Math.min(SIGNATURE_BYTES, text.length())];
        for (int i = 0; i < head.length; i++) {
            head[i] = (byte) text.charAt(i);
        }
        return head;
    }

    private static byte[] bytes(final List<Integer> values) {
        final byte[] out = new byte[values.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) (int) values.get(i);
        }
        return out;
    }


    // --------------------------------------------------------------------------------


    // The text's ranges replaced so far, and by what: each later finding outside them.
    private static final class Claims {

        private final String text;
        private final List<int[]> ranges = new ArrayList<>();
        private final List<String> replacements = new ArrayList<>();

        private Claims(final String text) {
            this.text = text;
        }

        private boolean claimed(final int from, final int to) {
            for (final int[] range : ranges) {
                if (from < range[1] && to > range[0]) {
                    return true;
                }
            }
            return false;
        }

        private void claim(final int from, final int to, final String replacement) {
            if (!claimed(from, to)) {
                ranges.add(new int[]{from, to, replacements.size()});
                replacements.add(replacement);
            }
        }

        private String apply() {
            if (ranges.isEmpty()) {
                return text;
            }
            ranges.sort(Comparator.comparingInt(range -> range[0]));
            final StringBuilder out = new StringBuilder();
            int at = 0;
            for (final int[] range : ranges) {
                out.append(text, at, range[0]).append(replacements.get(range[2]));
                at = range[1];
            }
            return out.append(text, at, text.length()).toString();
        }
    }


    /// A run of base64, base64url or hex characters, read a character at a time: what kinds of character it holds,
    /// its first characters (for its signature) and its length.
    static final class Run {

        private final StringBuilder head = new StringBuilder();
        private long chars;
        private long encodedChars;
        private boolean upper;
        private boolean lower;
        private boolean digit;
        private boolean standard;
        private boolean urlSafe;
        private boolean percent;
        private boolean hex = true;
        private final boolean[] seen = new boolean[128];
        private int distinct;

        /// @param text  The text.
        /// @param at    Where a character of the run is.
        /// @param width Its width: 1, or 3 for a URL-encoded `+` or `/`.
        void accept(final String text, final int at, final int width) {
            if (width == 3) {
                percent = true;
                hex = false;
                standard = true;
                add(text.charAt(at + 2) == 'B' || text.charAt(at + 2) == 'b'
                        ? '+'
                        : '/', 3);
                return;
            }
            add(text.charAt(at), 1);
        }

        /// @param c     A character of the run, as it decodes.
        /// @param width How many characters it is written in.
        void add(final char c, final int width) {
            chars++;
            encodedChars += width;
            if (head.length() < HEAD) {
                head.append(c);
            }
            if (c < seen.length && !seen[c]) {
                seen[c] = true;
                distinct++;
            }
            if (c >= 'A' && c <= 'Z') {
                upper = true;
                hex = hex && c <= 'F';
            } else if (c >= 'a' && c <= 'z') {
                lower = true;
                hex = hex && c <= 'f';
            } else if (c >= '0' && c <= '9') {
                digit = true;
            } else if (c == '+' || c == '/') {
                standard = true;
                hex = false;
            } else {
                urlSafe = true;
                hex = false;
            }
        }

        /// @return True if it is hex: hexadecimal digits only, digits and letters both, the letters of one case, and
        /// most of the sixteen digits seen.
        boolean isHex() {
            return hex && digit && (upper || lower) && !(upper && lower) && distinct >= HEX_DISTINCT;
        }

        /// @return True if what is read so far could be binary: hex, or base64 with capitals, small letters and
        /// digits, many of its characters seen (a run of one letter, or a word repeated, is none), not mixing
        /// base64's and base64url's own, and not JSON in base64 (`eyJ`, a JWT's start).
        boolean couldBeBinary() {
            if (isHex()) {
                return true;
            }
            return upper && lower && digit && distinct >= BASE64_DISTINCT && !(standard && urlSafe)
                   && head.indexOf("eyJ") != 0;
        }

        /// @param padding The `=` after it.
        /// @param written The characters it was written in, any `0x` and padding included.
        /// @param media   Its media type where known otherwise (a data URI's header), else null for its signature.
        /// @return Its placeholder; empty where it is no binary: of one kind of character, or not of a valid
        /// length.
        Optional<String> placeholder(final int padding, final long written, final String media) {
            if (!couldBeBinary()) {
                return Optional.empty();
            }
            if (isHex() && padding == 0 && !percent) {
                return Optional.of(BinaryText.placeholder("hex", media != null
                        ? media
                        : mediaOf(hexHead()), chars / 2, written));
            }
            if (padding > 0
                    ? (chars + padding) % 4 != 0
                    : chars % 4 == 1) {
                return Optional.empty();
            }
            final String encoding = urlSafe
                    ? "base64url"
                    : percent
                            ? "base64-urlencoded"
                            : "base64";
            return Optional.of(BinaryText.placeholder(encoding, media != null
                    ? media
                    : mediaOf(decodeBase64Head(head.toString())), chars * 3 / 4, written));
        }

        private byte[] hexHead() {
            final byte[] out = new byte[head.length() / 2];
            for (int i = 0; i < out.length; i++) {
                out[i] = (byte) Integer.parseInt(head.substring(2 * i, 2 * i + 2), 16);
            }
            return out;
        }
    }


    /// Long runs of base64 or hex (a data URI's payload too) replaced as the characters go by, never held whole:
    /// each character is written to the text given, but for a run, held until it is [#MIN_RUN] characters long and
    /// then, where it could be binary, counted rather than kept and written as its placeholder where it ends. What
    /// else [BinaryText#shorten] replaces is left for it.
    public static final class Runs {

        // The characters before a run read for a data URI's header.
        private static final int CONTEXT = 200;

        private final StringBuilder out;
        private final StringBuilder pending = new StringBuilder();
        private final StringBuilder recent = new StringBuilder();
        private Run run;
        private boolean swallowing;
        private boolean passing;
        private int padding;

        /// @param out Where the characters are written.
        public Runs(final StringBuilder out) {
            this.out = out;
        }

        /// @param c The next character.
        public void accept(final char c) {
            final boolean ofRun = isBase64(c) || c == '-' || c == '_';
            if (ofRun && padding == 0) {
                if (passing) {
                    emit(c);
                } else if (swallowing) {
                    run.add(c, 1);
                } else {
                    if (pending.isEmpty()) {
                        run = new Run();
                    }
                    pending.append(c);
                    run.add(c, 1);
                    if (pending.length() >= MIN_RUN) {
                        decide();
                    }
                }
                return;
            }
            if (c == '=' && swallowing && padding < 2) {
                padding++;
                return;
            }
            end();
            emit(c);
        }

        /// The text ended (or a part of it the caller writes alone): a run held or counted written.
        public void end() {
            if (swallowing) {
                final String media = dataMedia();
                final long written = run.encodedChars + padding;
                final long decoded = run.chars * 3 / 4;
                emitAll(run.placeholder(padding, written, media)
                        .orElseGet(() -> placeholder("base64", media, decoded, written)));
            } else {
                emitAll(pending);
            }
            pending.setLength(0);
            swallowing = false;
            passing = false;
            padding = 0;
            run = null;
        }

        /// Forgets what is held, as the text written is cleared.
        public void reset() {
            pending.setLength(0);
            recent.setLength(0);
            swallowing = false;
            passing = false;
            padding = 0;
            run = null;
        }

        // A run reaching MIN_RUN characters: counted where it could be binary, else passed on.
        private void decide() {
            if (run.couldBeBinary()) {
                swallowing = true;
            } else {
                passing = true;
                emitAll(pending);
            }
            pending.setLength(0);
        }

        // A data URI's own media type, where its header is just before the run; else null.
        private String dataMedia() {
            final Matcher header = DATA_URI.matcher(recent);
            String media = null;
            while (header.find()) {
                if (header.end() == recent.length() && header.group(1) != null) {
                    media = header.group(1).toLowerCase(Locale.ROOT);
                }
            }
            return media;
        }

        private void emitAll(final CharSequence text) {
            for (int i = 0; i < text.length(); i++) {
                emit(text.charAt(i));
            }
        }

        private void emit(final char c) {
            out.append(c);
            recent.append(c);
            if (recent.length() > 2 * CONTEXT) {
                recent.delete(0, recent.length() - CONTEXT);
            }
        }
    }


    // A text whose long runs of base64 or hex are replaced as they go by ([#shortenRuns]).
    private static final class RunsReader extends Reader {

        private final Reader in;
        private final StringBuilder out = new StringBuilder();
        private final Runs runs = new Runs(out);
        private final char[] chunk = new char[8192];
        private int outAt;
        private boolean ended;

        private RunsReader(final Reader in) {
            this.in = in;
        }

        @Override
        public int read(final char[] buffer, final int offset, final int length) throws IOException {
            while (out.length() - outAt == 0 && !ended) {
                fill();
            }
            final int available = out.length() - outAt;
            if (available == 0) {
                return -1;
            }
            final int count = Math.min(length, available);
            out.getChars(outAt, outAt + count, buffer, offset);
            outAt += count;
            if (outAt == out.length()) {
                out.setLength(0);
                outAt = 0;
            }
            return count;
        }

        private void fill() throws IOException {
            final int read = in.read(chunk);
            if (read < 0) {
                runs.end();
                ended = true;
                return;
            }
            for (int i = 0; i < read; i++) {
                runs.accept(chunk[i]);
            }
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}
