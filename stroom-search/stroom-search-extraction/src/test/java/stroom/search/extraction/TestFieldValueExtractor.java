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

package stroom.search.extraction;

import stroom.index.shared.IndexFieldImpl;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;
import stroom.query.common.v2.StringFieldValue;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDecimal;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValIp;
import stroom.query.language.functions.ValJson;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValString;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestFieldValueExtractor {

    private static final String FIELD_NAME = "field";

    @Test
    void testKeyword() {
        assertThat(convert(FieldType.KEYWORD, "jbloggs"))
                .isEqualTo(ValString.create("jbloggs"));
    }

    @Test
    void testIpv4Address() {
        assertThat(convert(FieldType.IPV4_ADDRESS, "192.168.1.2"))
                .isInstanceOf(ValIp.class)
                .hasToString("192.168.1.2");
    }

    @Test
    void testIpv6Address() {
        // A field of IP addresses holds IPv6 addresses too
        assertThat(convert(FieldType.IPV4_ADDRESS, "2001:DB8::1"))
                .isInstanceOf(ValIp.class)
                .hasToString("2001:db8::1");
    }

    @Test
    void testIpAddress_notAnAddress() {
        // Text that can't be read as the type of its field is no value
        assertThat(convert(FieldType.IPV4_ADDRESS, "not an address"))
                .isNull();
    }

    @Test
    void testDuration() {
        assertThat(convert(FieldType.DURATION, "1h30m"))
                .isEqualTo(ValDuration.create(Duration.ofMinutes(90)));
    }

    @Test
    void testDecimal() {
        assertThat(convert(FieldType.DECIMAL, "0.30000000000000000001"))
                .isEqualTo(ValDecimal.create(new BigDecimal("0.30000000000000000001")));
    }

    @Test
    void testDay() {
        assertThat(convert(FieldType.DAY, "2026-12-08"))
                .isEqualTo(ValDate.create(LocalDate.of(2026, 12, 8)));
    }

    @Test
    void testText() {
        assertThat(convert(FieldType.TEXT, "the cat sat"))
                .isEqualTo(ValString.create("the cat sat"));
    }

    @Test
    void testDate_iso() {
        assertThat(convert(FieldType.DATE, "2026-10-23T11:19:40.000Z"))
                .isEqualTo(ValDateTime.create(1792754380000L));
    }

    @Test
    void testDate_isoWithoutMillis() {
        assertThat(convert(FieldType.DATE, "2026-10-23T11:19:40Z"))
                .isEqualTo(ValDateTime.create(1792754380000L));
    }

    @Test
    void testDate_epochMillis() {
        assertThat(convert(FieldType.DATE, "1792754380000"))
                .isEqualTo(ValDateTime.create(1792754380000L));
    }

    @Test
    void testDate_invalid() {
        assertThat(convert(FieldType.DATE, "not a date"))
                .isNull();
    }

    @Test
    void testLong() {
        assertThat(convert(FieldType.LONG, "-5"))
                .isEqualTo(ValLong.create(-5L));
    }

    @Test
    void testLong_longBoundaries() {
        assertThat(convert(FieldType.LONG, "9223372036854775807"))
                .isEqualTo(ValLong.create(Long.MAX_VALUE));
        assertThat(convert(FieldType.LONG, "-9223372036854775808"))
                .isEqualTo(ValLong.create(Long.MIN_VALUE));
    }

    @Test
    void testLong_beyondRangeOfLong() {
        // An Elasticsearch `unsigned_long` value no Val type can hold is left blank
        assertThat(convert(FieldType.LONG, "18446744073709551615"))
                .isNull();
        assertThat(convert(FieldType.LONG, "9223372036854775808"))
                .isNull();
        assertThat(convert(FieldType.LONG, "-9223372036854775809"))
                .isNull();
    }

    @Test
    void testLong_invalid() {
        assertThat(convert(FieldType.LONG, "abc"))
                .isNull();
    }

    @Test
    void testLong_decimal() {
        // Not a whole number, so not beyond the range of a long, just not a long
        assertThat(convert(FieldType.LONG, "1.5"))
                .isNull();
    }

    @Test
    void testConvertList_keyword() {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create(FIELD_NAME);
        final FieldValueExtractor extractor = new FieldValueExtractor(
                fieldIndex,
                new IndexField[]{createField(FieldType.KEYWORD)});

        final List<FieldValue> fieldValues = extractor.convert(List.of(
                new StringFieldValue(FIELD_NAME, "jbloggs"),
                new StringFieldValue("unknown", "ignored")));

        assertThat(fieldValues)
                .extracting(FieldValue::value)
                .containsExactly(ValString.create("jbloggs"));
    }

    // A pipeline gives an object as its JSON text, which is read as JSON, and text that isn't JSON is an error.
    @Test
    void testJson() {
        assertThat(convert(FieldType.JSON, "{\"user\": {\"name\": \"bob\"}}"))
                .isEqualTo(ValJson.parse("{\"user\":{\"name\":\"bob\"}}"));
        final Val notJson = convert(FieldType.JSON, "not json");
        assertThat(notJson).isInstanceOf(ValErr.class);
        assertThat(notJson.toString()).contains("The value of field 'field' isn't JSON");
    }

    private Val convert(final FieldType fieldType, final String value) {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create(FIELD_NAME);
        final FieldValueExtractor extractor = new FieldValueExtractor(
                fieldIndex,
                new IndexField[]{createField(fieldType)});
        return extractor.convert(0, value).value();
    }

    private IndexField createField(final FieldType fieldType) {
        return IndexFieldImpl.builder()
                .fldName(FIELD_NAME)
                .fldType(fieldType)
                .build();
    }
}
