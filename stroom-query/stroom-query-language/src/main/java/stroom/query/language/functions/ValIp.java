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

package stroom.query.language.functions;

import stroom.util.shared.SerialisationTestConstructor;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.google.common.net.InetAddresses;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Objects;

/// An IPv4 or IPv6 address. Each has one form: an IPv4 address is never in its IPv6 form.
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class ValIp implements Val {

    public static final Type TYPE = Type.IP;

    private static final Comparator<Val> COMPARATOR = ValComparators.asGenericComparator(
            ValIp.class, ValComparators.AS_IP_COMPARATOR);
    private static final int IPV4_BYTES = 4;
    private static final int IPV6_BYTES = 16;

    @JsonProperty
    private final String value;
    @JsonIgnore
    private final byte[] bytes;
    @JsonIgnore
    private final InetAddress address;

    @JsonCreator
    private ValIp(@JsonProperty("value") final String value) {
        this(InetAddresses.forString(Objects.requireNonNull(value, "Value is null")));
    }

    @SerialisationTestConstructor
    private ValIp() {
        this("10.0.0.1");
    }

    private ValIp(final InetAddress address) {
        final InetAddress oneForm = InetAddresses.isMappedIPv4Address(InetAddresses.toAddrString(address))
                ? InetAddresses.getCoercedIPv4Address(address)
                : address;
        this.address = oneForm;
        this.bytes = oneForm.getAddress();
        this.value = InetAddresses.toAddrString(oneForm);
    }

    /// Creates an address.
    ///
    /// @param address The address, which is never looked up.
    /// @return The address, in its one form.
    public static ValIp create(final InetAddress address) {
        return new ValIp(Objects.requireNonNull(address, "Address is null"));
    }

    /// Creates an address of its bytes, as it is stored.
    ///
    /// @param bytes 4 bytes of an IPv4 address or 16 of an IPv6 one.
    /// @return The address.
    /// @throws IllegalArgumentException If there are not 4 or 16 bytes.
    public static ValIp create(final byte[] bytes) {
        if (bytes.length != IPV4_BYTES && bytes.length != IPV6_BYTES) {
            throw new IllegalArgumentException("An IP address has 4 or 16 bytes, not " + bytes.length);
        }
        try {
            return new ValIp(InetAddress.getByAddress(bytes));
        } catch (final UnknownHostException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    /// Gets the address.
    ///
    /// @return The address.
    @JsonIgnore
    public InetAddress getAddress() {
        return address;
    }

    /// Gets the bytes of the address, as it is stored: 4 for IPv4 and 16 for IPv6.
    ///
    /// @return A copy of the bytes.
    @JsonIgnore
    public byte[] getBytes() {
        return bytes.clone();
    }

    /// Tells whether this is an IPv4 address.
    ///
    /// @return True if it is IPv4, and false if it is IPv6.
    @JsonIgnore
    public boolean isIpv4() {
        return address instanceof Inet4Address;
    }

    @Override
    public String toString() {
        return value;
    }

    @Override
    public Integer toInteger() {
        return null;
    }

    @Override
    public Long toLong() {
        return null;
    }

    @Override
    public Float toFloat() {
        return null;
    }

    @Override
    public Double toDouble() {
        return null;
    }

    @Override
    public Boolean toBoolean() {
        return null;
    }

    @Override
    public void appendString(final StringBuilder sb) {
        // There is no literal of an IP address, so it is written as a cast of its text.
        sb.append("toIp('").append(this).append("')");
    }

    @Override
    public Type type() {
        return TYPE;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        return Arrays.equals(bytes, ((ValIp) o).bytes);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bytes);
    }

    @Override
    public Comparator<Val> getDefaultComparator(final boolean isCaseSensitive) {
        return COMPARATOR;
    }

    @Override
    public Object unwrap() {
        return address;
    }

    /// Compares two addresses: IPv4 before IPv6, and then by their bytes as unsigned numbers.
    ///
    /// @param other The other address.
    /// @return Less than zero if this is first, zero if they are the same, and more than zero if this is last.
    int compareAddress(final ValIp other) {
        final int byLength = Integer.compare(bytes.length, other.bytes.length);
        return byLength != 0
                ? byLength
                : Arrays.compareUnsigned(bytes, other.bytes);
    }
}
