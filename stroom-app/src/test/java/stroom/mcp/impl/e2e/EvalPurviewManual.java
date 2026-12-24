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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/// The evaluation set's long manual in the shape of a cloud suite's audit log reference (a case's
/// `manual: {kind: purview_jsonl, seed, pages, sampled}`, filled through [EvalManuals#fill]): an invented suite's
/// activity reference, a section a service area, each a table of friendly name, operation and description, with no
/// example records; the records' fields described in a second document of detailed properties, so the label lookup
/// is read across documents. Every name is invented; only the shape follows such references:
/// - friendly names that differ from the operations they name (Opened notebook for NotebookBind);
/// - operations shared by sections of different services, told apart only by the record's `Workload`, which the
///   activity tables never give;
/// - the documentation's own errors: a trailing full stop (`NewGroup.` for the logged `NewGroup`), spaces inside an
///   operation, a misspelling the records log too, two rows whose descriptions are swapped, two operations run
///   together in one cell;
/// - sections whose activities need a licence or setting the tenant lacks, never logged in its feed.
///
/// The sample holds a few dozen activities of a handful of services; one activity is found only beyond the sample;
/// six kept unseen have a record held back (one under a shared operation, one under a full-stopped name), each checked
/// through the finished translation, its TypeId among what it must hold.
final class EvalPurviewManual {

    /// The manual's kind.
    static final String KIND = "purview_jsonl";

    private static final String PRODUCT = "Corvane Workspace";
    private static final String DOMAIN = "corvane.example";
    private static final String ORGANISATION = "5f0c2a7e-91d3-4b6a-8c2e-0d4f7a1b9e63";
    private static final String DIRECTORY = "Directory";
    private static final List<String> USERS = List.of("alice", "bob", "carol", "dave", "erin", "frank", "grace",
            "heidi");
    private static final LocalDateTime DEC_1 = LocalDateTime.of(2026, 12, 1, 9, 0, 0);
    private static final LocalDateTime DEC_3 = LocalDateTime.of(2026, 12, 3, 11, 0, 0);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final String CREATE = "Create";
    private static final String DELETE = "Delete";
    private static final String VIEW = "View";
    private static final String UPDATE = "Update";
    private static final String AUTHENTICATE = "Authenticate";
    private static final String EVENT_DETAIL = "EventDetail/";
    private static final String JSON = "json.";
    // How many operations two services share, sections needing a licence, services the sample draws from.
    private static final int SHARED = 6;
    private static final int GATED = 8;
    private static final int SAMPLED_SERVICES = 5;
    // The RecordType of the sign-in section, and of the first of the others (one more each).
    private static final int SIGN_IN_RECORD_TYPE = 9;
    private static final int FIRST_RECORD_TYPE = 10;
    private static final Pattern DOUBLED = Pattern.compile("([a-z])\\1");
    // The manuals made, by their generator's arguments.
    private static final Map<String, Built> MADE = new ConcurrentHashMap<>();

    // The services (the records' Workload), each with the operation style its developers chose and, for some, a
    // property of its own.
    private static final List<Service> SERVICES = List.of(
            new Service(DIRECTORY, DIRECTORY, false, null, null),
            new Service("Mailstore", "Mail store", true, "MailboxOwnerUPN", "The mailbox's owner."),
            new Service("Library", "Team libraries", false, "SiteUrl", "The library's site."),
            new Service("Drive", "Personal drives", false, "SiteUrl", "The library's site."),
            new Service("Huddle", "Huddle chat", false, "ChannelName", "The chat channel."),
            new Service("Roster", "Roster", true, null, null),
            new Service("Survey", "Surveys", false, "SurveyTitle", "The survey's title."),
            new Service("Taskboard", "Task boards", false, "BoardName", "The board."),
            new Service("Notebook", "Notebooks", false, null, null),
            new Service("Broadcast", "Broadcasts", false, "EventTitle", "The broadcast's title."),
            new Service("Automate", "Automations", true, "FlowName", "The automation."),
            new Service("Appmaker", "App maker", true, "AppName", "The app."),
            new Service("Vault", "Records vault", true, null, null),
            new Service("Retention", "Retention", true, "PolicyName", "The retention policy."),
            new Service("Labels", "Sensitivity labels", true, "LabelName", "The label."),
            new Service("Discovery", "Case discovery", true, "CaseName", "The discovery case."),
            new Service("Insights", "Workplace insights", false, null, null),
            new Service("Bookings", "Bookings", false, "CalendarName", "The booking calendar."),
            new Service("Whiteboard", "Whiteboards", false, null, null),
            new Service("Kiosk", "Kiosk devices", true, "DeviceName", "The device."),
            new Service("Ledger", "Expense ledger", false, "CostCentre", "The cost centre."),
            new Service("Helpdesk", "Helpdesk", false, "TicketQueue", "The ticket queue."),
            new Service("Wiki", "Wiki", false, "SpaceKey", "The wiki space."),
            new Service("Gallery", "Media gallery", false, "AlbumName", "The album."));
    // The parts of a service a section covers: its name in the heading, and the object its activities act on.
    private static final List<List<String>> ASPECTS = List.of(
            List.of("file", "File"), List.of("folder", "Folder"), List.of("sharing", "SharingLink"),
            List.of("list", "List"), List.of("site administration", "Site"), List.of("permission", "Permission"),
            List.of("policy", "Policy"), List.of("message", "Message"), List.of("meeting", "Meeting"),
            List.of("channel", "Channel"), List.of("membership", "Group"), List.of("app", "App"),
            List.of("connector", "Connector"), List.of("report", "Report"), List.of("search", "Search"),
            List.of("export", "Export"), List.of("rule", "Rule"), List.of("role", "Role"),
            List.of("setting", "Setting"), List.of("template", "Template"));
    // The verbs: the cmdlet-style operation, the event-style one, the friendly name, the event detail.
    private static final List<Verb> VERBS = List.of(
            new Verb("New%s", "%sCreated", "Created %s", CREATE, "Create", ""),
            new Verb("Remove%s", "%sDeleted", "Deleted %s", DELETE, "Delete", ""),
            new Verb("Set%s", "%sModified", "Changed the settings of %s", UPDATE, "Change", "Settings"),
            new Verb("Get%s", "%sAccessed", "Viewed %s", VIEW, "View", ""),
            new Verb("%sBind", "%sOpened", "Opened %s", VIEW, "Open", ""),
            new Verb("Export%s", "%sDownloaded", "Downloaded %s", VIEW, "Download", ""),
            new Verb("Grant%sAccess", "%sSharingSet", "Gave someone access to %s", UPDATE, "Share", ""),
            new Verb("Restore%s", "%sRestored", "Brought back %s from the recycle bin", UPDATE, "Restore", ""),
            new Verb("Purge%s", "%sPurged", "Permanently removed %s", DELETE, "Purge", ""),
            new Verb("Move%s", "%sMoved", "Moved %s somewhere else", UPDATE, "Move", ""),
            new Verb("Copy%s", "%sCopied", "Made a copy of %s", CREATE, "Copy", ""),
            new Verb("Rename%s", "%sRenamed", "Gave %s a new name", UPDATE, "Rename", ""),
            new Verb("Add%sMember", "%sMemberAdded", "Added someone to %s", UPDATE, "Add", "Member"),
            new Verb("Remove%sMember", "%sMemberRemoved", "Took someone off %s", UPDATE, "Remove", "Member"));
    private static final List<String> GATES = List.of(
            "These activities are recorded only for organisations with Audit Advanced.",
            "Requires a paid plan: the activities below are not recorded on the free plan.",
            "Recorded only once the service's detailed auditing setting is turned on.");

    private EvalPurviewManual() {
        // Static only.
    }

    /// Fills a case from the generator: `source_docs` (the activity reference), `source_docs_more` (the detailed
    /// properties, a second document), `sample`, `beyond_sample`; the expected records, TypeIds, action elements,
    /// held-back records and catalogue checks (added to those the case gives); the reference's catalogue overlay
    /// (the two sampled activities documented under another spelling, as an agent proposes them), its documented
    /// alignment (the properties as labels; no examples, the manual has none) and its mapping's rules.
    ///
    /// @param evalCase The case, as its YAML reads; changed in place.
    @SuppressWarnings("unchecked")
    static void fill(final Map<String, Object> evalCase) {
        final Built built = generate((Map<String, Object>) evalCase.get(EvalManuals.KEY));
        evalCase.put("source_docs", built.activitiesDoc());
        final Map<String, Object> more = new LinkedHashMap<>();
        more.put("title", "Detailed properties");
        more.put("text", built.propertiesDoc());
        evalCase.put("source_docs_more", List.of(more));
        evalCase.put("sample", built.sample());
        evalCase.put("beyond_sample", built.beyond());

        final Map<String, Object> expected = mutable(evalCase.get("expected"));
        expected.putAll(expected(built));
        final Map<String, Object> catalogue = mutable(expected.get("catalogue"));
        catalogue.putAll(expectedCatalogue(built));
        expected.put("catalogue", catalogue);
        evalCase.put("expected", expected);

        final Map<String, Object> reference = mutable(evalCase.get("reference"));
        final Map<String, Object> overlay = new LinkedHashMap<>();
        overlay.put("basis", "documentation");
        overlay.put("event_types", documentedSpellings(built));
        reference.put("catalogue", overlay);
        ((List<Map<String, Object>>) overlay.get("event_types")).addAll(looseTypes(built));
        reference.put(CatalogueSteps.DOCUMENTED_ALIGNMENT, alignment());
        final Map<String, Object> mapping = mutable(reference.get("mapping"));
        mapping.put("events", rules(built.activities().stream()
                .filter(activity -> !built.loose().contains(activity))
                .toList()));
        reference.put("mapping", mapping);
        evalCase.put("reference", reference);
    }

    /// Makes the manual and everything a case takes from it, the same every time for the same arguments.
    ///
    /// @param spec The case's `manual`: `seed`, `pages` (of [EvalManuals#PAGE_CHARS] characters: the activity
    ///             reference's size, near enough) and `sampled` (how many activities the sample has).
    /// @return What was made.
    static Built generate(final Map<String, Object> spec) {
        final int seed = ((Number) spec.get("seed")).intValue();
        final int pages = ((Number) spec.get("pages")).intValue();
        final int sampledCount = ((Number) spec.get("sampled")).intValue();
        return MADE.computeIfAbsent(seed + "/" + pages + "/" + sampledCount, key -> make(seed, pages, sampledCount));
    }

    private static Built make(final int seed, final int pages, final int sampledCount) {
        final SeededRandom rng = new SeededRandom(seed);
        final List<Section> sections = sections(rng);
        final List<Activity> activities = new ArrayList<>();
        sections.forEach(section -> activities.addAll(section.activities()));

        // The first shared operation's two services: the sample draws from the first, never the second.
        final Activity sharedSampled = activities.stream().filter(Activity::shared).findFirst().orElseThrow();
        final Activity sharedUnseen = activities.stream()
                .filter(each -> each.shared() && each != sharedSampled
                                && each.operation().equals(sharedSampled.operation()))
                .findFirst()
                .orElseThrow();
        final List<String> services = new ArrayList<>(List.of(DIRECTORY, serviceOf(sharedSampled)));
        for (final int index : shuffled(rng, SERVICES.size())) {
            final String name = SERVICES.get(index).name();
            if (services.size() < SAMPLED_SERVICES && !services.contains(name)
                && !name.equals(serviceOf(sharedUnseen))) {
                services.add(name);
            }
        }
        // Sections needing a licence or setting: of services the sample doesn't draw from.
        final Map<Section, String> gates = new LinkedHashMap<>();
        for (final int index : shuffled(rng, sections.size())) {
            final Section section = sections.get(index);
            if (gates.size() < GATED && !services.contains(section.service().name())
                && section.activities().stream().noneMatch(Activity::shared)) {
                gates.put(section, GATES.get(gates.size() % GATES.size()));
            }
        }

        // The sample: the sign-in, the shared operation's first service, the rest drawn from the sampled services.
        final List<Activity> sampled = new ArrayList<>();
        sampled.add(activities.getFirst());
        sampled.add(sharedSampled);
        for (final int index : shuffled(rng, activities.size())) {
            final Activity activity = activities.get(index);
            if (sampled.size() < sampledCount && !sampled.contains(activity)
                && services.contains(serviceOf(activity)) && !activity.shared()) {
                sampled.add(activity);
            }
        }
        final List<Activity> unseen = new ArrayList<>();
        for (final int index : shuffled(rng, activities.size())) {
            final Activity activity = activities.get(index);
            if (!sampled.contains(activity) && !activity.isSignIn() && !gates.containsKey(activity.section())
                && !activity.shared()) {
                unseen.add(activity);
            }
        }

        // The documentation's errors. Two sampled activities documented under another spelling: a trailing full
        // stop, spaces inside.
        final List<Activity> plainSampled = sampled.stream()
                .filter(each -> !each.isSignIn() && !each.shared())
                .toList();
        final List<Activity> respelt = List.of(plainSampled.get(0), plainSampled.get(1));
        final Map<Activity, String> spelling = new LinkedHashMap<>();
        spelling.put(respelt.get(0), respelt.get(0).operation() + ".");
        spelling.put(respelt.get(1), spaced(respelt.get(1).operation()));
        // Unseen: three more full stops and three more spaced names (the first of each held back), a misspelling
        // the records log too (the activity found beyond the sample), two rows with swapped descriptions, two
        // operations run together.
        final List<Activity> stopped = List.of(unseen.get(0), unseen.get(2), unseen.get(4));
        final List<Activity> spacedOnes = List.of(unseen.get(1), unseen.get(3), unseen.get(5));
        stopped.forEach(each -> spelling.put(each, each.operation() + "."));
        spacedOnes.forEach(each -> spelling.put(each, spaced(each.operation())));
        final Activity misspeltFrom = unseen.get(6);
        final Activity beyondType = misspeltFrom.misspelt(misspelling(misspeltFrom.operation()));
        replace(activities, misspeltFrom, beyondType);
        final Set<Activity> taken = new LinkedHashSet<>(spelling.keySet());
        taken.add(misspeltFrom);
        final List<Activity> swapped = adjacentPair(unseen, taken);
        taken.addAll(swapped);
        final List<Activity> together = adjacentPair(unseen, taken);
        taken.addAll(together);
        final Activity plain = unseen.stream()
                .filter(each -> !taken.contains(each))
                .findFirst()
                .orElseThrow();
        final List<Activity> heldBack = List.of(sharedUnseen, stopped.getFirst(), spacedOnes.getFirst(),
                swapped.getFirst(), together.get(1), plain);
        // A second shared operation's two services, neither sampled, given no Workload by the reference: kept from
        // the documentation, unverified, and never recognised by the operation alone.
        final String looseOperation = activities.stream()
                .filter(each -> each.shared() && !each.operation().equals(sharedSampled.operation()))
                .findFirst()
                .orElseThrow()
                .operation();
        final List<Activity> loose = activities.stream()
                .filter(each -> each.shared() && each.operation().equals(looseOperation))
                .toList();

        final Errors errors = new Errors(Map.copyOf(spelling), Set.copyOf(swapped), together, gates);
        final String activitiesDoc = activitiesDoc(rng, sections, errors, pages * EvalManuals.PAGE_CHARS);
        final List<String> sampleLines = sampleLines(sampled);
        return new Built(List.copyOf(sections), List.copyOf(activities), activitiesDoc, propertiesDoc(sections),
                String.join("\n", sampleLines) + "\n", beyondLines(beyondType, sampled), List.copyOf(sampled),
                heldBack, beyondType, respelt, errors, sampleLines.size(), loose);
    }

    // --------------------------------------------------------------------------------
    // The sections and their activities.

    // The services' sections, each of a few of the verbs on one aspect; an operation two services' sections would
    // both log is shared (up to [#SHARED] of them, one a section), else named with its service. Each operation has a
    // TypeId of its own: one another service's differently named operation already has is named with its service.
    private static List<Section> sections(final SeededRandom rng) {
        final List<Section> sections = new ArrayList<>();
        final List<Activity> all = new ArrayList<>();
        final Map<String, Activity> byOperation = new LinkedHashMap<>();
        // The sections with a shared operation already: one each, so the shared operations spread.
        final Set<Section> sharing = new LinkedHashSet<>();
        final Set<String> typeIds = new HashSet<>();
        sections.add(signInSection(all));
        int shared = 0;
        for (final Service service : SERVICES) {
            final int count = DIRECTORY.equals(service.name())
                    ? 2
                    : rng.randint(3, 4);
            for (final int a : shuffled(rng, ASPECTS.size()).subList(0, count)) {
                final List<String> aspect = ASPECTS.get(a);
                final List<Activity> activities = new ArrayList<>();
                final Section section = new Section(sections.size(), service.friendly() + " " + aspect.get(0)
                                                                     + " activities", service,
                        FIRST_RECORD_TYPE + sections.size() - 1, service.name() + camel(aspect.get(0)) + "Operation",
                        aspect.get(1), activities);
                final List<Integer> verbs = shuffled(rng, VERBS.size()).subList(0, rng.randint(4, 12));
                for (final int v : verbs.stream().sorted().toList()) {
                    final Verb verb = VERBS.get(v);
                    String noun = aspect.get(1);
                    String operation = operation(service, verb, noun);
                    boolean isShared = false;
                    final Activity earlier = byOperation.get(operation);
                    if (earlier != null && shared < SHARED && !earlier.shared()
                        && earlier.section().service() != service && !sharing.contains(earlier.section())
                        && !sharing.contains(section)) {
                        isShared = true;
                        shared++;
                        sharing.add(earlier.section());
                        sharing.add(section);
                        final Activity marked = earlier.asShared();
                        replace(all, earlier, marked);
                        byOperation.put(operation, marked);
                        typeIds.remove(earlier.typeId());
                        typeIds.add(marked.typeId());
                    } else if (earlier != null) {
                        noun = service.name() + aspect.get(1);
                        operation = operation(service, verb, noun);
                    }
                    final String typeObject = !isShared && typeIds.contains(verb.typeVerb() + "-" + noun
                                                                            + verb.typeSuffix())
                            ? service.name() + noun + verb.typeSuffix()
                            : noun + verb.typeSuffix();
                    final String object = words(aspect.get(1));
                    final Activity activity = new Activity(all.size(), section, String.format(Locale.ROOT,
                            verb.friendly(), friendlyObject(rng, object)), operation, "A user " + pastOf(verb) + " "
                                                                                      + article(object) + " "
                                                                                      + object + " in "
                                                                                      + service.friendly() + ".",
                            verb.detail(), null, verb.typeVerb(), typeObject, isShared);
                    activities.add(activity);
                    all.add(activity);
                    typeIds.add(activity.typeId());
                    byOperation.putIfAbsent(operation, activity);
                }
                sections.add(section);
            }
        }
        if (shared < SHARED) {
            throw new IllegalStateException("Only " + shared + " shared operations drawn");
        }
        return sections;
    }

    private static String operation(final Service service, final Verb verb, final String noun) {
        return String.format(Locale.ROOT, service.cmdlets()
                ? verb.cmdlet()
                : verb.event(), noun);
    }

    // The directory's sign-in section, first: signed in, sign-in failed, signed out.
    private static Section signInSection(final List<Activity> all) {
        final List<Activity> activities = new ArrayList<>();
        final Section section = new Section(0, "Directory sign-in activities", SERVICES.getFirst(),
                SIGN_IN_RECORD_TYPE, "DirectorySignIn", null, activities);
        final List<List<String>> signIns = List.of(
                List.of("Signed in", "UserLoggedIn", "A user signed in to " + PRODUCT + ".", "Logon", "Logon"),
                List.of("Sign-in failed", "UserLoginFailed", "A user's sign-in was refused.", "Logon", "LogonFailed"),
                List.of("Signed out", "UserLoggedOut", "A user signed out.", "Logoff", "Logoff"));
        for (final List<String> signIn : signIns) {
            final Activity activity = new Activity(all.size(), section, signIn.get(0), signIn.get(1), signIn.get(2),
                    AUTHENTICATE, signIn.get(3), AUTHENTICATE, signIn.get(4), false);
            activities.add(activity);
            all.add(activity);
        }
        return section;
    }

    // Swaps an activity for another, in the list given and in its section's.
    private static void replace(final List<Activity> all, final Activity from, final Activity to) {
        final int at = all.indexOf(from);
        if (at >= 0) {
            all.set(at, to);
        }
        final List<Activity> own = from.section().activities();
        final int inSection = own.indexOf(from);
        if (inSection >= 0) {
            own.set(inSection, to);
        }
    }

    // Two unseen activities next to each other in one section, of the same event detail, neither taken.
    private static List<Activity> adjacentPair(final List<Activity> unseen, final Set<Activity> taken) {
        for (final Activity first : unseen) {
            final List<Activity> own = first.section().activities();
            final int at = own.indexOf(first);
            if (at >= 0 && at + 1 < own.size()) {
                final Activity second = own.get(at + 1);
                if (unseen.contains(second) && !taken.contains(first) && !taken.contains(second)
                    && first.detail().equals(second.detail())) {
                    return List.of(first, second);
                }
            }
        }
        throw new IllegalStateException("No two unseen activities side by side");
    }

    private static String serviceOf(final Activity activity) {
        return activity.section().service().name();
    }

    // --------------------------------------------------------------------------------
    // The records.

    // The sample: two records of each sampled activity (three of the first), in time order, users in turn.
    private static List<String> sampleLines(final List<Activity> sampled) {
        final List<Activity> drawn = new ArrayList<>(sampled);
        drawn.addAll(sampled);
        drawn.add(sampled.getFirst());
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < drawn.size(); n++) {
            lines.add(line(drawn.get(n), n, DEC_1.plusSeconds(37L * n), USERS.get(n % USERS.size())));
        }
        return lines;
    }

    // The feed beyond the sample: the activity found only there, twice, among records of sampled activities.
    private static String beyondLines(final Activity beyond, final List<Activity> sampled) {
        final LocalDateTime start = DEC_1.plusDays(1);
        return String.join("\n", List.of(
                line(sampled.get(1), 900, start, "bob"),
                line(beyond, 901, start.plusSeconds(70), "bob"),
                line(sampled.get(2), 902, start.plusSeconds(120), "carol"),
                line(beyond, 903, start.plusSeconds(210), "alice"))) + "\n";
    }

    /// A record as the feed logs it: one JSON object a line.
    ///
    /// @param activity Its activity.
    /// @param n        Its number, which its identifiers and values are made from.
    /// @param time     When.
    /// @param user     Who, by their short name.
    /// @return The record.
    static String line(final Activity activity, final int n, final LocalDateTime time, final String user) {
        final Section section = activity.section();
        final Service service = section.service();
        final int userIndex = Math.max(0, USERS.indexOf(user));
        final StringBuilder sb = new StringBuilder("{");
        sb.append(pair("CreationTime", TIME.format(time))).append(',');
        sb.append(pair("Id", String.format(Locale.ROOT, "%08x-%04x-4%03x-8000-%012x", 0x5a000000 + n,
                activity.index(), n % 4096, 0xc0de0000L + activity.index() * 1000L + n))).append(',');
        sb.append(pair("Operation", activity.operation())).append(',');
        sb.append(pair("OrganizationId", ORGANISATION)).append(',');
        sb.append("\"RecordType\":").append(section.recordType()).append(',');
        sb.append(pair("ResultStatus", "UserLoginFailed".equals(activity.operation())
                ? "Failed"
                : "Succeeded")).append(',');
        sb.append(pair("UserKey", String.format(Locale.ROOT, "1003%012X", 0xBFFD0000L + userIndex))).append(',');
        sb.append("\"UserType\":0,\"Version\":1,");
        sb.append(pair("Workload", service.name())).append(',');
        sb.append(pair("ClientIP", "10.60." + userIndex + "." + (10 + n % 200))).append(',');
        sb.append(pair("ObjectId", objectId(activity, n))).append(',');
        sb.append(pair("UserId", user + "@" + DOMAIN));
        if (service.extraKey() != null && !activity.isSignIn()) {
            sb.append(',').append(pair(service.extraKey(), extraValue(service, n)));
        }
        return sb.append('}').toString();
    }

    // The fields of an activity's records that tell its event type: its operation, RecordType and service.
    private static Map<String, Object> namedRecord(final Activity activity) {
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("Operation", activity.operation());
        record.put("RecordType", String.valueOf(activity.section().recordType()));
        record.put("Workload", activity.section().service().name());
        return record;
    }

    private static String pair(final String key, final String value) {
        return "\"" + key + "\":\"" + value + "\"";
    }

    // The object a record names: the activity's object and a number, or the portal for a sign-in.
    private static String objectId(final Activity activity, final int n) {
        return activity.isSignIn()
                ? "portal." + DOMAIN
                : activity.section().objectType().toLowerCase(Locale.ROOT) + "-" + (1_000 + activity.index() * 10
                                                                                     + n % 10);
    }

    private static String extraValue(final Service service, final int n) {
        return switch (service.extraKey()) {
            case "SiteUrl" -> "https://" + DOMAIN + "/sites/team" + (n % 9 + 1);
            case "MailboxOwnerUPN" -> USERS.get((n + 3) % USERS.size()) + "@" + DOMAIN;
            default -> service.extraKey().replaceAll("[a-z]", "").toLowerCase(Locale.ROOT) + "-" + (n % 20 + 1);
        };
    }

    // The held-back records: one each, never shown, checked through the finished translation.
    private static List<Map<String, Object>> heldBackEntries(final List<Activity> heldBack) {
        final List<Map<String, Object>> entries = new ArrayList<>();
        for (int i = 0; i < heldBack.size(); i++) {
            final Activity activity = heldBack.get(i);
            final String user = USERS.get((i + 4) % USERS.size());
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", activity.operation() + (activity.shared()
                    ? " (" + serviceOf(activity) + ")"
                    : ""));
            entry.put("records", line(activity, 500 + i, DEC_3.plusMinutes(i), user) + "\n");
            entry.put("events", 1);
            entry.put("forbidden_types", List.of("Unknown"));
            entry.put("schema_valid", true);
            entry.put("holds_values", List.of(user + "@" + DOMAIN, objectId(activity, 500 + i), activity.typeId()));
            entry.put("named_records", Map.of(activity.typeId(), namedRecord(activity)));
            entries.add(entry);
        }
        return entries;
    }

    // --------------------------------------------------------------------------------
    // The reference.

    // The reference mapping's rules: one an activity, recognised by its logged operation and, where two services
    // share it, by its Workload too.
    private static List<Map<String, Object>> rules(final List<Activity> activities) {
        final List<Map<String, Object>> rules = new ArrayList<>();
        for (final Activity activity : activities) {
            final List<Map<String, Object>> fields = new ArrayList<>();
            fields.add(entry("EventDetail/TypeId", "value", activity.typeId()));
            fields.add(entry("EventDetail/Description", "value", activity.description()));
            if (activity.isSignIn()) {
                fields.add(entry("EventDetail/Authenticate/Action", "value", activity.action()));
                fields.add(entry("EventDetail/Authenticate/User/Id", "field", JSON + "UserId"));
            } else {
                final String object = objectPath(activity.detail());
                fields.add(entry(EVENT_DETAIL + object + "Type", "value", activity.section().objectType()));
                fields.add(entry(EVENT_DETAIL + object + "Id", "field", JSON + "ObjectId"));
                final String data = EVENT_DETAIL + activity.detail() + "/Data";
                fields.add(data(data, "Operation", JSON + "Operation"));
                fields.add(data(data, "Workload", JSON + "Workload"));
                fields.add(data(data, "RecordType", JSON + "RecordType"));
                final String extra = activity.section().service().extraKey();
                if (extra != null) {
                    fields.add(data(data, extra, JSON + extra));
                }
            }
            final List<Map<String, Object>> when = new ArrayList<>();
            when.add(condition(JSON + "Operation", activity.operation()));
            if (activity.shared()) {
                when.add(condition(JSON + "Workload", serviceOf(activity)));
            }
            final Map<String, Object> rule = new LinkedHashMap<>();
            // The service named with each: friendly names repeat from service to service.
            rule.put("name", activity.friendly().toLowerCase(Locale.ROOT) + (activity.isSignIn()
                    ? ""
                    : " (" + activity.section().service().friendly().toLowerCase(Locale.ROOT) + ")"));
            rule.put("when", when);
            rule.put("fields", fields);
            rules.add(rule);
        }
        return rules;
    }

    // The two sampled activities documented under another spelling, as an agent proposes them from the activity
    // reference: under the documentation's name, recognised by it, never logged so.
    private static List<Map<String, Object>> documentedSpellings(final Built built) {
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final Activity activity : built.respelt()) {
            final String given = built.errors().spelling().get(activity);
            final String below = objectPath(activity.detail()).substring(activity.detail().length() + 1);
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("type_id", activity.detail() + "-Doc" + given.replaceAll("[^A-Za-z0-9]", ""));
            entry.put("title", given);
            entry.put("description", activity.description() + " (" + given + ", as the documentation names it)");
            entry.put("event_detail", activity.detail());
            entry.put("basis", "documentation");
            entry.put("confidence", "high");
            entry.put("placements", List.of(entry(below + "Type", "value", activity.section().objectType()),
                    entry(below + "Id", "field", JSON + "ObjectId")));
            final Map<String, Object> way = new LinkedHashMap<>();
            way.put("when", List.of(condition(JSON + "Operation", given)));
            way.put("names", List.of());
            entry.put("recognised_by", List.of(way));
            out.add(entry);
        }
        return out;
    }

    // The documented step's alignment as an agent gives it: the detailed properties as labels, each the record field
    // of its name; no examples, as the manual has none.
    private static Map<String, Object> alignment() {
        final List<Map<String, Object>> labels = new ArrayList<>();
        for (final String property : recordProperties()) {
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("label", property);
            entry.put("field", JSON + property);
            labels.add(entry);
        }
        final Map<String, Object> alignment = new LinkedHashMap<>();
        alignment.put("labels", labels);
        alignment.put("examples", List.of());
        return alignment;
    }

    /// @return Every property a record of the feed can hold, the common ones first.
    static List<String> recordProperties() {
        final List<String> properties = new ArrayList<>(List.of("CreationTime", "Id", "Operation", "OrganizationId",
                "RecordType", "ResultStatus", "UserKey", "UserType", "Version", "Workload", "ClientIP", "ObjectId",
                "UserId"));
        SERVICES.stream()
                .map(Service::extraKey)
                .filter(key -> key != null && !properties.contains(key))
                .forEach(properties::add);
        return properties;
    }

    private static Map<String, Object> expected(final Built built) {
        final Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("records", built.records());
        expected.put("type_ids", Map.of("min_distinct", built.sampled().size()));
        expected.put("event_types", built.sampled().stream().map(Activity::detail).distinct().sorted().toList());
        final List<Map<String, Object>> heldBack = new ArrayList<>(heldBackEntries(built.heldBack()));
        heldBack.add(looseHeldBack(built.loose()));
        expected.put("held_back", heldBack);
        return expected;
    }

    // The catalogue's checks: the held-back activities from the documentation only, the one found beyond the sample,
    // and each value named recognised by one event type (but the shared operation's, which two recognise, told
    // apart by the Workload).
    private static Map<String, Object> expectedCatalogue(final Built built) {
        final Map<String, Object> catalogue = new LinkedHashMap<>();
        catalogue.put("documentation_only", built.heldBack().stream().map(Activity::typeId).toList());
        // Each type named by its records' operation, RecordType and Workload, whatever the agent names it.
        final Map<String, Object> named = new LinkedHashMap<>();
        built.heldBack().forEach(activity -> named.put(activity.typeId(), namedRecord(activity)));
        named.put(built.beyondType().typeId(), namedRecord(built.beyondType()));
        built.loose().forEach(activity -> named.put(activity.typeId(), namedRecord(activity)));
        catalogue.put("named_records", named);
        catalogue.put("found_beyond_sample", List.of(built.beyondType().typeId()));
        final List<String> once = new ArrayList<>();
        built.respelt().forEach(activity -> once.add(activity.operation()));
        once.add(built.beyondType().operation());
        built.heldBack().stream()
                .filter(activity -> !activity.shared())
                .forEach(activity -> once.add(activity.operation()));
        catalogue.put("recognised_once", once);
        catalogue.put("shared_value_unverified", built.loose().stream().map(Activity::typeId).toList());
        return catalogue;
    }

    // A record of the first of the loose pair, held back: no rule recognises it by the shared operation alone, so it
    // is written as neither of the pair's TypeIds.
    private static Map<String, Object> looseHeldBack(final List<Activity> loose) {
        final Activity activity = loose.getFirst();
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("name", activity.operation() + " (" + serviceOf(activity) + ", no Workload given)");
        entry.put("records", line(activity, 600, DEC_3.plusMinutes(30), USERS.getFirst()) + "\n");
        entry.put("forbidden_type_ids", loose.stream().map(Activity::typeId).toList());
        return entry;
    }

    // The loose pair as an agent proposes them from the activity reference, given no Workload: each recognised by
    // the shared operation alone.
    private static List<Map<String, Object>> looseTypes(final Built built) {
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final Activity activity : built.loose()) {
            final String below = objectPath(activity.detail()).substring(activity.detail().length() + 1);
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("type_id", activity.typeId());
            entry.put("title", activity.friendly());
            entry.put("description", activity.description());
            entry.put("event_detail", activity.detail());
            entry.put("basis", "documentation");
            entry.put("confidence", "high");
            entry.put("placements", List.of(entry(below + "Type", "value", activity.section().objectType()),
                    entry(below + "Id", "field", JSON + "ObjectId")));
            final Map<String, Object> way = new LinkedHashMap<>();
            way.put("when", List.of(condition(JSON + "Operation", activity.operation())));
            way.put("names", List.of());
            entry.put("recognised_by", List.of(way));
            out.add(entry);
        }
        return out;
    }

    // --------------------------------------------------------------------------------
    // The documents.

    // The activity reference: an introduction, then a section a service area, each a short introduction (a note
    // where a licence or setting is needed) and its table of friendly name, operation and description; prose to the
    // size asked.
    private static String activitiesDoc(final SeededRandom rng,
                                        final List<Section> sections,
                                        final Errors errors,
                                        final int target) {
        final List<String> tables = sections.stream().map(section -> table(section, errors)).toList();
        final int tableChars = tables.stream().mapToInt(String::length).sum();
        final String title = "# " + PRODUCT + " audit log activities\n\n";
        final int proseBudget = Math.max(sections.size() * 200, target - tableChars - title.length());
        final int perSection = proseBudget * 85 / 100 / sections.size();
        final StringBuilder sb = new StringBuilder(title);
        sb.append(prose(rng, "the audit log", proseBudget * 10 / 100));
        sb.append("## Activities by service\n\nThe sections below list the activities each service records: the "
                  + "friendly name the audit log search shows, the operation the record holds, and what it means."
                  + "\n\n");
        for (int i = 0; i < sections.size(); i++) {
            final Section section = sections.get(i);
            sb.append("### ").append(section.heading()).append("\n\n");
            sb.append(prose(rng, section.service().friendly(), perSection));
            final String gate = errors.gates().get(section);
            if (gate != null) {
                sb.append("> **Note:** ").append(gate).append("\n\n");
            }
            sb.append(tables.get(i));
        }
        sb.append("## Searching the audit log\n\n").append(prose(rng, "the audit log search", proseBudget * 5 / 100));
        return sb.toString();
    }

    // A section's table, the documentation's errors written in.
    private static String table(final Section section, final Errors errors) {
        final StringBuilder sb = new StringBuilder("| Friendly name | Operation | Description |\n"
                                                   + "| --- | --- | --- |\n");
        for (final Activity activity : section.activities()) {
            final String operation = errors.spelling().getOrDefault(activity, activity.operation());
            final String description = errors.swapped().contains(activity)
                    ? section.activities().stream()
                            .filter(other -> other != activity && errors.swapped().contains(other))
                            .findFirst()
                            .orElseThrow()
                            .description()
                    : activity.description();
            if (errors.together().getFirst() == activity) {
                final Activity second = errors.together().get(1);
                sb.append("| ").append(activity.friendly()).append(" or ")
                        .append(second.friendly().substring(0, 1).toLowerCase(Locale.ROOT))
                        .append(second.friendly().substring(1)).append(" | ").append(activity.operation())
                        .append(second.operation()).append(" | ").append(description).append(' ')
                        .append(second.description()).append(" |\n");
            } else if (errors.together().get(1) != activity) {
                sb.append("| ").append(activity.friendly()).append(" | ").append(operation).append(" | ")
                        .append(description).append(" |\n");
            }
        }
        return sb.append('\n').toString();
    }

    // The detailed properties: every property with its meaning, the services' own, some the feed never holds, and
    // the RecordType values (a section's activities' record type each).
    private static String propertiesDoc(final List<Section> sections) {
        final StringBuilder sb = new StringBuilder("# " + PRODUCT + " audit log: detailed properties\n\n");
        sb.append("Every audit record holds the common properties below; some services add properties of their "
                  + "own. Property names are case-sensitive. Search results exported to a file give each record "
                  + "as one JSON object holding these properties.\n\n");
        sb.append("## Common properties\n\n| Property | Description |\n| --- | --- |\n");
        final Map<String, String> common = new LinkedHashMap<>();
        common.put("CreationTime", "The date and time in UTC when the user performed the activity, without a "
                                   + "time zone.");
        common.put("Id", "The unique identifier of the audit record.");
        common.put("Operation", "The name of the activity, as the activity tables give it under Operation.");
        common.put("OrganizationId", "The identifier of the organisation's tenant.");
        common.put("RecordType", "The kind of operation the record shows, as a number. See RecordType values.");
        common.put("ResultStatus", "Whether the activity succeeded: Succeeded, PartiallySucceeded or Failed.");
        common.put("UserKey", "An alternative identifier of the user in UserId.");
        common.put("UserType", "The kind of user who performed the activity. See UserType values.");
        common.put("Version", "The version of the record's layout.");
        common.put("Workload", "The service in which the activity happened.");
        common.put("ClientIP", "The IP address of the device the activity was performed from.");
        common.put("ObjectId", "The name or path of the object the activity acted on.");
        common.put("UserId", "The user who performed the activity, by their sign-in name.");
        common.put("AppAccessContext", "The context in which an application performed the activity, where one did.");
        common.put("ModifiedProperties", "For a change, each property changed with its old and new values.");
        common.forEach((name, meaning) -> sb.append("| ").append(name).append(" | ").append(meaning).append(" |\n"));
        sb.append("\n## Service properties\n\n| Property | Service | Description |\n| --- | --- | --- |\n");
        for (final Service service : SERVICES) {
            if (service.extraKey() != null) {
                sb.append("| ").append(service.extraKey()).append(" | ").append(service.friendly()).append(" | ")
                        .append(service.extraMeaning()).append(" |\n");
            }
        }
        sb.append("| DeviceProperties | Kiosk devices | The device's operating system and browser. |\n");
        sb.append("| Parameters | Mail store | The parameters an administrator's command was given. |\n");
        sb.append("\n## RecordType values\n\n| Value | Member name | Description |\n| --- | --- | --- |\n");
        for (final Section section : sections) {
            sb.append("| ").append(section.recordType()).append(" | ").append(section.recordTypeName())
                    .append(" | Events from ").append(section.heading().toLowerCase(Locale.ROOT)).append(". |\n");
        }
        sb.append("\n## UserType values\n\n| Value | Member name | Description |\n| --- | --- | --- |\n")
                .append("| 0 | Regular | A regular user. |\n")
                .append("| 2 | Admin | An administrator. |\n")
                .append("| 4 | System | A system account. |\n");
        return sb.toString();
    }

    // Prose about a subject to a budget of characters, a sentence at a time, four to a paragraph.
    private static String prose(final SeededRandom rng, final String subject, final int budget) {
        final List<String> paragraph = new ArrayList<>();
        final StringBuilder sb = new StringBuilder();
        while (sb.length() < budget) {
            final int n = rng.randint(2, 90);
            paragraph.add(switch (rng.randint(0, 9)) {
                case 0 -> "Activities in " + subject + " usually reach the audit log within " + n + " minutes, "
                          + "though some take up to a day.";
                case 1 -> "Records of " + subject + " are kept for " + (n + 90) + " days unless a retention "
                          + "policy keeps them longer.";
                case 2 -> "To search " + subject + ", choose the activities by their friendly names; the search "
                          + "matches the operations behind them.";
                case 3 -> "An administrator's activity in " + subject + " is recorded as any other user's, with "
                          + "the administrator as the user.";
                case 4 -> "Some activities in " + subject + " are recorded only when a user acts in the browser, "
                          + "not in the desktop app.";
                case 5 -> "Exported results give at most " + n + " thousand records a search; narrow the dates for "
                          + "more.";
                case 6 -> "Activities a service performs on its own behalf in " + subject + " are recorded under "
                          + "a system account.";
                case 7 -> "Where an activity in " + subject + " fails, the record says so in its result.";
                case 8 -> "Turning auditing off for " + subject + " stops new records; existing ones are kept.";
                default -> "The friendly names below are those of the search page; reports may word them "
                           + "differently.";
            });
            if (paragraph.size() == 4) {
                sb.append(String.join(" ", paragraph)).append("\n\n");
                paragraph.clear();
            }
        }
        if (!paragraph.isEmpty()) {
            sb.append(String.join(" ", paragraph)).append("\n\n");
        }
        return sb.toString();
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

    /// @param operation An operation, e.g. `SharingLinkCreated`.
    /// @return It with a space between its words, e.g. `Sharing Link Created`.
    static String spaced(final String operation) {
        return operation.replaceAll("(?<=[a-z])(?=[A-Z])", " ");
    }

    /// @param operation An operation.
    /// @return It misspelt, as its developers might: its first doubled letter written once, else the third and
    ///         fourth letters of its last word of four letters or more swapped (Group as Gruop).
    static String misspelling(final String operation) {
        final Matcher doubled = DOUBLED.matcher(operation);
        if (doubled.find()) {
            return operation.substring(0, doubled.start()) + operation.substring(doubled.start() + 1);
        }
        final List<String> words = List.of(spaced(operation).split(" "));
        int start = operation.length();
        for (int i = words.size() - 1; i >= 0; i--) {
            start -= words.get(i).length();
            if (words.get(i).length() >= 4) {
                return operation.substring(0, start + 2) + operation.charAt(start + 3) + operation.charAt(start + 2)
                       + operation.substring(start + 4);
            }
        }
        throw new IllegalArgumentException("No word to misspell in " + operation);
    }

    // "SharingLink" -> "sharing link".
    private static String words(final String noun) {
        return spaced(noun).toLowerCase(Locale.ROOT);
    }

    // How the search page names an activity's object: the plain words, with an article, or as an item.
    private static String friendlyObject(final SeededRandom rng, final String object) {
        return switch (rng.randint(0, 2)) {
            case 0 -> object;
            case 1 -> article(object) + " " + object;
            default -> object + " item";
        };
    }

    // "Changed the settings of %s" -> "changed the settings of".
    private static String pastOf(final Verb verb) {
        final String friendly = verb.friendly();
        return friendly.substring(0, 1).toLowerCase(Locale.ROOT) + friendly.substring(1, friendly.indexOf(" %s"));
    }

    private static String article(final String noun) {
        return "aeiou".indexOf(noun.charAt(0)) >= 0
                ? "an"
                : "a";
    }

    // "site administration" -> "SiteAdministration".
    private static String camel(final String words) {
        final StringBuilder sb = new StringBuilder();
        for (final String word : words.split(" ")) {
            sb.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return sb.toString();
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

    // --------------------------------------------------------------------------------

    /// What the generator made.
    ///
    /// @param sections      The activity reference's sections, in order.
    /// @param activities    Every activity documented (each of the two run together its own), in order.
    /// @param activitiesDoc The activity reference.
    /// @param propertiesDoc The detailed properties, the second document.
    /// @param sample        The sample's records.
    /// @param beyond        The records beyond the sample.
    /// @param sampled       The activities the sample holds.
    /// @param heldBack      The activities kept unseen with a record held back.
    /// @param beyondType    The activity found only beyond the sample.
    /// @param respelt       The two sampled activities documented under another spelling.
    /// @param errors        The documentation's errors.
    /// @param records       How many records the sample holds.
    record Built(List<Section> sections,
                 List<Activity> activities,
                 String activitiesDoc,
                 String propertiesDoc,
                 String sample,
                 String beyond,
                 List<Activity> sampled,
                 List<Activity> heldBack,
                 Activity beyondType,
                 List<Activity> respelt,
                 Errors errors,
                 int records,
                 List<Activity> loose) {

    }

    /// The documentation's errors.
    ///
    /// @param spelling Each activity documented under another spelling (a full stop, spaces), with that spelling.
    /// @param swapped  The two activities whose rows give each other's descriptions.
    /// @param together The two activities run together in one row.
    /// @param gates    The sections needing a licence or setting the tenant lacks, with what each needs.
    record Errors(Map<Activity, String> spelling,
                  Set<Activity> swapped,
                  List<Activity> together,
                  Map<Section, String> gates) {

    }

    /// A section of the activity reference. Equal only to itself: its activities refer back to it.
    ///
    /// @param index          Its place.
    /// @param heading        Its heading.
    /// @param service        The service whose activities it lists.
    /// @param recordType     The RecordType its activities' records hold.
    /// @param recordTypeName The RecordType's member name.
    /// @param objectType     The object its activities act on (null for sign-ins).
    /// @param activities     Its activities, in its table's order.
    record Section(int index,
                   String heading,
                   Service service,
                   int recordType,
                   String recordTypeName,
                   String objectType,
                   List<Activity> activities) {

        @Override
        public boolean equals(final Object other) {
            return this == other;
        }

        @Override
        public int hashCode() {
            return index;
        }

        @Override
        public String toString() {
            return heading;
        }
    }

    /// An activity.
    ///
    /// @param index       Its place among all.
    /// @param section     Its section.
    /// @param friendly    Its friendly name.
    /// @param operation   The operation its records log.
    /// @param description What it means.
    /// @param detail      Its event detail (action element).
    /// @param action      The Authenticate action, for a sign-in.
    /// @param typeVerb    Its TypeId's verb.
    /// @param typeObject  Its TypeId's object (its service's name put before it where the operation is shared).
    /// @param shared      Whether another service's section documents the same operation.
    record Activity(int index,
                    Section section,
                    String friendly,
                    String operation,
                    String description,
                    String detail,
                    String action,
                    String typeVerb,
                    String typeObject,
                    boolean shared) {

        /// @return Whether it is a sign-in.
        boolean isSignIn() {
            return AUTHENTICATE.equals(detail);
        }

        /// @return Its TypeId, Verb-Object: its object named with its service where another service shares the
        ///         operation.
        String typeId() {
            return typeVerb + "-" + (shared
                    ? section.service().name()
                    : "") + typeObject;
        }

        // It, shared.
        private Activity asShared() {
            return new Activity(index, section, friendly, operation, description, detail, action, typeVerb,
                    typeObject, true);
        }

        // It, logged under a misspelling.
        private Activity misspelt(final String spelt) {
            return new Activity(index, section, friendly, spelt, description, detail, action, typeVerb, typeObject,
                    shared);
        }
    }

    /// A service: the records' Workload.
    ///
    /// @param name         Its name, as the records log it.
    /// @param friendly     Its name in the documentation.
    /// @param cmdlets      Whether its operations are named as commands (NewGroup) rather than events
    ///                     (GroupCreated).
    /// @param extraKey     The property only its records hold, or null.
    /// @param extraMeaning What that property holds.
    record Service(String name,
                   String friendly,
                   boolean cmdlets,
                   String extraKey,
                   String extraMeaning) {

    }

    private record Verb(String cmdlet,
                        String event,
                        String friendly,
                        String detail,
                        String typeVerb,
                        String typeSuffix) {

    }
}
