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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueDiff;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.draft.GroupCatalogues;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.generation.ModelReader;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.documentation.shared.DocumentationDoc;
import stroom.feed.shared.FeedDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The build's catalogue in its source notes: carried from the promoted notes into a next version's build, what
/// changed since, and written back.
class TestCatalogueNotes {

    private static final String BUILD = "acme-v2";

    private final BuildWorld world = new BuildWorld();
    private final DocFinder docFinder = Mockito.mock(DocFinder.class);
    private final CatalogueNotes notes = new CatalogueNotes(world.guard(), world.documentAccess,
            new DocumentWrites(world.documentAccess), new FeedNames(() -> docFinder, world.documentAccess));

    @Test
    void aNextVersionStartsFromThePromotedCatalogueCarriedInAsAWorkingCopy() {
        final DocRef pipeline = promoted();

        final String said = notes.carryInto(BUILD, pipeline).orElseThrow();

        assertThat(said).contains("'Acme - Source notes' carried into the build", "2 event type(s)");
        final Catalogue carried = notes.catalogue(BUILD).orElseThrow();
        assertThat(carried.eventTypes()).extracting(EventType::typeId).containsExactly("Authenticate-Logon",
                "Authenticate-Logoff");
        assertThat(carried.eventTypes()).allSatisfy(type -> assertThat(type.confirmed()).isTrue());
        assertThat(notes.promoted(BUILD)).contains(carried);
        assertThat(notes.changedSincePromoted(BUILD).orElseThrow().none()).isTrue();
        // The build has notes now: not carried again.
        assertThat(notes.carryInto(BUILD, pipeline)).isEmpty();
    }

    @Test
    void aNextVersionStartsFromThePromotedCatalogueBesideItsFeedBeforeThePipelineIsCopied() {
        final DocRef pipeline = promoted();
        final DocRef feed = world.add(FeedDoc.TYPE, "ACME", world.folder("System/Feeds/Acme").uuid, "promoted-feed")
                .docRef();
        Mockito.when(docFinder.findByName(FeedDoc.TYPE, "*", true)).thenReturn(List.of(feed));

        assertThat(notes.carryBesideFeeds(BUILD, List.of("OTHER"))).isEmpty();
        final String said = notes.carryBesideFeeds(BUILD, List.of("acme")).orElseThrow();

        assertThat(said).contains("'Acme - Source notes' carried into the build", "2 event type(s)");
        final Catalogue carried = notes.catalogue(BUILD).orElseThrow();
        assertThat(carried.eventTypes()).extracting(EventType::typeId).containsExactly("Authenticate-Logon",
                "Authenticate-Logoff");
        assertThat(carried.eventTypes()).allSatisfy(type -> assertThat(type.confirmed()).isTrue());
        assertThat(notes.promoted(BUILD)).contains(carried);
        // Carried once: neither again nor by the pipeline's copy later.
        assertThat(notes.carryBesideFeeds(BUILD, List.of("ACME"))).isEmpty();
        assertThat(notes.carryInto(BUILD, pipeline)).isEmpty();
        assertThat(world.docs.values().stream()
                .filter(DocumentationDoc.class::isInstance)
                .map(DocumentationDoc.class::cast)
                .filter(doc -> doc.getName().equals("Acme - Source notes")))
                .hasSize(2);
    }

    @Test
    void whatChangedSinceThePromotedCatalogueIsSaidAndTheRestOfTheNotesKept() {
        notes.carryInto(BUILD, promoted());
        final Catalogue carried = notes.catalogue(BUILD).orElseThrow();
        final List<EventType> types = new ArrayList<>(carried.eventTypes());
        types.removeFirst();
        notes.write(null, BUILD, "Acme", carried.withEventTypes(types));

        final CatalogueDiff.Diff diff = notes.changedSincePromoted(BUILD).orElseThrow();

        assertThat(diff.removed()).containsExactly("Authenticate-Logon");
        final String text = world.docs.values().stream()
                .filter(DocumentationDoc.class::isInstance)
                .map(DocumentationDoc.class::cast)
                .filter(doc -> doc.getName().equals("Acme - Source notes") && !doc.getUuid().equals("promoted-notes"))
                .findFirst()
                .orElseThrow()
                .getData();
        assertThat(text).startsWith("# Acme source notes\n\nAcme's VPN.");
        assertThat(SourceNotes.readNotes(text)).containsEntry("source", "Acme");
    }

    // Eval case 150 (2026-12-05): a promoted heartbeat rule kept as Unknown was lost from a new version's draft, as
    // the catalogue carried had no entry for it.
    @Test
    void theTranslationsRulesKeptAsUnknownAreRecordedTheRestOfTheCatalogueAsItWas() {
        notes.carryInto(BUILD, promoted());
        final Map<String, Object> before = notesInBuild();
        final Catalogue.KeptUnknown heartbeats = new Catalogue.KeptUnknown("heartbeats",
                List.of(stroom.ai.impl.tools.generation.Condition.fromJson(Map.of("field", "action", "equals",
                        "ping"))), "heartbeats, no user activity", false, "Unknown", null);

        assertThat(notes.recordKeptUnknown(null, BUILD, List.of(heartbeats))).isTrue();

        final Catalogue now = notes.catalogue(BUILD).orElseThrow();
        assertThat(now.keptUnknown()).containsExactly(heartbeats);
        assertThat(now.withKeptUnknown(List.of())).isEqualTo(notes.promoted(BUILD).orElseThrow());
        final Map<String, Object> after = notesInBuild();
        assertThat(after.get(GroupCatalogues.CONFIRMING)).isEqualTo(before.get(GroupCatalogues.CONFIRMING));
        assertThat(after.get(GroupCatalogues.MADE_BY)).isEqualTo(before.get(GroupCatalogues.MADE_BY));
        // The same again: nothing written.
        assertThat(notes.recordKeptUnknown(null, BUILD, List.of(heartbeats))).isFalse();
        // None kept now: those recorded are taken out.
        assertThat(notes.recordKeptUnknown(null, BUILD, List.of())).isTrue();
        assertThat(notes.catalogue(BUILD).orElseThrow().keptUnknown()).isEmpty();
    }

    @Test
    void aBuildWithNoCatalogueRecordsNoRulesKeptAsUnknown() {
        assertThat(notes.recordKeptUnknown(null, BUILD, List.of(new Catalogue.KeptUnknown("heartbeats", List.of(),
                "heartbeats", false, null, null)))).isFalse();
        assertThat(notes.catalogue(BUILD)).isEmpty();
    }

    private Map<String, Object> notesInBuild() {
        return SourceNotes.readNotes(world.docs.values().stream()
                .filter(DocumentationDoc.class::isInstance)
                .map(DocumentationDoc.class::cast)
                .filter(doc -> doc.getName().equals("Acme - Source notes") && !doc.getUuid().equals("promoted-notes"))
                .findFirst()
                .orElseThrow()
                .getData());
    }

    @Test
    void aBuildWithNoNotesGetsOneWhenItsCatalogueIsWritten() {
        assertThat(notes.catalogue(BUILD)).isEmpty();
        assertThat(notes.promoted(BUILD)).isEmpty();

        notes.write(null, BUILD, "Acme", new Catalogue(List.of(), Catalogue.CatchAll.CONFIRMED, null));

        assertThat(notes.catalogue(BUILD).orElseThrow().catchAll().confirmed()).isTrue();
        assertThat(notes.changedSincePromoted(BUILD)).isEmpty();
    }

    @Test
    void notesMadeAfterTheTranslationWasWrittenAreLinkedFromItsXsltItsOwnTextKept() {
        final String own = "Translates Acme's VPN.\n\nAsk the network team before changing it.";
        final DocRef xslt = world.inBuild(BUILD, XsltDoc.TYPE, "Acme-V2.0-EVENTS", "build-xslt");
        world.docs.put("build-xslt", XsltDoc.builder().uuid("build-xslt").name("Acme-V2.0-EVENTS").version("v0")
                .description(KeptMapping.withMapping(own, KeptMapping.TRANSLATION, Map.of("mapping", Map.of())))
                .build());
        // An XSLT keeping no translation mapping (an indexing one, say) is left alone.
        world.inBuild(BUILD, XsltDoc.TYPE, "Acme indexing", "build-index-xslt");

        notes.write(null, BUILD, "Acme", new Catalogue(List.of(), Catalogue.CatchAll.CONFIRMED, null));

        final String description = ((XsltDoc) world.docs.get(xslt.getUuid())).getDescription();
        final DocRef linked = KeptMapping.readSourceNotes(description).orElseThrow();
        assertThat(world.docs.get(linked.getUuid())).isInstanceOf(DocumentationDoc.class);
        assertThat(linked.getName()).isEqualTo("Acme - Source notes");
        assertThat(KeptMapping.withoutBlock(description, null)).isEqualTo(own);
        assertThat(KeptMapping.readSourceNotes(((XsltDoc) world.docs.get("build-index-xslt")).getDescription()))
                .isEmpty();
        // Linked already: not written again.
        final int saves = world.saves.get();
        assertThat(SourceNotesLinks.linkTranslations(world.guard(), world.documentAccess, BUILD)).isEmpty();
        assertThat(world.saves.get()).isEqualTo(saves);
    }

    @Test
    void notesCarriedIntoABuildAreLinkedByThePromotedDocTheWorkingCopyIsOf() {
        final DocRef pipeline = promoted();
        world.inBuild(BUILD, XsltDoc.TYPE, "Acme-V2.0-EVENTS", "build-xslt");
        world.docs.put("build-xslt", XsltDoc.builder().uuid("build-xslt").name("Acme-V2.0-EVENTS").version("v0")
                .description(KeptMapping.withMapping("", KeptMapping.TRANSLATION, Map.of("mapping", Map.of())))
                .build());

        notes.carryInto(BUILD, pipeline).orElseThrow();

        assertThat(KeptMapping.readSourceNotes(((XsltDoc) world.docs.get("build-xslt")).getDescription())
                .orElseThrow().getUuid()).isEqualTo("promoted-notes");
        assertThat(SourceNotesLinks.notesOf(world.guard(), BUILD).orElseThrow().getUuid())
                .isEqualTo("promoted-notes");
        assertThat(SourceNotesLinks.notesOf(world.guard(), null)).isEmpty();
        assertThat(SourceNotesLinks.linked(world.guard(), "no-such-build", "text")).isEqualTo("text");
    }

    @Test
    void aLaterSourceTypeGroupsBuildStartsWithAnEmptyCatalogueOfItsOwnTheSharedNotesCarried() {
        final DocRef feed = groupedFeed();
        Mockito.when(docFinder.findByName(FeedDoc.TYPE, "*", true)).thenReturn(List.of(feed));
        scoped("Integration");

        final String said = notes.carryBesideFeeds(BUILD, List.of("ACME")).orElseThrow();

        // Seen in the PEGA walk (2026-12-03): the second group's build started with the first group's event types.
        assertThat(said).contains("source type group 'Integration' starts with a catalogue of its own, empty",
                "'Security'");
        assertThat(notes.catalogue(BUILD)).isEmpty();
        assertThat(notes.promoted(BUILD)).isEmpty();
        assertThat(notes.otherGroups(BUILD)).singleElement().satisfies(other -> {
            assertThat(other.group()).isEqualTo("Security");
            assertThat(other.catalogue().eventTypes()).extracting(EventType::typeId)
                    .containsExactly("Authenticate-Logon", "Authenticate-Logoff");
        });

        final EventType send = EventType.read(new ModelReader(), type("Send-Message", "send"), List.of());
        notes.write(null, BUILD, "ACME", new Catalogue(List.of(send), Catalogue.CatchAll.CONFIRMED, null));

        final Map<String, Object> stored = SourceNotes.readNotes(world.body(notes.notesDocRef(BUILD).orElseThrow()
                .getUuid()));
        // Each group's catalogue in its own entry; the shared notes kept as carried.
        assertThat(GroupCatalogues.entries(stored)).extracting(entry -> entry.get(GroupCatalogues.GROUP))
                .containsExactly("Security", "Integration");
        assertThat(SourceNotes.catalogue(GroupCatalogues.view(stored, "Security")).eventTypes())
                .extracting(EventType::typeId).containsExactly("Authenticate-Logon", "Authenticate-Logoff");
        assertThat(notes.catalogue(BUILD).orElseThrow().eventTypes()).extracting(EventType::typeId)
                .containsExactly("Send-Message");
        assertThat(stored).containsEntry("summary", "Acme's VPN.").containsKey("fields");
        assertThat(world.body(notes.notesDocRef(BUILD).orElseThrow().getUuid()))
                .contains("## Event types: source type group 'Security'",
                        "## Event types: source type group 'Integration'");
    }

    @Test
    void aGroupsNextBuildStartsFromItsOwnPromotedCatalogue() {
        final DocRef feed = groupedFeed();
        Mockito.when(docFinder.findByName(FeedDoc.TYPE, "*", true)).thenReturn(List.of(feed));
        scoped("Security");

        final String said = notes.carryBesideFeeds(BUILD, List.of("ACME")).orElseThrow();

        assertThat(said).contains("the catalogue of source type group 'Security' starts from the promoted one: 2 "
                                  + "event type(s)");
        assertThat(notes.catalogue(BUILD).orElseThrow().eventTypes()).hasSize(2);
        assertThat(notes.otherGroups(BUILD)).isEmpty();
        assertThat(notes.changedSincePromoted(BUILD).orElseThrow().none()).isTrue();
    }

    @Test
    void theBlockIsReplacedInPlaceOrAddedAfterTheText() {
        assertThat(CatalogueNotes.withBlock("# A\n\ntext\n\n<!-- stroom-mcp source notes\n{}\n-->\n\nafter\n",
                "<!-- stroom-mcp source notes\n{\"a\": 1}\n-->"))
                .isEqualTo("# A\n\ntext\n\n<!-- stroom-mcp source notes\n{\"a\": 1}\n-->\n\nafter\n");
        assertThat(CatalogueNotes.withBlock("# A\n", "<!-- stroom-mcp source notes\n{}\n-->"))
                .isEqualTo("# A\n\n<!-- stroom-mcp source notes\n{}\n-->\n");
    }

    // A promoted feed: its pipeline in its Events folder, its source notes beside the feed.
    // Decided by the user (2026-12-07; seen in external testing): the source type field switched, the old group's
    // catalogue was offered back as another group's. Dropped, and said by TypeId; one of the field kept now, and one
    // recorded with no field, stay.
    @Test
    void theCataloguesRecordedUnderAnotherSourceTypeFieldAreDroppedAndSaid() {
        world.folder("System/" + BuildWorld.WORKSPACE + "/" + BUILD);
        scoped("Audit");
        final Map<String, Object> old = new LinkedHashMap<>();
        old.put(GroupCatalogues.GROUP, "Pega security loggers");
        final Map<String, Object> drop = type("Drop-AuthLogs", "auth");
        drop.put("drop", true);
        old.put("event_types", List.of(type("Authenticate-Logon", "login"), drop));
        old.put("scope", Map.of("source_type_field", "event>logger_name", "source_types", List.of("a", "b")));
        final Map<String, Object> audit = new LinkedHashMap<>();
        audit.put(GroupCatalogues.GROUP, "Audit");
        audit.put("event_types", List.of(type("Authenticate-Operator", "operator")));
        audit.put("scope", Map.of("source_type_field", "event>appender_ref", "source_types", List.of("PEGA")));
        final Map<String, Object> unscoped = new LinkedHashMap<>();
        unscoped.put(GroupCatalogues.GROUP, "Other");
        unscoped.put("event_types", List.of(type("Send-Message", "send")));
        final Map<String, Object> block = new LinkedHashMap<>();
        block.put("source", "ACME");
        block.put("fields", List.of());
        block.put(GroupCatalogues.CATALOGUES, List.of(old, audit, unscoped));
        world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME - Source notes", "build-notes");
        world.docs.put("build-notes", DocumentationDoc.builder().uuid("build-notes").name("ACME - Source notes")
                .version("v0").data("# ACME source notes\n\n" + SourceNotes.block(block) + "\n").build());

        assertThat(notes.dropRecordedUnderOtherFields(null, BUILD, "event>appender_ref")).contains(
                "The catalogue recorded under the old source type field 'event>logger_name' (group 'Pega security "
                + "loggers') was dropped: Authenticate-Logon, Drop-AuthLogs (drop rule). Their records were told "
                + "apart by the old field's values; propose the event types again for the build's source types by "
                + "'event>appender_ref'.");

        final Map<String, Object> stored = SourceNotes.readNotes(world.body("build-notes"));
        assertThat(GroupCatalogues.entries(stored)).extracting(entry -> entry.get(GroupCatalogues.GROUP))
                .containsExactly("Audit", "Other");
        assertThat(notes.catalogue(BUILD).orElseThrow().eventTypes()).extracting(EventType::typeId)
                .containsExactly("Authenticate-Operator");
        assertThat(world.body("build-notes")).doesNotContain("Authenticate-Logon", "Drop-AuthLogs");
        // Nothing more to drop.
        assertThat(notes.dropRecordedUnderOtherFields(null, BUILD, "event>appender_ref")).isEmpty();
    }

    @Test
    void aLongListOfDroppedEventTypesIsCapped() {
        final List<Map<String, Object>> types = new ArrayList<>();
        for (int i = 0; i < 13; i++) {
            types.add(type("Process-Thing" + i, "t" + i));
        }
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("event_types", types);
        entry.put("scope", Map.of("source_type_field", "logger"));

        assertThat(CatalogueNotes.droppedSaid(List.of(entry), "appender"))
                .contains("old source type field 'logger' was dropped: Process-Thing0, ", "Process-Thing9 and 3 more.")
                .doesNotContain("Process-Thing10");
    }

    private DocRef promoted() {
        final BuildWorld.Node source = world.folder("System/Feeds/Acme");
        final BuildWorld.Node events = world.folder("System/Feeds/Acme/Events");
        final DocRef pipeline = world.add(PipelineDoc.TYPE, "Acme-Events", events.uuid, "promoted-pipeline")
                .docRef();
        world.add(DocumentationDoc.TYPE, "Acme - Source notes", source.uuid, "promoted-notes");
        final Map<String, Object> block = new LinkedHashMap<>();
        block.put("source", "Acme");
        block.put("fields", List.of());
        block.put("event_types", List.of(type("Authenticate-Logon", "login"), type("Authenticate-Logoff",
                "logout")));
        block.put("catch_all", Map.of("status", "confirmed"));
        world.docs.put("promoted-notes", DocumentationDoc.builder().uuid("promoted-notes").name("Acme - Source notes")
                .version("v0").data("# Acme source notes\n\nAcme's VPN.\n\n"
                                    + SourceNotes.block(GroupCatalogues.stored(block)) + "\n")
                .build());
        world.folder("System/" + BuildWorld.WORKSPACE + "/" + BUILD);
        return pipeline;
    }

    // A promoted aggregated feed whose notes hold its Security group's catalogue, the field dictionary shared.
    private DocRef groupedFeed() {
        final BuildWorld.Node source = world.folder("System/Feeds/Acme");
        final DocRef feed = world.add(FeedDoc.TYPE, "ACME", source.uuid, "promoted-feed").docRef();
        world.add(DocumentationDoc.TYPE, "ACME - Source notes", source.uuid, "promoted-notes");
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put(GroupCatalogues.GROUP, "Security");
        entry.put("event_types", List.of(type("Authenticate-Logon", "login"), type("Authenticate-Logoff",
                "logout")));
        entry.put("catch_all", Map.of("status", "confirmed"));
        final Map<String, Object> block = new LinkedHashMap<>();
        block.put("source", "ACME");
        block.put("summary", "Acme's VPN.");
        block.put("fields", List.of(Map.of("field", "action", "meaning", "What happened")));
        block.put(GroupCatalogues.CATALOGUES, List.of(entry));
        world.docs.put("promoted-notes", DocumentationDoc.builder().uuid("promoted-notes").name("ACME - Source notes")
                .version("v0").data("# ACME source notes\n\nAcme's VPN.\n\n" + SourceNotes.block(block) + "\n")
                .build());
        world.folder("System/" + BuildWorld.WORKSPACE + "/" + BUILD);
        return feed;
    }

    // The build's registry, its scope naming the group: the build is that source type group's.
    private void scoped(final String group) {
        final Map<String, Object> registry = new LinkedHashMap<>();
        registry.put("feed", "ACME");
        registry.put("field", "kind");
        registry.put("scope", Map.of("build", BUILD, "group", group, "source_types", List.of(group)));
        world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME - Source types", "build-registry");
        world.docs.put("build-registry", DocumentationDoc.builder().uuid("build-registry").name("ACME - Source types")
                .version("v0").data(SourceTypeRegistry.render(registry)).build());
    }

    private static Map<String, Object> type(final String typeId, final String value) {
        final Map<String, Object> type = new LinkedHashMap<>();
        type.put("type_id", typeId);
        type.put("event_detail", "Authenticate");
        type.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action", "equals", value)))));
        type.put("basis", "user_confirmed");
        type.put("status", "confirmed");
        return type;
    }
}
