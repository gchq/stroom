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

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.AiChatRunManager;
import stroom.ai.impl.ElicitationSchema;
import stroom.ai.impl.McpElicitations;
import stroom.ai.impl.tools.ChatModelNames;
import stroom.ai.impl.tools.ChatPlace;
import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.NeedsShowing;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.generation.DumpMode;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.instructions.AgentInstructions;
import stroom.ai.impl.tools.instructions.AgentKnowledge;
import stroom.ai.impl.tools.sample.DataSplitterSchema;
import stroom.ai.impl.tools.sample.SourceTypeProfiles;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.HeldSchemas;
import stroom.ai.impl.tools.validation.XsltCompileCheck;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.documentation.shared.DocumentationDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.security.api.SecurityContext;
import stroom.util.json.JsonUtil;
import stroom.util.shared.BuildInfo;
import stroom.xmlschema.shared.XmlSchemaDoc;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// The translation tools' world: the in-memory explorer of [BuildWorld], whose XSLTs, text converters and
/// dictionaries are saved as Stroom saves them; Stroom holding the event-logging 4.1.0 schema (the test resource); no
/// AGENTS docs unless a test gives some; every XSLT compiling unless a test says otherwise; and the translation tools
/// wired on them.
final class TranslationWorld {

    /// The event-logging version this Stroom holds.
    static final String VERSION = "4.1.0";
    /// Its schema.
    static final EventSchema SCHEMA = schema();
    /// What the user types in an open question's box where the option they take by default needs text there, as
    /// Stroom's form never lets it be sent blank (decided by the user 2026-12-16).
    static final String TYPED_BY_DEFAULT = "typed-by-user";

    final BuildWorld world = new BuildWorld();
    final FakeBuildFacts facts = new FakeBuildFacts();
    final HeldSchemas heldSchemas = Mockito.mock(HeldSchemas.class);
    final DocFinder docFinder = Mockito.mock(DocFinder.class);
    final XsltCompileCheck compileCheck = Mockito.mock(XsltCompileCheck.class);
    final AgentInstructions agentInstructions = Mockito.mock(AgentInstructions.class);
    final StreamReader streamReader = Mockito.mock(StreamReader.class);
    final SampleStreamTexts sampleStreamTexts = SampleStreamTextsMocks.mock();
    final PipelineStepping stepping = Mockito.mock(PipelineStepping.class);
    final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
    final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    final Consent consent = new Consent(() -> auditLog);
    final BuildMemory memory = new BuildMemory();
    final BuildPlan plan = new BuildPlan(facts, world.guard(), consent, memory);
    final CheckXsltTool checkXslt = new CheckXsltTool(heldSchemas, () -> docFinder, world.documentAccess,
            compileCheck, () -> this.eventVersions);
    // What the environment's translations already write: nothing inferred unless a test says.
    final EventsTargetInference inference = Mockito.mock(EventsTargetInference.class);
    final EventVersions eventVersions = new EventVersions(heldSchemas, consent, memory, world::guard,
            world::records, () -> inference);
    final KeptCode keptCode = new KeptCode(eventVersions);
    final HandEditGate handEditGate = new HandEditGate(keptCode, consent);
    // The model each chat runs on: none unless a test says.
    final ChatModelNames chatModelNames = Mockito.mock(ChatModelNames.class);
    final XsltHistory history = new XsltHistory(securityContext, () -> new BuildInfo(0L, "7.13.0", 0L),
            () -> chatModelNames, Clock.fixed(Instant.parse("2026-10-22T00:00:00Z"), ZoneOffset.UTC));
    final RequiredImports requiredImports = new RequiredImports(agentInstructions, world::guard, () -> docFinder,
            world.documentAccess);
    final LookupAgreements lookups = new LookupAgreements(consent);
    // The stage's existing pipelines: none calling shared templates unless a test says so.
    final PipelineTemplates pipelineTemplates = Mockito.mock(PipelineTemplates.class);
    final SiblingSharedCalls siblingSharedCalls = new SiblingSharedCalls(pipelineTemplates);
    // The Data Splitter schema Stroom holds: the test resource, unless a test says another or none (null).
    String dataSplitterXsd = DataSplitterSchemas.XSD;
    final DataSplitterSchema dataSplitterSchema = DataSplitterSchemas.of(() -> dataSplitterXsd);
    final TranslationDocs docs = new TranslationDocs(world.guard(), world.documentAccess, () -> plan, checkXslt,
            requiredImports, eventVersions, handEditGate, history, lookups, () -> Mockito.mock(AgentKnowledge.class),
            siblingSharedCalls, dataSplitterSchema);
    final TranslationBuilds builds = new TranslationBuilds(world.guard(), world.documentAccess, docs, compileCheck,
            streamReader);
    // The feeds' source type registries: none unless a test says.
    final SourceTypeRegistries registries = Mockito.mock(SourceTypeRegistries.class);
    final SourceTypeGroups groups = new SourceTypeGroups(world.guard(), world.documentAccess, registries, docs,
            builds, world.records());
    final SampleProfiling sampleProfiling = new SampleProfiling.Profiled();
    // No feed translated now, unless a test says what is.
    final CurrentTranslations currentTranslations = Mockito.mock(CurrentTranslations.class);
    final List<String> versions = new ArrayList<>(List.of(VERSION));
    // What the user answers each form with, by its question's start (`yes` or `no` for a confirmation or an
    // approval, else the choice picked); none: no forms.
    final Map<String, String> answers = new LinkedHashMap<>();
    // Each form's message, as the user was shown it, in order.
    final List<String> asked = new ArrayList<>();
    // The same messages, as the consent tests read them.
    final List<String> shown = asked;
    // Each detail shown first, over /mcp, before the form that follows on the call made again, in order.
    final List<String> shownFirst = new ArrayList<>();
    // Each form's schema, as the user was shown it, in order.
    final List<Map<String, Object>> formsShown = new ArrayList<>();
    // Each form's title and message, `<title>: <message>` (the message alone where it has no title), in order: a
    // form told by its title, as the EventSource forms are, whose messages don't repeat it.
    final List<String> labelled = new ArrayList<>();
    // The call each form was shown for, in order.
    final List<String> askedFor = new ArrayList<>();
    boolean forms;
    /// The side calls a call may ask (none by default).
    ModelSideCalls sideCalls = ModelSideCalls.NONE;
    // The forms, by their message's or title's start, that can't be shown, so fail the call as Stroom's chat does.
    final Set<String> unshowable = new HashSet<>();
    // The forms, by their message's or title's start, the user declines.
    final Set<String> declined = new HashSet<>();
    // The forms, by their message's or title's start, the user puts aside by sending a message in the chat instead:
    // what they sent.
    final Map<String, String> sentInstead = new LinkedHashMap<>();
    // Where the chat stands at each call: none known unless a test says.
    ChatPlace chatPlace;
    // As in the chat: a form's first asking stops the call (the run waits for the user), and the same call, made
    // again, gets the answer.
    boolean waitsForUser;
    // The id of the calls made ([#call]): the chat makes a call again with its id; the agent's next call has its own.
    String callId = "1";
    // As Stroom AI's chat since 2026-12-16: a table a tool shows is put in the chat above the form it asks next, once
    // for the call (by its id and the table's key).
    boolean showsTables;
    /// What the chat showed, in order, where it shows tables: `table: ` and a table's first line, `form: ` and a
    /// form's message.
    final List<String> chat = new ArrayList<>();
    private final Set<String> tablesShown = new HashSet<>();
    private final Set<String> waited = new HashSet<>();
    /// Where [#waitsForUser], each form's message as the user was first shown it (the call stopping for it), in order:
    /// a form the chat makes again with its answer is not in it again.
    final List<String> waitedFor = new ArrayList<>();
    // The same forms, labelled as [#labelled] labels them.
    final List<String> waitedForLabelled = new ArrayList<>();
    final ChatWorkspace chatWorkspace = Mockito.mock(ChatWorkspace.class);
    private final Map<String, String> files = new LinkedHashMap<>();
    // The user's own workspace (chat USER_CHAT), which outlasts the session: what is kept with their builds.
    private final Map<String, String> userFiles = new LinkedHashMap<>();
    /// The session the calls are made in: another stands for a new session of the same user (its own workspace,
    /// the same user's workspace).
    String sessionId = "mcp-session-1";
    /// The kind of session the calls are made in: a chat in Stroom (its id a number) or an MCP client's.
    ToolSession.Kind sessionKind = ToolSession.Kind.MCP;
    /// False for a session with no user's workspace (e.g. a chat in Stroom).
    boolean userWorkspace = true;
    /// The clock build_translation_xslt's sample check reads (when it starts, so a test can tell).
    Clock clock = Clock.systemUTC();
    /// What the calls told the client of how they were getting on, in order.
    final List<String> progress = Collections.synchronizedList(new ArrayList<>());

    TranslationWorld() {
        Mockito.when(heldSchemas.eventVersions()).thenAnswer(inv -> {
            if (versions.isEmpty()) {
                throw new stroom.ai.impl.tools.ToolRefusal(HeldSchemas.NO_EVENT_LOGGING);
            }
            return List.copyOf(versions);
        });
        Mockito.when(heldSchemas.eventSchema(anyString())).thenReturn(SCHEMA);
        Mockito.when(heldSchemas.translationVersion(any(), any())).thenAnswer(inv -> {
            final String kept = inv.getArgument(0);
            if (kept != null) {
                return kept;
            }
            final String written = HeldSchemas.eventLoggingVersion(inv.getArgument(1));
            return written != null
                    ? written
                    : versions.getFirst();
        });
        Mockito.when(heldSchemas.systemIds()).thenReturn(List.of());
        // Sample streams measured whole: nothing longer than their text, unless a test says so.
        Mockito.when(streamReader.recordLengths(Mockito.anyLong(), any()))
                .thenReturn(new StreamReader.PartLengths(List.of(), 0));
        Mockito.when(compileCheck.compile(anyString())).thenReturn(new XsltCompileCheck.Compiled(List.of()));
        Mockito.when(compileCheck.compile(anyString(), Mockito.anyMap()))
                .thenReturn(new XsltCompileCheck.Compiled(List.of()));
        Mockito.when(securityContext.getUserIdentityForAudit()).thenReturn("jane");
        Mockito.when(agentInstructions.importsRequired(any(), anyString(), any(), any())).thenReturn(List.of());
        Mockito.when(agentInstructions.applicableInstructions(any(), anyString(), any()))
                .thenReturn(Map.of("instructions", List.of()));
        Mockito.when(docFinder.findByName(eq(XsltDoc.TYPE), anyString(), anyBoolean())).thenReturn(List.of());
        wireWorkspace();
    }

    /// @return build_translation_xslt, wired on the world.
    BuildTranslationXsltTool buildTool() {
        return new BuildTranslationXsltTool(docs, builds, eventVersions, requiredImports, consent,
                sampleStreamTexts, stepping, agentInstructions, () -> auditLog, currentTranslations, groups,
                Mockito.mock(LookupKeyCounts.class), plan, clock);
    }

    /// @return draft_translation_mapping, wired on the world.
    DraftTranslationMappingTool draftTool() {
        return new DraftTranslationMappingTool(eventVersions, sampleStreamTexts, builds, sampleProfiling,
                currentTranslations, siblingSharedCalls, requiredImports, consent, world::records, plan, groups);
    }

    /// @return save_xslt, wired on the world, with no plans drafted.
    SaveXsltTool saveXsltTool() {
        return saveXsltTool(Map.of());
    }

    /// @param drafted The plans drafted in the session, by index name.
    /// @return save_xslt, wired on the world, with the plans drafted given.
    SaveXsltTool saveXsltTool(final Map<String, FieldPlan> drafted) {
        final IndexingMemory memory = Mockito.mock(IndexingMemory.class);
        Mockito.when(memory.drafted(any())).thenReturn(drafted);
        return new SaveXsltTool(docs, requiredImports, memory, eventVersions, world.guard());
    }

    /// @return The context of a call from an MCP client, with a workspace, that shows forms only when [#forms]
    /// is set (answering each from [#answers], by the start of its question).
    ToolCallContext context() {
        return ToolCallContext.builder(new ToolSession(sessionKind, sessionId,
                        sessionKind == ToolSession.Kind.CHAT
                                ? new ToolCaller(ToolCaller.Kind.STROOM_AI_CHAT, "Stroom AI")
                                : new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .userQuestions(new UserQuestions() {
                    @Override
                    public boolean canAsk() {
                        return forms;
                    }

                    @Override
                    public boolean canShow() {
                        return forms && showsTables;
                    }

                    @Override
                    public boolean show(final String toolName,
                                        final String callId,
                                        final String key,
                                        final String markdown) {
                        if (!canShow()) {
                            return false;
                        }
                        if (tablesShown.add(UserQuestions.formCallId(callId, key))) {
                            chat.add("table: " + markdown.lines().findFirst().orElse(""));
                        }
                        return true;
                    }

                    @Override
                    public void showingFirst(final NeedsShowing showing) {
                        final String table = String.valueOf(showing.result().get("table"));
                        shownFirst.add(table);
                        chat.add("table: " + table.lines().findFirst().orElse(""));
                    }

                    @Override
                    public ElicitResult ask(final String toolName,
                                            final String callId,
                                            final String intro,
                                            final Map<String, Object> form) {
                        asked.add(intro);
                        formsShown.add(form);
                        final String label = form.get("title") instanceof final String title
                                ? title + ": " + intro
                                : intro;
                        labelled.add(label);
                        askedFor.add(callId);
                        chat.add("form: " + intro);
                        // As the chat refuses them, so no test passes on a form the user would never see.
                        if (form.get("properties") instanceof final Map<?, ?> fields
                            && fields.size() > ElicitationSchema.MAX_FIELDS) {
                            throw new ToolRefusal("Stroom couldn't show this tool's form: it has "
                                                  + fields.size() + " fields");
                        }
                        if (unshowable.stream().anyMatch(start -> intro.startsWith(start) || label.startsWith(start))) {
                            throw new ToolRefusal("Stroom couldn't show this tool's form");
                        }
                        if (declined.stream().anyMatch(start -> intro.startsWith(start) || label.startsWith(start))) {
                            return new ElicitResult(ElicitResult.Action.DECLINE, null);
                        }
                        final Optional<String> sent = sentInstead.entrySet().stream()
                                .filter(entry -> intro.startsWith(entry.getKey())
                                                 || label.startsWith(entry.getKey()))
                                .map(Map.Entry::getValue)
                                .findFirst();
                        if (sent.isPresent()) {
                            return new ElicitResult(ElicitResult.Action.CANCEL, null,
                                    Map.of(McpElicitations.SENT_INSTEAD, sent.get()));
                        }
                        if (waitsForUser && waited.add(callId)) {
                            waitedFor.add(intro);
                            waitedForLabelled.add(label);
                            throw new AiChatRunManager.WaitingForUserException("Waiting for " + callId);
                        }
                        if (isSeveralQuestions(form)) {
                            return severalAnswered(form);
                        }
                        if (isOpenQuestions(form)) {
                            return openAnswered(form);
                        }
                        return answers.entrySet().stream()
                                .filter(answer -> intro.startsWith(answer.getKey()))
                                .findFirst()
                                .map(answer -> new ElicitResult(ElicitResult.Action.ACCEPT, isYesOrNo(form)
                                        ? Map.of("value", !"no".equals(answer.getValue()))
                                        : isAnswer(form)
                                                ? Map.of("answer", answer.getValue())
                                                : Map.of("choice", answer.getValue(), "value", true)))
                                .orElse(new ElicitResult(ElicitResult.Action.DECLINE, null));
                    }
                })
                .chatPlace(chatPlace)
                .sideCalls(sideCalls)
                .workspace(new SessionWorkspace(chatWorkspace, 1))
                .progress(progress::add)
                .userWorkspace(userWorkspace
                        ? () -> new SessionWorkspace(chatWorkspace, USER_CHAT)
                        : null)
                .build();
    }

    /// @return The result of a call of the tool with the arguments, as JSON, its text as `error` when refused.
    /// As [#call], once: a `needs_showing` result as it comes, not followed.
    ///
    /// @param tool      The tool.
    /// @param arguments Its arguments.
    /// @return Its result, read; an error as `error`.
    Map<String, Object> callOnce(final stroom.ai.impl.tools.StroomTool tool, final Object arguments) {
        final ToolResult result = tool.execute(new ToolCall(callId, tool.definition().name(),
                JsonUtil.writeValueAsString(arguments, false)), context());
        if (result.isError()) {
            return Map.of("error", result.text());
        }
        return BuildToolCalls.json(result.text());
    }

    Map<String, Object> call(final stroom.ai.impl.tools.StroomTool tool, final Object arguments) {
        final ToolResult result = ShownFirst.execute(tool, new ToolCall(callId, tool.definition().name(),
                JsonUtil.writeValueAsString(arguments, false)), context());
        if (result.isError()) {
            return Map.of("error", result.text());
        }
        return BuildToolCalls.json(result.text());
    }

    /// @return A document made in a build by the tools.
    DocRef inBuild(final String build, final String type, final String name) {
        return world.inBuild(build, type, name, null);
    }

    /// Gives the build a survey whose source types are read from the field given, as survey_feed keeps it.
    ///
    /// @param build The build.
    /// @param feed  The feed surveyed.
    /// @param field The source type field, e.g. `meta:Roles`.
    void sourceTypeField(final String build, final String feed, final String field) {
        final String uuid = inBuild(build, DocumentationDoc.TYPE, SurveyDoc.docName(feed)).getUuid();
        final Map<String, Object> state = Map.of("feed", feed, "format", "json lines", "streams_read", List.of(7),
                "surveys", List.of(), "shapes", Map.of(), SourceTypeProfiles.STATE_KEY,
                Map.of(SourceTypeProfiles.FIELD, field));
        world.docs.put(uuid, ((DocumentationDoc) world.docs.get(uuid)).copy().data(SurveyDoc.render(state))
                .build());
    }

    /// @return The XSLT as it is now.
    XsltDoc xslt(final String uuid) {
        return (XsltDoc) world.docs.get(uuid);
    }

    /// Event-logging [#VERSION] held in two XML schema documents, doc-a (group EVENTS) and doc-b (group ACME),
    /// each read as [#SCHEMA].
    void twoSchemaDocuments() {
        final String systemId = HeldSchemas.eventLoggingSystemId(VERSION);
        final List<XmlSchemaDoc> docs = List.of(
                XmlSchemaDoc.builder().uuid("doc-a").name("doc-a").systemId(systemId).schemaGroup("EVENTS")
                        .data("<xs:schema/>").build(),
                XmlSchemaDoc.builder().uuid("doc-b").name("doc-b").systemId(systemId).schemaGroup("ACME")
                        .data("<xs:schema><!-- edited --></xs:schema>").build());
        Mockito.when(heldSchemas.documents(systemId)).thenReturn(docs);
        Mockito.when(heldSchemas.all()).thenReturn(Map.of(systemId, docs));
        Mockito.when(heldSchemas.eventSchema(eq(VERSION), anyString())).thenReturn(SCHEMA);
    }

    /// Changes an XSLT's code as a person does in Stroom's editor.
    void editByHand(final String uuid, final Function<String, String> edit) {
        final XsltDoc doc = xslt(uuid);
        world.docs.put(uuid, doc.copy().data(edit.apply(doc.getData())).updateUser("bob").build());
    }

    /// @return The files the session's workspace holds, by path.
    Map<String, String> files() {
        return files;
    }

    /// @return The files the user's own workspace holds, by path.
    Map<String, String> userFiles() {
        return userFiles;
    }

    /// Starts a new session of the same user: its workspace is empty; the user's own is kept.
    ///
    /// @param id The new session's id.
    void newSession(final String id) {
        sessionId = id;
        files.clear();
    }

    /// @return A mapping: a Data Splitter's records, logons and the rest.
    static Map<String, Object> mapping() {
        return JsonUtil.readValue(MAPPING, Map.class);
    }

    /// @return The same, read.
    static TranslationMapping parsed() {
        return TranslationMapping.parse(mapping());
    }

    /// @return The mapping as the tools keep it.
    static Map<String, Object> kept(final TranslationMapping mapping) {
        return mapping.toJson(DumpMode.COMPACT);
    }

    /// The hidden chat holding the user's own workspace.
    static final int USER_CHAT = 99;

    /// The mapping: common fields, logons and a rule for the rest.
    static final String MAPPING = """
            {"input": "data_splitter", "unmatched": "skip",
             "common": [{"path": "EventTime/TimeCreated", "field": "time"},
                        {"path": "EventSource/System/Name", "value": "Acme VPN"},
                        {"path": "EventSource/System/Environment", "value": "Dev"},
                        {"path": "EventSource/Generator", "value": "vpnd"},
                        {"path": "EventSource/Device/HostName", "field": "host", "default": "unknown"},
                        {"path": "EventSource/User/Id", "field": "user"}],
             "events": [{"name": "logon", "when": [{"field": "action", "equals": "login"}],
                         "fields": [{"path": "EventDetail/TypeId", "value": "Logon"},
                                    {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                                    {"path": "EventDetail/Authenticate/User/Id", "field": "user"},
                                    {"path": "EventDetail/Authenticate/Outcome/Success", "field": "result",
                                     "map": {"ok": "true", "fail": "false"}},
                                    {"path": "EventDetail/Authenticate/Data", "data_name": "session",
                                     "field": "sid"}]},
                        {"name": "other", "fields": [{"path": "EventDetail/TypeId", "field": "action"},
                                                     {"path": "EventDetail/Unknown/Data", "data_name": "action",
                                                      "field": "action"}]}]}""";

    // The session's workspace and the user's, as files kept in memory.
    private void wireWorkspace() {
        Mockito.when(chatWorkspace.write(Mockito.anyInt(), any(WorkspacePath.class), anyString(), any()))
                .thenAnswer(inv -> {
                    final Map<String, String> in = filesOf(inv.getArgument(0));
                    in.put(String.valueOf((Object) inv.getArgument(1)), inv.getArgument(2));
                    return in.size();
                });
        Mockito.when(chatWorkspace.find(Mockito.anyInt(), any(WorkspacePath.class))).thenAnswer(inv ->
                filesOf(inv.getArgument(0)).containsKey(String.valueOf((Object) inv.getArgument(1)))
                        ? Optional.of(1)
                        : Optional.empty());
        Mockito.doAnswer(inv -> filesOf(inv.getArgument(0)).remove(String.valueOf((Object) inv.getArgument(1))))
                .when(chatWorkspace).delete(Mockito.anyInt(), any(WorkspacePath.class));
        Mockito.when(chatWorkspace.readLines(Mockito.anyInt(), any(WorkspacePath.class), Mockito.anyLong(),
                Mockito.anyInt())).thenAnswer(inv ->
                List.of(filesOf(inv.getArgument(0)).get(String.valueOf((Object) inv.getArgument(1)))
                        .split("\n", -1)));
    }

    private Map<String, String> filesOf(final int chatId) {
        return chatId == USER_CHAT
                ? userFiles
                : files;
    }

    // Whether a form asks several questions (Consent.chooseEach): fields q1, q2, ...
    private static boolean isSeveralQuestions(final Map<String, Object> form) {
        return form.get("properties") instanceof final Map<?, ?> properties && properties.containsKey("q1");
    }

    // Each question answered from answers, by the start of its title; declined if none is answered.
    private ElicitResult severalAnswered(final Map<String, Object> form) {
        final Map<String, Object> content = new LinkedHashMap<>();
        ((Map<?, ?>) form.get("properties")).forEach((key, field) -> {
            final String title = String.valueOf(((Map<?, ?>) field).get("title"));
            answers.entrySet().stream()
                    .filter(answer -> title.startsWith(answer.getKey()))
                    .findFirst()
                    .ifPresent(answer -> content.put(String.valueOf(key), answer.getValue()));
        });
        return content.isEmpty()
                ? new ElicitResult(ElicitResult.Action.DECLINE, null)
                : new ElicitResult(ElicitResult.Action.ACCEPT, content);
    }

    // Whether a form asks open questions (Consent.chooseOrTypeEach, chooseAndTypeEach): fields a1, a1_typed, ...
    private static boolean isOpenQuestions(final Map<String, Object> form) {
        return form.get("properties") instanceof final Map<?, ?> properties && properties.containsKey("a1");
    }

    // Each open question's field answered from answers, by the start of its title, else as the user taking the
    // proposal does (its default; a typed field left empty, unless the default needs text there, as Stroom's form
    // requires it: then [#TYPED_BY_DEFAULT] typed).
    private ElicitResult openAnswered(final Map<String, Object> form) {
        final Map<String, Object> content = new LinkedHashMap<>();
        final Set<String> byDefault = new HashSet<>();
        final Map<?, ?> properties = (Map<?, ?>) form.get("properties");
        properties.forEach((key, field) -> {
            final Map<?, ?> schema = (Map<?, ?>) field;
            final String title = String.valueOf(schema.get("title"));
            final Optional<String> answer = answers.entrySet().stream()
                    .filter(each -> title.startsWith(each.getKey()))
                    .map(Map.Entry::getValue)
                    .findFirst();
            if (answer.isPresent()) {
                content.put(String.valueOf(key), answer.get());
            } else if (schema.get("default") != null) {
                content.put(String.valueOf(key), schema.get("default"));
                byDefault.add(String.valueOf(key));
            }
        });
        properties.forEach((key, field) -> {
            final Map<?, ?> schema = (Map<?, ?>) field;
            if (schema.get(Consent.TYPED_FOR) instanceof final Map<?, ?> typedFor && schema.get("oneOf") == null
                && !content.containsKey(String.valueOf(key))) {
                final String choice = String.valueOf(typedFor.get("field"));
                final Object chosen = content.get(choice);
                final Object needing = typedFor.get("required_for") != null
                        ? typedFor.get("required_for")
                        : typedFor.get("options");
                if (byDefault.contains(choice) && needing instanceof final List<?> options
                    && options.contains(chosen)) {
                    content.put(String.valueOf(key), TYPED_BY_DEFAULT);
                }
            }
        });
        return new ElicitResult(ElicitResult.Action.ACCEPT, content);
    }

    // Whether a form asks for an answer, suggested ones or the user's own words (Consent.answer).
    private static boolean isAnswer(final Map<String, Object> form) {
        return form.get("properties") instanceof final Map<?, ?> properties && properties.containsKey("answer");
    }

    // Whether a form is a confirmation's or an approval's: a yes or no.
    private static boolean isYesOrNo(final Map<String, Object> form) {
        return form.get("properties") instanceof final Map<?, ?> properties && properties.containsKey("value");
    }

    private static EventSchema schema() {
        return EventSchema.parse(resource("event-logging-v4.1.0.xsd"));
    }

    /// @param name A test resource beside this class, e.g. `test-fork-events.xsd`.
    /// @return Its text.
    static String resource(final String name) {
        try (final InputStream in = TranslationWorld.class.getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
