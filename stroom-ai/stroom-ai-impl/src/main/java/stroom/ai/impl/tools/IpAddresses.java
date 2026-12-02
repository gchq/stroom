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

package stroom.ai.impl.tools;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;

/// IP addresses as the tools check a document's values: an IPv4 address of four decimal octets with no leading
/// zeros, or an IPv6 address (at most one `::`, an IPv4 address as its last part, an optional `%scope`).
/// Elasticsearch's ip type takes what it takes.
public final class IpAddresses {

    private static final int HEXTETS = 8;
    private static final int MAX_PORT = 65_535;
    /// The suffix of the field an address with a port gives its address as, when split.
    public static final String ADDRESS_SUFFIX = ".address";
    /// The suffix of the field an address with a port gives its port as, when split.
    public static final String PORT_SUFFIX = ".port";
    // A host name: labels of letters, digits and hyphens, one with a letter (so `12:30` is no host and port).
    private static final Pattern HOST = Pattern.compile("(?=.*[A-Za-z])[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?"
                                                        + "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)*");

    private IpAddresses() {
        // Static only.
    }

    /// @param text A text.
    /// @return True if it is an IPv4 or IPv6 address.
    public static boolean isAddress(final String text) {
        return isIpv4(text) || isIpv6(text);
    }

    /// @param text A text.
    /// @return True if it is an IPv4 address.
    public static boolean isIpv4(final String text) {
        return ipv4(text) >= 0;
    }

    // The address as a number, or -1 if it isn't one.
    private static long ipv4(final String text) {
        if (text.isEmpty()) {
            return -1;
        }
        final String[] octets = text.split("\\.", -1);
        if (octets.length != 4) {
            return -1;
        }
        long value = 0;
        for (final String octet : octets) {
            if (octet.isEmpty() || octet.length() > 3 || !octet.chars().allMatch(c -> c >= '0' && c <= '9')
                || (!"0".equals(octet) && octet.charAt(0) == '0')) {
                return -1;
            }
            final int number = Integer.parseInt(octet);
            if (number > 255) {
                return -1;
            }
            value = (value << 8) | number;
        }
        return value;
    }

    /// @param text A text.
    /// @return True if it is an IPv6 address (with an optional scope).
    public static boolean isIpv6(final String text) {
        final int percent = text.indexOf('%');
        final String address;
        if (percent >= 0) {
            final String scope = text.substring(percent + 1);
            if (scope.isEmpty() || scope.contains("%")) {
                return false;
            }
            address = text.substring(0, percent);
        } else {
            address = text;
        }
        if (address.isEmpty()) {
            return false;
        }
        final List<String> parts = new ArrayList<>(List.of(address.split(":", -1)));
        if (parts.size() < 3) {
            return false;
        }
        if (parts.getLast().contains(".")) {
            final long ipv4 = ipv4(parts.removeLast());
            if (ipv4 < 0) {
                return false;
            }
            parts.add(Long.toHexString((ipv4 >> 16) & 0xFFFF));
            parts.add(Long.toHexString(ipv4 & 0xFFFF));
        }
        if (parts.size() > HEXTETS + 1) {
            return false;
        }
        int skip = -1;
        for (int i = 1; i < parts.size() - 1; i++) {
            if (parts.get(i).isEmpty()) {
                if (skip >= 0) {
                    return false;
                }
                skip = i;
            }
        }
        final int high;
        final int low;
        if (skip >= 0) {
            int partsHigh = skip;
            int partsLow = parts.size() - skip - 1;
            if (parts.getFirst().isEmpty()) {
                partsHigh--;
                if (partsHigh != 0) {
                    return false;
                }
            }
            if (parts.getLast().isEmpty()) {
                partsLow--;
                if (partsLow != 0) {
                    return false;
                }
            }
            if (HEXTETS - (partsHigh + partsLow) < 1) {
                return false;
            }
            high = partsHigh;
            low = partsLow;
        } else {
            if (parts.size() != HEXTETS || parts.getFirst().isEmpty() || parts.getLast().isEmpty()) {
                return false;
            }
            high = parts.size();
            low = 0;
        }
        for (int i = 0; i < high; i++) {
            if (!hextet(parts.get(i))) {
                return false;
            }
        }
        for (int i = parts.size() - low; i < parts.size(); i++) {
            if (!hextet(parts.get(i))) {
                return false;
            }
        }
        return true;
    }

    /// An address with a port, as a field may hold one where an element takes the address alone (eval case 136,
    /// 2026-12-01: `203.0.113.10:443` refused by the schema's IP pattern): an IPv4 address, an IPv6 address in
    /// brackets, or a host name, then `:` and a port of 0 to 65535.
    ///
    /// @param text A text.
    /// @return Its address and port, or null if it is not one.
    public static AddressPort addressPort(final String text) {
        final String stripped = text == null
                ? ""
                : text.strip();
        final int colon = stripped.lastIndexOf(':');
        if (colon <= 0 || colon == stripped.length() - 1) {
            return null;
        }
        final String port = stripped.substring(colon + 1);
        if (port.length() > 5 || !port.chars().allMatch(c -> c >= '0' && c <= '9')
            || Integer.parseInt(port) > MAX_PORT) {
            return null;
        }
        final String before = stripped.substring(0, colon);
        if (before.startsWith("[") && before.endsWith("]")) {
            final String inside = before.substring(1, before.length() - 1);
            return isIpv6(inside)
                    ? new AddressPort(inside, port)
                    : null;
        }
        return isIpv4(before) || HOST.matcher(before).matches()
                ? new AddressPort(before, port)
                : null;
    }

    /// @param values A field's values.
    /// @return True if there are some and every one is an address with a port ([#addressPort(String)]).
    public static boolean addressPorts(final Collection<String> values) {
        return values != null && !values.isEmpty() && values.stream().allMatch(value -> addressPort(value) != null);
    }

    /// @param values Addresses with ports ([#addressPorts(Collection)]).
    /// @return The regex an extract splits them with into the address and the port: the brackets of an IPv6
    /// address left out of the address when some are bracketed.
    public static String splitRegex(final Collection<String> values) {
        return values.stream().anyMatch(value -> value.strip().startsWith("["))
                ? "^\\[?([^\\]]+)\\]?:(\\d+)$"
                : "^(.+):(\\d+)$";
    }

    /// @param field  A field holding addresses with ports.
    /// @param values Its values.
    /// @return The extract entry that splits them, as words for a note: `{field: 'f', regex: '^(.+):(\d+)$',
    /// names: ['f.address', 'f.port']}`.
    public static String splitExtract(final String field, final Collection<String> values) {
        return "{field: '" + field + "', regex: '" + splitRegex(values) + "', names: ['" + field + ADDRESS_SUFFIX
               + "', '" + field + PORT_SUFFIX + "']}";
    }

    private static boolean hextet(final String text) {
        return !text.isEmpty() && text.length() <= 4 && text.chars().allMatch(c -> (c >= '0' && c <= '9')
                                                                                   || (c >= 'a' && c <= 'f')
                                                                                   || (c >= 'A' && c <= 'F'));
    }


    // --------------------------------------------------------------------------------


    /// An address and its port.
    ///
    /// @param address The address, an IPv6 one without its brackets.
    /// @param port    The port.
    public record AddressPort(String address, String port) {

    }
}
