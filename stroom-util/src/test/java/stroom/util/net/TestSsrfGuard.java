/*
 * Copyright 2016-2026 Crown Copyright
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

package stroom.util.net;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestSsrfGuard {

    @Test
    void requirePublicHostRejectsAllInternalAddresses() {
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://127.0.0.1/x"));                 // loopback
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://169.254.169.254/latest/meta")); // cloud metadata
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://10.0.0.5:8080/"));              // RFC1918
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://192.168.1.1/"));               // RFC1918
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://172.16.0.1/"));                // RFC1918
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://0.0.0.0/"));                   // wildcard
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://[::1]:9200/"));                // IPv6 loopback
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://100.64.0.1/"));                // carrier-grade NAT
    }

    @Test
    void requirePublicHostAllowsPublicAddresses() {
        assertThatCode(() -> SsrfGuard.requirePublicHost("https://8.8.8.8/v1/models"))
                .doesNotThrowAnyException();
        assertThatCode(() -> SsrfGuard.requirePublicHost("https://1.1.1.1/"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectMetadataAndWildcardBlocksMetadataButAllowsPrivateAndLoopback() {
        // Never-legitimate targets are blocked...
        assertBlocked(() -> SsrfGuard.rejectMetadataAndWildcard("http://169.254.169.254/latest/meta"));
        assertBlocked(() -> SsrfGuard.rejectMetadataAndWildcard("http://0.0.0.0:9200/"));

        // ...but loopback and private addresses are allowed, because an Elasticsearch cluster legitimately
        // lives there (dev on localhost, internal clusters on RFC1918).
        assertThatCode(() -> SsrfGuard.rejectMetadataAndWildcard("http://127.0.0.1:9200/"))
                .doesNotThrowAnyException();
        assertThatCode(() -> SsrfGuard.rejectMetadataAndWildcard("http://10.1.2.3:9200/"))
                .doesNotThrowAnyException();
        assertThatCode(() -> SsrfGuard.rejectMetadataAndWildcard("https://8.8.8.8:9200/"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectMetadataAndWildcardBlocksMetadataEmbeddedInIpv6() {
        // 169.254.169.254 is a9fe:a9fe in hex.
        assertBlocked(() -> SsrfGuard.rejectMetadataAndWildcard("http://[64:ff9b::a9fe:a9fe]/latest/meta"));
        assertBlocked(() -> SsrfGuard.rejectMetadataAndWildcard("http://[64:ff9b::169.254.169.254]/"));
        assertBlocked(() -> SsrfGuard.rejectMetadataAndWildcard("http://[64:ff9b:1::a9fe:a9fe]/"));
        assertBlocked(() -> SsrfGuard.rejectMetadataAndWildcard("http://[2002:a9fe:a9fe::1]/"));
        assertBlocked(() -> SsrfGuard.rejectMetadataAndWildcard("http://[::169.254.169.254]/"));
        assertBlocked(() -> SsrfGuard.rejectMetadataAndWildcard("http://[::a9fe:a9fe]/"));
        // IPv4-mapped, which Java turns into an IPv4 address itself.
        assertBlocked(() -> SsrfGuard.rejectMetadataAndWildcard("http://[::ffff:169.254.169.254]/"));
        // Embedded multicast (224.0.0.1) and wildcard (0.0.0.0).
        assertBlocked(() -> SsrfGuard.rejectMetadataAndWildcard("http://[64:ff9b::e000:1]/"));
        assertBlocked(() -> SsrfGuard.rejectMetadataAndWildcard("http://[2002:e000:1::1]/"));
        assertBlocked(() -> SsrfGuard.rejectMetadataAndWildcard("http://[64:ff9b::]/"));
        assertBlocked(() -> SsrfGuard.rejectMetadataAndWildcard("http://[2002::1]/"));
        assertBlocked(() -> SsrfGuard.rejectMetadataAndWildcard("http://[::224.0.0.1]/"));
        // IPv4-translated.
        assertBlocked(() -> SsrfGuard.rejectMetadataAndWildcard("http://[::ffff:0:a9fe:a9fe]/"));
        // The IPv6 wildcard itself.
        assertBlocked(() -> SsrfGuard.rejectMetadataAndWildcard("http://[::]/"));
    }

    @Test
    void rejectMetadataAndWildcardAllowsOtherAddressesEmbeddedInIpv6() {
        // On an IPv6-only network DNS64 gives every IPv4-only host a 64:ff9b:: address, so these must
        // be treated just as the IPv4 address inside them would be: public (8.8.8.8), private (10.1.2.3)
        // and loopback (127.0.0.1) are all allowed at this level.
        assertAllowed(() -> SsrfGuard.rejectMetadataAndWildcard("http://[64:ff9b::808:808]:9200/"));
        assertAllowed(() -> SsrfGuard.rejectMetadataAndWildcard("http://[64:ff9b::a01:203]:9200/"));
        assertAllowed(() -> SsrfGuard.rejectMetadataAndWildcard("http://[64:ff9b::7f00:1]:9200/"));
        assertAllowed(() -> SsrfGuard.rejectMetadataAndWildcard("http://[64:ff9b:1::a01:203]:9200/"));
        assertAllowed(() -> SsrfGuard.rejectMetadataAndWildcard("http://[2002:808:808::1]:9200/"));
        assertAllowed(() -> SsrfGuard.rejectMetadataAndWildcard("http://[::10.1.2.3]:9200/"));
        assertAllowed(() -> SsrfGuard.rejectMetadataAndWildcard("http://[::ffff:0:a01:203]:9200/"));
        // IPv6 loopback and ordinary IPv6 addresses are unaffected.
        assertAllowed(() -> SsrfGuard.rejectMetadataAndWildcard("http://[::1]:9200/"));
        assertAllowed(() -> SsrfGuard.rejectMetadataAndWildcard("http://[2606:4700:4700::1111]/"));
        // Only the first 16 bits make an address 6to4, so 2001:... with a9fe:a9fe further in is not.
        assertAllowed(() -> SsrfGuard.rejectMetadataAndWildcard("http://[2001:db8:a9fe:a9fe::1]/"));
    }

    @Test
    void requirePublicHostRejectsInternalAddressesEmbeddedInIpv6() {
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://[64:ff9b::7f00:1]/"));      // 127.0.0.1
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://[64:ff9b::a9fe:a9fe]/"));   // 169.254.169.254
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://[64:ff9b::6440:1]/"));      // 100.64.0.1
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://[64:ff9b::ac10:fe01]/"));   // 172.16.254.1
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://[64:ff9b:1::a00:5]/"));     // 10.0.0.5
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://[2002:7f00:1::]/"));        // 127.0.0.1
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://[2002:c0a8:101::]/"));      // 192.168.1.1
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://[::127.0.0.1]/"));
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://[::10.0.0.5]/"));
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://[::ffff:0:7f00:1]/"));      // 127.0.0.1
        assertBlocked(() -> SsrfGuard.requirePublicHost("http://[::]/"));
    }

    @Test
    void natPrefixesWhoseLayoutIsNotKnownAreNotLookedInside() {
        // Only the first /96 of the local-use NAT64 prefix (64:ff9b:1::/48) is looked inside. Elsewhere
        // in it the place of the IPv4 address depends on how the network has set it up, and guessing
        // would block good addresses, e.g. the last 32 bits are all zero for every host in some layouts.
        assertAllowed(() -> SsrfGuard.rejectMetadataAndWildcard("http://[64:ff9b:1:1::a9fe:a9fe]/"));
        assertAllowed(() -> SsrfGuard.rejectMetadataAndWildcard("http://[64:ff9b:1:a01:2:300::]/"));
    }

    @Test
    void requirePublicHostAllowsPublicAddressesEmbeddedInIpv6() {
        assertAllowed(() -> SsrfGuard.requirePublicHost("https://[64:ff9b::808:808]/"));    // 8.8.8.8
        assertAllowed(() -> SsrfGuard.requirePublicHost("https://[64:ff9b:1::808:808]/"));
        assertAllowed(() -> SsrfGuard.requirePublicHost("https://[2002:808:808::1]/"));
        assertAllowed(() -> SsrfGuard.requirePublicHost("https://[2606:4700:4700::1111]/"));
    }

    @Test
    void malformedOrHostlessUrlsAreRejected() {
        assertBlocked(() -> SsrfGuard.requirePublicHost("not a url"));
        assertBlocked(() -> SsrfGuard.requirePublicHost("/relative/only"));
    }

    private static void assertAllowed(final ThrowingCallable call) {
        assertThatCode(call).doesNotThrowAnyException();
    }

    private static void assertBlocked(final ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(IllegalArgumentException.class);
    }
}
