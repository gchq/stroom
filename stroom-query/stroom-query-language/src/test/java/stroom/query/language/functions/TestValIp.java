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

import stroom.util.json.JsonUtil;

import com.google.common.net.InetAddresses;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestValIp {

    @Test
    void shownInItsShortestForm() {
        assertThat(ip("10.0.0.1")).hasToString("10.0.0.1");
        assertThat(ip("2001:DB8:0:0:0:0:0:1")).hasToString("2001:db8::1");
        assertThat(ip("::1")).hasToString("::1");
    }

    // So that values that are equal are stored and grouped as one.
    @Test
    void ipv4IsNeverInItsIpv6Form() {
        final ValIp mapped = ValIp.create(new byte[]{0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xff, (byte) 0xff,
                10, 0, 0, 1});
        assertThat(mapped).isEqualTo(ip("10.0.0.1")).hasSameHashCodeAs(ip("10.0.0.1"));
        assertThat(mapped.isIpv4()).isTrue();
        assertThat(mapped.getBytes()).hasSize(4);
        assertThat(ip("2001:db8::1").getBytes()).hasSize(16);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 3, 5, 15, 17})
    void bytesOfNoAddress(final int length) {
        final byte[] bytes = new byte[length];
        assertThatThrownBy(() -> ValIp.create(bytes))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("An IP address has 4 or 16 bytes, not " + length);
    }

    // Its bytes are its own, so it can't be changed.
    @Test
    void bytesAreACopy() {
        final ValIp ip = ip("10.0.0.1");
        ip.getBytes()[0] = 99;
        assertThat(ip).hasToString("10.0.0.1");
    }

    @Test
    void isNotANumber() {
        final ValIp ip = ip("10.0.0.1");
        assertThat(ip.type()).isEqualTo(Type.IP);
        assertThat(ip.type().isNumber()).isFalse();
        assertThat(ip.hasNumericValue()).isFalse();
        assertThat(ip.toLong()).isNull();
        assertThat(ip.toDouble()).isNull();
        assertThat(ip.toBoolean()).isNull();
        assertThat(ip.unwrap()).isEqualTo(InetAddresses.forString("10.0.0.1"));
    }

    // IPv4 first, then each by its bytes as numbers, so 10.0.0.2 is before 192.168.0.1 and 10.0.0.10.
    @Test
    void sortsByAddress() {
        final List<Val> values = new ArrayList<>(List.of(ip("::1"), ip("192.168.0.1"), ip("10.0.0.10"),
                ip("10.0.0.2"), ip("2001:db8::1")));
        values.sort(ip("10.0.0.1").getDefaultComparator(false));
        assertThat(values).containsExactly(ip("10.0.0.2"), ip("10.0.0.10"), ip("192.168.0.1"), ip("::1"),
                ip("2001:db8::1"));
    }

    @Test
    void json() {
        for (final ValIp ip : List.of(ip("10.0.0.1"), ip("2001:db8::1"))) {
            final String json = JsonUtil.writeValueAsString(ip);
            assertThat(json).containsPattern("\"value\"\\s*:\\s*\"" + ip + "\"");
            assertThat(JsonUtil.readValue(json, Val.class)).isEqualTo(ip);
        }
    }

    @Test
    void fromJava() {
        assertThat(Val.create(InetAddresses.forString("10.0.0.1"))).isEqualTo(ip("10.0.0.1"));
    }

    private static ValIp ip(final String text) {
        return ValIp.create(InetAddresses.forString(text));
    }
}
