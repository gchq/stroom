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

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;

/// The evaluation set's long vendor manuals (a case's `manual: {kind, seed, pages, sampled}`): an invented vendor's
/// whole product manual, its audit events spread across chapters among many that aren't about events (installing,
/// configuration, the API, troubleshooting, a catalogue of error messages), with the sample, the records beyond it,
/// the held-back records and the reference's catalogue, alignment and mapping rules made from the same event types,
/// so that a case of hundreds of pages and event types is a few lines of YAML ([#fill]). The same text every run (the
/// generator draws from [SeededRandom] by its seed), pinned by SHA-256 in `generated-sha256.json`.
///
/// The kinds, each a product and a record format of its own (every name invented):
/// - `fleet_jsonl`: Brackwater Fleetdesk, JSON lines; 12 modules of ten operations, and four sign-in events.
/// - `gateway_kv`: Pellinor Gatehouse, key=value pairs behind a timestamp, host and program; 24 objects of ten
///   operations, and four sign-in events.
/// - `orbis_messages`: Quillon Orbis, an ERP kernel's security audit log in the shape of a message catalogue: a
///   message ID a record, its variable data `&A&B&C` given meaning by each message's text (`Vendor Master &A locked
///   by &B`), the record layout in a chapter of its own; 20 areas of 28 messages, and four sign-in messages.
/// - `purview_jsonl`: a cloud suite's activity reference in two documents, made by [EvalPurviewManual].
///
/// Each event type's section is laid out in one of several ways (a field table and a raw example, prose and a
/// pretty-printed redacted example, a bullet list, a table row holding the raw example, an annotated sample, one
/// sentence, a compact row of event, fields and example; an Orbis message mostly a row of its area's table). Two
/// sampled event types are documented under a spelling the records don't log (the same once normalised), one is
/// found only beyond the sample, and some kept unseen have a record held back, checked through the finished
/// translation.
final class EvalManuals {

    /// The case key naming the manual's generator.
    static final String KEY = "manual";
    /// The characters a page of the manual holds, near enough.
    static final int PAGE_CHARS = 3_000;

    private static final String FLEET = "fleet_jsonl";
    private static final String GATEWAY = "gateway_kv";
    private static final String ORBIS = "orbis_messages";
    private static final List<String> USERS = List.of("alice", "bob", "carol", "dave", "erin", "frank", "grace",
            "heidi");
    private static final List<String> DOC_USERS = List.of("jsmith", "mlee", "kpatel", "rnovak");
    private static final LocalDateTime DEC_1 = LocalDateTime.of(2026, 12, 1, 9, 0, 0);
    private static final LocalDateTime DEC_3 = LocalDateTime.of(2026, 12, 3, 11, 0, 0);
    private static final LocalDateTime NOV_4 = LocalDateTime.of(2026, 11, 4, 8, 0, 0);
    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'");
    private static final String CREATE = "Create";
    private static final String DELETE = "Delete";
    private static final String VIEW = "View";
    private static final String UPDATE = "Update";
    private static final String AUTHENTICATE = "Authenticate";
    private static final String EVENT_DETAIL = "EventDetail/";
    // The ways an event type's section is laid out.
    private static final int TABLE_AND_RAW = 0;
    private static final int PROSE_AND_PRETTY = 1;
    private static final int BULLETS = 2;
    private static final int TABLE_ROW_RAW = 3;
    private static final int ANNOTATED = 4;
    private static final int ONE_SENTENCE = 5;
    private static final int COMPACT_ROW = 6;
    private static final int LAYOUTS = 7;
    // An Orbis message shown only as a row of its area's table.
    private static final int MESSAGE_ROW = 7;
    // An Orbis message with a section of its own as well: what its variable data holds, and a raw record.
    private static final int MESSAGE_SECTION = 8;
    // The kept-unseen event types with a record held back, and the pristine examples the alignment gives at most.
    private static final int HELD_BACK = 6;
    private static final int ALIGNED_EXAMPLES = 12;
    // The manuals made, by their generator's arguments.
    private static final Map<String, String> DOCS = new ConcurrentHashMap<>();

    private static final List<Verb> VERBS = List.of(
            new Verb("Create", "created", "create", CREATE),
            new Verb("Delete", "deleted", "delete", DELETE),
            new Verb("View", "viewed", "read", VIEW),
            new Verb("Update", "updated", "update", UPDATE),
            new Verb("Approve", "approved", "approve", UPDATE),
            new Verb("Reject", "rejected", "reject", UPDATE),
            new Verb("Archive", "archived", "archive", UPDATE),
            new Verb("Restore", "restored", "restore", UPDATE),
            new Verb("Lock", "locked", "lock", UPDATE),
            new Verb("Unlock", "unlocked", "unlock", UPDATE));

    // Fleetdesk's modules: each a subject of ten operations, with the one field of its own its events carry.
    private static final List<Subject> FLEET_SUBJECTS = List.of(
            new Subject("Vehicle", "registration", "Registration", "VH", "KX%02dLMN"),
            new Subject("Driver", "licence_no", "Licence number", "DR", "DL%05d"),
            new Subject("Route", "route_code", "Route code", "RT", "R%03d"),
            new Subject("Depot", "depot_name", "Depot name", "DP", "depot-%d"),
            new Subject("Work Order", "priority", "Priority", "WO", "P%d"),
            new Subject("Fuel Card", "card_last4", "Card ending", "FC", "%04d"),
            new Subject("Telematics Unit", "imei", "IMEI", "TU", "35%013d"),
            new Subject("Geofence", "zone", "Zone", "GF", "zone-%d"),
            new Subject("Report", "report_name", "Report name", "RP", "monthly-cost-%d"),
            new Subject("Invoice", "amount", "Amount", "IN", "%d.50"),
            new Subject("Integration", "endpoint", "Endpoint", "IG", "https://erp.example/hook/%d"),
            new Subject("Alert Rule", "threshold", "Threshold", "AR", "%d"));
    // Gatehouse's objects.
    private static final List<Subject> GATEWAY_SUBJECTS = List.of(
            new Subject("Tenant", "plan", "Plan", "TN", "plan-%d"),
            new Subject("Realm", "realm_type", "Realm type", "RM", "type-%d"),
            new Subject("Client Application", "client_id", "Client ID", "CA", "app-%05d"),
            new Subject("API Key", "key_prefix", "Key prefix", "AK", "pk_%06d"),
            new Subject("Route", "path_prefix", "Path prefix", "RO", "/svc/%d"),
            new Subject("Upstream", "upstream_url", "Upstream address", "UP", "https://svc%d.internal.example"),
            new Subject("Certificate", "serial", "Serial number", "CE", "%08X"),
            new Subject("Policy", "policy_version", "Policy version", "PO", "v%d"),
            new Subject("Rate Limit", "limit_rps", "Requests per second", "RL", "%d"),
            new Subject("User", "user_dn", "Directory name", "US", "u%d.people"),
            new Subject("Group", "member_count", "Member count", "GR", "%d"),
            new Subject("Role", "role_scope", "Role scope", "RS", "scope-%d"),
            new Subject("Session", "session_ttl", "Session lifetime", "SE", "%ds"),
            new Subject("Token", "token_kind", "Token kind", "TK", "kind-%d"),
            new Subject("Secret", "secret_path", "Secret path", "SC", "/kv/app/%d"),
            new Subject("Plugin", "plugin_version", "Plugin version", "PL", "1.%d.0"),
            new Subject("Webhook", "hook_url", "Callback address", "WH", "https://hooks.example/%d"),
            new Subject("Audit Export", "export_target", "Export target", "AE", "bucket-%d"),
            new Subject("Backup", "backup_size", "Backup size", "BK", "%d"),
            new Subject("Cluster Node", "node_name", "Node name", "CN", "gw-node-%d"),
            new Subject("Licence", "seats", "Seats", "LI", "%d"),
            new Subject("Admin Account", "admin_level", "Admin level", "AA", "level-%d"),
            new Subject("Signing Key", "key_alg", "Key algorithm", "SK", "alg-%d"),
            new Subject("Consent", "consent_scope", "Consent scope", "CO", "openid-%d"));
    // Orbis's areas, each a letter of its message IDs.
    private static final List<String> ORBIS_AREAS = List.of("Vendor Master", "Customer Master", "Ledger Posting",
            "Purchase Requisition", "Sales Order", "Batch Job", "Transport Request", "Spool Request",
            "RFC Destination", "User Master", "Authorisation Role", "Authorisation Profile", "Client Setting",
            "Table Entry", "Report Program", "Transaction Code", "Workflow Item", "Interface Message", "Payment Run",
            "Material Master");
    // Orbis's messages of an area: the TypeId's verb, the action element, the text (&A the object, &B and &C as
    // each says) and what &B and &C hold, as Data names (null where the text has none).
    private static final List<Message> ORBIS_MESSAGES = List.of(
            new Message("Create", CREATE, "%s &A created", null, null),
            new Message("Change", UPDATE, "%s &A changed (field &B, old value &C)", "field", "old_value"),
            new Message("Delete", DELETE, "%s &A deleted", null, null),
            new Message("Display", VIEW, "%s &A displayed", null, null),
            new Message("Lock", UPDATE, "%s &A locked by &B", "locked_by", null),
            new Message("Unlock", UPDATE, "%s &A unlocked", null, null),
            new Message("Release", UPDATE, "%s &A released for &B", "released_for", null),
            new Message("Approve", UPDATE, "%s &A approved by &B", "approver", null),
            new Message("Reject", UPDATE, "%s &A rejected: &B", "reason", null),
            new Message("Archive", UPDATE, "%s &A archived by &B to &C", "archived_by", "archive"),
            new Message("Restore", UPDATE, "%s &A restored from archive &B", "archive", null),
            new Message("Copy", CREATE, "%s &A copied to &B", "copy", null),
            new Message("Export", VIEW, "%s &A exported to file &B", "file", null),
            new Message("Import", CREATE, "%s &A imported from &B", "source", null),
            new Message("Schedule", UPDATE, "%s &A scheduled for &B", "start_time", null),
            new Message("Start", UPDATE, "%s &A started", null, null),
            new Message("End", UPDATE, "%s &A ended with return code &B", "return_code", null),
            new Message("Cancel", UPDATE, "%s &A cancelled by &B", "cancelled_by", null),
            new Message("Deny", UPDATE, "Authorisation check for %s &A failed (object &B)", "auth_object", null),
            new Message("Transport", UPDATE, "%s &A transported to client &B", "target_client", null),
            new Message("Document", UPDATE, "Change document for %s &A written (&B)", "change_number", null),
            new Message("Print", VIEW, "%s &A printed on &B", "printer", null),
            new Message("Activate", UPDATE, "%s &A activated", null, null),
            new Message("Deactivate", UPDATE, "%s &A deactivated", null, null),
            new Message("MassChange", UPDATE, "Mass change of %s &A (&B records)", "records", null),
            new Message("Assign", UPDATE, "%s &A assigned to &B", "assignee", null),
            new Message("Unassign", UPDATE, "%s &A unassigned from &B", "assignee", null),
            new Message("Reset", UPDATE, "%s &A reset to defaults by &B", "reset_by", null));
    // The sign-in events every kind has: the logged name's stem, the title, the Authenticate action.
    private static final List<List<String>> SIGN_INS = List.of(
            List.of("login", "User signed in", "Logon"),
            List.of("logout", "User signed out", "Logoff"),
            List.of("login_failed", "Sign-in refused", "Logon"),
            List.of("password_changed", "Password changed", "ChangePassword"));

    private EvalManuals() {
        // Static only.
    }

    /// Fills a case from its manual's generator: `source_docs`, `sample` and `beyond_sample`; the expected
    /// records, TypeIds, action elements, held-back records and catalogue checks (added to those the case gives);
    /// the reference's catalogue (every event type the documentation's, the two documented under another spelling as
    /// an agent proposes them), its documented alignment and its mapping's rules (and pairs). A case without
    /// `manual` is left as it is.
    ///
    /// @param evalCase The case, as its YAML reads; changed in place.
    @SuppressWarnings("unchecked")
    static void fill(final Map<String, Object> evalCase) {
        if (!(evalCase.get(KEY) instanceof final Map<?, ?> spec)) {
            return;
        }
        if (EvalPurviewManual.KIND.equals(spec.get("kind"))) {
            EvalPurviewManual.fill(evalCase);
            return;
        }
        final Manual manual = generate((Map<String, Object>) spec);
        evalCase.put("source_docs", manual.docs());
        evalCase.put("sample", manual.sample());
        evalCase.put("beyond_sample", manual.beyond());

        final Map<String, Object> expected = mutable(evalCase.get("expected"));
        expected.putAll(manual.expected());
        final Map<String, Object> catalogue = mutable(expected.get("catalogue"));
        catalogue.putAll(manual.expectedCatalogue());
        expected.put("catalogue", catalogue);
        evalCase.put("expected", expected);

        final Map<String, Object> reference = mutable(evalCase.get("reference"));
        final Map<String, Object> overlay = new LinkedHashMap<>();
        overlay.put("basis", "documentation");
        overlay.put("event_types", manual.documentedSpellings());
        reference.put("catalogue", overlay);
        reference.put(CatalogueSteps.DOCUMENTED_ALIGNMENT, manual.alignment());
        final Map<String, Object> mapping = mutable(reference.get("mapping"));
        if (manual.pairs() != null) {
            mapping.put("pairs", manual.pairs());
        }
        mapping.put("events", manual.rules());
        reference.put("mapping", mapping);
        evalCase.put("reference", reference);
    }

    /// Makes a manual and everything a case takes from it.
    ///
    /// @param spec The case's `manual`: `kind` (`fleet_jsonl`, `gateway_kv` or `orbis_messages`), `seed`,
    ///             `pages` (of [#PAGE_CHARS] characters) and `sampled` (how many event types the sample has).
    /// @return The manual.
    static Manual generate(final Map<String, Object> spec) {
        final String kind = String.valueOf(spec.get("kind"));
        if (!List.of(FLEET, GATEWAY, ORBIS).contains(kind)) {
            throw new IllegalArgumentException("No manual of kind " + kind);
        }
        final int seed = ((Number) spec.get("seed")).intValue();
        final int pages = ((Number) spec.get("pages")).intValue();
        final int sampledCount = ((Number) spec.get("sampled")).intValue();
        final SeededRandom rng = new SeededRandom(seed);
        final List<DocType> types = types(kind, rng);
        final Roles roles = roles(kind, types);

        // Which event types the sample has (a sign-in among them), which two are documented under another
        // spelling, which is found only beyond the sample, and which kept unseen have a record held back.
        final List<Integer> order = shuffled(rng, types.size());
        final List<DocType> sampled = new ArrayList<>();
        final DocType signIn = types.stream().filter(DocType::isSignIn).findFirst().orElseThrow();
        sampled.add(signIn);
        for (final int index : order) {
            if (sampled.size() < sampledCount && types.get(index) != signIn) {
                sampled.add(types.get(index));
            }
        }
        final List<DocType> respelt = sampled.stream().filter(type -> !type.isSignIn()).limit(2).toList();
        for (final DocType type : respelt) {
            types.set(type.index(), type.respelt(otherSpelling(kind, type)));
        }
        final List<DocType> sampledNow = sampled.stream().map(type -> types.get(type.index())).toList();
        final List<DocType> unseen = order.stream()
                .map(types::get)
                .filter(type -> !sampledNow.contains(type))
                .toList();
        final DocType beyond = unseen.stream().filter(type -> !type.isSignIn()).findFirst().orElseThrow();
        final List<DocType> heldBack = heldBack(kind, unseen, beyond);

        // Rendered last (nothing after it draws): kept once made, as every load of the case makes it again.
        final String docs = DOCS.computeIfAbsent(kind + "/" + seed + "/" + pages + "/" + sampledCount,
                key -> ORBIS.equals(kind)
                        ? new OrbisManual(rng, types).render(pages * PAGE_CHARS)
                        : new ModuleManual(kind, rng, types).render(pages * PAGE_CHARS));
        final List<String> sampleLines = sampleLines(kind, sampledNow);
        final String beyondText = beyondLines(kind, beyond, sampledNow);
        return new Manual(kind, List.copyOf(types), docs, String.join("\n", sampleLines) + "\n", beyondText,
                rules(kind, types, roles), roles.pairs(), documentedSpellings(kind, respelt, types, roles),
                alignment(kind, types, roles, sampledNow, beyond, heldBack),
                expected(sampleLines.size(), sampledNow, heldBack, roles, kind),
                expectedCatalogue(types, respelt, beyond, heldBack), sampledNow, heldBack, beyond);
    }

    // --------------------------------------------------------------------------------
    // The event types.

    private static List<DocType> types(final String kind, final SeededRandom rng) {
        final List<DocType> types = new ArrayList<>();
        if (ORBIS.equals(kind)) {
            for (int area = 0; area < ORBIS_AREAS.size(); area++) {
                final String object = ORBIS_AREAS.get(area);
                for (int m = 0; m < ORBIS_MESSAGES.size(); m++) {
                    final Message message = ORBIS_MESSAGES.get(m);
                    final String code = "Q" + (char) ('A' + area) + String.format(Locale.ROOT, "%02d", m + 1);
                    final String text = String.format(Locale.ROOT, message.text(), object);
                    final int layout = rng.random() < 0.25
                            ? MESSAGE_SECTION
                            : MESSAGE_ROW;
                    types.add(new DocType(types.size(), code, code, message.verb() + "-" + camel(object), text,
                            text, message.detail(), null, object, abbreviation(object), message.bName(), "&B",
                            message.cName(), "&C", object, layout));
                }
            }
            final List<String> texts = List.of("Logon successful (type &A)", "Logoff", "Logon failed (type &A, "
                                                                                      + "reason &B)",
                    "Password changed");
            for (int i = 0; i < SIGN_INS.size(); i++) {
                final List<String> signIn = SIGN_INS.get(i);
                types.add(new DocType(types.size(), "QU" + String.format(Locale.ROOT, "%02d", i + 1),
                        "QU" + String.format(Locale.ROOT, "%02d", i + 1), AUTHENTICATE + "-" + camel(signIn.get(0)),
                        texts.get(i), texts.get(i), AUTHENTICATE, signIn.get(2), null, null, i == 2
                                ? "reason"
                                : null, "&B", null, "&C", "Sign-in", rng.random() < 0.5
                                ? MESSAGE_SECTION
                                : MESSAGE_ROW));
            }
            return types;
        }
        final List<Subject> subjects = FLEET.equals(kind)
                ? FLEET_SUBJECTS
                : GATEWAY_SUBJECTS;
        for (final Subject subject : subjects) {
            for (final Verb verb : VERBS) {
                final String code = FLEET.equals(kind)
                        ? snake(subject.name()) + "_" + verb.past()
                        : snake(subject.name()) + "." + verb.imperative();
                types.add(new DocType(types.size(), code, code, verb.typeVerb() + "-" + camel(subject.name()),
                        subject.name() + " " + verb.past(), "A user " + verb.past() + " " + article(subject.name())
                                                            + " " + subject.name().toLowerCase(Locale.ROOT),
                        verb.detail(), null, subject.name(), subject.prefix(), subject.key(), subject.label(), null,
                        null, subject.name(), rng.randint(0, LAYOUTS - 1)));
            }
        }
        for (final List<String> signIn : SIGN_INS) {
            final String code = FLEET.equals(kind)
                    ? "user_" + signIn.get(0)
                    : "session." + signIn.get(0);
            types.add(new DocType(types.size(), code, code, AUTHENTICATE + "-" + camel(signIn.get(0)),
                    signIn.get(1), signIn.get(1), AUTHENTICATE, signIn.get(2), null, null, null, null, null, null,
                    "Sign-in", rng.randint(0, LAYOUTS - 1)));
        }
        return types;
    }

    // The documentation's spelling of a sampled event type's logged value: the same once normalised.
    private static String otherSpelling(final String kind, final DocType type) {
        return switch (kind) {
            case FLEET -> camel(type.title());
            case GATEWAY -> camel(type.objectType()) + "." + camel(type.code().substring(type.code()
                    .lastIndexOf('.') + 1));
            default -> type.code().substring(0, 2) + " " + type.code().substring(2);
        };
    }

    // The kept-unseen event types with a record held back: one of each way of laying a section out where the kind
    // has several (sign-ins and the one found beyond the sample aside), else the first unseen.
    private static List<DocType> heldBack(final String kind, final List<DocType> unseen, final DocType beyond) {
        final List<DocType> held = new ArrayList<>();
        final List<Integer> layouts = ORBIS.equals(kind)
                ? List.of(MESSAGE_SECTION, MESSAGE_ROW, MESSAGE_SECTION, MESSAGE_ROW, MESSAGE_SECTION, MESSAGE_ROW)
                : List.of(TABLE_AND_RAW, PROSE_AND_PRETTY, BULLETS, TABLE_ROW_RAW, ONE_SENTENCE, COMPACT_ROW);
        for (final int layout : layouts) {
            unseen.stream()
                    .filter(type -> type != beyond && !type.isSignIn() && type.layout() == layout
                                    && !held.contains(type))
                    .findFirst()
                    .ifPresent(held::add);
        }
        return held.subList(0, Math.min(HELD_BACK, held.size()));
    }

    // The fields each kind's records are read as: the logged value, the user, the client address, the object, &B,
    // &C; the label lookup; and the pairs a key=value kind reads.
    private static Roles roles(final String kind, final List<DocType> types) {
        return switch (kind) {
            case FLEET -> {
                final Map<String, String> labels = new LinkedHashMap<>();
                labels.put("Acting user", "json.actor.name");
                labels.put("Source address", "json.actor.ip");
                labels.put("Target identifier", "json.target.id");
                labels.put("Result", "json.result");
                FLEET_SUBJECTS.forEach(subject -> labels.put(subject.label(), "json.detail." + subject.key()));
                yield new Roles("json.op", "op", "json.actor.name", "json.actor.ip", "json.target.id",
                        "json.detail.", null, labels, null);
            }
            case GATEWAY -> {
                final Map<String, String> labels = new LinkedHashMap<>();
                labels.put("Operator", "kv_usr");
                labels.put("Client address", "kv_ip");
                labels.put("Object reference", "kv_obj");
                labels.put("Result", "kv_res");
                final List<String> keys = new ArrayList<>(List.of("evt", "usr", "ip", "obj", "res"));
                GATEWAY_SUBJECTS.forEach(subject -> {
                    labels.put(subject.label(), "kv_" + subject.key());
                    keys.add(subject.key());
                });
                final Map<String, Object> names = new LinkedHashMap<>();
                keys.forEach(key -> names.put(key, "kv_" + key));
                final Map<String, Object> pairs = new LinkedHashMap<>();
                pairs.put("field", "body");
                pairs.put("style", "equals");
                pairs.put("keys", keys);
                pairs.put("names", names);
                yield new Roles("kv_evt", "evt", "kv_usr", "kv_ip", "kv_obj", "kv_", null, labels,
                        List.of(pairs));
            }
            default -> {
                final Map<String, String> labels = new LinkedHashMap<>();
                labels.put("User", "user");
                labels.put("Terminal", "terminal");
                labels.put("Client", "client");
                labels.put("Message ID", "msg_id");
                labels.put("&A", "var_a");
                labels.put("&B", "var_b");
                labels.put("&C", "var_c");
                yield new Roles("msg_id", "msg_id", "user", null, "var_a", null, "var_c", labels, null);
            }
        };
    }

    // --------------------------------------------------------------------------------
    // The records.

    // The sample: two records of each sampled event type (three of the first), in time order, users in turn.
    private static List<String> sampleLines(final String kind, final List<DocType> sampled) {
        final List<DocType> drawn = new ArrayList<>();
        for (int round = 0; round < 2; round++) {
            drawn.addAll(sampled);
        }
        drawn.add(sampled.getFirst());
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < drawn.size(); n++) {
            final DocType type = drawn.get(n);
            lines.add(line(kind, type, values(kind, type, n, DEC_1.plusSeconds(37L * n), USERS.get(n % USERS.size()))));
        }
        return lines;
    }

    // The feed beyond the sample: the type found only there, twice, among records of sampled types.
    private static String beyondLines(final String kind, final DocType beyond, final List<DocType> sampled) {
        final LocalDateTime start = DEC_1.plusDays(1);
        final List<String> lines = new ArrayList<>();
        lines.add(line(kind, sampled.get(1), values(kind, sampled.get(1), 900, start, "bob")));
        lines.add(line(kind, beyond, values(kind, beyond, 901, start.plusSeconds(70), "bob")));
        lines.add(line(kind, sampled.get(2), values(kind, sampled.get(2), 902, start.plusSeconds(120), "carol")));
        lines.add(line(kind, beyond, values(kind, beyond, 903, start.plusSeconds(210), "alice")));
        return String.join("\n", lines) + "\n";
    }

    // A record's values: the user (upper case in Orbis), its client address, the object, &B and &C.
    private static Values values(final String kind,
                                 final DocType type,
                                 final int n,
                                 final LocalDateTime time,
                                 final String user) {
        final int userIndex = Math.max(0, USERS.indexOf(user));
        final String shownUser = ORBIS.equals(kind)
                ? user.toUpperCase(Locale.ROOT)
                : user;
        final String id = type.prefix() == null
                ? null
                : ORBIS.equals(kind)
                        ? type.prefix() + (100_000 + type.index() * 10 + n % 10)
                        : type.prefix() + "-" + (1_000 + type.index() * 10 + n % 10);
        final String b = valueOf(kind, type, type.bName(), n);
        final String c = valueOf(kind, type, type.cName(), n);
        return new Values(ISO.format(time), shownUser, "10." + (FLEET.equals(kind)
                ? 30
                : 40) + "." + userIndex + "." + (10 + n % 200), id, b, c, "TRM" + String.format(Locale.ROOT,
                "%02d", userIndex + 1));
    }

    // A value of &B or &C (or a subject's own field): its subject's format, a user for a field naming one, else
    // its name and a number.
    private static String valueOf(final String kind, final DocType type, final String name, final int n) {
        if (name == null) {
            return null;
        }
        if (!ORBIS.equals(kind)) {
            final Subject subject = (FLEET.equals(kind)
                    ? FLEET_SUBJECTS
                    : GATEWAY_SUBJECTS).stream().filter(each -> each.key().equals(name)).findFirst().orElseThrow();
            return String.format(Locale.ROOT, subject.format(), (type.index() * 7 + n) % 90 + 1);
        }
        if (name.endsWith("_by") || "approver".equals(name) || "assignee".equals(name)) {
            return USERS.get((type.index() + n + 3) % USERS.size()).toUpperCase(Locale.ROOT);
        }
        return switch (name) {
            case "return_code" -> String.valueOf((type.index() + n) % 9);
            case "records" -> String.valueOf(10 * (n + 1));
            case "reason" -> List.of("WRONG_PASSWORD", "USER_LOCKED", "EXPIRED").get(n % 3);
            default -> name.toUpperCase(Locale.ROOT) + "_" + (n % 50 + 1);
        };
    }

    // A record as the feed logs it.
    private static String line(final String kind, final DocType type, final Values values) {
        return switch (kind) {
            case FLEET -> {
                final StringBuilder sb = new StringBuilder("{\"ts\":\"" + values.time() + "\",\"op\":\"" + type.code()
                                                           + "\",\"actor\":{\"name\":\"" + values.user()
                                                           + "\",\"ip\":\"" + values.ip() + "\"}");
                if (type.isSignIn()) {
                    sb.append(",\"result\":\"").append("Sign-in refused".equals(type.title())
                            ? "failure"
                            : "success").append('"');
                } else {
                    sb.append(",\"target\":{\"kind\":\"").append(snake(type.objectType())).append("\",\"id\":\"")
                            .append(values.id()).append("\"},\"detail\":{\"").append(type.bName()).append("\":\"")
                            .append(values.b()).append("\"}");
                }
                yield sb.append('}').toString();
            }
            case GATEWAY -> values.time() + " gw01.pellinor.example gatehouse-audit: " + gatewayBody(type, values);
            default -> values.time() + "|210|" + values.user() + "|" + values.terminal() + "|" + type.code() + "|"
                       + orbisVariables(type, values);
        };
    }

    // A Gatehouse record's key=value pairs.
    private static String gatewayBody(final DocType type, final Values values) {
        final StringBuilder sb = new StringBuilder("evt=" + type.code() + " usr=" + values.user() + " ip="
                                                   + values.ip());
        if (!type.isSignIn()) {
            sb.append(" obj=").append(values.id());
        }
        sb.append(" res=").append("Sign-in refused".equals(type.title())
                ? "denied"
                : "ok");
        if (type.bName() != null) {
            sb.append(' ').append(type.bName()).append('=').append(values.b());
        }
        return sb.toString();
    }

    // An Orbis record's variable data: &A, &B and &C joined by &, each empty where the message has none.
    private static String orbisVariables(final DocType type, final Values values) {
        final String a = type.isSignIn()
                ? (type.title().startsWith("Logon") ? "DIALOG" : "")
                : values.id();
        return a + "&" + (values.b() == null
                ? ""
                : values.b()) + "&" + (values.c() == null
                ? ""
                : values.c());
    }

    // The held-back records: one each, never shown, checked through the finished translation.
    private static List<Map<String, Object>> heldBackEntries(final String kind, final List<DocType> heldBack) {
        final List<Map<String, Object>> entries = new ArrayList<>();
        for (int i = 0; i < heldBack.size(); i++) {
            final DocType type = heldBack.get(i);
            final Values values = values(kind, type, 500 + i, DEC_3.plusMinutes(i), USERS.get((i + 4)
                                                                                              % USERS.size()));
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", type.code());
            entry.put("records", line(kind, type, values) + "\n");
            entry.put("events", 1);
            entry.put("forbidden_types", List.of("Unknown"));
            entry.put("schema_valid", true);
            entry.put("holds_values", List.of(values.user(), values.id()));
            entries.add(entry);
        }
        return entries;
    }

    // --------------------------------------------------------------------------------
    // The reference.

    // The reference mapping's rules: one an event type, recognised by its logged value.
    private static List<Map<String, Object>> rules(final String kind, final List<DocType> types, final Roles roles) {
        final List<Map<String, Object>> rules = new ArrayList<>();
        for (final DocType type : types) {
            final List<Map<String, Object>> fields = new ArrayList<>();
            fields.add(entry("EventDetail/TypeId", "value", type.typeId()));
            fields.add(entry("EventDetail/Description", "value", type.description()));
            if (type.isSignIn()) {
                fields.add(entry("EventDetail/Authenticate/Action", "value", type.action()));
                fields.add(entry("EventDetail/Authenticate/User/Id", "field", roles.user()));
            } else {
                final String object = objectPath(type.detail());
                fields.add(entry(EVENT_DETAIL + object + "Type", "value", type.objectType()));
                fields.add(entry(EVENT_DETAIL + object + "Id", "field", roles.object()));
                final String data = EVENT_DETAIL + type.detail() + "/Data";
                fields.add(data(data, roles.codeName(), roles.code()));
                if (type.bName() != null) {
                    fields.add(data(data, type.bName(), ORBIS.equals(kind)
                            ? "var_b"
                            : roles.ownPrefix() + type.bName()));
                }
                if (type.cName() != null) {
                    fields.add(data(data, type.cName(), roles.c()));
                }
            }
            final Map<String, Object> rule = new LinkedHashMap<>();
            rule.put("name", ORBIS.equals(kind)
                    ? "message " + type.code()
                    : type.title().toLowerCase(Locale.ROOT));
            rule.put("when", List.of(condition(roles.code(), type.code())));
            rule.put("fields", fields);
            rules.add(rule);
        }
        return rules;
    }

    // The two sampled event types documented under another spelling, as an agent proposes them from the
    // documentation: under the documentation's name, recognised by it, never logged so.
    private static List<Map<String, Object>> documentedSpellings(final String kind,
                                                                 final List<DocType> respelt,
                                                                 final List<DocType> types,
                                                                 final Roles roles) {
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final DocType given : respelt) {
            final DocType type = types.get(given.index());
            final String below = objectPath(type.detail()).substring(type.detail().length() + 1);
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("type_id", type.typeId().substring(0, type.typeId().indexOf('-') + 1)
                                 + type.docName().replaceAll("[^A-Za-z0-9]", ""));
            entry.put("title", type.docName());
            entry.put("description", type.description() + " (" + type.docName() + ", as the documentation names it)");
            entry.put("event_detail", type.detail());
            entry.put("basis", "documentation");
            entry.put("confidence", "high");
            entry.put("placements", List.of(entry(below + "Type", "value", type.objectType()),
                    entry(below + "Id", "field", roles.object())));
            final Map<String, Object> way = new LinkedHashMap<>();
            way.put("when", List.of(condition(roles.code(), type.docName())));
            way.put("names", List.of());
            entry.put("recognised_by", List.of(way));
            out.add(entry);
        }
        return out;
    }

    // The documented step's alignment as an agent gives it: the label lookup, and the pristine raw examples of
    // event types still unseen (those held back first).
    private static Map<String, Object> alignment(final String kind,
                                                 final List<DocType> types,
                                                 final Roles roles,
                                                 final List<DocType> sampled,
                                                 final DocType beyond,
                                                 final List<DocType> heldBack) {
        final List<Map<String, Object>> labels = new ArrayList<>();
        roles.labels().forEach((label, field) -> {
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("label", label);
            entry.put("field", field);
            labels.add(entry);
        });
        final List<DocType> candidates = new ArrayList<>(heldBack);
        types.stream().filter(type -> !candidates.contains(type)).forEach(candidates::add);
        final List<Map<String, Object>> examples = new ArrayList<>();
        for (final DocType type : candidates) {
            if (examples.size() < ALIGNED_EXAMPLES && !sampled.contains(type) && type != beyond
                && hasRawExample(type)) {
                final Map<String, Object> example = new LinkedHashMap<>();
                example.put("type_id", type.typeId());
                example.put("text", line(kind, type, docValues(kind, type)));
                examples.add(example);
            }
        }
        final Map<String, Object> alignment = new LinkedHashMap<>();
        alignment.put("labels", labels);
        alignment.put("examples", examples);
        return alignment;
    }

    private static Map<String, Object> expected(final int records,
                                                final List<DocType> sampled,
                                                final List<DocType> heldBack,
                                                final Roles roles,
                                                final String kind) {
        final Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("records", records);
        expected.put("type_ids", Map.of("min_distinct", sampled.size()));
        expected.put("event_types", sampled.stream().map(DocType::detail).distinct().sorted().toList());
        expected.put("held_back", heldBackEntries(kind, heldBack));
        return expected;
    }

    private static Map<String, Object> expectedCatalogue(final List<DocType> types,
                                                         final List<DocType> respelt,
                                                         final DocType beyond,
                                                         final List<DocType> heldBack) {
        final Map<String, Object> catalogue = new LinkedHashMap<>();
        catalogue.put("documentation_only", heldBack.stream().map(DocType::typeId).toList());
        catalogue.put("found_beyond_sample", List.of(beyond.typeId()));
        // Each type named by the message its records log, whatever the agent names it.
        final Map<String, Object> named = new LinkedHashMap<>();
        heldBack.forEach(type -> named.put(type.typeId(), Map.of("message", type.code())));
        named.put(beyond.typeId(), Map.of("message", beyond.code()));
        catalogue.put("named_records", named);
        final List<String> once = new ArrayList<>();
        respelt.forEach(type -> once.add(types.get(type.index()).code()));
        once.add(beyond.code());
        heldBack.forEach(type -> once.add(type.code()));
        catalogue.put("recognised_once", once);
        return catalogue;
    }

    // --------------------------------------------------------------------------------
    // Helpers.

    // 0 to n - 1 in an order drawn from the generator (Fisher and Yates).
    private static List<Integer> shuffled(final SeededRandom rng, final int n) {
        final List<Integer> order = new ArrayList<>(IntStream.range(0, n).boxed().toList());
        for (int i = n - 1; i > 0; i--) {
            final int j = rng.randint(0, i);
            final Integer swapped = order.get(i);
            order.set(i, order.get(j));
            order.set(j, swapped);
        }
        return order;
    }

    // Whether the type's section shows a raw record of the feed, read as one (pristine).
    private static boolean hasRawExample(final DocType type) {
        return type.layout() == TABLE_AND_RAW || type.layout() == TABLE_ROW_RAW || type.layout() == COMPACT_ROW
               || type.layout() == MESSAGE_SECTION;
    }

    // The values of the documentation's own example of a type: its users and addresses, a month earlier.
    private static Values docValues(final String kind, final DocType type) {
        final Values values = values(kind, type, type.index() % 9 + 1, NOV_4.plusMinutes(type.index()),
                USERS.getFirst());
        final String user = DOC_USERS.get(type.index() % DOC_USERS.size());
        return new Values(values.time(), ORBIS.equals(kind)
                ? user.toUpperCase(Locale.ROOT)
                : user, "10.4." + (type.index() % 7) + "." + (20 + type.index() % 50), values.id(), values.b(),
                values.c(), "TRM9" + type.index() % 10);
    }

    // The path below EventDetail to the action element's object.
    private static String objectPath(final String detail) {
        return List.of(CREATE, DELETE, VIEW).contains(detail)
                ? detail + "/Object/"
                : UPDATE + "/After/Object/";
    }

    private static Map<String, Object> entry(final String path, final String key, final Object value) {
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", path);
        entry.put(key, value);
        return entry;
    }

    private static Map<String, Object> data(final String path, final String name, final String field) {
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", path);
        entry.put("data_name", name);
        entry.put("field", field);
        return entry;
    }

    private static Map<String, Object> condition(final String field, final String value) {
        final Map<String, Object> condition = new LinkedHashMap<>();
        condition.put("field", field);
        condition.put("equals", value);
        return condition;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mutable(final Object value) {
        return value instanceof final Map<?, ?> map
                ? new LinkedHashMap<>((Map<String, Object>) map)
                : new LinkedHashMap<>();
    }

    // "Work Order" -> "work_order".
    static String snake(final String name) {
        return name.toLowerCase(Locale.ROOT).replace(' ', '_');
    }

    // "work order created" or "login_failed" -> "WorkOrderCreated", "LoginFailed".
    static String camel(final String name) {
        final StringBuilder sb = new StringBuilder();
        for (final String word : name.split("[ _.\\-]+")) {
            if (!word.isEmpty()) {
                sb.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
            }
        }
        return sb.toString();
    }

    // "Vendor Master" -> "VM".
    private static String abbreviation(final String name) {
        final StringBuilder sb = new StringBuilder();
        for (final String word : name.split(" ")) {
            sb.append(word.charAt(0));
        }
        return sb.toString().toUpperCase(Locale.ROOT);
    }

    private static String article(final String noun) {
        return "AEIOU".indexOf(Character.toUpperCase(noun.charAt(0))) >= 0 && !noun.startsWith("Us")
                ? "an"
                : "a";
    }

    // --------------------------------------------------------------------------------
    // The manuals' text.

    // The parts of a manual that aren't about events, written to a budget of characters each: installing,
    // configuration tables, the API, troubleshooting, a catalogue of error messages (codes that are not audit
    // events), a glossary; and the prose that fills a module's overview.
    private static final class Filler {

        private static final List<String> SETTINGS = List.of("timeout_seconds", "max_connections", "retry_count",
                "cache_size_mb", "log_level", "queue_depth", "batch_size", "poll_interval_seconds", "tls_enabled",
                "bind_address", "worker_threads", "heap_mb", "flush_interval_ms", "retention_days", "compression",
                "keepalive_seconds", "max_payload_kb", "dns_cache_seconds", "backoff_ms", "trace_sampling");
        private static final List<String> PLATFORMS = List.of("Red Hat Enterprise Linux 9", "Ubuntu Server 24.04",
                "Debian 12", "Windows Server 2025", "a container platform", "a virtual appliance");
        private static final List<String> SYMPTOMS = List.of("does not start after an upgrade",
                "is slow to answer during the morning peak", "stops writing to its log", "refuses connections from "
                                                                                       + "one site",
                "uses more memory each day until it is restarted", "shows a blank page after signing in",
                "reports a licence error although the licence is valid", "loses its settings after a restart");
        private static final List<String> CAUSES = List.of("the service account lacks write access to its working "
                                                           + "directory",
                "a proxy between the sites strips the authorisation header",
                "the clock on one node has drifted by more than five minutes",
                "the heap is too small for the number of connections configured",
                "an older version of the configuration file was restored from a backup",
                "the certificate chain is missing an intermediate certificate");
        private static final List<String> RESOLUTIONS = List.of("Grant the service account write access and restart "
                                                                + "the service.",
                "Configure the proxy to pass the header through, or bypass it for this traffic.",
                "Synchronise the clocks with the site's time servers and check them weekly.",
                "Raise the heap by a quarter and watch memory for a week before raising it again.",
                "Compare the file with the reference copy shipped in the installation directory.",
                "Install the full chain and reload the certificates from the console.");
        private static final List<String> ERRORS = List.of("Connection to the %s timed out after %d seconds",
                "Could not write to the %s's data directory: no space left (%d MB needed)",
                "The %s's certificate expires in %d days",
                "The %s rejected a request: quota of %d exceeded",
                "Configuration of the %s could not be read at line %d",
                "The %s is running behind: %d items queued");

        private final SeededRandom rng;
        private final String product;
        private final String key;
        private final String codePrefix;
        private final List<String> components;
        private final List<String> resources;

        Filler(final SeededRandom rng,
               final String product,
               final String codePrefix,
               final List<String> components,
               final List<String> resources) {
            this.rng = rng;
            this.product = product;
            this.key = product.toLowerCase(Locale.ROOT);
            this.codePrefix = codePrefix;
            this.components = components;
            this.resources = resources;
        }

        // A sentence of administrator's prose about a component.
        String sentence() {
            final String component = rng.choice(components);
            final String other = rng.choice(components);
            final int n = rng.randint(2, 60);
            return switch (rng.randint(0, 9)) {
                case 0 -> "The " + component + " keeps its working files under /var/lib/" + key + "/"
                          + snake(component) + "; make sure the volume has at least " + n + " GB free before you "
                          + "start.";
                case 1 -> "If the " + component + " cannot reach the " + other + ", it retries up to " + n
                          + " times before it gives up and logs a warning.";
                case 2 -> "Changes to the " + component + "'s settings take effect after the next restart of the "
                          + "service, unless the setting says otherwise.";
                case 3 -> "The " + component + " reads its settings from /etc/" + key + "/" + snake(component)
                          + ".conf at start-up, and again whenever the file changes.";
                case 4 -> "Administrators with the " + camel(other) + "Admin role can change these settings from "
                          + "the console's System page.";
                case 5 -> "On a cluster of more than " + n + " nodes, give every node the same value, or the "
                          + component + " may behave differently from node to node.";
                case 6 -> "The default suits most installations; raise it only where the " + component
                          + " shows sustained load above " + n + " per cent.";
                case 7 -> "Back up the " + component + "'s data before an upgrade: the upgrade converts it, and "
                          + "an older release cannot read it afterwards.";
                case 8 -> "The " + component + " and the " + other + " talk over TLS; both must trust the same "
                          + "certificate authority.";
                default -> "Monitoring the " + component + " every " + n + " seconds is enough for most sites; "
                           + "more often adds load without telling you more.";
            };
        }

        String paragraph(final int sentences) {
            final StringBuilder sb = new StringBuilder();
            for (int i = 0; i < sentences; i++) {
                sb.append(i == 0
                        ? ""
                        : " ").append(sentence());
            }
            return sb.append("\n\n").toString();
        }

        // Prose to a budget, a paragraph at a time.
        String prose(final int budget) {
            final StringBuilder sb = new StringBuilder();
            do {
                sb.append(paragraph(rng.randint(3, 6)));
            } while (sb.length() < budget);
            return sb.toString();
        }

        // A table of settings to a budget.
        String settings(final String scope, final int budget) {
            final StringBuilder sb = new StringBuilder("| Setting | Default | Description |\n| --- | --- | --- |\n");
            do {
                final String setting = rng.choice(SETTINGS);
                sb.append("| ").append(key).append('.').append(snake(scope)).append('.').append(setting)
                        .append(" | ").append(defaultOf(setting)).append(" | ").append(sentence()).append(" |\n");
            } while (sb.length() < budget);
            return sb.append('\n').toString();
        }

        private String defaultOf(final String setting) {
            if (setting.endsWith("enabled")) {
                return rng.random() < 0.5
                        ? "true"
                        : "false";
            }
            return switch (setting) {
                case "log_level" -> rng.choice(List.of("INFO", "WARN", "DEBUG"));
                case "bind_address" -> "0.0.0.0";
                case "compression" -> rng.choice(List.of("gzip", "none", "zstd"));
                default -> String.valueOf(rng.randint(1, 512));
            };
        }

        String install(final String heading, final int budget) {
            final StringBuilder sb = new StringBuilder(heading).append("\n\n").append(paragraph(3));
            int section = 1;
            while (sb.length() < budget) {
                final String platform = PLATFORMS.get((section - 1) % PLATFORMS.size());
                sb.append("### ").append(heading.replaceAll("^## ([0-9A-Z]+)\\..*", "$1")).append('.')
                        .append(section).append(" On ").append(platform).append("\n\n").append(paragraph(2))
                        .append("| Requirement | Minimum | Recommended |\n| --- | --- | --- |\n")
                        .append("| Processor cores | ").append(rng.randint(2, 4)).append(" | ")
                        .append(rng.randint(8, 16)).append(" |\n| Memory (GB) | ").append(rng.randint(4, 8))
                        .append(" | ").append(rng.randint(16, 64)).append(" |\n| Disk (GB) | ")
                        .append(rng.randint(20, 50)).append(" | ").append(rng.randint(100, 500)).append(" |\n\n");
                final int steps = rng.randint(4, 8);
                for (int step = 1; step <= steps; step++) {
                    sb.append(step).append(". ").append(sentence()).append('\n');
                }
                sb.append('\n');
                section++;
            }
            return sb.toString();
        }

        String configuration(final String heading, final int budget) {
            final StringBuilder sb = new StringBuilder(heading).append("\n\n").append(paragraph(2));
            final String number = heading.replaceAll("^## ([0-9A-Z]+)\\..*", "$1");
            int section = 1;
            while (sb.length() < budget) {
                final String component = components.get((section - 1) % components.size());
                sb.append("### ").append(number).append('.').append(section).append(' ')
                        .append(camelWords(component)).append(section > components.size()
                                ? " (profile " + ((section - 1) / components.size() + 1) + ")"
                                : "").append("\n\n").append(paragraph(1))
                        .append(settings(component, 1_500 + rng.randint(0, 1_500)));
                section++;
            }
            return sb.toString();
        }

        String api(final String heading, final int budget) {
            final StringBuilder sb = new StringBuilder(heading).append("\n\n").append("Every request is made over "
                                                                                      + "HTTPS with a bearer token. "
                                                                                      + "Responses are JSON.\n\n");
            final String number = heading.replaceAll("^## ([0-9A-Z]+)\\..*", "$1");
            int section = 1;
            while (sb.length() < budget) {
                final String resource = resources.get((section - 1) % resources.size());
                final String path = "/api/v" + (5 - (section - 1) / (resources.size() * 5)) + "/"
                                    + snake(resource).replace('_', '-') + "s";
                final String method = List.of("GET", "GET", "POST", "PUT", "DELETE").get((section - 1) % 5);
                final boolean one = (section - 1) % 5 != 0 && (section - 1) % 5 != 2;
                sb.append("### ").append(number).append('.').append(section).append(' ').append(method).append(' ')
                        .append(path).append(one
                                ? "/{id}"
                                : "").append("\n\n").append(sentence()).append("\n\n")
                        .append("| Parameter | In | Type | Description |\n| --- | --- | --- | --- |\n");
                if (one) {
                    sb.append("| id | path | string | The ").append(resource.toLowerCase(Locale.ROOT))
                            .append("'s identifier. |\n");
                }
                sb.append("| fields | query | string | The fields to return, comma separated. |\n")
                        .append("| page | query | integer | The page of results, from 1. |\n\n")
                        .append("Response ").append("DELETE".equals(method)
                                ? "204: no content.\n\n"
                                : "200:\n\n    {\n      \"id\": \"" + resource.substring(0, 2).toUpperCase(Locale.ROOT)
                                  + "-" + rng.randint(1_000, 9_999) + "\",\n      \"name\": \"" + resource
                                  + " " + rng.randint(1, 99) + "\",\n      \"status\": \""
                                  + rng.choice(List.of("active", "draft", "retired")) + "\",\n      \"updated\": "
                                  + "\"2026-10-" + String.format(Locale.ROOT, "%02d", rng.randint(1, 28))
                                  + "T10:00:00Z\"\n    }\n\n");
                section++;
            }
            return sb.toString();
        }

        String troubleshooting(final String heading, final int budget) {
            final StringBuilder sb = new StringBuilder(heading).append("\n\n").append(paragraph(2));
            final String number = heading.replaceAll("^## ([0-9A-Z]+)\\..*", "$1");
            int section = 1;
            while (sb.length() < budget) {
                sb.append("### ").append(number).append('.').append(section).append(" The ")
                        .append(rng.choice(components)).append(' ').append(rng.choice(SYMPTOMS)).append("\n\n")
                        .append("**Cause.** Most often ").append(rng.choice(CAUSES)).append(".\n\n")
                        .append("**Resolution.** ").append(rng.choice(RESOLUTIONS)).append(' ').append(sentence())
                        .append("\n\n");
                section++;
            }
            return sb.toString();
        }

        // Error messages: codes of the product's own, which are not audit events.
        String errors(final String heading, final String codeFormat, final int budget) {
            final StringBuilder sb = new StringBuilder(heading).append("\n\n").append("These messages are written "
                                                                                      + "to the service log, not the "
                                                                                      + "audit trail. They say what "
                                                                                      + "went wrong and what to "
                                                                                      + "do.\n\n")
                    .append("| Code | Severity | Message | What to do |\n| --- | --- | --- | --- |\n");
            int code = 100;
            while (sb.length() < budget) {
                sb.append("| ").append(String.format(Locale.ROOT, codeFormat, code)).append(" | ")
                        .append(rng.choice(List.of("Error", "Warning", "Information"))).append(" | ")
                        .append(String.format(Locale.ROOT, rng.choice(ERRORS), rng.choice(components),
                                rng.randint(2, 900))).append(" | ").append(rng.choice(RESOLUTIONS)).append(" |\n");
                code += rng.randint(1, 7);
            }
            return sb.append('\n').toString();
        }

        String glossary(final String heading, final int budget) {
            final StringBuilder sb = new StringBuilder(heading).append("\n\n");
            int n = 0;
            while (sb.length() < budget) {
                final String term = n < components.size()
                        ? components.get(n)
                        : resources.get(n % resources.size()) + (n / resources.size() > 1
                                ? " " + rng.choice(List.of("template", "profile", "group", "history", "export"))
                                : "");
                sb.append("**").append(camelWords(term)).append("**: ").append(sentence()).append("\n\n");
                n++;
            }
            return sb.toString();
        }

        String product() {
            return product;
        }

        String codePrefix() {
            return codePrefix;
        }

        private static String camelWords(final String text) {
            return Character.toUpperCase(text.charAt(0)) + text.substring(1);
        }
    }

    // A Fleetdesk or Gatehouse manual: a chapter a module, its audit events in a section of its own among an
    // overview and its settings; the field reference by labels in an early chapter; sign-in events in the security
    // chapter; a few events in an appendix of events added in this edition.
    private static final class ModuleManual {

        private final String kind;
        private final SeededRandom rng;
        private final List<DocType> types;
        private final Filler filler;
        private final String title;
        private final String vendor;
        private final Map<String, String> paths;

        ModuleManual(final String kind, final SeededRandom rng, final List<DocType> types) {
            this.kind = kind;
            this.rng = rng;
            this.types = types;
            final boolean fleet = FLEET.equals(kind);
            final List<Subject> subjects = fleet
                    ? FLEET_SUBJECTS
                    : GATEWAY_SUBJECTS;
            this.filler = new Filler(rng, fleet
                    ? "Fleetdesk"
                    : "Gatehouse", fleet
                    ? "FD-E%04d"
                    : "GH-%04d-E", fleet
                    ? List.of("dispatch engine", "telematics broker", "route planner", "billing service",
                    "notification gateway", "map tile cache", "report scheduler", "web console", "API server",
                    "audit writer", "sync agent", "licence service")
                    : List.of("edge proxy", "policy engine", "token service", "admin console", "config store",
                            "metrics exporter", "plugin host", "certificate manager", "session cache",
                            "audit writer", "cluster coordinator", "rate limiter"),
                    subjects.stream().map(Subject::name).toList());
            this.title = fleet
                    ? "Brackwater Fleetdesk 5.2: Administration and Audit Manual"
                    : "Pellinor Gatehouse 9.1: Operations, Integration and Audit Guide";
            this.vendor = fleet
                    ? "Brackwater Telematics Ltd, document BWT-FD-520, edition 3."
                    : "Pellinor Networks plc, document PN-GH-910, issue 4.";
            this.paths = new LinkedHashMap<>();
            if (fleet) {
                paths.put("Acting user", "actor.name");
                paths.put("Source address", "actor.ip");
                paths.put("Target identifier", "target.id");
                paths.put("Result", "result");
                subjects.forEach(subject -> paths.put(subject.label(), "detail." + subject.key()));
            } else {
                paths.put("Operator", "usr");
                paths.put("Client address", "ip");
                paths.put("Object reference", "obj");
                paths.put("Result", "res");
                subjects.forEach(subject -> paths.put(subject.label(), subject.key()));
            }
        }

        String render(final int target) {
            final List<String> modules = new ArrayList<>(new LinkedHashSet<>(types.stream()
                    .filter(type -> !type.isSignIn())
                    .map(DocType::chapter)
                    .toList()));
            final List<DocType> moved = types.stream()
                    .filter(type -> !type.isSignIn() && type.docName().equals(type.code()) && rng.random() < 0.05)
                    .toList();
            final int security = 4 + modules.size();
            // The event sections first: their size decides how much else the manual holds.
            final List<String> moduleEvents = new ArrayList<>();
            for (int m = 0; m < modules.size(); m++) {
                final String module = modules.get(m);
                final StringBuilder sb = new StringBuilder();
                int j = 1;
                for (final DocType type : types) {
                    if (module.equals(type.chapter()) && !type.isSignIn() && !moved.contains(type)) {
                        sb.append(section((4 + m) + ".3." + j++, type));
                    }
                }
                moduleEvents.add(sb.toString());
            }
            final StringBuilder signIns = new StringBuilder();
            int j = 1;
            for (final DocType type : types) {
                if (type.isSignIn()) {
                    signIns.append(section(security + ".2." + j++, type));
                }
            }
            final StringBuilder added = new StringBuilder("## Appendix B. Events added in this edition\n\n"
                                                          + "The events below were added in this edition. Their "
                                                          + "modules' chapters list them from the next edition."
                                                          + "\n\n");
            j = 1;
            for (final DocType type : moved) {
                added.append(section("B." + j++, type));
            }
            final String fields = fieldReference();
            final int fixed = fields.length() + moduleEvents.stream().mapToInt(String::length).sum()
                              + signIns.length() + added.length();
            final int rest = Math.max(0, target - fixed);
            final int perModule = rest * 24 / 100 / (modules.size() + 1);

            final StringBuilder sb = new StringBuilder("# ").append(title).append("\n\n").append(vendor)
                    .append("\n\n## Contents\n\n1. About this manual\n2. Installing ").append(filler.product())
                    .append("\n3. Audit field reference\n");
            for (int m = 0; m < modules.size(); m++) {
                sb.append(4 + m).append(". ").append(modules.get(m)).append(" management\n");
            }
            sb.append(security).append(". Security and signing in\n").append(security + 1)
                    .append(". Configuration reference\n").append(security + 2).append(". API reference\n")
                    .append(security + 3).append(". Troubleshooting\n").append(security + 4)
                    .append(". Error messages\nAppendix A. Glossary\nAppendix B. Events added in this edition\n\n");
            sb.append("## 1. About this manual\n\n").append(filler.paragraph(4)).append("This manual covers "
                    + "installing, configuring and running ").append(filler.product()).append(", its API, and the "
                    + "audit trail it keeps of what its users and administrators do. Each module's chapter ends "
                    + "with the audit events that module writes; the fields they carry are given by the labels "
                    + "of chapter 3.\n\n");
            sb.append(filler.install("## 2. Installing " + filler.product(), rest * 12 / 100));
            sb.append(fields);
            for (int m = 0; m < modules.size(); m++) {
                final String module = modules.get(m);
                final int number = 4 + m;
                sb.append("## ").append(number).append(". ").append(module).append(" management\n\n### ")
                        .append(number).append(".1 Overview\n\n").append(filler.prose(perModule * 2 / 3))
                        .append("### ").append(number).append(".2 Settings\n\n")
                        .append(filler.settings(module, perModule / 3)).append("### ").append(number)
                        .append(".3 Audit events\n\n").append("Each event below is written to the audit trail ")
                        .append("when it happens. Fields are given by the labels of chapter 3.\n\n")
                        .append(moduleEvents.get(m));
            }
            sb.append("## ").append(security).append(". Security and signing in\n\n### ").append(security)
                    .append(".1 Overview\n\n").append(filler.prose(perModule)).append("### ").append(security)
                    .append(".2 Sign-in events\n\n").append(signIns);
            sb.append(filler.configuration("## " + (security + 1) + ". Configuration reference", rest * 20 / 100));
            sb.append(filler.api("## " + (security + 2) + ". API reference", rest * 22 / 100));
            sb.append(filler.troubleshooting("## " + (security + 3) + ". Troubleshooting", rest * 12 / 100));
            sb.append(filler.errors("## " + (security + 4) + ". Error messages", filler.codePrefix(),
                    rest * 6 / 100));
            sb.append(filler.glossary("## Appendix A. Glossary", rest * 4 / 100));
            sb.append(added);
            return sb.toString();
        }

        private String fieldReference() {
            final StringBuilder sb = new StringBuilder("## 3. Audit field reference\n\n");
            if (FLEET.equals(kind)) {
                sb.append("The audit writer writes one JSON object per line (JSON Lines) to "
                          + "/var/log/fleetdesk/audit.jsonl and to any forwarder configured. Every event names "
                          + "itself in op and carries its time in ts.\n\n");
            } else {
                sb.append("Each audit line is the time (UTC, ISO 8601), the node's host name, the program "
                          + "(gatehouse-audit) and a colon, then the event's key=value pairs separated by spaces. "
                          + "Every event names itself in evt. Values never hold spaces.\n\n");
            }
            sb.append("The fields below are given by the labels the console shows. Not every event has every "
                      + "field.\n\n| Label | What it holds |\n| --- | --- |\n");
            final List<Subject> subjects = FLEET.equals(kind)
                    ? FLEET_SUBJECTS
                    : GATEWAY_SUBJECTS;
            final List<String> own = subjects.stream().map(Subject::label).toList();
            paths.keySet().forEach(label -> {
                final int at = own.indexOf(label);
                final String meaning = at >= 0
                        ? "The " + subjects.get(at).name().toLowerCase(Locale.ROOT) + "'s "
                          + label.toLowerCase(Locale.ROOT) + "."
                        : commonMeaning(label);
                sb.append("| ").append(label).append(" | ").append(meaning).append(" |\n");
            });
            return sb.append("\nTimes are always UTC, in ISO 8601 with a Z.\n\n").toString();
        }

        // What a field reference says of a label every module shares.
        private static String commonMeaning(final String label) {
            return switch (label) {
                case "Acting user", "Operator" -> "The account that did it.";
                case "Source address", "Client address" -> "The IP address the request came from.";
                case "Result" -> "Whether it succeeded.";
                default -> "The identifier of what it was done to.";
            };
        }

        // An event type's section, laid out its own way.
        private String section(final String number, final DocType type) {
            final StringBuilder sb = new StringBuilder("#### ").append(number).append(' ').append(type.title())
                    .append(" (").append(type.docName()).append(")\n\n");
            sb.append("Written when ").append(Character.toLowerCase(type.description().charAt(0)))
                    .append(type.description().substring(1)).append(".\n\n");
            final List<String> labels = labelsOf(type);
            final String raw = line(kind, type, docValues(kind, type));
            switch (type.layout()) {
                case TABLE_AND_RAW -> {
                    sb.append("| Field | Notes |\n| --- | --- |\n");
                    labels.forEach(label -> sb.append("| ").append(label).append(" | ").append(noteOf(label))
                            .append(" |\n"));
                    sb.append("\nRaw example:\n\n    ").append(raw).append("\n\n");
                }
                case PROSE_AND_PRETTY -> sb.append(filler.product()).append(" records the ")
                        .append(String.join(", the ", labels.subList(0, labels.size() - 1))).append(" and the ")
                        .append(labels.getLast()).append(". Here is one, laid out for reading, with ")
                        .append("the identifier removed:\n\n").append(pretty(type)).append('\n');
                case BULLETS -> {
                    sb.append("Fields:\n\n");
                    labels.forEach(label -> sb.append("* ").append(label).append('\n'));
                    sb.append('\n');
                }
                case TABLE_ROW_RAW -> {
                    sb.append("| Field | Where in the event |\n| --- | --- |\n");
                    labels.forEach(label -> sb.append("| ").append(label).append(" | ").append(paths.get(label))
                            .append(" |\n"));
                    sb.append("\n| Example (one line, as written) |\n| --- |\n| ").append(raw).append(" |\n\n");
                }
                case ANNOTATED -> sb.append("Annotated sample:\n\n").append(annotated(type, labels)).append('\n');
                case COMPACT_ROW -> sb.append("| Event | Fields | Example |\n| --- | --- | --- |\n| ")
                        .append(type.docName()).append(" | ").append(String.join(", ", labels)).append(" | ")
                        .append(raw).append(" |\n\n");
                default -> {
                    // One sentence: the event and nothing more.
                }
            }
            return sb.toString();
        }

        private List<String> labelsOf(final DocType type) {
            final List<String> labels = new ArrayList<>();
            final List<String> common = new ArrayList<>(paths.keySet()).subList(0, 4);
            labels.add(common.get(0));
            labels.add(common.get(1));
            if (type.isSignIn()) {
                labels.add("Result");
                return labels;
            }
            labels.add(common.get(2));
            if (GATEWAY.equals(kind)) {
                labels.add("Result");
            }
            labels.add(type.bLabel());
            return labels;
        }

        private String noteOf(final String label) {
            return switch (label) {
                case "Acting user", "Operator" -> "Who did it.";
                case "Source address", "Client address" -> "Where from.";
                case "Result" -> "ok or denied (success or failure in JSON).";
                default -> "As chapter 3 says.";
            };
        }

        // The example laid out for reading, its identifier removed: not a record of the feed.
        private String pretty(final DocType type) {
            final Values values = docValues(kind, type);
            if (FLEET.equals(kind)) {
                final StringBuilder sb = new StringBuilder("    {\n      \"ts\": \"" + values.time() + "\",\n      "
                                                           + "\"op\": \"" + type.code() + "\",\n      \"actor\": "
                                                           + "{ \"name\": \"" + values.user() + "\", \"ip\": \""
                                                           + values.ip() + "\" }");
                if (!type.isSignIn()) {
                    sb.append(",\n      \"target\": { \"kind\": \"").append(snake(type.objectType()))
                            .append("\", \"id\": \"<redacted>\" },\n      \"detail\": { \"").append(type.bName())
                            .append("\": \"").append(values.b()).append("\" }");
                }
                return sb.append("\n    }\n").toString();
            }
            final StringBuilder sb = new StringBuilder("    time  " + values.time() + "\n    host  "
                                                       + "gw01.pellinor.example\n");
            for (final String pair : gatewayBody(type, values).split(" ")) {
                final String[] kv = pair.split("=", 2);
                sb.append("    ").append(String.format(Locale.ROOT, "%-16s", kv[0])).append("= ").append("obj"
                        .equals(kv[0])
                        ? "<redacted>"
                        : kv[1]).append('\n');
            }
            return sb.toString();
        }

        // The example with numbered call-outs under it, the feed's envelope left out: not a record of the feed.
        private String annotated(final DocType type, final List<String> labels) {
            final Values values = docValues(kind, type);
            final String body = FLEET.equals(kind)
                    ? line(kind, type, values).replaceFirst("\"ts\":\"[^\"]+\",", "")
                    : gatewayBody(type, values);
            final StringBuilder marks = new StringBuilder();
            final StringBuilder said = new StringBuilder("    (1) the event");
            for (int i = 0; i <= labels.size(); i++) {
                marks.append(String.format(Locale.ROOT, "%-12s", "(" + (i + 1) + ")"));
                if (i > 0) {
                    said.append("   (").append(i + 1).append(") ").append(labels.get(i - 1));
                }
            }
            return "    " + body + "\n    " + marks.toString().stripTrailing() + "\n" + said + "\n";
        }
    }

    // An Orbis guide: the record layout in a chapter of its own, the messages by area in tables, every message's
    // long text in another chapter (what its variable data holds; a raw record for some), two messages added in an
    // appendix under IDs written with a space, a chapter of system log messages that are not audit messages.
    private static final class OrbisManual {

        private static final Map<String, String> MEANINGS = Map.ofEntries(
                Map.entry("field", "the name of the field changed"),
                Map.entry("old_value", "the field's value before the change"),
                Map.entry("locked_by", "the user who locked it"),
                Map.entry("released_for", "the step it was released for"),
                Map.entry("approver", "the user who approved it"),
                Map.entry("reason", "the reason given"),
                Map.entry("archived_by", "the user who archived it"),
                Map.entry("archive", "the archive's name"),
                Map.entry("copy", "the key of the copy"),
                Map.entry("file", "the file written"),
                Map.entry("source", "where it was imported from"),
                Map.entry("start_time", "when it is to start"),
                Map.entry("return_code", "the return code"),
                Map.entry("cancelled_by", "the user who cancelled it"),
                Map.entry("auth_object", "the authorisation object checked"),
                Map.entry("target_client", "the client it was transported to"),
                Map.entry("change_number", "the change document's number"),
                Map.entry("printer", "the output device"),
                Map.entry("records", "how many records were changed"),
                Map.entry("assignee", "the user or group"),
                Map.entry("reset_by", "the user who reset it"));

        private final List<DocType> types;
        private final Filler filler;

        OrbisManual(final SeededRandom rng, final List<DocType> types) {
            this.types = types;
            this.filler = new Filler(rng, "Orbis", "QZ%03d", List.of("application server", "enqueue server",
                    "message server", "spool work process", "batch scheduler", "gateway service",
                    "database interface", "transport controller", "audit writer", "update task",
                    "dialog dispatcher", "RFC listener"), ORBIS_AREAS);
        }

        String render(final int target) {
            final StringBuilder messages = new StringBuilder("## 5. Audit messages by area\n\n"
                                                             + "The messages are grouped by area, the second letter "
                                                             + "of their ID. Each message's text says what its "
                                                             + "variable data holds (chapter 3).\n\n");
            final List<String> chapters = new ArrayList<>(new LinkedHashSet<>(types.stream()
                    .map(DocType::chapter)
                    .toList()));
            for (int a = 0; a < chapters.size(); a++) {
                final String chapter = chapters.get(a);
                final List<DocType> inArea = types.stream()
                        .filter(type -> chapter.equals(type.chapter()) && type.docName().equals(type.code()))
                        .toList();
                final String letters = inArea.getFirst().code().substring(0, 2);
                messages.append("### 5.").append(a + 1).append(' ').append("Sign-in".equals(chapter)
                        ? "Sign-in messages (" + letters + ")"
                        : "Area " + letters + ": " + chapter).append("\n\n").append(filler.paragraph(2))
                        .append("| Message | Class | Severity | Text |\n| --- | --- | --- | --- |\n");
                inArea.forEach(type -> messages.append("| ").append(type.code()).append(" | ")
                        .append(classOf(type)).append(" | ").append(severityOf(type)).append(" | ")
                        .append(type.title()).append(" |\n"));
                messages.append('\n');
            }
            // Every message's long text, in a chapter of its own: what its variable data holds, how the system
            // responds, what to do; a raw record for some.
            final StringBuilder longTexts = new StringBuilder("## 6. Message long texts\n\nEach message's long text "
                                                              + "says what its variable data holds. The messages are "
                                                              + "in the order of chapter 5.\n\n");
            int j = 1;
            for (final DocType type : types) {
                if (!type.docName().equals(type.code())) {
                    continue;
                }
                longTexts.append("### 6.").append(j++).append(' ').append(type.code()).append(": ")
                        .append(type.title()).append("\n\n**Diagnosis.** ").append(meaning(type))
                        .append("\n\n**System response.** The record is written to the security audit log in audit ")
                        .append("class ").append(classOf(type)).append(", severity ").append(severityOf(type))
                        .append(".\n\n**What to do.** ").append(filler.sentence()).append("\n\n");
                if (type.layout() == MESSAGE_SECTION) {
                    longTexts.append("Example record:\n\n    ").append(line(ORBIS, type, docValues(ORBIS, type)))
                            .append("\n\n");
                }
            }
            final StringBuilder added = new StringBuilder("## Appendix A. Messages added in release 3.4\n\n"
                                                          + "These messages are written from kernel patch level 7 "
                                                          + "on. Chapter 5's tables list them from the next "
                                                          + "edition.\n\n");
            types.stream().filter(type -> !type.docName().equals(type.code())).forEach(type -> added
                    .append("#### Message ").append(type.docName()).append("\n\nText: ").append(type.title())
                    .append(". Audit class ").append(classOf(type)).append(", severity ").append(severityOf(type))
                    .append(". ").append(meaning(type)).append("\n\n"));
            final String layout = layout();
            final int fixed = messages.length() + longTexts.length() + added.length() + layout.length();
            final int rest = Math.max(0, target - fixed);

            final StringBuilder sb = new StringBuilder("# Quillon Orbis 3.4: Security Audit Log and System "
                                                       + "Administration Guide\n\nQuillon Systems plc, document "
                                                       + "QS-ORB-34-SAL, release 2.\n\n## Contents\n\n"
                                                       + "1. About this guide\n2. Installing and upgrading Orbis\n"
                                                       + "3. Audit record layout\n4. Configuring the security "
                                                       + "audit log\n5. Audit messages by area\n6. Message long "
                                                       + "texts\n7. Profile parameter reference\n8. RFC and API "
                                                       + "interfaces\n9. Troubleshooting\n10. System log messages\n"
                                                       + "Appendix A. "
                                                       + "Messages added in release 3.4\nAppendix B. Glossary\n\n");
            sb.append("## 1. About this guide\n\n").append(filler.paragraph(4)).append("The security audit log "
                    + "records who did what in which client. Chapter 3 gives the layout of its records; chapter 5 "
                    + "lists every message, area by area.\n\n");
            sb.append(filler.install("## 2. Installing and upgrading Orbis", rest * 12 / 100));
            sb.append(layout);
            sb.append(filler.configuration("## 4. Configuring the security audit log", rest * 14 / 100));
            sb.append(messages);
            sb.append(longTexts);
            sb.append(filler.configuration("## 7. Profile parameter reference", rest * 22 / 100));
            sb.append(filler.api("## 8. RFC and API interfaces", rest * 22 / 100));
            sb.append(filler.troubleshooting("## 9. Troubleshooting", rest * 14 / 100));
            sb.append(filler.errors("## 10. System log messages", filler.codePrefix(), rest * 12 / 100));
            sb.append(added);
            sb.append(filler.glossary("## Appendix B. Glossary", rest * 4 / 100));
            return sb.toString();
        }

        // Chapter 3: the record's fields, apart from the messages that give the variable data its meaning.
        private String layout() {
            final DocType first = types.getFirst();
            return "## 3. Audit record layout\n\nEach audit record is one line of six fields separated by a "
                   + "vertical bar (|), always in this order:\n\n| Position | Field | What it holds |\n"
                   + "| --- | --- | --- |\n| 1 | Time | When, UTC, ISO 8601 with a Z. |\n"
                   + "| 2 | Client | The client the user worked in. |\n| 3 | User | The user's logon name. |\n"
                   + "| 4 | Terminal | The terminal or host the user worked from. |\n"
                   + "| 5 | Message ID | The message (chapter 5). |\n"
                   + "| 6 | Variable data | Up to three values, &A, &B and &C, joined by &. What each holds depends "
                   + "on the message: its text says (" + first.title() + "). |\n\nA value the message has none of "
                   + "is left empty, but both separators are always written. Example:\n\n    "
                   + line(ORBIS, first, docValues(ORBIS, first)) + "\n\n" + filler.paragraph(2);
        }

        private String meaning(final DocType type) {
            final StringBuilder sb = new StringBuilder();
            if (type.isSignIn()) {
                sb.append("&A is the logon type (DIALOG, RFC).");
            } else {
                sb.append("&A is the ").append(type.objectType().toLowerCase(Locale.ROOT)).append("'s key.");
            }
            if (type.bName() != null) {
                sb.append(" &B is ").append(MEANINGS.getOrDefault(type.bName(), type.bName())).append('.');
            }
            if (type.cName() != null) {
                sb.append(" &C is ").append(MEANINGS.getOrDefault(type.cName(), type.cName())).append('.');
            }
            return sb.toString();
        }

        private static String classOf(final DocType type) {
            return switch (type.detail()) {
                case AUTHENTICATE -> "Logon";
                case VIEW -> "Display";
                default -> "Change";
            };
        }

        private static String severityOf(final DocType type) {
            return List.of("Low", "Medium", "High").get(type.index() % 3);
        }
    }

    /// A long manual and what a case takes from it.
    ///
    /// @param kind                The generator.
    /// @param types               Every event type the manual documents, in its order.
    /// @param docs                The manual's text.
    /// @param sample              The sample's records.
    /// @param beyond              The feed's records beyond the sample.
    /// @param rules               The reference mapping's rules.
    /// @param pairs               The reference mapping's pairs (a key=value kind's), or null.
    /// @param documentedSpellings The two sampled event types as documented under another spelling.
    /// @param alignment           The documented step's alignment.
    /// @param expected            The case's expectations made from the manual.
    /// @param expectedCatalogue   The case's catalogue checks made from the manual.
    /// @param sampled             The event types the sample has.
    /// @param heldBack            The kept-unseen event types with a record held back.
    /// @param beyondType          The event type found only beyond the sample.
    record Manual(String kind,
                  List<DocType> types,
                  String docs,
                  String sample,
                  String beyond,
                  List<Map<String, Object>> rules,
                  List<Map<String, Object>> pairs,
                  List<Map<String, Object>> documentedSpellings,
                  Map<String, Object> alignment,
                  Map<String, Object> expected,
                  Map<String, Object> expectedCatalogue,
                  List<DocType> sampled,
                  List<DocType> heldBack,
                  DocType beyondType) {

    }

    /// An event type the manual documents.
    ///
    /// @param index       Its place in the manual's list.
    /// @param code        Its logged value.
    /// @param docName     Its name in the documentation (the logged value but for two, spelt otherwise).
    /// @param typeId      The reference's TypeId.
    /// @param title       Its title (an Orbis message's text).
    /// @param description What happened.
    /// @param detail      Its action element.
    /// @param action      A sign-in's Authenticate action, else null.
    /// @param objectType  What it is done to, or null for a sign-in.
    /// @param prefix      Its objects' identifiers' prefix, or null.
    /// @param bName       The Data name of its own field (an Orbis message's &B), or null.
    /// @param bLabel      That field's label.
    /// @param cName       The Data name of an Orbis message's &C, or null.
    /// @param cLabel      That field's label.
    /// @param chapter     The chapter (module, area) documenting it.
    /// @param layout      How its section is laid out.
    record DocType(int index,
                   String code,
                   String docName,
                   String typeId,
                   String title,
                   String description,
                   String detail,
                   String action,
                   String objectType,
                   String prefix,
                   String bName,
                   String bLabel,
                   String cName,
                   String cLabel,
                   String chapter,
                   int layout) {

        /// @return True for a sign-in event type.
        boolean isSignIn() {
            return action != null;
        }

        /// @param name The documentation's spelling.
        /// @return This event type documented under that spelling.
        DocType respelt(final String name) {
            return new DocType(index, code, name, typeId, title, description, detail, action, objectType, prefix,
                    bName, bLabel, cName, cLabel, chapter, layout);
        }
    }

    // The fields a kind's records are read as, its label lookup and its pairs.
    private record Roles(String code,
                         String codeName,
                         String user,
                         String ip,
                         String object,
                         String ownPrefix,
                         String c,
                         Map<String, String> labels,
                         List<Map<String, Object>> pairs) {

    }

    private record Values(String time, String user, String ip, String id, String b, String c, String terminal) {

    }

    private record Verb(String typeVerb, String past, String imperative, String detail) {

    }

    private record Subject(String name, String key, String label, String prefix, String format) {

    }

    private record Message(String verb, String detail, String text, String bName, String cName) {

    }
}
