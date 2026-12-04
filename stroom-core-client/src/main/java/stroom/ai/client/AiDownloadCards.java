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

import stroom.svg.shared.SvgImage;
import stroom.util.shared.ModelStringUtil;
import stroom.widget.util.client.HtmlBuilder;
import stroom.widget.util.client.HtmlBuilder.Attribute;

import com.google.gwt.json.client.JSONArray;
import com.google.gwt.json.client.JSONNumber;
import com.google.gwt.json.client.JSONObject;
import com.google.gwt.json.client.JSONValue;
import com.google.gwt.safehtml.shared.SafeHtml;
import com.google.gwt.safehtml.shared.SafeHtmlUtils;

import java.util.ArrayList;
import java.util.List;

/// The cards an answer shows files offered for download on (`offer_downloads`, decided by the user 2026-12-04): a
/// card per file with its icon, its name, its rows or sections and its size as it downloads, and a download
/// button; and with two or more, a Download all button (a zip). A download that is refused (the file has changed
/// or gone, or the user can no longer use what it came from) says why on the card.
///
/// The offer comes from the tool result that keeps it ([AiToolMessages#downloadOffer]); its names are escaped as
/// any text is.
final class AiDownloadCards {

    /// The attribute of a card or download button naming the offer: a click anywhere on a card downloads its file.
    static final String OFFER_ATTRIBUTE = "data-ai-download-offer";
    /// The attribute of a card or download button naming the file of the offer (from 0), or [#ALL].
    static final String FILE_ATTRIBUTE = "data-ai-download-file";
    /// The file attribute's value of the Download all button.
    static final String ALL = "all";
    /// The class of the element a download's refusal is shown in.
    static final String STATUS_CLASS = "ai-download-status";
    /// The class of a card (and of the Download all row), within which its status is shown.
    static final String CARD_CLASS = "ai-download-card";

    private static final SafeHtml BUTTON = SafeHtmlUtils.fromSafeConstant("button");

    private AiDownloadCards() {
        // Static only.
    }

    /// @param offer An offer, as a tool result keeps it.
    /// @return The names of its files, as they download.
    static List<String> names(final JSONObject offer) {
        final List<String> names = new ArrayList<>();
        final JSONArray files = files(offer);
        for (int i = 0; i < files.size(); i++) {
            final JSONObject file = files.get(i).isObject();
            final String name = file != null
                    ? string(file, "name")
                    : null;
            if (name != null) {
                names.add(name);
            }
        }
        return names;
    }

    /// @param offerId The offer's id.
    /// @param offer   The offer, as a tool result keeps it.
    /// @return The offer's cards, as HTML.
    static String cards(final String offerId, final JSONObject offer) {
        final JSONArray files = files(offer);
        final HtmlBuilder hb = new HtmlBuilder();
        hb.div(cards -> {
            for (int i = 0; i < files.size(); i++) {
                final JSONObject file = files.get(i).isObject();
                if (file != null) {
                    card(cards, offerId, i, file);
                }
            }
            if (files.size() > 1) {
                cards.div(row -> {
                    row.elem(AiDownloadCards::downloadAllContent,
                            BUTTON,
                            Attribute.className("ai-download-all"),
                            Attribute.title("Download all " + files.size() + " files as a zip"),
                            new Attribute(OFFER_ATTRIBUTE, offerId),
                            new Attribute(FILE_ATTRIBUTE, ALL));
                    row.div("", Attribute.className(STATUS_CLASS));
                }, Attribute.className(CARD_CLASS + " ai-download-all-row"));
            }
        }, Attribute.className("ai-downloads"));
        return hb.toSafeHtml().asString();
    }

    /// @param name A file's name, as it downloads.
    /// @return The icon of its kind: a table for CSV, a document for Markdown, JSON, XML or text, else a file.
    static SvgImage icon(final String name) {
        final String extension = extension(name);
        switch (extension) {
            case "csv":
                return SvgImage.TABLE;
            case "md":
                return SvgImage.DOCUMENT_DOCUMENTATION;
            case "json":
            case "jsonl":
                return SvgImage.PIPELINE_JSON;
            case "xml":
            case "xsl":
            case "xslt":
            case "xsd":
                return SvgImage.PIPELINE_XML;
            case "txt":
                return SvgImage.PIPELINE_TEXT;
            default:
                return SvgImage.FILE;
        }
    }

    /// @param file A file of an offer.
    /// @return What it holds and its size as it downloads, e.g. "1,234 rows · 56K".
    static String detail(final JSONObject file) {
        final Long rows = number(file, "rows");
        final Long sections = number(file, "sections");
        final Long size = number(file, "sizeBytes");
        final StringBuilder sb = new StringBuilder();
        if (rows != null) {
            sb.append(rows).append(rows == 1
                    ? " row"
                    : " rows");
        } else if (sections != null) {
            sb.append(sections).append(sections == 1
                    ? " section"
                    : " sections");
        }
        if (size != null) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(ModelStringUtil.formatIECByteSizeString(size, true));
        }
        return sb.toString();
    }

    // The Download all button's icon and label.
    private static void downloadAllContent(final HtmlBuilder button) {
        button.div(icon -> icon.appendTrustedString(SvgImage.PIPELINE_FILES.getSvg()),
                Attribute.className("svg-image " + SvgImage.PIPELINE_FILES.getClassName() + " face"));
        button.span("Download all", Attribute.className("ai-download-all-label"));
    }

    // A file's card.
    private static void card(final HtmlBuilder hb, final String offerId, final int index, final JSONObject file) {
        final String name = nonNull(string(file, "name"));
        final SvgImage icon = icon(name);
        hb.div(card -> {
            card.div(div -> div.appendTrustedString(icon.getSvg()),
                    Attribute.className("svgIcon ai-download-icon " + icon.getClassName()));
            card.div(text -> {
                text.div(name, Attribute.className("ai-download-name"), Attribute.title(name));
                text.div(detail(file), Attribute.className("ai-download-detail"));
                text.div("", Attribute.className(STATUS_CLASS));
            }, Attribute.className("ai-download-text"));
            card.elem(button -> button.div(div -> div.appendTrustedString(SvgImage.DOWNLOAD.getSvg()),
                            Attribute.className("svg-image " + SvgImage.DOWNLOAD.getClassName() + " face")),
                    BUTTON,
                    Attribute.className("ai-download-button icon-button"),
                    Attribute.title("Download " + name),
                    new Attribute(OFFER_ATTRIBUTE, offerId),
                    new Attribute(FILE_ATTRIBUTE, String.valueOf(index)));
        }, Attribute.className(CARD_CLASS + " ai-download-file"),
                Attribute.title("Download " + name),
                new Attribute(OFFER_ATTRIBUTE, offerId),
                new Attribute(FILE_ATTRIBUTE, String.valueOf(index)));
    }

    private static JSONArray files(final JSONObject offer) {
        final JSONValue files = offer != null
                ? offer.get("files")
                : null;
        final JSONArray array = files != null
                ? files.isArray()
                : null;
        return array != null
                ? array
                : new JSONArray();
    }

    private static String extension(final String name) {
        final int dot = name.lastIndexOf('.');
        return dot >= 0
                ? name.substring(dot + 1).toLowerCase()
                : "";
    }

    private static String string(final JSONObject object, final String key) {
        final JSONValue value = object.get(key);
        return value != null && value.isString() != null
                ? value.isString().stringValue()
                : null;
    }

    private static Long number(final JSONObject object, final String key) {
        final JSONValue value = object.get(key);
        final JSONNumber number = value != null
                ? value.isNumber()
                : null;
        return number != null
                ? (long) number.doubleValue()
                : null;
    }

    private static String nonNull(final String text) {
        return text == null
                ? ""
                : text;
    }
}
