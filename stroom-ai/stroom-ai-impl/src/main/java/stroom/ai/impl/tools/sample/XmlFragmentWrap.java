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

import stroom.ai.impl.tools.ToolText;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// XML fragments (several root elements, no root of their own) read inside a root, as the XMLFragmentParser reads
/// them inside its text converter's wrapper, with the namespace prefixes the fragments use but never declare
/// declared on that root. Seen in eval case 138: log4j's XMLLayout writes `<log4j:event>` and never declares
/// `log4j:` (the reader's wrapper does), so the fragments read in a bare root failed to parse, and the profile, the
/// survey, the catalogue and the checks read them as key=value text. A prefix the tools can't know the namespace of
/// is declared with a placeholder namespace ([#UNDECLARED_NAMESPACE] and the prefix), said wherever it is used, for
/// the source's own to be put in its place.
public final class XmlFragmentWrap {

    /// The start of the placeholder namespace an undeclared prefix is read in: the prefix follows it.
    public static final String UNDECLARED_NAMESPACE = "urn:undeclared-prefix:";

    private static final String NAME = "[A-Za-z_][A-Za-z0-9._-]*";
    // An element's prefixed name, opening or closing.
    private static final Pattern PREFIXED_ELEMENT = Pattern.compile("</?(" + NAME + "):" + NAME);
    // An attribute's prefixed name, before its value.
    private static final Pattern PREFIXED_ATTRIBUTE = Pattern.compile("\\s(" + NAME + "):" + NAME + "\\s*=\\s*[\"']");
    // A prefix's declaration.
    private static final Pattern DECLARATION = Pattern.compile(
            "\\sxmlns:(" + NAME + ")\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')");
    // Text that holds no names: CDATA sections and comments.
    private static final Pattern NO_NAMES = Pattern.compile("<!\\[CDATA\\[.*?]]>|<!--.*?-->", Pattern.DOTALL);
    // A wrapper's root element's start tag, after its prolog.
    private static final Pattern ROOT_START = Pattern.compile("<([A-Za-z_][A-Za-z0-9._:-]*)(\\s[^>]*)?>");
    private static final Set<String> RESERVED = Set.of("xml", "xmlns");

    private XmlFragmentWrap() {
        // Static only.
    }

    /// @param body XML fragments, without any XML declaration.
    /// @return The prefixes their element and attribute names use that no fragment declares, each with the
    /// placeholder namespace it is read in, in the order first used.
    public static Map<String, String> undeclaredPrefixes(final String body) {
        final String names = NO_NAMES.matcher(body).replaceAll(" ");
        final Set<String> declared = new LinkedHashSet<>();
        final Matcher declaration = DECLARATION.matcher(names);
        while (declaration.find()) {
            declared.add(declaration.group(1));
        }
        final Map<String, String> out = new LinkedHashMap<>();
        for (final Pattern pattern : new Pattern[]{PREFIXED_ELEMENT, PREFIXED_ATTRIBUTE}) {
            final Matcher used = pattern.matcher(names);
            while (used.find()) {
                final String prefix = used.group(1);
                if (!RESERVED.contains(prefix) && !declared.contains(prefix)) {
                    out.putIfAbsent(prefix, UNDECLARED_NAMESPACE + prefix);
                }
            }
        }
        return out;
    }

    /// @param body XML fragments, without any XML declaration.
    /// @return Them inside a `<fragments>` root that declares each prefix they use undeclared, in its placeholder
    /// namespace ([#undeclaredPrefixes]).
    public static String wrapped(final String body) {
        final StringBuilder out = new StringBuilder("<fragments");
        undeclaredPrefixes(body).forEach((prefix, namespace) -> out.append(" xmlns:").append(prefix).append("=\"")
                .append(namespace).append('"'));
        return out.append('>').append(body).append("</fragments>").toString();
    }

    /// @param wrapperCode A fragment wrapper's code (an XML_FRAGMENT text converter's).
    /// @return The prefixes its root element declares, each with its namespace; none where it has no root.
    public static Map<String, String> declaredBy(final String wrapperCode) {
        final Map<String, String> out = new LinkedHashMap<>();
        final String start = rootStart(wrapperCode);
        if (start == null) {
            return out;
        }
        final Matcher declaration = DECLARATION.matcher(start);
        while (declaration.find()) {
            out.put(declaration.group(1), declaration.group(2) != null
                    ? declaration.group(2)
                    : declaration.group(3));
        }
        return out;
    }

    /// @param wrapperCode A fragment wrapper's code.
    /// @param prefixes    Prefixes the fragments use undeclared, each with the namespace to declare it in.
    /// @return The code with its root element declaring those it doesn't already; the code as it is where it
    /// declares them all or has no root.
    public static String declaring(final String wrapperCode, final Map<String, String> prefixes) {
        final String start = rootStart(wrapperCode);
        if (start == null || prefixes.isEmpty()) {
            return wrapperCode;
        }
        final Map<String, String> declared = declaredBy(wrapperCode);
        final StringBuilder added = new StringBuilder();
        prefixes.forEach((prefix, namespace) -> {
            if (!declared.containsKey(prefix)) {
                added.append(" xmlns:").append(prefix).append("=\"").append(namespace).append('"');
            }
        });
        if (added.isEmpty()) {
            return wrapperCode;
        }
        final Matcher name = ROOT_START.matcher(start);
        if (!name.find() || wrapperCode.indexOf(start) < 0) {
            return wrapperCode;
        }
        // Straight after the root's name, before its own attributes.
        final int nameEnd = wrapperCode.indexOf(start) + 1 + name.group(1).length();
        return wrapperCode.substring(0, nameEnd) + added + wrapperCode.substring(nameEnd);
    }

    /// @param namespace A namespace a profile read fragments in.
    /// @return The prefix it is the placeholder for, or null when it is no placeholder.
    public static String placeholderPrefix(final String namespace) {
        return namespace != null && namespace.startsWith(UNDECLARED_NAMESPACE)
                ? namespace.substring(UNDECLARED_NAMESPACE.length())
                : null;
    }

    // The wrapper's root element's start tag: the first start tag after its prolog (the XML declaration, the
    // DOCTYPE with its entity, comments); null where there is none.
    private static String rootStart(final String wrapperCode) {
        final String prolog = ToolText.sub(ToolText.re("<\\?.*?\\?>|<!--.*?-->|<!DOCTYPE[^\\[>]*(\\[.*?])?\\s*>",
                Pattern.DOTALL), "", wrapperCode);
        final Matcher found = ROOT_START.matcher(prolog);
        return found.find()
                ? found.group()
                : null;
    }
}
