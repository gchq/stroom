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

package stroom.ai.impl.tools.validation;

import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.xml.SaxonPolicy;
import stroom.util.xml.SaxonSecurity;

import net.sf.saxon.jaxp.SaxonTransformerFactory;
import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerConfigurationException;
import javax.xml.transform.TransformerException;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

/// Reads XML text (XSLTs, Events, XML Schemas) as namespace-aware DOM trees for the validation checks: a DOCTYPE is
/// refused and nothing outside the text is ever loaded, as the text comes from the model or from logs.
public final class XmlTrees {

    /// The XSLT namespace.
    public static final String XSL = "http://www.w3.org/1999/XSL/Transform";
    /// The attributes of XSLT instructions (and `xsl:use-when` on any element) that hold an XPath expression or
    /// pattern rather than an attribute value template, in the order the checks report them. The one list for
    /// everything that reads an XSLT's XPath: XsltChecks' namespace check, HandLayouts' JSON key rewrite,
    /// XsltLookupAnalyser and PipelineTemplates' contract.
    public static final List<String> XPATH_ATTRIBUTES = List.of("match", "select", "test", "group-by", "use",
            "use-when", "group-adjacent", "group-starting-with", "group-ending-with", "value", "from", "count",
            "start-at", "for-each-item", "for-each-source", "initial-value", "context-item", "key", "xpath",
            "with-params", "namespace-context");
    /// The namespace `xmlns` attributes are in.
    public static final String XMLNS = XMLConstants.XMLNS_ATTRIBUTE_NS_URI;
    /// XML 1.0, the version of a document that declares none.
    public static final String XML_1_0 = "1.0";
    /// XML 1.1, the version Stroom writes its XML streams (Events among them) in: it allows the control
    /// characters XML 1.0 forbids (other than NUL), written as character references, e.g. `&#xc;`.
    public static final String XML_1_1 = "1.1";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(XmlTrees.class);
    // Saxon secured to read nothing, as all Stroom code makes it; it only copies a tree to text here.
    private static final SaxonTransformerFactory SERIALISERS = SaxonSecurity.newTransformerFactory(
            SaxonPolicy.LOCKED);

    private XmlTrees() {
        // Static only.
    }

    /// @param text XML text.
    /// @return Its root element.
    /// @throws NotWellFormedException if it is not well-formed XML (or has a DOCTYPE), with the line and why.
    public static Element parse(final String text) {
        try {
            final DocumentBuilder builder = factory().newDocumentBuilder();
            // Errors are not printed: a document that doesn't parse is said by the caller.
            builder.setErrorHandler(null);
            final Document document = builder.parse(new InputSource(new StringReader(Objects.requireNonNullElse(
                    text, ""))));
            return document.getDocumentElement();
        } catch (final SAXParseException e) {
            throw new NotWellFormedException(e.getLineNumber(), e.getColumnNumber(), e.getMessage());
        } catch (final ParserConfigurationException | SAXException | IOException e) {
            throw new NotWellFormedException(-1, e.getMessage());
        }
    }

    /// @param text XML text, e.g. an XSLT, or null.
    /// @return Its root element, or empty if it is blank or not well-formed XML (or has a DOCTYPE).
    public static Optional<Element> tryParse(final String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(parse(text));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to parse XML: {}", e.getMessage()));
            return Optional.empty();
        }
    }

    /// @param element An element.
    /// @return Its child elements, in order.
    public static List<Element> children(final Node element) {
        final List<Element> children = new ArrayList<>();
        final NodeList nodes = element.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            if (nodes.item(i) instanceof final Element child) {
                children.add(child);
            }
        }
        return children;
    }

    /// @param root An element.
    /// @return It and every element below it, in document order.
    public static List<Element> descendantsAndSelf(final Element root) {
        final List<Element> all = new ArrayList<>();
        all.add(root);
        final NodeList nodes = root.getElementsByTagNameNS("*", "*");
        for (int i = 0; i < nodes.getLength(); i++) {
            all.add((Element) nodes.item(i));
        }
        return all;
    }

    /// @param root      An element.
    /// @param namespace A namespace, or null for none.
    /// @param localName A local name, or `*` for any.
    /// @return The elements below root (and root itself) of that name, in document order.
    public static List<Element> named(final Element root, final String namespace, final String localName) {
        return descendantsAndSelf(root).stream()
                .filter(element -> Objects.equals(namespace, element.getNamespaceURI()))
                .filter(element -> "*".equals(localName) || localName.equals(element.getLocalName()))
                .toList();
    }

    /// @param element   An element.
    /// @param namespace The namespace of the element wanted, or null for none.
    /// @param localName The local name of the element wanted.
    /// @return Its first child element of that name, if any.
    public static Optional<Element> child(final Element element, final String namespace, final String localName) {
        return children(element).stream()
                .filter(child -> is(child, namespace, localName))
                .findFirst();
    }

    /// @param node      A node.
    /// @param namespace A namespace, or null for none.
    /// @param localName A local name.
    /// @return True if it is an element of that name.
    public static boolean is(final Node node, final String namespace, final String localName) {
        return node instanceof final Element element
               && Objects.equals(element.getNamespaceURI(), namespace)
               && localName.equals(element.getLocalName());
    }

    /// @param element An element.
    /// @return True if it is an XSLT element.
    public static boolean isXsl(final Node element) {
        return element instanceof Element && XSL.equals(element.getNamespaceURI());
    }

    /// @param element   An element.
    /// @param localName A local name.
    /// @return True if it is the XSLT element of that name, e.g. `template`.
    public static boolean isXsl(final Node element, final String localName) {
        return isXsl(element) && localName.equals(element.getLocalName());
    }

    /// @param element An element.
    /// @param name    An attribute's name (in no namespace).
    /// @return Its value, or null if it has none (an empty value is kept, not taken as none).
    public static String attribute(final Element element, final String name) {
        return element.hasAttribute(name)
                ? element.getAttribute(name)
                : null;
    }

    /// @param element An element.
    /// @return Its attributes other than namespace declarations, by name as written (e.g. `Name` or
    /// `xsl:use-when`), in document order.
    public static List<Attr> attributes(final Element element) {
        final List<Attr> found = new ArrayList<>();
        final NamedNodeMap map = element.getAttributes();
        for (int i = 0; i < map.getLength(); i++) {
            final Attr attr = (Attr) map.item(i);
            if (!XMLNS.equals(attr.getNamespaceURI())) {
                found.add(attr);
            }
        }
        return found;
    }

    /// @param node A node, or null.
    /// @return The prefixes in scope at it (the default namespace under the key ""); empty for null.
    public static Map<String, String> namespaces(final Node node) {
        final List<Element> chain = new ArrayList<>();
        Node current = node;
        while (current instanceof final Element element) {
            chain.addFirst(element);
            current = element.getParentNode();
        }
        final Map<String, String> namespaces = new LinkedHashMap<>();
        for (final Element element : chain) {
            final NamedNodeMap map = element.getAttributes();
            for (int i = 0; i < map.getLength(); i++) {
                final Attr attr = (Attr) map.item(i);
                if (XMLNS.equals(attr.getNamespaceURI())) {
                    final String prefix = "xmlns".equals(attr.getName())
                            ? ""
                            : attr.getLocalName();
                    if (attr.getValue().isEmpty()) {
                        namespaces.remove(prefix);
                    } else {
                        namespaces.put(prefix, attr.getValue());
                    }
                }
            }
        }
        return namespaces;
    }

    /// @param node An element, or null.
    /// @return Its own text before its first child element, comment or processing instruction, stripped; ""
    /// for null.
    public static String text(final Node node) {
        if (node == null) {
            return "";
        }
        final StringBuilder sb = new StringBuilder();
        Node child = node.getFirstChild();
        while (child != null && !(child instanceof Element)) {
            if (child.getNodeType() == Node.TEXT_NODE || child.getNodeType() == Node.CDATA_SECTION_NODE) {
                sb.append(child.getNodeValue());
            } else if (child.getNodeType() == Node.COMMENT_NODE
                       || child.getNodeType() == Node.PROCESSING_INSTRUCTION_NODE) {
                break;
            }
            child = child.getNextSibling();
        }
        return sb.toString().strip();
    }

    /// @param node A node.
    /// @return All the text below it, joined in document order.
    public static String allText(final Node node) {
        return Objects.requireNonNullElse(node.getTextContent(), "");
    }

    /// @param element An element.
    /// @return True if it has no child element.
    public static boolean isLeaf(final Element element) {
        return children(element).isEmpty();
    }

    /// @param element An element.
    /// @return Its ancestor elements, nearest first.
    public static List<Element> ancestors(final Element element) {
        final List<Element> found = new ArrayList<>();
        Node current = element.getParentNode();
        while (current instanceof final Element parent) {
            found.add(parent);
            current = parent.getParentNode();
        }
        return found;
    }

    /// @param node A node.
    /// @return It as XML text, without an XML declaration.
    public static String serialise(final Node node) {
        return serialise(node, XML_1_0);
    }

    /// @param node       A node.
    /// @param xmlVersion The XML version to write it as: [#XML_1_1] writes it with a 1.1 XML declaration, so the text
    ///                   reads back as XML 1.1 (a control character such as U+000C, written as a character reference,
    ///                   is well-formed only there); anything else writes it without a declaration, as before.
    /// @return It as XML text.
    public static String serialise(final Node node, final String xmlVersion) {
        try {
            final Transformer transformer = newSerialiser();
            if (XML_1_1.equals(xmlVersion)) {
                transformer.setOutputProperty(OutputKeys.VERSION, XML_1_1);
                transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no");
            } else {
                transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
            }
            final StringWriter writer = new StringWriter();
            transformer.transform(new DOMSource(node), new StreamResult(writer));
            return writer.toString();
        } catch (final TransformerException e) {
            throw new IllegalStateException("Unable to write XML: " + e.getMessage(), e);
        }
    }

    /// @return A new transformer that copies a tree as it is, e.g. a DOM node to text, with Saxon secured so it reads
    /// nothing outside what it is given.
    /// @throws TransformerConfigurationException if one can't be made.
    public static Transformer newSerialiser() throws TransformerConfigurationException {
        return SERIALISERS.newTransformer();
    }

    private static DocumentBuilderFactory factory() throws ParserConfigurationException {
        final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        return factory;
    }


    // --------------------------------------------------------------------------------


    /// XML text that is not well-formed.
    public static class NotWellFormedException extends RuntimeException {

        private final int line;
        private final int column;

        /// @param line    The line the parser stopped at, or -1 if unknown.
        /// @param message Why, as the parser said.
        public NotWellFormedException(final int line, final String message) {
            this(line, -1, message);
        }

        /// @param line    The line the parser stopped at, or -1 if unknown.
        /// @param column  The column (from 1) on that line the parser stopped at, just past the fault, or -1 if
        ///                unknown.
        /// @param message Why, as the parser said.
        public NotWellFormedException(final int line, final int column, final String message) {
            super(message);
            this.line = line;
            this.column = column;
        }

        /// @return The line the parser stopped at, or -1 if unknown.
        public int getLine() {
            return line;
        }

        /// @return The column (from 1) on [#getLine()] the parser stopped at, just past the fault, or -1 if
        /// unknown.
        public int getColumn() {
            return column;
        }
    }
}
