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

package stroom.ai.impl.tools.query;

import stroom.ai.api.ElasticDocumentPages;
import stroom.ai.api.ElasticDocumentPages.Hit;
import stroom.ai.api.ElasticDocumentPages.Page;
import stroom.ai.api.ElasticDocumentPages.PageRequest;
import stroom.docref.DocRef;
import stroom.search.elastic.shared.ElasticIndexDoc;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// Tests [ObjectArrays]: arrays of objects found from the mapping's nested fields and from a sample of documents,
/// the warning a search naming two leaves of one is given, and what describe_data_source says of them.
class TestObjectArrays {

    private static final DocRef MAIL = new DocRef(ElasticIndexDoc.TYPE, "mail-uuid", "Mail");
    private static final List<String> FIELDS = List.of("EventTime", "Email.Subject", "Email.Recipients.Name",
            "Email.Recipients.Type", "Email.Recipients.Name.keyword", "Resources.name", "Resources.grants.role",
            "Resources.grants.user", "Device.Host", "Device.Ip");

    private final ElasticDocumentPages documents = Mockito.mock(ElasticDocumentPages.class);
    private final ObjectArrays objectArrays = new ObjectArrays(() -> documents);

    @Test
    void aNestedFieldIsFoundFromTheMappingAndAnOrdinaryObjectArrayFromTheSample() {
        Mockito.when(documents.nestedFields(MAIL)).thenReturn(Set.of("Email.Recipients"));
        Mockito.when(documents.page(Mockito.any())).thenReturn(page(
                Map.of("Resources", List.of(Map.of("name", "r1", "grants", List.of(Map.of("role", "admin")))),
                        "Device", Map.of("Host", "h1"), "Email", Map.of("Subject", "hi")),
                // A document holding Device as one object, another as several: an array either way.
                Map.of("Device", List.of(Map.of("Host", "h2"), Map.of("Host", "h3")))));

        final ObjectArrays.Shape shape = objectArrays.shape(MAIL, FIELDS, null, () -> false);

        assertThat(shape.arrays()).containsExactly(Map.entry("Email.Recipients", ObjectArrays.Kind.NESTED),
                Map.entry("Device", ObjectArrays.Kind.FLATTENED), Map.entry("Resources", ObjectArrays.Kind.FLATTENED),
                Map.entry("Resources.grants", ObjectArrays.Kind.FLATTENED));
        assertThat(shape.sampled()).isEqualTo(2);
        // Email is an object, not an array; a multi-field's parent (Email.Recipients.Name) is a field, not an
        // object.
        assertThat(shape.objects()).doesNotContain("Email.Recipients", "Email.Recipients.Name")
                .contains("Email", "Resources", "Resources.grants", "Device");
        final ArgumentCaptor<PageRequest> asked = ArgumentCaptor.forClass(PageRequest.class);
        Mockito.verify(documents).page(asked.capture());
        // Only the top-level objects' sources, in the order they are held, a small sample.
        assertThat(asked.getValue().fields()).containsExactlyInAnyOrder("Email", "Resources", "Device");
        assertThat(asked.getValue().sort()).extracting(ElasticDocumentPages.Sort::field)
                .containsExactly(ElasticDocumentPages.DOC_ORDER);
        assertThat(asked.getValue().size()).isEqualTo(ObjectArrays.SAMPLE_DOCUMENTS);

        assertThat(shape.arrayOf("Email.Recipients.Name")).isEqualTo("Email.Recipients");
        assertThat(shape.arrayOf("Resources.grants.role")).isEqualTo("Resources.grants");
        assertThat(shape.arrayOf("Email.Subject")).isNull();
        assertThat(shape.leaves(FIELDS)).containsEntry("Email.Recipients", List.of("Name", "Type"))
                .containsEntry("Resources", List.of("name"))
                .containsEntry("Resources.grants", List.of("role", "user"));
    }

    @Test
    void noDocumentIsReadWhereEveryObjectIsNestedOrThereIsNone() {
        Mockito.when(documents.nestedFields(MAIL)).thenReturn(Set.of("Email.Recipients", "Email"));

        final ObjectArrays.Shape shape = objectArrays.shape(MAIL, List.of("Email.Recipients.Name", "User"), null,
                () -> false);

        assertThat(shape.arrays()).containsOnlyKeys("Email", "Email.Recipients");
        assertThat(objectArrays.shape(MAIL, List.of("User", "Host"), null, () -> false).arrays())
                .containsOnlyKeys("Email", "Email.Recipients");
        Mockito.verify(documents, Mockito.never()).page(Mockito.any());
    }

    @Test
    void aSampleThatCantBeReadIsSaid() {
        Mockito.when(documents.page(Mockito.any())).thenThrow(new ElasticDocumentPages.Refusal(
                ElasticDocumentPages.Reason.TIMEOUT, "it took too long"));

        final ObjectArrays.Shape shape = objectArrays.shape(MAIL, FIELDS, null, () -> false);

        assertThat(shape.sampled()).isEqualTo(-1);
        assertThat(ObjectArrays.note(shape, FIELDS)).contains("Whether Email, Email.Recipients, Resources, "
                                                              + "Resources.grants, Device hold arrays of objects "
                                                              + "isn't known", "it took too long");
    }

    @Test
    void aSearchNamingTwoLeavesOfAFlattenedArrayIsWarnedAndOfANestedOneToldTheyArePaired() {
        Mockito.when(documents.nestedFields(MAIL)).thenReturn(Set.of("Email.Recipients"));
        Mockito.when(documents.page(Mockito.any())).thenReturn(page(Map.of("Resources", List.of(
                Map.of("name", "r1")))));

        final List<String> flattened = objectArrays.searchWarnings(MAIL, List.of("Resources.name",
                "Resources.grants.role", "EventTime"), () -> false);
        final List<String> nested = objectArrays.searchWarnings(MAIL, List.of("Email.Recipients.Name",
                "Email.Recipients.Type"), () -> false);

        assertThat(flattened).singleElement().asString()
                .startsWith("Resources.name and Resources.grants.role are leaves of Resources, an ordinary object "
                            + "array Elasticsearch flattens: they may match different objects")
                .contains("can't pair them", "Events XML", "fetch_events");
        assertThat(nested).singleElement().asString()
                .contains("nested field Email.Recipients", "joined by AND match within one object");
    }

    @Test
    void aSearchNamingOneLeafOfEachObjectReadsNothing() {
        assertThat(objectArrays.searchWarnings(MAIL, List.of("Resources.name", "Email.Recipients.Name", "User"),
                () -> false)).isEmpty();
        // Not an Elastic Index: nothing.
        assertThat(objectArrays.searchWarnings(new DocRef("Index", "l", "Lucene"), List.of("a.b", "a.c"),
                () -> false)).isEmpty();
        assertThat(objectArrays.searchWarnings(null, List.of("a.b", "a.c"), () -> false)).isEmpty();
        Mockito.verifyNoInteractions(documents);
    }

    @Test
    void twoLevelsOfNestingAreEachDescribedWithTheirOwnLeavesAndPairedWithoutReadingADocument() {
        final List<String> fields = List.of("EventTime", "Resources.Name", "Resources.Grants.Role",
                "Resources.Grants.User");
        Mockito.when(documents.nestedFields(MAIL)).thenReturn(Set.of("Resources", "Resources.Grants"));

        final ObjectArrays.Shape shape = objectArrays.shape(MAIL, fields, null, () -> false);

        assertThat(shape.arrays()).containsExactly(Map.entry("Resources", ObjectArrays.Kind.NESTED),
                Map.entry("Resources.Grants", ObjectArrays.Kind.NESTED));
        assertThat(ObjectArrays.note(shape, fields)).contains("- Resources: nested (conditions on its leaves joined "
                                                              + "by AND match within one object): Name\n"
                                                              + "- Resources.Grants: nested (conditions on its "
                                                              + "leaves joined by AND match within one object): "
                                                              + "Role, User\n");
        // Two leaves of the inner array: paired within one grant.
        assertThat(objectArrays.searchWarnings(MAIL, List.of("Resources.Grants.Role", "Resources.Grants.User"),
                () -> false)).containsExactly("Resources.Grants.Role and Resources.Grants.User are leaves of the "
                                              + "nested field Resources.Grants: conditions on them joined by AND "
                                              + "match within one object.");
        // A leaf of each level: Stroom's search nests the grant's condition within the resource's, so they are
        // paired within one resource.
        assertThat(objectArrays.searchWarnings(MAIL, List.of("Resources.Name", "Resources.Grants.User"),
                () -> false)).containsExactly("Resources.Name and Resources.Grants.User are leaves of the nested "
                                              + "field Resources: conditions on them joined by AND match within "
                                              + "one object.");
        Mockito.verify(documents, Mockito.never()).page(Mockito.any());
    }

    @Test
    void aNestedArrayInsideAnOrdinaryOneIsPairedWithinItsObjectsButNotWithItsParentsLeaves() {
        final List<String> fields = List.of("Folders.Path", "Folders.Acl.Role", "Folders.Acl.User");
        Mockito.when(documents.nestedFields(MAIL)).thenReturn(Set.of("Folders.Acl"));
        Mockito.when(documents.page(Mockito.any())).thenReturn(page(Map.of("Folders", List.of(
                Map.of("Path", "/a", "Acl", List.of(Map.of("Role", "owner", "User", "bob"))),
                Map.of("Path", "/b")))));

        final ObjectArrays.Shape shape = objectArrays.shape(MAIL, fields, null, () -> false);

        assertThat(shape.arrays()).containsExactly(Map.entry("Folders.Acl", ObjectArrays.Kind.NESTED),
                Map.entry("Folders", ObjectArrays.Kind.FLATTENED));
        assertThat(ObjectArrays.note(shape, fields)).contains("- Folders.Acl: nested (conditions on its leaves "
                                                              + "joined by AND match within one object): Role, "
                                                              + "User\n")
                .contains("- Folders: an ordinary object array, flattened (conditions on two of its leaves may "
                          + "match different objects; Events XML keeps each object whole): Path\n");
        assertThat(objectArrays.searchWarnings(MAIL, List.of("Folders.Acl.Role", "Folders.Acl.User"),
                () -> false)).singleElement().asString().contains("nested field Folders.Acl",
                "match within one object");
        // A folder's path and an entry of its Acl: the folders are flattened, so they may be different folders'.
        assertThat(objectArrays.searchWarnings(MAIL, List.of("Folders.Path", "Folders.Acl.User"), () -> false))
                .singleElement().asString()
                .startsWith("Folders.Path and Folders.Acl.User are leaves of Folders, an ordinary object array "
                            + "Elasticsearch flattens: they may match different objects");
    }

    @Test
    void anOrdinaryArrayInsideAnOrdinaryOneIsWarnedAtEachLevelItsLeavesShare() {
        Mockito.when(documents.page(Mockito.any())).thenReturn(page(Map.of("Devices", List.of(
                Map.of("Host", "h1", "Ports", List.of(Map.of("Number", "22", "Proto", "tcp")))))));

        final ObjectArrays.Shape shape = objectArrays.shape(MAIL, List.of("Devices.Host", "Devices.Ports.Number",
                "Devices.Ports.Proto"), null, () -> false);

        assertThat(shape.arrays()).containsExactly(Map.entry("Devices", ObjectArrays.Kind.FLATTENED),
                Map.entry("Devices.Ports", ObjectArrays.Kind.FLATTENED));
        assertThat(shape.leaves(List.of("Devices.Host", "Devices.Ports.Number", "Devices.Ports.Proto")))
                .containsExactly(Map.entry("Devices", List.of("Host")),
                        Map.entry("Devices.Ports", List.of("Number", "Proto")));
        assertThat(objectArrays.searchWarnings(MAIL, List.of("Devices.Ports.Number", "Devices.Ports.Proto"),
                () -> false)).singleElement().asString()
                .startsWith("Devices.Ports.Number and Devices.Ports.Proto are leaves of Devices.Ports, an ordinary "
                            + "object array");
        assertThat(objectArrays.searchWarnings(MAIL, List.of("Devices.Host", "Devices.Ports.Number"), () -> false))
                .singleElement().asString()
                .startsWith("Devices.Host and Devices.Ports.Number are leaves of Devices, an ordinary object array");
        // All three: the host and a port may be different devices', and a port's number and protocol different
        // ports'.
        assertThat(objectArrays.searchWarnings(MAIL, List.of("Devices.Host", "Devices.Ports.Number",
                "Devices.Ports.Proto"), () -> false))
                .satisfiesExactly(
                        devices -> assertThat(devices).startsWith("Devices.Host and Devices.Ports.Number and "
                                                                  + "Devices.Ports.Proto are leaves of Devices, an "
                                                                  + "ordinary object array"),
                        ports -> assertThat(ports).startsWith("Devices.Ports.Number and Devices.Ports.Proto are "
                                                              + "leaves of Devices.Ports, an ordinary object "
                                                              + "array"));
    }

    @Test
    void anOrdinaryArrayInsideANestedOneIsWarnedForItsOwnLeaves() {
        Mockito.when(documents.nestedFields(MAIL)).thenReturn(Set.of("Resources"));
        Mockito.when(documents.page(Mockito.any())).thenReturn(page(Map.of("Resources", List.of(
                Map.of("Name", "r1", "Labels", List.of(Map.of("Key", "env", "Value", "prod")))))));

        final List<String> warnings = objectArrays.searchWarnings(MAIL, List.of("Resources.Labels.Key",
                "Resources.Labels.Value"), () -> false);

        assertThat(warnings).singleElement().asString()
                .startsWith("Resources.Labels.Key and Resources.Labels.Value are leaves of Resources.Labels, an "
                            + "ordinary object array");
        // A resource's name and one of its labels: paired within the resource.
        assertThat(objectArrays.searchWarnings(MAIL, List.of("Resources.Name", "Resources.Labels.Key"),
                () -> false)).singleElement().asString().contains("nested field Resources");
    }

    @Test
    void theSharedObjectsAreThoseHoldingTwoOrMoreOfTheFields() {
        assertThat(ObjectArrays.shared(List.of("a.b.c", "a.b.d", "a.e", "f", "a.b.c")))
                .containsExactly("a", "a.b");
        assertThat(ObjectArrays.shared(List.of("a.b", "c.d"))).isEmpty();
        assertThat(ObjectArrays.shared(null)).isEmpty();
    }

    @Test
    void theNoteListsEachArrayWithItsLeavesAndWhetherItKeepsItsPairing() {
        final ObjectArrays.Shape shape = new ObjectArrays.Shape(Map.of("Email.Recipients", ObjectArrays.Kind.NESTED),
                12, null, List.of());

        assertThat(ObjectArrays.note(shape, FIELDS))
                .isEqualTo("\nArrays of objects (from the mapping's nested fields and a sample of 12 documents), "
                           + "each with its leaves:\n- Email.Recipients: nested (conditions on its leaves joined by "
                           + "AND match within one object): Name, Type\n");
        assertThat(ObjectArrays.note(new ObjectArrays.Shape(Map.of("Resources", ObjectArrays.Kind.FLATTENED), 3,
                null, List.of("Resources")), FIELDS))
                .contains("- Resources: an ordinary object array, flattened (conditions on two of its leaves may "
                          + "match different objects; Events XML keeps each object whole): name, grants.role, "
                          + "grants.user");
        assertThat(ObjectArrays.note(ObjectArrays.Shape.NONE, FIELDS)).isEmpty();
    }

    @Test
    void theArraysInADocumentAreFoundAtAnyDepthAndUnderDottedKeys() {
        assertThat(ObjectArrays.arraysIn(Map.of("a", Map.of("b", List.of(Map.of("c", List.of(Map.of("d", 1)))),
                "tags", List.of("x", "y")), "e.f", List.of(List.of(Map.of("g", 1))))))
                .containsExactlyInAnyOrder("a.b", "a.b.c", "e.f");
        assertThat(ObjectArrays.arraysIn(Map.of())).isEmpty();
    }

    @SafeVarargs
    private static Page page(final Map<String, Object>... sources) {
        return new Page(Arrays.stream(sources).map(source -> new Hit("id", source)).toList(), null, "{}",
                1);
    }
}
