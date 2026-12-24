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

package stroom.mcp.impl.e2e;

import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.draft.GroupCatalogues;
import stroom.ai.impl.tools.processing.MergedPipeline;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.ai.shared.AiToolAccess;
import stroom.data.shared.StreamTypeNames;
import stroom.data.store.api.InputStreamProvider;
import stroom.data.store.api.OutputStreamProvider;
import stroom.data.store.api.SegmentOutputStream;
import stroom.data.store.api.Source;
import stroom.data.store.api.Store;
import stroom.data.store.api.Target;
import stroom.docref.DocRef;
import stroom.documentation.impl.DocumentationStore;
import stroom.documentation.shared.DocumentationDoc;
import stroom.explorer.api.ExplorerNodeService;
import stroom.explorer.api.ExplorerService;
import stroom.explorer.shared.ExplorerConstants;
import stroom.explorer.shared.ExplorerNode;
import stroom.explorer.shared.PermissionInheritance;
import stroom.feed.shared.FeedDoc;
import stroom.index.impl.IndexShardManager;
import stroom.index.impl.IndexShardManager.IndexShardAction;
import stroom.index.shared.FindIndexShardCriteria;
import stroom.mcp.impl.DraftedMappings;
import stroom.mcp.impl.McpTestClient;
import stroom.mcp.impl.McpTestClients;
import stroom.meta.api.AttributeMap;
import stroom.meta.api.AttributeMapUtil;
import stroom.meta.api.MetaProperties;
import stroom.meta.api.MetaService;
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaExpressionUtil;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.Status;
import stroom.pipeline.PipelineStore;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.data.PipelineData;
import stroom.pipeline.shared.data.PipelineDataBuilder;
import stroom.pipeline.shared.data.PipelineElement;
import stroom.pipeline.shared.data.PipelineLink;
import stroom.pipeline.shared.data.PipelineProperty;
import stroom.pipeline.shared.data.PipelinePropertyValue;
import stroom.pipeline.xslt.XsltStore;
import stroom.processor.api.ProcessorFilterService;
import stroom.processor.api.ProcessorService;
import stroom.processor.shared.CreateProcessFilterRequest;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.ProcessorType;
import stroom.processor.shared.QueryData;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.search.elastic.ElasticClusterStore;
import stroom.search.elastic.ElasticTestNode;
import stroom.search.elastic.shared.ElasticClusterDoc;
import stroom.search.elastic.shared.ElasticConnectionConfig;
import stroom.security.api.SecurityContext;
import stroom.test.AbstractAiIntegrationTest;
import stroom.test.CommonTestControl;
import stroom.test.CommonTranslationTestHelper;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.DocPath;
import stroom.util.shared.NullSafe;
import stroom.util.shared.UserRef;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.ElicitFormRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import static org.assertj.core.api.Assertions.assertThat;

/// What the end-to-end suites share: an administrator's client of the REAL tools ([McpTestClient], by way of
/// [McpTestClients]) granted every tool, on a real Stroom (the integration test database and stream store, the
/// standard content packs' template pipelines and event-logging schemas).
///
/// The user's part is played by the test: the client agrees to every form unless told otherwise, a review
/// (`needs_review`) is confirmed and each field described (`needs_descriptions`) by [#agreed], and the processor
/// tasks and index shard flushes Stroom's jobs would run are run with [#processAll()] and [#flushIndexShards()]. The
/// suites' shared helpers are here too: the onboarding of a sample ([#onboard]), the reads of Stroom that check what
/// the tools did (streams, documents, folders, tags), and the fixtures made directly in Stroom (shared XSLTs and
/// template pipelines outside any build, documents edited by hand).
@SuppressWarnings("unchecked")
abstract class AbstractE2eTest extends AbstractAiIntegrationTest {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AbstractE2eTest.class);

    /// The most rounds [#answered] answers of one gated call: enough for 1,000 fields described 25 a round, and a
    /// review or two.
    static final int MOST_ROUNDS = 40;
    // create_index_doc's refusal of a plan the user hasn't confirmed, and the next call it gives.
    private static final String CREATE_INDEX_DOC = "create_index_doc";
    // draft_translation_mapping, whose wrapper table is shown before its form ([#json]).
    private static final String DRAFT_TRANSLATION_MAPPING = "draft_translation_mapping";
    private static final String SURVEY_FEED = "survey_feed";
    // The builds' workspace, as an explorer path.
    private static final String WORKSPACE_PATH = "System/MCP Workspace";
    // The tools whose call shows a table (needs_showing) before the form that follows on the call made again.
    private static final Set<String> SHOWS_BEFORE_ITS_FORM = Set.of(DRAFT_TRANSLATION_MAPPING, SURVEY_FEED,
            "build_translation_xslt");
    private static final String UNCONFIRMED = "Not created: the user hasn't confirmed the index plan";
    private static final Pattern NEXT_CALL = Pattern.compile("next (\\{.*\\})\\. Once they accept it");

    /// The event-logging version the content pack holds.
    static final String VERSION = "4.1.0";
    /// The event-logging namespace.
    static final String EVENT_NS = "event-logging:3";
    /// A single feed's EventSource/Generator as the user gives it in the chat (`event_source_choices`), for a save
    /// whose draft has none of its own (no `source_name`): the save asks it, and refuses it left blank, as this
    /// client leaves a typed row with nothing proposed.
    static final Map<String, Object> CHAT_GENERATOR = Map.of("Generator", "E2E test product");
    /// The CSV case's sample.
    static final String CSV_SAMPLE = """
            time,user,host,ip,result
            2026-09-28T10:00:00,alice,ws01,10.0.0.1,ok
            2026-09-28T10:05:00,bob,ws02,10.0.0.2,fail
            2026-09-28T10:07:30,carol,ws03,10.0.0.3,ok
            """;
    /// The Data Splitter for a CSV with a header line.
    static final String CSV_SPLITTER = textResource("csv_splitter.xml");
    /// The hand-written translation for the CSV case, at [#VERSION].
    static final String CSV_XSLT = textResource("e2e_translation-csv.xsl");
    /// The CSV case.
    static final Case CSV_CASE = new Case("csv", "Event Data (Text)", CSV_SAMPLE, CSV_SPLITTER, CSV_XSLT);
    /// The tool that catalogues a source's event types.
    static final String CATALOGUE = CatalogueSteps.CATALOGUE;
    /// The start choice's option for starting a build from the existing pipeline.
    static final String START_FROM_EXISTING = "Start from the existing pipeline (recommended)";
    /// A catalogue form's message: how many event types it puts to the user, and how many drop rules (counted apart:
    /// "Accept all 2 event types and 1 drop rule"; a set of one "Accept the 1 drop rule").
    static final Pattern ACCEPT_ALL = Pattern.compile("Accept (?:all|the) (?=\\d)(?:(\\d+) event types?)?(?: and )?"
                                                      + "(?:(\\d+) drop rules?)?");

    // The next calls [#leadsOn] makes: those that only read or step, so following them leaves the suite's state
    // as it was.
    private static final Set<String> FOLLOWED = Set.of("step_sample", "step_records", "build_status",
            "processing_status", "describe_template", "find_pipeline_templates", "get_instructions");
    // The source notes' JSON block, as the notes doc holds it.
    private static final Pattern NOTES_BLOCK = Pattern.compile("<!-- stroom-mcp source notes\n(.*?)\n-->",
            Pattern.DOTALL);

    @Inject
    private McpTestClients clients;
    @Inject
    private SecurityContext securityContext;
    @Inject
    private CommonTestControl commonTestControl;
    @Inject
    private CommonTranslationTestHelper translationTestHelper;
    @Inject
    private ExplorerNodeService explorerNodeService;
    @Inject
    private ExplorerService explorerService;
    @Inject
    private MetaService metaService;
    @Inject
    private Store store;
    @Inject
    private XsltStore xsltStore;
    @Inject
    private PipelineStore pipelineStore;
    @Inject
    private DocumentAccess pipelineAccess;
    @Inject
    private DocumentationStore documentationStore;
    @Inject
    private ProcessorFilterService processorFilterService;
    @Inject
    private IndexShardManager indexShardManager;
    @Inject
    private ProcessorService processorService;
    @Inject
    private ElasticClusterStore elasticClusterStore;

    /// The administrator's client, which shows forms: the user answers them (see [McpTestClient#agree]).
    McpTestClient client;
    /// The same user's client with no forms: gates come back as a `status` (`needs_confirmation`, `needs_approval`,
    /// `needs_guidance`) for the agent to act on.
    McpTestClient plainClient;
    /// The administrator the suite works as.
    UserRef admin;

    // False while [#agreedNotFollowed] makes its call.
    private boolean following = true;

    @BeforeEach
    void setUpClients() {
        admin = administrator();
        // The template pipelines (Event Data (Text), Indexing, ...) and the event-logging schemas.
        asUser(admin, () -> commonTestControl.createRequiredXMLSchemas());
        toolPolicy("Everything", AiToolAccess.READ_WRITE, admin);
        client = clients.client(admin, true);
        plainClient = clients.client(admin, false);
    }

    /// Whether [#agreed] follows each reply's `next.call`, as an agent working unprompted would: the tool it
    /// names must be one the session is offered and, where it only reads or steps, making it as given must not be
    /// refused. Off unless a suite turns it on.
    ///
    /// @return True to follow.
    boolean followsNext() {
        return false;
    }

    /// Whether [#agreed] enables a processor filter its call made disabled, as the user would in Stroom (filters
    /// made disabled are the user's to enable). Off unless a suite turns it on.
    ///
    /// @return True to enable them.
    boolean enablesDisabledFilters() {
        return false;
    }

    // --------------------------------------------------------------------------------
    // Calls

    /// Calls a tool that is expected to answer in JSON, failing if it refuses.
    ///
    /// @param tool      The tool.
    /// @param arguments Its arguments.
    /// @return Its answer.
    Map<String, Object> json(final String tool, final Map<String, Object> arguments) {
        if (CREATE_INDEX_DOC.equals(tool)) {
            final CallToolResult tried = client.call(tool, arguments);
            final String text = McpTestClient.text(tried);
            if (!tried.isError()) {
                return JsonUtil.readValue(text, Map.class);
            }
            if (text.startsWith(UNCONFIRMED)) {
                confirmPlan(text);
            }
        }
        Map<String, Object> answer = client.json(tool, arguments);
        // A table shown first (the wrapper's; the optional EventSource values'; the source type field's, the long
        // values' and the users' Ids carrying a domain); its
        // form follows on the call after, made with the same arguments as an agent following the hint makes it. One
        // table a call at most, each shown once.
        // Any tool's short form whose detail is shown first (every form's detail
        // shown first, over /mcp too) is followed by the client itself (McpTestClient#call), its table kept as shown.
        for (int shown = 0; shown < 4 && "needs_showing".equals(answer.get("status"))
                            && SHOWS_BEFORE_ITS_FORM.contains(tool); shown++) {
            client.shown(String.valueOf(answer.get("table")));
            answer = client.json(tool, arguments);
        }
        return answer;
    }

    /// The index plan confirmed as an agent following create_index_doc's refusal does (a new index
    /// doc is made from a plan the user confirmed in draft_index_mapping's own form): the
    /// refusal's next call (draft_index_mapping confirm=true) is made and its form agreed, the table shown again
    /// first where it asks.
    ///
    /// @param refused create_index_doc's refusal for an unconfirmed plan.
    @SuppressWarnings("unchecked")
    void confirmPlan(final String refused) {
        final Matcher next = NEXT_CALL.matcher(refused);
        assertThat(next.find()).as("no next call in: %s", refused).isTrue();
        final Map<String, Object> call = JsonUtil.readValue(next.group(1), Map.class);
        final Map<String, Object> confirm = (Map<String, Object>) call.get("arguments");
        Map<String, Object> answer = client.json((String) call.get("tool"), confirm);
        if ("needs_showing".equals(answer.get("status"))) {
            // Shown again first; the form follows on the call after.
            answer = client.json((String) call.get("tool"), confirm);
        }
        assertThat(answer.get("status")).as("plan confirmation: %s", answer).isEqualTo("confirmed");
    }

    /// A gated call made as a user agreeing would: the forms are agreed by the client; a `needs_review` reply (what to
    /// show the user in the chat) is called again with its review id, and a `needs_descriptions` one with a description
    /// of each field ([#described]), as the agent would. The answer must not be left waiting on anything else. A
    /// disabled filter is then enabled if the suite [enables them][#enablesDisabledFilters], and the answer's next call
    /// followed if the suite [follows them][#followsNext].
    ///
    /// @param tool      The tool.
    /// @param arguments Its arguments.
    /// @return The answer once nothing more is asked.
    Map<String, Object> agreed(final String tool, final Map<String, Object> arguments) {
        final Map<String, Object> result = answered(tool, arguments, call -> json(tool, call));
        final String status = String.valueOf(result.get("status"));
        if (!"needs_showing".equals(status) || !showsOnly(tool, arguments)) {
            // Any other needs_showing is a table shown before a form that never followed (e.g.
            // catalogue_event_types confirm=true answering needs_showing six times in a row).
            assertThat(status).as("%s left waiting: %s", tool, result).doesNotStartWith("needs_");
        }
        if (enablesDisabledFilters()) {
            enableIfDisabled(result);
        }
        if (followsNext() && following) {
            leadsOn(tool, result);
        }
        return result;
    }

    /// Whether a `needs_showing` answer of the call asks nothing more: content the user is to see as it is, with no
    /// form to follow. Only draft_index_mapping's plan as drafted or amended (not its confirm=true, whose
    /// needs_showing shows the plan again before its form) is such (promote_build's layout as promoted is `promoted`).
    /// catalogue_event_types, propose_annotation, propose_context_lookup and set_shape_handling show a table before
    /// the form of a call with confirm=true.
    ///
    /// @param tool      The tool.
    /// @param arguments Its arguments.
    /// @return True if a needs_showing answer leaves nothing waiting.
    static boolean showsOnly(final String tool, final Map<String, Object> arguments) {
        return switch (tool) {
            case "draft_index_mapping" -> !Boolean.TRUE.equals(arguments.get("confirm"))
                                          || arguments.get("changes") != null;
            default -> false;
        };
    }

    /// The rounds of a gated call answered as [#agreed] answers them: a `needs_review` reply called again with its
    /// review id, a `needs_descriptions` one with a description of each field it lists ([#described]), those given
    /// before kept, until a reply asks for neither. A tool asks for descriptions a round at a time (25 fields, fewer
    /// when long), so a mapping of many fields takes many rounds: up to [#MOST_ROUNDS] (1,000 fields at the most a
    /// round holds), and a round asking only for fields already described fails at once, as the tool going round in
    /// circles.
    ///
    /// @param tool      The tool, for the failure's message.
    /// @param arguments Its arguments.
    /// @param caller    Makes the call with the arguments given, returning its reply.
    /// @return The first reply asking for neither.
    /// @throws AssertionError When a round asks again only for fields described, or after [#MOST_ROUNDS] rounds.
    static Map<String, Object> answered(final String tool,
                                        final Map<String, Object> arguments,
                                        final UnaryOperator<Map<String, Object>> caller) {
        final Map<String, Object> call = new LinkedHashMap<>(arguments);
        int reviews = 0;
        for (int round = 0; round < MOST_ROUNDS; round++) {
            final Map<String, Object> result = caller.apply(call);
            final String status = String.valueOf(result.get("status"));
            if ("needs_review".equals(status)) {
                // Shown to the user in the chat, then confirmed in a form: the id of what was shown.
                dump(tool + " needs_review", result);
                call.put("reviewed", result.get("review_id"));
                reviews++;
            } else if ("needs_descriptions".equals(status)) {
                final Map<String, Object> descriptions = new LinkedHashMap<>(
                        (Map<String, Object>) call.getOrDefault("field_descriptions", Map.of()));
                final Map<String, Object> asked = described(list(result, "fields"));
                if (!asked.isEmpty() && descriptions.keySet().containsAll(asked.keySet())) {
                    throw new AssertionError(tool + " asked again for fields already described, " + asked.keySet()
                                             + ", in round " + (round + 1) + ": " + result);
                }
                descriptions.putAll(asked);
                call.put("field_descriptions", descriptions);
                if (result.get("confirmation_id") != null) {
                    call.put("confirmation_id", result.get("confirmation_id"));
                }
            } else {
                return result;
            }
        }
        throw new AssertionError(tool + " still asked after " + MOST_ROUNDS + " rounds (" + reviews
                                 + " review(s) confirmed, "
                                 + ((Map<?, ?>) call.getOrDefault("field_descriptions", Map.of())).size()
                                 + " field(s) described): " + call);
    }

    /// As [#agreed], without following the reply's `next`: for a suite's check of the state before the agent
    /// would follow it (e.g. the processing gate before the replaced code is stepped).
    ///
    /// @param tool      The tool.
    /// @param arguments Its arguments.
    /// @return The answer once nothing more is asked.
    Map<String, Object> agreedNotFollowed(final String tool, final Map<String, Object> arguments) {
        following = false;
        try {
            return agreed(tool, arguments);
        } finally {
            following = true;
        }
    }

    /// What an agent answers a `needs_descriptions` round with: a stand-in description of each field, from its
    /// values.
    ///
    /// @param fields The fields asked about.
    /// @return A description of each.
    static Map<String, Object> described(final List<Map<String, Object>> fields) {
        final Map<String, Object> descriptions = new LinkedHashMap<>();
        for (final Map<String, Object> field : fields) {
            final List<?> values = (List<?>) field.getOrDefault("values", List.of());
            descriptions.put((String) field.get("field"), "E2E: " + field.get("field") + ", seen as "
                                                          + (values.isEmpty()
                    ? "nothing"
                    : values.stream().map(String::valueOf).collect(Collectors.joining(", "))));
        }
        return descriptions;
    }

    /// Calls a tool that is expected to refuse, failing if it doesn't.
    ///
    /// @param tool      The tool.
    /// @param arguments Its arguments.
    /// @return The refusal's text.
    String refusal(final String tool, final Map<String, Object> arguments) {
        final CallToolResult result = client.call(tool, arguments);
        final String text = McpTestClient.text(result);
        assertThat(result.isError()).as("%s was expected to refuse, but answered %s", tool, text).isTrue();
        return text;
    }

    /// Calls a tool whose answer may or may not be a refusal, for its text either way.
    ///
    /// @param tool      The tool.
    /// @param arguments Its arguments.
    /// @return The refusal's text, or the answer's JSON when it wasn't refused.
    String replyText(final String tool, final Map<String, Object> arguments) {
        return McpTestClient.text(client.call(tool, arguments));
    }

    /// Checks that a result's `next` names a tool the session is offered, and returns it: following `next` is what
    /// keeps an agent working unprompted.
    ///
    /// @param result A tool's result.
    /// @return Its next step.
    Map<String, Object> next(final Map<String, Object> result) {
        final Map<String, Object> next = map(result, "next");
        final Map<String, Object> call = (Map<String, Object>) next.get("call");
        if (call != null && call.get("tool") != null) {
            assertThat(client.toolNames()).as("the tool next names, in %s", next).contains((String) call.get("tool"));
        }
        return next;
    }

    /// @param result A tool's result.
    /// @return The tool its `next` says to call (see [#next]).
    String nextTool(final Map<String, Object> result) {
        final Map<String, Object> call = (Map<String, Object>) next(result).get("call");
        assertThat(call).as("next's call in %s", result).isNotNull();
        return (String) call.get("tool");
    }

    /// @param result A tool's result.
    /// @return Its `next.step`, or null when it has no next.
    static String nextStep(final Map<String, Object> result) {
        return result.get("next") instanceof final Map<?, ?> next
                ? (String) next.get("step")
                : null;
    }

    // --------------------------------------------------------------------------------
    // The tools the suites call most

    /// `create_feed` in a build, as the user agrees to its name.
    ///
    /// @param build The build.
    /// @param name  The feed's name.
    /// @return The answer.
    Map<String, Object> createFeed(final String build, final String name) {
        final Map<String, Object> feed = agreed("create_feed", args("build", build, "name", name));
        assertThat(feed).containsEntry("name", name);
        return feed;
    }

    /// `upload_sample` of a text.
    ///
    /// @param feed The feed.
    /// @param text The sample.
    /// @return The raw stream's id.
    long upload(final String feed, final String text) {
        return upload(feed, text, null);
    }

    /// `upload_sample` of a text, with receipt headers.
    ///
    /// @param feed    The feed.
    /// @param text    The sample.
    /// @param headers Extra receipt headers, or null for none.
    /// @return The raw stream's id.
    long upload(final String feed, final String text, final Map<String, String> headers) {
        final Map<String, Object> upload = json("upload_sample", args("feed", feed, "sample", text,
                "headers", headers));
        assertThat(upload.get("stream_id")).as("upload_sample's stream of %s", upload).isNotNull();
        return number(upload.get("stream_id"));
    }

    /// The candidate template pipelines for a stage (`find_pipeline_templates`).
    ///
    /// @param stage The stage (translation, indexing, ...).
    /// @return Its candidates.
    List<Map<String, Object>> templates(final String stage) {
        return list(json("find_pipeline_templates", args("stage", stage)), "candidates");
    }

    /// @param stage The stage (translation, indexing, ...).
    /// @param name  The template pipeline's name, e.g. `Event Data (JSON)`.
    /// @return Its UUID, as find_pipeline_templates offers it.
    String templateUuid(final String stage, final String name) {
        final List<Map<String, Object>> candidates = templates(stage);
        return candidates.stream()
                .filter(candidate -> name.equals(candidate.get("name")))
                .map(candidate -> (String) candidate.get("uuid"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No " + stage + " template " + name + " in " + candidates));
    }

    /// `save_text_converter` of a Data Splitter in a build (`translation.create_text_converter`).
    ///
    /// @param build The build.
    /// @param name  The converter's name.
    /// @param code  The Data Splitter.
    /// @return Its UUID.
    String saveTextConverter(final String build, final String name, final String code) {
        return uuidOf(agreed("save_text_converter", args("build", build, "name", name, "code", code,
                "converter_type", "DATA_SPLITTER")));
    }

    /// `save_xslt` of hand-written code in a build (`translation.create_xslt`).
    ///
    /// @param build The build.
    /// @param name  The XSLT's name.
    /// @param code  The code.
    /// @return Its UUID.
    String saveXslt(final String build, final String name, final String code) {
        return uuidOf(agreed("save_xslt", args("build", build, "name", name, "code", code)));
    }

    /// `create_pipeline` from a template, its forms agreed.
    ///
    /// @param build      The build.
    /// @param name       The pipeline's name.
    /// @param template   The template's UUID.
    /// @param properties Its set_properties ([#docProperty] and [#valueProperty]), none to leave them to the
    ///                   build.
    /// @return The answer.
    Map<String, Object> createPipeline(final String build,
                                       final String name,
                                       final String template,
                                       final Map<?, ?>... properties) {
        return agreed("create_pipeline", args("build", build, "name", name, "template_uuid", template,
                "set_properties", properties.length == 0
                        ? null
                        : List.of(properties)));
    }

    /// A property naming a document, as create_pipeline's `set_properties` takes it.
    ///
    /// @param element The element.
    /// @param name    The property.
    /// @param uuid    The document's UUID.
    /// @param type    The document's type.
    /// @return The property.
    static Map<String, Object> docProperty(final String element,
                                           final String name,
                                           final String uuid,
                                           final String type) {
        return Map.of("element", element, "name", name, "doc_uuid", uuid, "doc_type", type);
    }

    /// A property with a plain value, as create_pipeline's `set_properties` takes it.
    ///
    /// @param element The element.
    /// @param name    The property.
    /// @param value   Its value.
    /// @return The property.
    static Map<String, Object> valueProperty(final String element, final String name, final Object value) {
        return Map.of("element", element, "name", name, "value", value);
    }

    /// `step_sample` over streams.
    ///
    /// @param pipeline The pipeline's UUID.
    /// @param streams  The streams.
    /// @return The answer.
    Map<String, Object> stepSample(final String pipeline, final List<Long> streams) {
        return json("step_sample", args("pipeline_uuid", pipeline, "stream_ids", streams));
    }

    /// The output of one element for one record, as step_pipeline gives it.
    ///
    /// @param pipeline The pipeline's UUID.
    /// @param stream   The stream.
    /// @param record   The record, from 0.
    /// @param element  The element, e.g. `translationFilter`.
    /// @return Its output.
    String stepOutput(final String pipeline, final long stream, final int record, final String element) {
        return stepOutput(pipeline, stream, record, null, element);
    }

    /// One record's output of the translation (the translationFilter), as step_pipeline gives it.
    ///
    /// @param pipeline The pipeline's UUID.
    /// @param stream   The stream.
    /// @param record   The record, from 0.
    /// @return Its output.
    String translationOutput(final String pipeline, final long stream, final int record) {
        return stepOutput(pipeline, stream, record, null, "translationFilter");
    }

    /// One record's output of the translation (the translationFilter), from a part of a multi-part stream, as
    /// step_pipeline gives it.
    ///
    /// @param pipeline The pipeline's UUID.
    /// @param stream   The stream.
    /// @param record   The record, from 0.
    /// @param part     The part, from 0.
    /// @return Its output.
    String translationOutput(final String pipeline, final long stream, final int record, final int part) {
        return stepOutput(pipeline, stream, record, part, "translationFilter");
    }

    /// Each record's Events, as Stroom writes them, canonical.
    ///
    /// @param pipeline The pipeline's UUID.
    /// @param stream   The raw stream.
    /// @param records  The records, from 0.
    /// @return Their events.
    List<String> eventsOf(final String pipeline, final long stream, final List<Integer> records) {
        final List<String> out = new ArrayList<>();
        for (final int record : records) {
            final Element root = parse(translationOutput(pipeline, stream, record)).getDocumentElement();
            for (final Element event : children(root, "Event")) {
                out.add(canonical(event));
            }
        }
        return out;
    }

    /// `survey_feed` of a build's own sample streams: the plan's surveyed step, which catalogue_event_types waits
    /// for.
    ///
    /// @param build   The build.
    /// @param feed    The feed the streams are in.
    /// @param streams The sample streams.
    /// @return The survey's answer.
    Map<String, Object> surveyed(final String build, final String feed, final List<?> streams) {
        final Map<String, Object> survey = json("survey_feed", args("feed", feed, "build", build, "stream_ids",
                streams));
        assertThat(survey).as("survey_feed of %s", streams).doesNotContainKey("error");
        return survey;
    }

    // --------------------------------------------------------------------------------
    // The event type catalogue

    /// `catalogue_event_types` (the plan's catalogue step) answered as an agent and user would who take the draft's
    /// seed as it is: the seed's event types added, each the check says may be several said to be one, every set
    /// confirmed in its form, then the catch-all. For tests of what follows, whose drafts stay as they were.
    ///
    /// @param build   The build.
    /// @param streams The sample streams.
    /// @return The last catalogue_event_types answer (its `next` the plan's following step).
    Map<String, Object> cataloguedAsSeeded(final String build, final List<?> streams) {
        return CatalogueSteps.cataloguedAsSeeded(client, build, streams);
    }

    /// As [#cataloguedAsSeeded(String, List)], the records' user field placed at User/Id where the check says an
    /// event type needs one ([CatalogueSteps#cataloguedAsSeeded(McpTestClient, String, List, String)]).
    ///
    /// @param build     The build.
    /// @param streams   The sample streams.
    /// @param userField The records' field holding the user.
    /// @return The last catalogue_event_types answer.
    Map<String, Object> cataloguedAsSeeded(final String build, final List<?> streams, final String userField) {
        return CatalogueSteps.cataloguedAsSeeded(client, build, streams, userField);
    }

    /// The build's survey and catalogue, where its plan has them to do, before a translation is saved into it: a
    /// translation is saved only into a build whose catalogue is confirmed. The
    /// build's own feed is surveyed over its raw sample streams, else as the plan's next call says; then the
    /// catalogue is listed and confirmed with no event types, every record the catch-all's ([#confirmedCatalogue]), so
    /// the test's own mapping contradicts nothing confirmed. Nothing is done where the plan has the
    /// catalogue done, or not needed. For tests of what follows, whose translations stay as they were.
    ///
    /// @param build The build.
    @SuppressWarnings("unchecked")
    void surveyAndCatalogue(final String build) {
        for (int round = 0; round < 3; round++) {
            final Map<String, Object> status = json("build_status", args("build", build));
            final Map<String, Object> steps = (Map<String, Object>) status.getOrDefault("steps", Map.of());
            if (!"to do".equals(steps.get("catalogue"))) {
                return;
            }
            final List<Object> raw = new ArrayList<>((List<Object>) ((Map<String, Object>) status.getOrDefault(
                    "sample_streams", Map.of())).getOrDefault(StreamTypeNames.RAW_EVENTS, List.of()));
            final Map<String, Object> next = (Map<String, Object>) status.getOrDefault("next", Map.of());
            final Map<String, Object> call = (Map<String, Object>) next.getOrDefault("call", Map.of());
            final Map<String, Object> nextArgs = (Map<String, Object>) call.getOrDefault("arguments", Map.of());
            final List<Object> feeds = (List<Object>) status.getOrDefault("feeds", List.of());
            if ("to do".equals(steps.get("surveyed"))) {
                if (!raw.isEmpty() && !feeds.isEmpty()) {
                    surveyed(build, String.valueOf(feeds.getFirst()), raw);
                } else if ("surveyed".equals(next.get("step"))) {
                    json(String.valueOf(call.get("tool")), nextArgs);
                } else {
                    throw new AssertionError("No survey to make for build " + build + ": " + status);
                }
                continue;
            }
            // Listed, then confirmed with no event types of its own: every record is the catch-all's, so nothing
            // the catalogue confirms is translated otherwise by the test's own mapping.
            // Where a pipeline translates the feed already, its first call asks how the build starts: the test's
            // own translation is drafted anew, as it goes on to save it.
            final Function<ElicitFormRequest, ElicitResult> answering = client.answering();
            client.answeringWith(choosing("Draft a new translation"));
            try {
                json(CATALOGUE, args("build", build, "stream_ids", raw.isEmpty()
                        ? nextArgs.get("stream_ids")
                        : raw));
            } finally {
                client.answeringWith(answering);
            }
            confirmedCatalogue(build);
            return;
        }
        throw new AssertionError("Build " + build + "'s catalogue still to do after its survey and catalogue");
    }

    /// `catalogue_event_types` with proposals, as the agent sends them.
    ///
    /// @param build     The build.
    /// @param streams   The sample streams (null for the build's own).
    /// @param proposals The proposals ([#eventType] and its like).
    /// @return The check's answer.
    Map<String, Object> proposed(final String build, final List<?> streams, final List<Map<String, Object>> proposals) {
        final Map<String, Object> checked = json(CATALOGUE, args("build", build, "stream_ids", streams,
                "proposals", proposals));
        dump(CATALOGUE + " proposals", checked);
        return checked;
    }

    /// Every set of the build's catalogue put to the user (`confirm=true`) until the catch-all is confirmed: each
    /// form answered by the client's user, a `needs_review` answered with its review id, the catch-all agreed with
    /// a reason (asked only when some records are uncatalogued; with none, it stands with no form).
    ///
    /// @param build The build.
    /// @return The last answer.
    Map<String, Object> confirmedCatalogue(final String build) {
        return CatalogueSteps.confirmedCatalogue(client, build);
    }

    /// A new version of a pipeline whose XSLT keeps no mapping ([#onboard] writes its XSLT by hand): the copy's XSLT
    /// read back into a mapping and catalogue, the feed surveyed, and the catalogue listed and confirmed, as the
    /// build's gates require before the copy's XSLT changes or the build is promoted.
    ///
    /// @param build      The build.
    /// @param feed       The feed the copy translates.
    /// @param copyXslt   The copy's XSLT.
    /// @param copy       The copied pipeline.
    /// @param rawStreams The sample raw streams.
    /// @return The catalogue confirmed.
    Map<String, Object> readBackCopy(final String build,
                                     final String feed,
                                     final String copyXslt,
                                     final String copy,
                                     final List<Long> rawStreams) {
        final Map<String, Object> rebuilt = agreed("rebuild_mapping", args("uuid", copyXslt, "pipeline_uuid", copy,
                "stream_ids", rawStreams, "change", "Read back from the translation written by hand"));
        assertThat(rebuilt.get("saved")).as("read back: %s", rebuilt).isNotNull();
        json("survey_feed", args("feed", feed, "build", build));
        json(CATALOGUE, args("build", build, "stream_ids", rawStreams));
        return confirmedCatalogue(build);
    }

    /// What the schema requires of a Process event placed as constants, for the tests whose subject is something
    /// else (a set isn't put to the user while an event type leaves an element the schema requires empty).
    ///
    /// @param proposal An event type proposed under Process.
    /// @return It with its Action, Type and Command placed.
    static Map<String, Object> processPlaced(final Map<String, Object> proposal) {
        return withKeys(proposal, "placements", List.of(args("path", "Action", "value", "Execute"),
                args("path", "Type", "value", "Application"), args("path", "Command", "value", "e2e")));
    }

    /// An event type as the agent proposes it: added, with its meaning and its ways of being recognised.
    ///
    /// @param typeId      Its TypeId (null for the default).
    /// @param eventDetail Its event detail element.
    /// @param confidence  high, medium or low.
    /// @param ways        Its ways of being recognised, each the conditions all of which must hold ([#when]).
    /// @return The proposal, to add to.
    @SafeVarargs
    static Map<String, Object> eventType(final String typeId,
                                         final String eventDetail,
                                         final String confidence,
                                         final List<Map<String, Object>>... ways) {
        final List<Map<String, Object>> recognisedBy = new ArrayList<>();
        for (final List<Map<String, Object>> way : ways) {
            recognisedBy.add(args("when", way, "names", List.of()));
        }
        return args("op", "add", "type_id", typeId, "title", typeId == null
                        ? eventDetail
                        : typeId.replace('-', ' '),
                "description", "E2E: " + (typeId == null
                        ? eventDetail
                        : typeId),
                "event_detail", eventDetail, "recognised_by", recognisedBy, "basis", "agent_knowledge",
                "confidence", confidence, "doubt", "high".equals(confidence)
                        ? null
                        : "E2E: unsure of " + typeId);
    }

    /// @param proposal A proposal (or any map).
    /// @param pairs    More keys and values, in turn.
    /// @return A copy with them.
    static Map<String, Object> withKeys(final Map<String, Object> proposal, final Object... pairs) {
        final Map<String, Object> changed = new LinkedHashMap<>(proposal);
        changed.putAll(args(pairs));
        return changed;
    }

    /// The mapping a draft_translation_mapping result drafted, as this test's client (one outside Stroom) gets it
    /// ([DraftedMappings#of]).
    ///
    /// @param draft A draft_translation_mapping result.
    /// @return Its mapping.
    Map<String, Object> draftedMapping(final Map<String, Object> draft) {
        return DraftedMappings.of(client, draft);
    }

    /// @param drafted A draft's mapping.
    /// @return The changes= a build of it sends, as the agent would: only the common entries whose time the draft
    /// couldn't choose, chosen (the first candidate).
    static Map<String, Object> timeChosenChanges(final Map<String, Object> drafted) {
        final List<Map<String, Object>> chosen = list(timeChosen(drafted), "common").stream()
                .filter(entry -> list(drafted, "common").stream()
                        .anyMatch(was -> was.get("choose_from") != null && was.get("path").equals(entry.get("path"))))
                .toList();
        return chosen.isEmpty()
                ? Map.of()
                : Map.of("common", chosen);
    }

    /// @param drafted A draft's mapping.
    /// @return It with a time the draft couldn't choose chosen as the agent would (the first candidate).
    static Map<String, Object> timeChosen(final Map<String, Object> drafted) {
        final Map<String, Object> mapping = new LinkedHashMap<>(drafted);
        final List<Map<String, Object>> common = new ArrayList<>();
        for (final Map<String, Object> entry : list(mapping, "common")) {
            final Map<String, Object> kept = new LinkedHashMap<>(entry);
            if (kept.remove("choose_from") instanceof final List<?> candidates) {
                kept.put("field", candidates.getFirst());
            }
            common.add(kept);
        }
        mapping.put("common", common);
        return mapping;
    }

    /// @param tests Each condition's field, test (`equals`, `one_of`, `matches`, `present`, `starts_with`,
    ///              `contains`) and value, in turn.
    /// @return The conditions, all of which must hold.
    static List<Map<String, Object>> when(final Object... tests) {
        final List<Map<String, Object>> conditions = new ArrayList<>();
        for (int i = 0; i < tests.length; i += 3) {
            conditions.add(args("field", tests[i], (String) tests[i + 1], tests[i + 2]));
        }
        return conditions;
    }

    /// @param result A catalogue_event_types answer.
    /// @return Its check.
    static Map<String, Object> checkOf(final Map<String, Object> result) {
        return map(result, "check");
    }

    /// @param result A catalogue_event_types answer.
    /// @return The event types its check says may be several and that can't be confirmed so.
    static List<Map<String, Object>> severalOf(final Map<String, Object> result) {
        return CatalogueSteps.severalOf(result);
    }

    /// @param result A catalogue_event_types answer.
    /// @return The number of records its check counts for each TypeId.
    static Map<String, Long> countsOf(final Map<String, Object> result) {
        final Map<String, Long> counts = new LinkedHashMap<>();
        map(checkOf(result), "counts").forEach((typeId, count) -> counts.put(typeId,
                number(((Map<?, ?>) count).get("records"))));
        return counts;
    }

    /// The build's catalogue as its source notes keep it (their JSON block).
    ///
    /// @param build The build.
    /// @return The catalogue: `event_types`, `catch_all` and `scope`.
    Map<String, Object> catalogueOf(final String build) {
        // The build's own source type group's catalogue (the feed's one where it has no group).
        return GroupCatalogues.view(notesOf(build), groupOf(build));
    }

    /// The build's source notes as their doc stores them: every source type group's catalogue (`catalogues`) and
    /// the notes the groups share.
    ///
    /// @param build The build.
    /// @return The notes' JSON block.
    Map<String, Object> notesOf(final String build) {
        final Matcher block = NOTES_BLOCK.matcher(notesDocText(build));
        assertThat(block.find()).as("the source notes' JSON block").isTrue();
        return JsonUtil.readValue(block.group(1), Map.class);
    }

    /// @param build A build.
    /// @return The source type group its own registry's scope names; null for a build of no group.
    @SuppressWarnings("unchecked")
    String groupOf(final String build) {
        final Optional<ExplorerNode> folder = findFolder("System/MCP Workspace/" + build);
        if (folder.isEmpty()) {
            return null;
        }
        return securityContext.asProcessingUserResult(() -> explorerNodeService.getChildren(folder.get()
                        .getDocRef()))
                .stream()
                .filter(node -> DocumentationDoc.TYPE.equals(node.getType())
                                && node.getName().endsWith(" - Source types"))
                .map(node -> SourceTypeRegistry.read(documentation(node.getUuid())))
                .filter(Objects::nonNull)
                .map(state -> (Map<String, Object>) state.getOrDefault("scope", Map.of()))
                .filter(scope -> build.equals(scope.get("build")) && scope.get("group") != null)
                .map(scope -> String.valueOf(scope.get("group")))
                .findFirst()
                .orElse(null);
    }

    /// @param build A build.
    /// @return The names of the documents still in its workspace folder or its subfolders (none once the folder is
    /// gone); folders themselves are not listed.
    List<String> workspaceLeft(final String build) {
        final List<String> left = new ArrayList<>();
        findFolder("System/MCP Workspace/" + build).ifPresent(folder -> documentsIn(folder, left));
        return left;
    }

    /// @param build A build.
    /// @return The names of the folders in its workspace folder, at any depth, that hold nothing (none once the
    /// folder is gone).
    List<String> emptyFoldersLeft(final String build) {
        final List<String> empty = new ArrayList<>();
        findFolder("System/MCP Workspace/" + build).ifPresent(folder -> emptyFoldersIn(folder, empty));
        return empty;
    }

    private void emptyFoldersIn(final ExplorerNode folder, final List<String> into) {
        for (final ExplorerNode child : securityContext.asProcessingUserResult(() -> explorerNodeService
                .getChildren(folder.getDocRef()))) {
            if (ExplorerConstants.FOLDER_TYPE.equals(child.getType())) {
                if (securityContext.asProcessingUserResult(() -> explorerNodeService
                        .getChildren(child.getDocRef())).isEmpty()) {
                    into.add(child.getName());
                } else {
                    emptyFoldersIn(child, into);
                }
            }
        }
    }

    private void documentsIn(final ExplorerNode folder, final List<String> into) {
        for (final ExplorerNode child : securityContext.asProcessingUserResult(() -> explorerNodeService
                .getChildren(folder.getDocRef()))) {
            if (ExplorerConstants.FOLDER_TYPE.equals(child.getType())) {
                documentsIn(child, into);
            } else {
                into.add(child.getName());
            }
        }
    }

    /// The build's source notes doc as the user reads it: its field dictionary, its "Event types" table (every
    /// event type, with its records) and its JSON block.
    ///
    /// @param build The build.
    /// @return The doc's text.
    String notesDocText(final String build) {
        final ExplorerNode folder = findFolder("System/MCP Workspace/" + build)
                .orElseThrow(() -> new AssertionError("No workspace folder for " + build));
        final List<ExplorerNode> notes = securityContext.asProcessingUserResult(() -> explorerNodeService
                        .getChildren(folder.getDocRef()))
                .stream()
                .filter(node -> EvalScore.isSourceNotes(node.getType(), node.getName()))
                .toList();
        assertThat(notes).as("the source notes of %s", build).hasSize(1);
        return documentation(notes.getFirst().getUuid());
    }

    /// The catalogue promotion wrote back: the source notes in the folder given or the nearest one above it holding
    /// some (as promotion places them beside the group's pipeline, or at the feed's base).
    ///
    /// @param folderPath A promoted pipeline's folder, e.g. `System/Eval Feeds/Messaging/Events/V1.1`.
    /// @return The catalogue (the notes' JSON block), or null when no folder up the path holds source notes.
    Map<String, Object> catalogueNear(final String folderPath) {
        return catalogueNear(folderPath, null);
    }

    /// The catalogue of a source type group promotion wrote back, as [#catalogueNear(String)] finds the notes.
    ///
    /// @param folderPath A promoted pipeline's folder.
    /// @param group      The source type group whose catalogue is wanted, or null for the notes' only one (else
    ///                   the feed's one of no group).
    /// @return The catalogue (the notes' JSON block as the group's build reads it), or null when no folder up the
    /// path holds source notes.
    Map<String, Object> catalogueNear(final String folderPath, final String group) {
        final Map<String, Object> stored = notesNear(folderPath);
        return stored == null
                ? null
                : groupView(stored, group);
    }

    /// The catalogue promotion wrote back beside a feed: the source notes named for it ([EvalScore#isSourceNotesOf])
    /// in the folder the feed was promoted to, or the nearest one above it holding them, whichever folder promotion
    /// put the feed in.
    ///
    /// @param feed  The feed's name.
    /// @param group The source type group whose catalogue is wanted, or null as [#catalogueNear(String, String)]
    ///              takes it.
    /// @return The catalogue, or null when the feed is in no folder outside the builds' workspace, or no folder up
    /// its path holds its source notes.
    Map<String, Object> catalogueBesideFeed(final String feed, final String group) {
        final String folder = folderOutsideWorkspace(FeedDoc.TYPE, feed);
        if (folder == null) {
            return null;
        }
        final Map<String, Object> stored = notesNear(folder, node -> EvalScore.isSourceNotesOf(node.getType(),
                node.getName(), feed));
        return stored == null
                ? null
                : groupView(stored, group);
    }

    /// @param type A document type.
    /// @param name A document's name, any case.
    /// @return The explorer path of the folder holding the first document of that type and name outside the builds'
    /// workspace, or null when there is none.
    String folderOutsideWorkspace(final String type, final String name) {
        return securityContext.asProcessingUserResult(() -> explorerNodeService.getDescendants(
                        explorerNodeService.getRoot().getDocRef()))
                .stream()
                .filter(node -> type.equals(node.getType()) && name.equalsIgnoreCase(node.getName()))
                .map(node -> folderOf(node.getUuid()))
                .filter(path -> !path.equals(WORKSPACE_PATH) && !path.startsWith(WORKSPACE_PATH + "/"))
                .findFirst()
                .orElse(null);
    }

    // The catalogue of source notes as a group's build reads it: the group's, else the notes' only one, else the
    // feed's one of no group.
    private static Map<String, Object> groupView(final Map<String, Object> stored, final String group) {
        if (group != null) {
            return GroupCatalogues.view(stored, group);
        }
        // Promoted notes hold a catalogue a source type group: the only one, else the feed's one.
        final List<Map<String, Object>> entries = GroupCatalogues.entries(stored);
        return GroupCatalogues.view(stored, entries.size() == 1
                ? (String) entries.getFirst().get(GroupCatalogues.GROUP)
                : null);
    }

    /// The source notes promotion wrote back, as their doc stores them: those in the folder given or the nearest one
    /// above it holding some.
    ///
    /// @param folderPath A promoted pipeline's folder.
    /// @return The notes' JSON block (every group's catalogue, and the notes they share), or null when no folder up
    /// the path holds source notes with one.
    Map<String, Object> notesNear(final String folderPath) {
        return notesNear(folderPath, node -> EvalScore.isSourceNotes(node.getType(), node.getName()));
    }

    // The source notes in the folder given or the nearest one above it holding some that are wanted.
    private Map<String, Object> notesNear(final String folderPath, final Predicate<ExplorerNode> wanted) {
        String path = folderPath;
        while (path != null && path.contains("/")) {
            final Optional<ExplorerNode> folder = findFolder(path);
            if (folder.isPresent()) {
                final Optional<ExplorerNode> notes = securityContext.asProcessingUserResult(() -> explorerNodeService
                                .getChildren(folder.get().getDocRef()))
                        .stream()
                        .filter(wanted)
                        .findFirst();
                if (notes.isPresent()) {
                    final Matcher block = NOTES_BLOCK.matcher(documentation(notes.get().getUuid()));
                    return block.find()
                            ? JsonUtil.readValue(block.group(1), Map.class)
                            : null;
                }
            }
            path = path.substring(0, path.lastIndexOf('/'));
        }
        return null;
    }

    /// @param build The build.
    /// @return Its catalogue's event types, by TypeId.
    Map<String, Map<String, Object>> eventTypesOf(final String build) {
        final Map<String, Map<String, Object>> types = new LinkedHashMap<>();
        list(catalogueOf(build), "event_types").forEach(type -> types.put((String) type.get("type_id"), type));
        return types;
    }

    /// @param forms Forms the user was shown.
    /// @return How many event types (drop rules among them) each catalogue form put to them ("Accept all N event
    /// types"), in order;
    /// forms of anything else left out.
    static List<Integer> eventTypesPutInEachForm(final List<ElicitFormRequest> forms) {
        final List<Integer> sizes = new ArrayList<>();
        for (final ElicitFormRequest form : forms) {
            final Matcher accept = ACCEPT_ALL.matcher(form.message());
            if (accept.find() && (accept.group(1) != null || accept.group(2) != null)) {
                sizes.add((accept.group(1) == null
                        ? 0
                        : Integer.parseInt(accept.group(1))) + (accept.group(2) == null
                        ? 0
                        : Integer.parseInt(accept.group(2))));
            }
        }
        return sizes;
    }

    /// `create_processor_filter` for sample streams, Stroom's processing run as its job would ([#processAll]), and
    /// `wait_for_processing`.
    ///
    /// @param pipeline The pipeline's UUID.
    /// @param streams  The streams.
    /// @return The wait's answer.
    Map<String, Object> process(final String pipeline, final List<Long> streams) {
        agreed("create_processor_filter", args("pipeline_uuid", pipeline, "stream_ids", streams));
        processAll();
        return json("wait_for_processing", args("pipeline_uuid", pipeline, "stream_ids", streams,
                "timeout_seconds", 10));
    }

    /// Onboards a source from its sample to valid, documented Events (feed, upload, template, converter and XSLT
    /// written by hand, pipeline, stepping, processing, validation, documentation).
    ///
    /// @param sample The case: its format names the build (`e2e-<format>`) and feed (`E2E-<FORMAT>`).
    /// @return What was made.
    Onboarded onboard(final Case sample) {
        final String build = "e2e-" + sample.format();
        final String feed = "E2E-" + sample.format().toUpperCase();
        final Map<String, Object> profile = json("profile_sample", args("sample", sample.sample()));
        LOGGER.info(() -> LogUtil.message("profile: {}; parser: {}", profile.get("format"),
                profile.get("suggested_parser")));
        assertThat(profile.get("format")).as("profiled").isNotNull();
        createFeed(build, feed);
        final long raw = upload(feed, sample.sample());
        final String templateUuid = templateUuid("translation", sample.template());
        final List<Map<String, Object>> properties = new ArrayList<>();
        if (sample.converter() != null) {
            final Map<String, Object> converter = json("save_text_converter", args("build", build, "name", feed,
                    "converter_type", "DATA_SPLITTER", "code", sample.converter()));
            properties.add(docProperty("dsParser", "textConverter", uuidOf(converter), "TextConverter"));
        }
        final String pipelineName = feed + "-Events";
        final Map<String, Object> xslt = json("save_xslt", args("build", build, "name", pipelineName,
                "code", sample.xslt()));
        properties.add(docProperty("translationFilter", "xslt", uuidOf(xslt), "XSLT"));
        if ("json".equals(sample.format())) {
            properties.add(valueProperty("jsonParser", "addRootObject", false));
        }
        final Map<String, Object> pipeline = agreed("create_pipeline", args("build", build, "name", pipelineName,
                "template_uuid", templateUuid, "set_properties", properties));
        final String pipelineUuid = uuidOf(pipeline);
        final Map<String, Object> stepped = stepSample(pipelineUuid, List.of(raw));
        assertThat(stepped).as("stepped clean: %s", stepped.get("groups")).containsEntry("verdict", "clean");
        // A hand-written XSLT keeps no mapping, so the plan's translation step (an XSLT saved from a mapping) stays
        // to do, and next names draft_translation_mapping whatever follows.
        assertThat(nextTool(stepped)).isEqualTo("draft_translation_mapping");
        final Map<String, Object> filter = agreed("create_processor_filter", args("pipeline_uuid", pipelineUuid,
                "stream_ids", List.of(raw)));
        assertThat(filter).containsEntry("enabled", true);
        processAll();
        final Map<String, Object> gate = json("wait_for_processing", args("pipeline_uuid", pipelineUuid,
                "stream_ids", List.of(raw), "timeout_seconds", 10));
        assertThat(gate).as("one Events stream per raw stream: %s", gate.get("streams"))
                .containsEntry("gate", "pass");
        final long eventsId = number(((List<?>) list(gate, "streams").getFirst().get("events")).getFirst());
        // validate_events and check_event_quality on the first record: check_events does both.
        final Map<String, Object> checked = json("check_events", args("stream_ids", List.of(eventsId)));
        assertThat(map(checked, "schema")).as("Events valid against %s", map(checked, "schema").get("schema"))
                .containsEntry("valid", true);
        assertThat(checked).as("event quality checks pass: %s", checked).containsEntry("ok", true);
        final Map<String, Object> doc = agreed("write_documentation", args("build", build,
                "pipeline_uuid", pipelineUuid,
                "markdown", "# " + pipelineName + "\n\n## Purpose and data\n\n" + sample.format()
                            + " sample for the translation e2e test.\n\n"
                            // Written by hand (no mapping kept with the XSLT): the section is generated from
                            // the Events it writes, replacing this one.
                            + "## Field mapping\n\n| XPath | From |\n| --- | --- |\n"
                            + "| `EventSource/User/Id` | the user field |\n",
                "change", "Created"));
        final String docUuid = uuidOf(doc);
        final String text = documentation(docUuid);
        assertThat(text).as("documentation written to the doc's body: %s chars", text.length())
                .contains("translation e2e test", "## Version control");
        assertThat(text).as("the Field mapping generated from the Events the hand-written XSLT writes")
                .contains("The XSLT was written by hand", "### Common fields", "### Event types",
                        "`EventTime/TimeCreated`")
                .doesNotContain("| `EventSource/User/Id` | the user field |");
        return new Onboarded(build, feed, raw, pipelineUuid, pipelineName, uuidOf(xslt), docUuid, eventsId);
    }

    /// The documentation as Stroom keeps it goes down to the field.
    ///
    /// @param docUuid The Documentation doc.
    /// @param fields  The fields that must each have a row.
    /// @param values  Values expected in their field's row.
    void documentedToTheField(final String docUuid, final List<String> fields, final Map<String, String> values) {
        final String text = documentation(docUuid);
        final String section = text.contains("## Field mapping")
                ? text.split("## Field mapping", 2)[1].split("\n## ", 2)[0]
                : "";
        final Map<String, List<String>> rows = fieldRows(section);
        assertThat(section).as("the documentation has a Field mapping section").isNotEmpty();
        assertThat(rows.keySet()).as("a row for each of its %s fields", fields.size()).containsAll(fields);
        assertThat(rows).as("every row (%s) says what the sample gave", rows.size())
                .allSatisfy((field, cells) -> assertThat(cells).as(field).isNotEmpty().last()
                        .asString().isNotEmpty());
        assertThat(section).contains("Sample values", "| Description |");
        rows.forEach((field, cells) -> {
            assertThat(cells.getFirst().strip()).as("%s described", field).isNotEmpty();
            for (final String repeat : List.of("sampled document", "in the sample", "distinct value",
                    "document that has it")) {
                assertThat(cells.getFirst()).as("%s's description repeats the sample", field)
                        .doesNotContain(repeat);
            }
        });
        values.forEach((field, value) -> assertThat(rows.getOrDefault(field, List.of("")).getLast())
                .as("%s's row has the sample's value %s", field, value)
                .contains("`" + value));
        if (section.contains("In sample")) {
            int counted = 0;
            String header = "";
            final List<String> unsaid = new ArrayList<>();
            for (final String line : section.split("\n")) {
                if (line.startsWith("| ") && !line.startsWith("| `") && !line.contains("---")) {
                    header = line;
                } else if (line.startsWith("| `") && header.contains("In sample")) {
                    counted++;
                    if (List.of("always", "% of", "not in the sample", "not stored", "not read", "not surveyed")
                            .stream().noneMatch(line::contains)) {
                        unsaid.add(line.split(" \\| ")[0]);
                    }
                }
            }
            assertThat(counted).as("rows with how often each was populated").isPositive();
            assertThat(unsaid).as("how often each was populated in the sample").isEmpty();
        }
    }

    /// The Field mapping tables' rows, by field (the cells after its name).
    ///
    /// @param section The Field mapping section.
    /// @return Each field's cells.
    static Map<String, List<String>> fieldRows(final String section) {
        final Map<String, List<String>> rows = new LinkedHashMap<>();
        for (final String line : section.split("\n")) {
            if (line.startsWith("| `")) {
                final String inner = stripped(line.strip(), '|');
                final List<String> cells = new ArrayList<>();
                for (final String cell : inner.split(" \\| ", -1)) {
                    cells.add(cell.strip());
                }
                rows.putIfAbsent(stripped(cells.getFirst(), '`'), List.copyOf(cells.subList(1, cells.size())));
            }
        }
        return rows;
    }

    // --------------------------------------------------------------------------------
    // Stroom's jobs

    /// Stroom's processing job: every processor task the filters make is created and run, one at a time.
    void processAll() {
        securityContext.asProcessingUser(() -> translationTestHelper.processAll());
    }

    /// Stroom's index writer job: every Lucene index shard is flushed, so searches and shard counts see what was
    /// indexed.
    void flushIndexShards() {
        securityContext.asProcessingUser(() -> indexShardManager.performAction(FindIndexShardCriteria.matchAll(),
                IndexShardAction.FLUSH));
    }

    // --------------------------------------------------------------------------------
    // Stroom, directly

    /// @param id A stream's id.
    /// @return Its meta, whatever its status.
    Meta meta(final long id) {
        return securityContext.asProcessingUserResult(() -> metaService.getMeta(id, true));
    }

    /// @param feed A feed's name.
    /// @return Its unlocked streams.
    List<Meta> streamsOf(final String feed) {
        return securityContext.asProcessingUserResult(() -> metaService.find(new FindMetaCriteria(
                MetaExpressionUtil.createFeedExpression(feed))).getValues());
    }

    /// @param feed A feed's name.
    /// @return The ids of its unlocked streams, oldest first.
    List<Long> streamIdsOf(final String feed) {
        return streamsOf(feed).stream().map(Meta::getId).sorted().toList();
    }

    /// A stream of parts stored in a feed, as Stroom's receiver stores what a proxy aggregated: each part its text and
    /// the receipt headers it came with.
    ///
    /// @param feed  The feed.
    /// @param parts Each part's receipt headers and text.
    /// @return The Raw Events stream's id.
    long storeParts(final String feed, final List<Map.Entry<Map<String, String>, String>> parts) {
        return storeParts(feed, parts, System.currentTimeMillis());
    }

    /// As [#storeParts(String, List)], the stream created when given: a dormant feed's, say.
    ///
    /// @param feed     The feed.
    /// @param parts    Each part's headers and text, in order.
    /// @param createMs When the stream was created.
    /// @return The stream's id.
    long storeParts(final String feed, final List<Map.Entry<Map<String, String>, String>> parts, final long createMs) {
        return securityContext.asProcessingUserResult(() -> {
            final MetaProperties properties = MetaProperties.builder()
                    .feedName(feed)
                    .typeName(StreamTypeNames.RAW_EVENTS)
                    .createMs(createMs)
                    .build();
            try (final Target target = store.openTarget(properties)) {
                for (final Map.Entry<Map<String, String>, String> part : parts) {
                    try (final OutputStreamProvider provider = target.next()) {
                        try (final OutputStream data = provider.get()) {
                            data.write(part.getValue().getBytes(StandardCharsets.UTF_8));
                        }
                        final AttributeMap attributes = new AttributeMap();
                        part.getKey().forEach(attributes::put);
                        try (final OutputStream meta = provider.get(StreamTypeNames.META)) {
                            AttributeMapUtil.write(attributes, meta);
                        }
                    }
                }
                return target.getMeta().getId();
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /// An Events stream stored in a feed, segmented as a pipeline writes one: its header, then an event a segment, then
    /// its footer, so each event's EventId is its segment (its place in the list, from 1).
    ///
    /// @param feed   The feed.
    /// @param events Each event's `<Event>` element.
    /// @return The Events stream's id.
    long storeEvents(final String feed, final List<String> events) {
        return securityContext.asProcessingUserResult(() -> {
            final MetaProperties properties = MetaProperties.builder()
                    .feedName(feed)
                    .typeName(StreamTypeNames.EVENTS)
                    .createMs(System.currentTimeMillis())
                    .build();
            try (final Target target = store.openTarget(properties)) {
                try (final OutputStreamProvider provider = target.next();
                        final SegmentOutputStream out = provider.get()) {
                    out.write(("<?xml version=\"1.1\" encoding=\"UTF-8\"?>\n<Events xmlns=\"event-logging:3\" "
                               + "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" Version=\"4.1.0\">\n")
                            .getBytes(StandardCharsets.UTF_8));
                    for (final String event : events) {
                        out.addSegment();
                        out.write((event + "\n").getBytes(StandardCharsets.UTF_8));
                    }
                    out.addSegment();
                    out.write("</Events>\n".getBytes(StandardCharsets.UTF_8));
                }
                return target.getMeta().getId();
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /// @param id A stream's id.
    /// @return Each of its parts as Stroom stores it, in order: its text and its meta attributes (what
    /// `stroom:meta()` reads).
    List<StoredPart> storedParts(final long id) {
        return securityContext.asProcessingUserResult(() -> {
            try (final Source source = store.openSource(id)) {
                final List<StoredPart> out = new ArrayList<>();
                for (long part = 0; part < source.count(); part++) {
                    try (final InputStreamProvider provider = source.get(part)) {
                        final String text;
                        try (final InputStream in = provider.get()) {
                            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                        }
                        final AttributeMap attributes = new AttributeMap();
                        try (final InputStream in = provider.get(StreamTypeNames.META)) {
                            if (in != null) {
                                AttributeMapUtil.read(in, attributes);
                            }
                        }
                        final Map<String, String> meta = new LinkedHashMap<>();
                        attributes.forEach(meta::put);
                        out.add(new StoredPart(text, meta));
                    }
                }
                return out;
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /// @param id A stream's id.
    /// @return Its text, as Stroom stores it: every part's, in order.
    String storedText(final long id) {
        return securityContext.asProcessingUserResult(() -> {
            try (final Source source = store.openSource(id)) {
                final StringBuilder out = new StringBuilder();
                for (long part = 0; part < source.count(); part++) {
                    try (final InputStreamProvider provider = source.get(part);
                            final InputStream in = provider.get()) {
                        out.append(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    }
                }
                return out.toString();
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /// @param parentId A stream's id.
    /// @return Its unlocked child streams, oldest first.
    List<Meta> childrenOf(final long parentId) {
        return securityContext.asProcessingUserResult(() -> metaService.find(new FindMetaCriteria(
                        MetaExpressionUtil.createParentIdExpression(parentId, Status.UNLOCKED))).getValues())
                .stream()
                .sorted(Comparator.comparingLong(Meta::getId))
                .toList();
    }

    /// @param uuid A pipeline's UUID.
    /// @return Its own layer's properties as Stroom keeps them (added ones), as JSON.
    List<Map<String, Object>> addedProperties(final String uuid) {
        return added(uuid, "properties");
    }

    /// @param uuid A pipeline's UUID.
    /// @param part The part of its own layer: `elements`, `links` or `properties`.
    /// @return What its own layer adds there, as Stroom keeps it, as JSON.
    List<Map<String, Object>> added(final String uuid, final String part) {
        return securityContext.asProcessingUserResult(() -> {
            final Object data = pipelineStore.readDocument(new DocRef(PipelineDoc.TYPE, uuid)).getPipelineData();
            final Map<String, Object> json = JsonUtil.readValue(JsonUtil.writeValueAsString(data, false), Map.class);
            final Map<String, Object> adds = NullSafe.map((Map<String, Object>) json.get(part));
            return NullSafe.list((List<Map<String, Object>>) adds.get("add"));
        });
    }

    /// @param uuid An XSLT's UUID.
    /// @return It, as Stroom holds it.
    XsltDoc readXslt(final String uuid) {
        return asUser(admin, () -> xsltStore.readDocument(new DocRef(XsltDoc.TYPE, uuid)));
    }

    /// @param uuid An XSLT's UUID.
    /// @return The mapping kept with it (`read_mapping(...)[1]['mapping']`).
    Map<String, Object> keptMapping(final String uuid) {
        final KeptMapping.Kept kept = KeptMapping.readMapping(readXslt(uuid).getDescription())
                .orElseThrow(() -> new AssertionError("No mapping kept with " + uuid));
        return (Map<String, Object>) kept.payload().get("mapping");
    }

    /// The XSLT's Documentation tab cleared, as a user might in Stroom.
    ///
    /// @param uuid The XSLT's UUID.
    void clearDescription(final String uuid) {
        editXslt(uuid, doc -> doc.copy().description("").build());
    }

    /// An XSLT changed directly in Stroom, as in its editor.
    ///
    /// @param uuid   The XSLT's UUID.
    /// @param change The change.
    void editXslt(final String uuid, final UnaryOperator<XsltDoc> change) {
        asUser(admin, () -> xsltStore.writeDocument(change.apply(xsltStore.readDocument(
                new DocRef(XsltDoc.TYPE, uuid)))));
    }

    /// @return The folder the standard template pipelines are in (Template Pipelines), where the
    /// suites' own fixtures go (found from the template: the content pack's folder isn't found by name).
    ExplorerNode templateFolder() {
        final String uuid = templateUuid("translation", "Event Data (Text)");
        return securityContext.asProcessingUserResult(() -> explorerNodeService.getParent(
                new DocRef(PipelineDoc.TYPE, uuid)).orElseThrow(() -> new AssertionError("No folder for " + uuid)));
    }

    /// A shared XSLT outside any build, beside the template pipelines (`shared_doc`): Stroom resolves an import by the
    /// document's name.
    ///
    /// @param name Its name.
    /// @param code Its code.
    /// @return Its UUID.
    String sharedXslt(final String name, final String code) {
        final ExplorerNode node = create(XsltDoc.TYPE, name, templateFolder());
        editXslt(node.getUuid(), doc -> doc.copy().data(code).build());
        return node.getUuid();
    }

    /// A template of the suite's own, a copy of a standard one beside it (`fixture_template`), so its children are
    /// only the suite's.
    ///
    /// @param name   Its name.
    /// @param source The standard translation template it copies.
    /// @return Its UUID.
    String fixtureTemplate(final String name, final String source) {
        final ExplorerNode node = create(PipelineDoc.TYPE, name, templateFolder());
        final String sourceUuid = templateUuid("translation", source);
        asUser(admin, () -> {
            final PipelineDoc original = pipelineStore.readDocument(new DocRef(PipelineDoc.TYPE, sourceUuid));
            final PipelineDoc fixture = pipelineStore.readDocument(node.getDocRef());
            pipelineStore.writeDocument(fixture.copy()
                    .parentPipeline(original.getParentPipeline())
                    .pipelineData(original.getPipelineData())
                    .description("Fixture for the e2e suite")
                    .build());
        });
        return node.getUuid();
    }

    /// A pipeline made directly in Stroom, outside any build: a child of a pipeline, with properties of its own.
    ///
    /// @param folder     The folder.
    /// @param name       Its name.
    /// @param parentUuid The pipeline it inherits from.
    /// @param properties Its own properties ([#property]).
    /// @return Its UUID.
    String childPipeline(final ExplorerNode folder,
                         final String name,
                         final String parentUuid,
                         final List<PipelineProperty> properties) {
        final ExplorerNode node = create(PipelineDoc.TYPE, name, folder);
        asUser(admin, () -> {
            final PipelineDoc parent = pipelineStore.readDocument(new DocRef(PipelineDoc.TYPE, parentUuid));
            final PipelineDoc child = pipelineStore.readDocument(node.getDocRef());
            pipelineStore.writeDocument(child.copy()
                    .parentPipeline(parent.asDocRef())
                    .pipelineData(new PipelineDataBuilder().addProperties(properties).build())
                    .build());
        });
        return node.getUuid();
    }

    /// @param uuid A pipeline's UUID.
    /// @return It, as the administrator reads it.
    PipelineDoc readPipeline(final String uuid) {
        return asUser(admin, () -> pipelineStore.readDocument(new DocRef(PipelineDoc.TYPE, uuid)));
    }

    /// @param path A folder's explorer path, e.g. `System/MCP Workspace/a-build`.
    /// @return The pipelines in it and the folders below it, as the administrator reads them; none if there is no
    /// such folder.
    List<PipelineDoc> pipelinesIn(final String path) {
        final Optional<ExplorerNode> folder = findFolder(path);
        if (folder.isEmpty()) {
            return List.of();
        }
        final List<PipelineDoc> out = new ArrayList<>();
        final List<ExplorerNode> pending = new ArrayList<>(List.of(folder.get()));
        while (!pending.isEmpty()) {
            final ExplorerNode current = pending.removeFirst();
            for (final ExplorerNode child : securityContext.asProcessingUserResult(() -> explorerNodeService
                    .getChildren(current.getDocRef()))) {
                if (PipelineDoc.TYPE.equals(child.getType())) {
                    out.add(readPipeline(child.getUuid()));
                } else if (ExplorerConstants.isFolder(child)) {
                    pending.add(child);
                }
            }
        }
        return out;
    }

    /// A CEF forwarding template made directly in Stroom, as a site holds one: one Event a record, an open XSLT slot
    /// the child fills, then (for two stages) the shared XSLT given, which turns the slot's output into Kafka
    /// records, a schema filter on kafka-records:1 and the Kafka producer with the KafkaConfig given. The open slot
    /// is `flattenFilter` with a shared XSLT (`kafkaOutputFilter` its stage), else `xsltFilter`.
    ///
    /// @param folder The folder it goes in.
    /// @param name   Its name.
    /// @param kafka  The KafkaConfig its producer sends with.
    /// @param shared The shared XSLT, or null for a template of one stage.
    /// @return Its UUID.
    String forwardingTemplate(final ExplorerNode folder, final String name, final DocRef kafka, final DocRef shared) {
        return forwardingTemplateRunning(folder, name, kafka, shared == null
                ? List.of()
                : List.of(shared));
    }

    /// As [#forwardingTemplate(ExplorerNode, String, DocRef, DocRef)], with several shared XSLTs run in turn after
    /// the open slot: each but the last at `sharedFilter1`, `sharedFilter2`..., the last at `kafkaOutputFilter`.
    ///
    /// @param folder The folder it goes in.
    /// @param name   Its name.
    /// @param kafka  The KafkaConfig its producer sends with.
    /// @param shared The shared XSLTs, in the order run; none for a template of one stage.
    /// @return Its UUID.
    String forwardingTemplateRunning(final ExplorerNode folder,
                                     final String name,
                                     final DocRef kafka,
                                     final List<DocRef> shared) {
        final List<List<String>> chain = new ArrayList<>(List.of(List.of("xmlParser", "XMLParser"),
                List.of("splitFilter", "SplitFilter")));
        final List<String> sharedAt = new ArrayList<>();
        if (!shared.isEmpty()) {
            chain.add(List.of("flattenFilter", "XSLTFilter"));
            for (int i = 1; i < shared.size(); i++) {
                sharedAt.add("sharedFilter" + i);
            }
            sharedAt.add("kafkaOutputFilter");
            sharedAt.forEach(element -> chain.add(List.of(element, "XSLTFilter")));
        } else {
            chain.add(List.of("xsltFilter", "XSLTFilter"));
        }
        chain.add(List.of("schemaFilter", "SchemaFilter"));
        chain.add(List.of("standardKafkaProducer", "StandardKafkaProducer"));
        final PipelineDataBuilder data = new PipelineDataBuilder();
        data.addElement(new PipelineElement("Source", "Source"));
        String previous = "Source";
        for (final List<String> element : chain) {
            data.addElement(new PipelineElement(element.get(0), element.get(1)));
            data.addLink(previous, element.get(0));
            previous = element.get(0);
        }
        data.addProperty(new PipelineProperty("splitFilter", "splitCount", new PipelinePropertyValue(1)));
        data.addProperty(new PipelineProperty("schemaFilter", "namespaceURI",
                new PipelinePropertyValue("kafka-records:1")));
        data.addProperty(property("standardKafkaProducer", "kafkaConfig", kafka));
        for (int i = 0; i < shared.size(); i++) {
            data.addProperty(property(sharedAt.get(i), "xslt", shared.get(i)));
        }
        final DocRef ref = create(PipelineDoc.TYPE, name, folder).getDocRef();
        asUser(admin, () -> pipelineStore.writeDocument(pipelineStore.readDocument(ref).copy()
                .pipelineData(data.build()).build()));
        return ref.getUuid();
    }

    /// An indexing template reading Events into Elasticsearch: the content pack's Indexing, its Lucene filter swapped
    /// for Elasticsearch's, with a JSON schema filter before it, as the live one has.
    ///
    /// @param name        Its name, beside the standard templates.
    /// @param description Its description (the suite it is a fixture for).
    /// @return Its UUID.
    @SuppressWarnings("unchecked")
    String elasticEventsTemplate(final String name, final String description) {
        final String lucene = templateUuid("indexing", "Indexing");
        final ExplorerNode created = create(PipelineDoc.TYPE, name, templateFolder());
        asUser(admin, () -> {
            final PipelineDoc source = pipelineStore.readDocument(new DocRef(PipelineDoc.TYPE, lucene));
            final String json = JsonUtil.writeValueAsString(source.getPipelineData(), false)
                    .replace("\"indexingFilter\"", "\"elasticIndexingFilter\"")
                    .replace("\"IndexingFilter\"", "\"ElasticIndexingFilter\"");
            final Map<String, Object> data = JsonUtil.readValue(json, Map.class);
            final List<Map<String, Object>> elements = (List<Map<String, Object>>) ((Map<String, Object>)
                    data.computeIfAbsent("elements", key -> new LinkedHashMap<>()))
                    .computeIfAbsent("add", key -> new ArrayList<>());
            elements.add(Map.of("id", "schemaFilter", "type", "SchemaFilter"));
            ((List<Map<String, Object>>) ((Map<String, Object>) data.computeIfAbsent("properties",
                    key -> new LinkedHashMap<>())).computeIfAbsent("add", key -> new ArrayList<>()))
                    .add(Map.of("element", "schemaFilter", "name", "schemaGroup", "value", Map.of("string", "JSON")));
            final List<Map<String, Object>> links = (List<Map<String, Object>>) ((Map<String, Object>)
                    data.computeIfAbsent("links", key -> new LinkedHashMap<>()))
                    .computeIfAbsent("add", key -> new ArrayList<>());
            for (final Map<String, Object> link : links) {
                if ("xsltFilter".equals(link.get("from")) && "elasticIndexingFilter".equals(link.get("to"))) {
                    link.put("to", "schemaFilter");
                }
            }
            links.add(Map.of("from", "schemaFilter", "to", "elasticIndexingFilter"));
            pipelineStore.writeDocument(pipelineStore.readDocument(created.getDocRef()).copy()
                    .description(description)
                    .pipelineData(JsonUtil.readValue(JsonUtil.writeValueAsString(data, false), PipelineData.class))
                    .build());
        });
        return created.getUuid();
    }

    /// An Elastic Cluster document for a live test node, beside the standard templates.
    ///
    /// @param node The test node.
    /// @param name The document's name.
    /// @return The document.
    DocRef liveElasticCluster(final ElasticTestNode node, final String name) {
        return elasticCluster(name, node.getUrl());
    }

    /// An Elastic Cluster document connecting to a URL, beside the standard templates: one nothing answers at, for
    /// a cluster whose connection test fails.
    ///
    /// @param name The document's name.
    /// @param url  Its connection URL.
    /// @return The document.
    DocRef elasticCluster(final String name, final String url) {
        final ExplorerNode created = create(ElasticClusterDoc.TYPE, name, templateFolder());
        final ElasticConnectionConfig connection = new ElasticConnectionConfig();
        connection.setConnectionUrls(List.of(url));
        asUser(admin, () -> elasticClusterStore.writeDocument(elasticClusterStore.readDocument(created.getDocRef())
                .copy()
                .connection(connection)
                .build()));
        return created.getDocRef();
    }

    /// The cluster admin applies a Dev Tools request the user was given (its first line the method and path, the
    /// rest the body).
    ///
    /// @param node     The test node.
    /// @param devTools The request.
    /// @return The index template it puts, for the test to remove; null for any other request.
    static String applyDevTools(final ElasticTestNode node, final String devTools) {
        final int newline = devTools.indexOf('\n');
        final String[] line = devTools.substring(0, newline).strip().split(" ", 2);
        final String path = line[1].strip();
        final ElasticTestNode.Response response = node.request(line[0], "/" + path,
                devTools.substring(newline + 1));
        assertThat(response.isSuccess()).as("%s %s: %s %s", line[0], path, response.status(), response.body())
                .isTrue();
        return path.startsWith("_index_template/")
                ? path.substring("_index_template/".length())
                : null;
    }

    /// A template made directly in Stroom of a pipeline writing lines of text to a file, as a CEF pipeline in an
    /// environment might be (XMLParser, XSLTFilter, TextWriter, FileAppender), its XSLT left for a child to set.
    ///
    /// @param folder     The folder.
    /// @param name       Its name.
    /// @param outputPath The file its appender writes.
    /// @return Its UUID.
    String textFileTemplate(final ExplorerNode folder, final String name, final String outputPath) {
        final ExplorerNode node = create(PipelineDoc.TYPE, name, folder);
        final PipelineDataBuilder data = new PipelineDataBuilder();
        String previous = null;
        for (final List<String> element : List.of(List.of("Source", "Source"), List.of("xmlParser", "XMLParser"),
                List.of("xsltFilter", "XSLTFilter"), List.of("textWriter", "TextWriter"),
                List.of("fileAppender", "FileAppender"))) {
            data.addElement(new PipelineElement(element.get(0), element.get(1)));
            if (previous != null) {
                data.addLink(previous, element.get(0));
            }
            previous = element.get(0);
        }
        data.addProperty(PipelineProperty.builder()
                .element("fileAppender")
                .name("outputPaths")
                .value(new PipelinePropertyValue(outputPath))
                .build());
        asUser(admin, () -> pipelineStore.writeDocument(pipelineStore.readDocument(node.getDocRef()).copy()
                .pipelineData(data.build())
                .description("Fixture for the e2e suite")
                .build()));
        return node.getUuid();
    }

    /// A processor filter made directly in Stroom, as an environment's own pipeline has: every stream of one type
    /// on a feed, enabled.
    ///
    /// @param feed       The feed's name.
    /// @param streamType The stream type.
    /// @param pipeline   The pipeline's UUID.
    void feedFilter(final String feed, final String streamType, final String pipeline) {
        feedFilter(feed, streamType, pipeline, true);
    }

    /// A processor filter made directly in Stroom, as in its Processors tab, reading a feed's streams of a type by the
    /// feed's name, with no Pipeline term, its processor enabled.
    ///
    /// @param feed       The feed's name.
    /// @param streamType The stream type it reads.
    /// @param pipeline   The pipeline's UUID.
    /// @param enabled    Whether the filter is enabled.
    /// @return The filter.
    ProcessorFilter feedFilter(final String feed,
                               final String streamType,
                               final String pipeline,
                               final boolean enabled) {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, feed)
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, streamType)
                .build();
        return asUser(admin, () -> {
            final ProcessorFilter filter = processorFilterService.create(CreateProcessFilterRequest.builder()
                    .processorType(ProcessorType.PIPELINE)
                    .pipeline(new DocRef(PipelineDoc.TYPE, pipeline))
                    .queryData(QueryData.builder().dataSource(MetaFields.STREAM_STORE_DOC_REF).expression(expression)
                            .build())
                    .enabled(enabled)
                    .priority(10)
                    .maxProcessingTasks(2)
                    .build());
            processorService.setEnabled(filter.getProcessor().getId(), true);
            return filter;
        });
    }

    /// A feed and its translation as an environment made them by hand, never through the tools: the feed (in a folder
    /// of its own), its records stored as a Raw Events stream, an XSLT and a child of a translation template running
    /// it (with any further properties), and a processor filter reading the feed's raw data; stepped once, so a
    /// translation that doesn't run fails here. E.g. [TestE2eStartFromExistingPipeline]'s, and eval case 97's
    /// (`setup: {hand_written: ...}`).
    ///
    /// @param folder     The folder's Explorer path, e.g. `System/Feeds/HandVpn`.
    /// @param feed       The feed's name.
    /// @param xslt       The translation's XSLT.
    /// @param name       The pipeline's and the XSLT's name.
    /// @param template   The translation template's name, e.g. `Event Data (JSON)`.
    /// @param properties Further properties of the pipeline, e.g. the JSON parser's `addRootObject`.
    /// @param streamType The stream type the processor filter reads, e.g. `Raw Events`.
    /// @param sample     The feed's records.
    /// @return The feed's raw stream, the pipeline and its XSLT.
    HandWritten handWritten(final String folder,
                            final String feed,
                            final String xslt,
                            final String name,
                            final String template,
                            final List<PipelineProperty> properties,
                            final String streamType,
                            final String sample) {
        return handWritten(folder, feed, xslt, name, template, properties, streamType, sample, true);
    }

    /// As [#handWritten(String, String, String, String, String, List, String, String)], the pipeline checked to
    /// step clean only where asked: one a pre-processor is still to be put before ([#withPreProcessor]) may not.
    ///
    /// @param folder     The folder, e.g. `System/Feeds/HandVpn`.
    /// @param feed       The feed's name.
    /// @param xslt       The translation's code.
    /// @param name       The XSLT's and the pipeline's name.
    /// @param template   The translation template the pipeline is a child of.
    /// @param properties Its further properties.
    /// @param streamType The stream type its processor filter reads.
    /// @param sample     The feed's sample.
    /// @param checked    True to check the pipeline steps the sample clean.
    /// @return What was made.
    HandWritten handWritten(final String folder,
                            final String feed,
                            final String xslt,
                            final String name,
                            final String template,
                            final List<PipelineProperty> properties,
                            final String streamType,
                            final String sample,
                            final boolean checked) {
        final ExplorerNode node = folder(folder);
        create(FeedDoc.TYPE, feed, node);
        final long raw = storeParts(feed, List.of(Map.entry(Map.of("Feed", feed), sample)));
        final ExplorerNode xsltNode = create(XsltDoc.TYPE, name, node);
        editXslt(xsltNode.getUuid(), doc -> doc.copy().data(xslt).build());
        final ExplorerNode pipeline = create(PipelineDoc.TYPE, name, node);
        final String templateUuid = templateUuid("translation", template);
        final PipelineDataBuilder data = new PipelineDataBuilder();
        data.addProperty(property("translationFilter", "xslt", xsltNode.getDocRef()));
        properties.forEach(data::addProperty);
        asUser(admin, () -> pipelineStore.writeDocument(pipelineStore.readDocument(pipeline.getDocRef()).copy()
                .parentPipeline(new DocRef(PipelineDoc.TYPE, templateUuid))
                .pipelineData(data.build())
                .description("Written by hand")
                .build()));
        feedFilter(feed, streamType, pipeline.getUuid());
        if (checked) {
            assertThat(stepSample(pipeline.getUuid(), List.of(raw)).get("verdict"))
                    .as("the hand-written pipeline works").isEqualTo("clean");
        }
        return new HandWritten(raw, pipeline.getUuid(), xsltNode.getUuid());
    }

    /// The user starts a build from the existing pipeline catalogue_event_types offers (its start choice, which
    /// copy_pipeline waits for before copying a hand-written translation): asked in a form, answered with the
    /// existing pipeline; the user agrees to everything after.
    ///
    /// @param build A build working from a feed a hand-written translation serves, surveyed.
    /// @return catalogue_event_types' answer.
    Map<String, Object> startFromExisting(final String build) {
        client.answeringWith(choosing(START_FROM_EXISTING));
        final Map<String, Object> chosen = json(CATALOGUE, args("build", build));
        client.answeringWith(McpTestClient::agree);
        assertThat(chosen).as("the start chosen: %s", chosen).containsEntry("status", "start_from_existing");
        return chosen;
    }

    /// Puts a pre-processor XSLT between a pipeline's parser and its translation, as an environment might: the
    /// pipeline's own layer adds the `preFilter` element, links it in before `translationFilter`, and sets both
    /// XSLTs and the properties given.
    ///
    /// @param pipeline    The pipeline.
    /// @param pre         The pre-processor's XSLT.
    /// @param translation The translation's XSLT.
    /// @param properties  The pipeline's other own properties, kept.
    void withPreProcessor(final String pipeline,
                          final String pre,
                          final String translation,
                          final List<PipelineProperty> properties) {
        final MergedPipeline merged = asUser(admin, () -> MergedPipeline.load(pipelineAccess, pipeline)
                .orElseThrow());
        final List<String> chain = merged.chain();
        final String before = chain.get(chain.indexOf("translationFilter") - 1);
        asUser(admin, () -> {
            final PipelineDoc doc = pipelineStore.readDocument(new DocRef(PipelineDoc.TYPE, pipeline));
            final PipelineDataBuilder data = new PipelineDataBuilder()
                    .addElement(new PipelineElement("preFilter", "XSLTFilter"))
                    .removeLink(new PipelineLink(before, "translationFilter"))
                    .addLink(new PipelineLink(before, "preFilter"))
                    .addLink(new PipelineLink("preFilter", "translationFilter"))
                    .addProperty(property("preFilter", "xslt", new DocRef(XsltDoc.TYPE, pre)))
                    .addProperty(property("translationFilter", "xslt", new DocRef(XsltDoc.TYPE, translation)));
            properties.forEach(data::addProperty);
            pipelineStore.writeDocument(doc.copy().pipelineData(data.build()).build());
        });
    }

    /// The XSLTs a pipeline runs, its own and those its templates set.
    ///
    /// @param pipeline The pipeline's UUID.
    /// @return Their UUIDs; none if the pipeline isn't found.
    Set<String> pipelineXslts(final String pipeline) {
        return asUser(admin, () -> MergedPipeline.load(pipelineAccess, pipeline)
                .map(merged -> merged.translationDocs(pipeline).stream()
                        .map(MergedPipeline.TranslationDoc::doc)
                        .filter(doc -> XsltDoc.TYPE.equals(doc.getType()))
                        .map(DocRef::getUuid)
                        .collect(Collectors.toSet()))
                .orElse(Set.of()));
    }

    /// A pipeline property naming a document, as Stroom keeps it.
    ///
    /// @param element  An element.
    /// @param name     A property of it.
    /// @param document The document it names.
    /// @return The property.
    static PipelineProperty property(final String element, final String name, final DocRef document) {
        return PipelineProperty.builder()
                .element(element)
                .name(name)
                .value(new PipelinePropertyValue(document))
                .build();
    }

    /// @param uuid A Documentation doc's UUID.
    /// @return Its text, as Stroom keeps it (empty for none).
    String documentation(final String uuid) {
        return asUser(admin, () -> NullSafe.string(documentationStore.readDocument(
                new DocRef(DocumentationDoc.TYPE, uuid)).getData()));
    }

    /// A Documentation doc made directly in Stroom, its text typed in as in the UI.
    ///
    /// @param folder The folder's path.
    /// @param name   Its name.
    /// @param text   Its text.
    /// @return Its UUID.
    String documentationDoc(final String folder, final String name, final String text) {
        return documentationDoc(findFolder(folder).orElseThrow(() -> new AssertionError("No folder " + folder)), name,
                text);
    }

    /// A Documentation doc made directly in Stroom, its text typed in as in the UI.
    ///
    /// @param folder The folder.
    /// @param name   Its name.
    /// @param text   Its text.
    /// @return Its UUID.
    String documentationDoc(final ExplorerNode folder, final String name, final String text) {
        final ExplorerNode node = create(DocumentationDoc.TYPE, name, folder);
        asUser(admin, () -> documentationStore.writeDocument(documentationStore.readDocument(node.getDocRef())
                .copy()
                .data(text)
                .build()));
        return node.getUuid();
    }

    /// @param uuid A document's UUID.
    /// @return True if the explorer still has it.
    boolean exists(final String uuid) {
        return securityContext.asProcessingUserResult(() -> explorerNodeService.getNodeByUuid(uuid).isPresent());
    }

    /// @param id A stream's id.
    /// @return Its status, whatever it is (deleted included).
    Status status(final long id) {
        return securityContext.asProcessingUserResult(() -> metaService.getMeta(id, true).getStatus());
    }

    /// @param uuid A document's UUID.
    /// @return Its explorer tags.
    Set<String> tags(final String uuid) {
        return securityContext.asProcessingUserResult(() -> explorerNodeService.getNodeByUuid(uuid)
                .map(ExplorerNode::getTags)
                .map(Set::copyOf)
                .orElse(Set.of()));
    }

    /// A document made directly in Stroom, as in its explorer, in a folder given by its path.
    ///
    /// @param type   Its type.
    /// @param name   Its name.
    /// @param folder The folder's path, e.g. `System/Template Pipelines`.
    /// @return Its node.
    ExplorerNode create(final String type, final String name, final String folder) {
        return create(type, name, findFolder(folder).orElseThrow(() -> new AssertionError("No folder " + folder)));
    }

    /// A document made directly in Stroom, as in its explorer, in a folder.
    ///
    /// @param type   Its type.
    /// @param name   Its name.
    /// @param folder The folder.
    /// @return Its node.
    ExplorerNode create(final String type, final String name, final ExplorerNode folder) {
        return asUser(admin, () -> explorerService.create(type, name, folder, PermissionInheritance.DESTINATION));
    }

    /// Deletes a document or folder directly in Stroom, as in its explorer.
    ///
    /// @param docRef The document.
    void delete(final DocRef docRef) {
        asUser(admin, () -> {
            final ExplorerNode node = explorerNodeService.getNode(docRef).orElseThrow();
            explorerService.delete(List.of(node));
        });
    }

    /// The folder at an explorer path, made directly in Stroom (with any folders above it) where it isn't there
    /// yet.
    ///
    /// @param path Its explorer path from the root, e.g. `System/E2E Bases`.
    /// @return The folder.
    ExplorerNode folder(final String path) {
        final List<String> names = List.of(path.split("/"));
        return asUser(admin, () -> explorerService.ensureFolderPath(DocPath.fromParts(names.subList(1,
                names.size())), explorerNodeService.getRoot(), PermissionInheritance.DESTINATION));
    }

    /// @param path An explorer path from the root, e.g. `System/MCP Workspace/a-build`.
    /// @return The folder there, if there is one.
    Optional<ExplorerNode> findFolder(final String path) {
        return securityContext.asProcessingUserResult(() -> {
            final List<String> names = List.of(path.split("/"));
            Optional<ExplorerNode> folder = Optional.of(explorerNodeService.getRoot());
            for (final String name : names.subList(1, names.size())) {
                folder = folder.flatMap(parent -> explorerNodeService.getNodesByNameAndType(parent, name,
                                ExplorerConstants.FOLDER_TYPE)
                        .stream()
                        .findFirst());
            }
            return folder;
        });
    }

    /// @param uuid A document's UUID.
    /// @return The explorer path of its folder, e.g. `System/MCP Workspace/a-build`.
    String folderOf(final String uuid) {
        return securityContext.asProcessingUserResult(() -> {
            final ExplorerNode node = explorerNodeService.getNodeByUuid(uuid).orElseThrow(() ->
                    new AssertionError("No explorer node for " + uuid));
            return explorerNodeService.getPath(node.getDocRef()).stream()
                    .map(ExplorerNode::getName)
                    .collect(Collectors.joining("/"));
        });
    }

    /// @param folder A folder's path.
    /// @param type   A document type.
    /// @param name   A document name.
    /// @return The documents of that type and name in it.
    List<ExplorerNode> documentsIn(final String folder, final String type, final String name) {
        return securityContext.asProcessingUserResult(() -> findFolder(folder)
                .map(parent -> explorerNodeService.getNodesByNameAndType(parent, name, type))
                .orElse(List.of()));
    }

    // --------------------------------------------------------------------------------
    // Forms

    /// A user who answers a choice with the first of the given options it offers, and agrees to everything else.
    ///
    /// @param choices The options to pick, in order of preference.
    /// @return The user.
    static Function<ElicitFormRequest, ElicitResult> choosing(final String... choices) {
        return form -> {
            final ElicitResult agreed = McpTestClient.agree(form);
            final Map<String, Object> content = new LinkedHashMap<>(agreed.content());
            final Object properties = form.requestedSchema().get("properties");
            if (properties instanceof final Map<?, ?> fields) {
                fields.forEach((name, field) -> {
                    if (field instanceof final Map<?, ?> schema
                        && McpTestClient.choices(schema) instanceof final List<?> options) {
                        for (final String choice : choices) {
                            if (options.contains(choice)) {
                                content.put(String.valueOf(name), choice);
                                break;
                            }
                        }
                    }
                });
            }
            return new ElicitResult(ElicitResult.Action.ACCEPT, content, null);
        };
    }

    /// @return The tables the user has been shown before their forms (a `needs_showing` answer's, followed by the
    /// client or by [#json]), in order.
    List<String> tablesShown() {
        return client.tablesShown();
    }

    /// A gated call whose form the user declines, so nothing is done: what it showed is read with [#lastShown]. Its
    /// other forms (where a promotion's roles go, say) are answered as before.
    ///
    /// @param tool      The tool.
    /// @param arguments Its arguments.
    /// @param formStart How the message of the form declined starts.
    /// @return The call's text: the refusal saying the user didn't agree.
    String declined(final String tool, final Map<String, Object> arguments, final String formStart) {
        final Function<ElicitFormRequest, ElicitResult> before = client.answering();
        client.answeringWith(form -> form.message().startsWith(formStart)
                ? McpTestClient.decline(form)
                : before.apply(form));
        try {
            return McpTestClient.text(client.call(tool, arguments));
        } finally {
            client.answeringWith(before);
        }
    }

    /// @return The details last shown to the user right above a form (a `needs_showing` answer's table), as plain
    /// text: the Markdown bold of each detail's label taken out, so a detail reads as its tool gave it.
    String lastShown() {
        final List<String> shown = tablesShown();
        if (shown.isEmpty()) {
            throw new AssertionError("Nothing was shown to the user above a form");
        }
        return shown.getLast().replace("**", "");
    }

    /// @return The code block of the latest details shown above a form that have one: an index template's Dev Tools
    /// request (where the request to commit it, shown after, only points to it); empty when none has.
    String lastShownCode() {
        final List<String> shown = tablesShown();
        for (int i = shown.size() - 1; i >= 0; i--) {
            final String table = shown.get(i);
            final int start = table.indexOf("```");
            final int end = start < 0
                    ? -1
                    : table.indexOf("```", start + 3);
            if (end >= 0) {
                return table.substring(start + 3, end);
            }
        }
        return "";
    }

    /// @return promote_build's layout last shown above a form ([#lastShown]): the nested list under "Where the
    /// build's documents will go", each document as `name (kind)`, without the details after it (the tidy-up
    /// included); empty when none is shown.
    String lastShownLayout() {
        final String shown = lastShown();
        final String heading = "#### Where the build's documents will go";
        final int start = shown.indexOf(heading);
        if (start < 0) {
            return "";
        }
        final StringBuilder list = new StringBuilder();
        for (final String line : shown.substring(start + heading.length()).strip().split("\n")) {
            if (!line.startsWith("-") && !line.startsWith(" ")) {
                break;
            }
            list.append(line).append('\n');
        }
        return list.toString();
    }

    /// @return The messages of the forms the user has been shown, in order.
    List<String> formMessages() {
        return client.forms().stream().map(ElicitFormRequest::message).toList();
    }

    /// What the user was shown in forms: each form's message and its fields.
    ///
    /// @param forms The forms.
    /// @return Their text, a line each.
    static String formsText(final List<ElicitFormRequest> forms) {
        final StringBuilder sb = new StringBuilder();
        for (final ElicitFormRequest form : forms) {
            sb.append(form.message()).append(' ').append(JsonUtil.writeValueAsString(form.requestedSchema(), false))
                    .append('\n');
        }
        return sb.toString();
    }

    /// The forms the user has been shown since a count of them.
    ///
    /// @param before How many had been shown.
    /// @return Those shown since.
    List<ElicitFormRequest> formsSince(final int before) {
        final List<ElicitFormRequest> all = client.forms();
        return all.subList(before, all.size());
    }

    // --------------------------------------------------------------------------------
    // Results

    /// @param pairs Keys and values, in turn.
    /// @return A map of them in their order, nulls left out, for a tool's arguments.
    static Map<String, Object> args(final Object... pairs) {
        final Map<String, Object> args = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                args.put((String) pairs[i], pairs[i + 1]);
            }
        }
        return args;
    }

    /// @param result A result.
    /// @param key    A key in it whose value is an object.
    /// @return That object.
    static Map<String, Object> map(final Map<String, Object> result, final String key) {
        assertThat(result.get(key)).as("%s of %s", key, result).isInstanceOf(Map.class);
        return (Map<String, Object>) result.get(key);
    }

    /// @param result A result.
    /// @param key    A key in it whose value is a list of objects.
    /// @return That list, empty if there is none.
    static List<Map<String, Object>> list(final Map<String, Object> result, final String key) {
        final Object value = result.get(key);
        if (value == null) {
            return List.of();
        }
        assertThat(value).as("%s of %s", key, result).isInstanceOf(List.class);
        return (List<Map<String, Object>>) value;
    }

    /// @param result A result.
    /// @param key    A key in it whose value is a list.
    /// @return Its items as text, empty if there is none.
    static List<String> strings(final Map<String, Object> result, final String key) {
        final Object value = result.get(key);
        return value instanceof final List<?> items
                ? items.stream().map(String::valueOf).toList()
                : List.of();
    }

    /// @param result A result.
    /// @param key    A key in it whose value is a list of numbers (e.g. stream ids).
    /// @return Them as longs, empty if there is none.
    static List<Long> ids(final Map<String, Object> result, final String key) {
        return ((List<?>) result.getOrDefault(key, List.of())).stream()
                .map(id -> ((Number) id).longValue())
                .toList();
    }

    /// The records a source type group's pipeline passed over in processing, as review_coverage tells them from the
    /// raw streams it processed (by the registry's rows): its XSLT logs nothing of them.
    ///
    /// @param pipeline The group's pipeline's UUID.
    /// @return `source_types.processing.passed_over.records` of its review.
    long passedOverInProcessing(final String pipeline) {
        final Map<String, Object> review = json("review_coverage", args("pipeline_uuid", pipeline, "follow_on",
                false));
        return number(map(map(map(review, "source_types"), "processing"), "passed_over").get("records"));
    }

    /// @param value A JSON number.
    /// @return It as a long.
    static long number(final Object value) {
        assertThat(value).isInstanceOf(Number.class);
        return ((Number) value).longValue();
    }

    /// @param result A tool's answer about a document: its `uuid`, or its `saved` document's.
    /// @return The document's UUID.
    static String uuidOf(final Map<String, Object> result) {
        if (result.get("uuid") instanceof final String uuid) {
            return uuid;
        }
        if (result.get("saved") instanceof final Map<?, ?> saved && saved.get("uuid") instanceof final String uuid) {
            return uuid;
        }
        throw new AssertionError("No uuid in " + result);
    }

    /// @param value Any result.
    /// @return It as JSON, to look for text in.
    static String jsonOf(final Object value) {
        return JsonUtil.writeValueAsString(value, false);
    }

    /// @param groups A stepping verdict's groups.
    /// @return Each group's class and reason, to say why a verdict isn't the one expected.
    static List<String> said(final List<Map<String, Object>> groups) {
        return groups.stream().map(group -> group.get("class") + ": " + group.get("reason")).toList();
    }

    /// Logs a result whole, for reading a failure.
    ///
    /// @param step   What it is.
    /// @param result The result.
    static void dump(final String step, final Object result) {
        LOGGER.info(() -> LogUtil.message("{}: {}", step, JsonUtil.writeValueAsString(result, true)));
    }

    /// @param name The name of a text resource next to this class (a fixture shared by the suites).
    /// @return Its text.
    static String textResource(final String name) {
        try (final InputStream in = AbstractE2eTest.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IllegalStateException("No test resource " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// @param name The name of a JSON resource next to this class.
    /// @return It, read.
    static Map<String, Object> jsonResource(final String name) {
        return JsonUtil.readValue(textResource(name), Map.class);
    }

    // --------------------------------------------------------------------------------
    // XML

    /// @param xml XML text.
    /// @return It parsed, namespace aware.
    static Document parse(final String xml) {
        try {
            final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            final DocumentBuilder builder = factory.newDocumentBuilder();
            return builder.parse(new InputSource(new StringReader(xml)));
        } catch (final Exception e) {
            throw new AssertionError("Not XML: " + xml, e);
        }
    }

    /// @param parent An element.
    /// @param name   A local name.
    /// @return Its child elements of that name.
    static List<Element> children(final Element parent, final String name) {
        final List<Element> found = new ArrayList<>();
        final NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            if (nodes.item(i) instanceof final Element element && name.equals(element.getLocalName())) {
                found.add(element);
            }
        }
        return found;
    }

    /// @param parent An element.
    /// @param path   Local names below it, separated by /.
    /// @return The first element at that path, if there is one.
    static Optional<Element> at(final Element parent, final String path) {
        Element current = parent;
        for (final String name : path.split("/")) {
            final List<Element> next = children(current, name);
            if (next.isEmpty()) {
                return Optional.empty();
            }
            current = next.getFirst();
        }
        return Optional.of(current);
    }

    /// @param parent An element.
    /// @param path   Local names below it, separated by /.
    /// @return The text of the first element at that path, or null.
    static String textAt(final Element parent, final String path) {
        return at(parent, path).map(Node::getTextContent).orElse(null);
    }

    /// @param parent An element.
    /// @param name   A local name.
    /// @return Every element of that name below it.
    static List<Element> descendants(final Element parent, final String name) {
        final List<Element> found = new ArrayList<>();
        final NodeList nodes = parent.getElementsByTagNameNS("*", name);
        for (int i = 0; i < nodes.getLength(); i++) {
            found.add((Element) nodes.item(i));
        }
        return found;
    }

    /// An element as text with whitespace-only text left out, to compare two XSLTs' output.
    ///
    /// @param element The element.
    /// @return Its text.
    static String canonical(final Element element) {
        final Element copy = (Element) element.cloneNode(true);
        stripWhitespace(copy);
        try {
            final Transformer transformer = TransformerFactory.newInstance().newTransformer();
            transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
            transformer.setOutputProperty(OutputKeys.INDENT, "no");
            final StringWriter writer = new StringWriter();
            transformer.transform(new DOMSource(copy), new StreamResult(writer));
            return writer.toString();
        } catch (final Exception e) {
            throw new AssertionError(e);
        }
    }

    // --------------------------------------------------------------------------------
    // Private

    private String stepOutput(final String pipeline,
                              final long stream,
                              final int record,
                              final Integer part,
                              final String element) {
        final Map<String, Object> step = json("step_pipeline", args("pipeline_uuid", pipeline, "stream_id", stream,
                "record", record, "part", part));
        return String.valueOf(map(map(step, "elements"), element).get("output"));
    }

    // Filters made disabled are the user's to enable in Stroom: enabled through Stroom's API, as them.
    private void enableIfDisabled(final Map<String, Object> result) {
        if (result.get("filter_id") != null && Boolean.FALSE.equals(result.get("enabled"))) {
            final int filterId = (int) number(result.get("filter_id"));
            asUser(admin, () -> processorFilterService.setEnabled(filterId, true));
            LOGGER.info("Enabled filter {}, as the user would in Stroom", filterId);
        }
    }

    // What keeps an agent working unprompted: a reply's next.call names a tool the session is offered, and, where
    // that call only reads or steps (and its arguments are complete, no <placeholder>), making it as given is not
    // refused.
    private void leadsOn(final String tool, final Map<String, Object> result) {
        if (!(result.get("next") instanceof final Map<?, ?> next)
            || !(next.get("call") instanceof final Map<?, ?> call)) {
            return;
        }
        final String nextTool = String.valueOf(call.get("tool"));
        final Map<String, Object> arguments = call.get("arguments") instanceof final Map<?, ?> given
                ? (Map<String, Object>) given
                : Map.of();
        assertThat(client.toolNames()).as("%s's next names a tool the session has: %s", tool, next)
                .contains(nextTool);
        if (FOLLOWED.contains(nextTool) && !jsonOf(arguments).contains("<")) {
            final CallToolResult followed = client.call(nextTool, arguments);
            assertThat(followed.isError()).as("following %s's next, %s %s, leads on: %s", tool, nextTool,
                    arguments, McpTestClient.text(followed)).isNotEqualTo(true);
        }
    }

    private static void stripWhitespace(final Node node) {
        final NodeList nodes = node.getChildNodes();
        for (int i = nodes.getLength() - 1; i >= 0; i--) {
            final Node child = nodes.item(i);
            if (child.getNodeType() == Node.TEXT_NODE && child.getTextContent().isBlank()) {
                node.removeChild(child);
            } else {
                stripWhitespace(child);
            }
        }
    }

    private static String stripped(final String text, final char c) {
        int start = 0;
        int end = text.length();
        while (start < end && text.charAt(start) == c) {
            start++;
        }
        while (end > start && text.charAt(end - 1) == c) {
            end--;
        }
        return text.substring(start, end);
    }


    // --------------------------------------------------------------------------------


    /// A sample to onboard.
    ///
    /// @param format    The case's name (`csv`, `json`, ...), in the build's and feed's names; `json` tells the
    ///                  parser not to add a root object.
    /// @param template  The translation template the case uses.
    /// @param sample    The sample.
    /// @param converter The Data Splitter, or null for none.
    /// @param xslt      The hand-written XSLT.
    record Case(String format, String template, String sample, String converter, String xslt) {

    }

    /// One part of a stream, as Stroom stores it.
    ///
    /// @param text       Its text.
    /// @param attributes Its meta attributes.
    record StoredPart(String text, Map<String, String> attributes) {

    }

    /// What [#onboard] made: build, feed, raw stream, pipeline, XSLT and doc.
    ///
    /// @param build        The build.
    /// @param feed         The feed's name.
    /// @param raw          The sample's raw stream.
    /// @param pipelineUuid The translation pipeline.
    /// @param pipelineName Its name.
    /// @param xsltUuid     Its XSLT.
    /// @param docUuid      Its Documentation doc.
    /// @param events       The Events stream processing made of the raw stream.
    record Onboarded(String build,
                     String feed,
                     long raw,
                     String pipelineUuid,
                     String pipelineName,
                     String xsltUuid,
                     String docUuid,
                     long events) {

    }

    /// A feed's translation written by hand ([#handWritten]).
    ///
    /// @param raw      The feed's raw stream.
    /// @param pipeline The pipeline's UUID.
    /// @param xslt     Its XSLT's UUID.
    record HandWritten(long raw, String pipeline, String xslt) {

    }
}
