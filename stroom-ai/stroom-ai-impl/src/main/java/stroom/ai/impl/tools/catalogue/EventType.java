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

package stroom.ai.impl.tools.catalogue;

import stroom.ai.impl.tools.generation.ModelReader;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/// One event type of a source's catalogue: what type of event it is, what it means, how a record of it is
/// recognised, and where that knowledge came from.
///
/// @param typeId         `type_id`: Verb-Object (`Update-Password`), unique in the build; null until given (see
///                       [TypeIds#defaultTypeId(EventType)]).
/// @param title          A short title (`Password change`), unique in the build.
/// @param description    What happened, as a reader is told it.
/// @param eventDetail    `event_detail`: the event-logging action element (`Update`, `Network/Permit`).
/// @param action         Its Action, or null.
/// @param success        Its outcome (a field, or a fixed value), or null.
/// @param actor          The field naming who acted, or null.
/// @param affected       The field naming what was acted on, or null.
/// @param affectedAs     `affected_as`: what that is under the action element (`User`), or null.
/// @param recognisedBy   `recognised_by`: the ways a record of it is told; empty only for a sole event type.
/// @param drop           True when its records are dropped (the user's word only).
/// @param basis          `draft`, `agent_knowledge`, `documentation` or `user_confirmed`.
/// @param confidence     `high`, `medium` or `low` (medium and low proposed only with a doubt); where not given, high,
///                       or medium when a doubt is given.
/// @param oneTypeBecause `one_type_because`: why records that look like several event types are one, or null.
/// @param status         `proposed` or `confirmed`.
/// @param doubt          Optional: why the agent is unsure of it (a medium or low confidence's reason), said to the
///                       user where the event type is worth a look; null when none was given.
/// @param placements     `placements`: the fields (or constants) its records' events type below the action element
///                       ([Placement]); empty when none are given. `affected` and `affected_as` are one more,
///                       read as such ([#allPlacements()]).
/// @param timelineRole   `timeline_role`: what it means to an activity timeline ([TimelineRole]'s names), or null
///                       when not settled ([TimelineRoles]).
/// @param timelineRoleFrom `timeline_role_from`: [TimelineRoles#FROM_SCHEMA] (filled in from its element and Action)
///                       , [TimelineRoles#FROM_GIVEN] (the user's answer) or [TimelineRoles#FROM_PROPOSED] (the
///                       agent's, not yet accepted); null with no role.
/// @param timelinePeriod `timeline_period` and `timeline_period_key`: the kind of period a `period_start` or
///                       `period_end` role starts or ends, and the key its ends are paired by where not the kind's
///                       default ([TimelinePeriod]); null for any other role.
/// @param keptAsData     `kept_as_data`: the fields its records keep as Data, each with why (the agent accounts for
///                       each Data field, placed or kept as Data with a reason, a first-class answer); empty when none
///                       are given.
public record EventType(String typeId,
                        String title,
                        String description,
                        String eventDetail,
                        String action,
                        String success,
                        String actor,
                        String affected,
                        String affectedAs,
                        List<Way> recognisedBy,
                        boolean drop,
                        String basis,
                        String confidence,
                        String oneTypeBecause,
                        String status,
                        String doubt,
                        List<Placement> placements,
                        String timelineRole,
                        String timelineRoleFrom,
                        TimelinePeriod timelinePeriod,
                        Map<String, String> keptAsData) {

    /// The seed's, from the draft's rules: never the user's until the user confirms it.
    public static final String DRAFT = "draft";
    /// From the agent's own knowledge of the product.
    public static final String AGENT_KNOWLEDGE = "agent_knowledge";
    /// From the vendor's documentation.
    public static final String DOCUMENTATION = "documentation";
    /// Named by the user in the chat: like a documented one, searched for in the whole feed when the sample has no
    /// record of it ([#searchedFor]). Needs no documentation kept.
    public static final String USER_NAMED = "user_named";
    /// The user's: confirmed (or amended, or dropped) in the user's form.
    public static final String USER_CONFIRMED = "user_confirmed";
    /// Read back from the XSLT of an existing pipeline a build started from: its TypeId kept as that pipeline writes
    /// it, Verb-Object or not, so the new version's Events keep it.
    public static final String EXISTING_PIPELINE = "existing_pipeline";
    /// The key of where an event type comes from.
    public static final String BASIS = "basis";
    /// The bases an event type may have.
    public static final List<String> BASES = List.of(DRAFT, AGENT_KNOWLEDGE, DOCUMENTATION, USER_NAMED,
            USER_CONFIRMED, EXISTING_PIPELINE);
    /// The confidence of an event type the agent has no doubt of.
    public static final String HIGH = "high";
    /// The confidence of an event type the agent has some doubt of: proposed only with a doubt saying why.
    public static final String MEDIUM = "medium";
    /// The confidence of an event type the agent has much doubt of: proposed only with a doubt saying why.
    public static final String LOW = "low";
    /// The confidences an event type may have.
    public static final List<String> CONFIDENCES = List.of(HIGH, MEDIUM, LOW);
    /// Proposed, not yet confirmed.
    public static final String PROPOSED = "proposed";
    /// Confirmed by the user.
    public static final String CONFIRMED = "confirmed";
    /// The statuses an event type (and the catch-all) may have.
    public static final List<String> STATUSES = List.of(PROPOSED, CONFIRMED);
    /// The key of its placements.
    public static final String PLACEMENTS = "placements";
    /// The key of the fields it keeps as Data, each with why.
    public static final String KEPT_AS_DATA = "kept_as_data";

    /// The key of its timeline role.
    public static final String TIMELINE_ROLE = "timeline_role";
    /// The key of where its timeline role came from.
    public static final String TIMELINE_ROLE_FROM = "timeline_role_from";
    /// The key of the kind of period its timeline role starts or ends.
    public static final String TIMELINE_PERIOD = "timeline_period";
    /// The key of the key its period's ends are paired by.
    public static final String TIMELINE_PERIOD_KEY = "timeline_period_key";
    /// The keys an event type may have, as [#toJson()] writes them.
    public static final List<String> KEYS = List.of("type_id", "title", "description", "event_detail", "action",
            "success", "actor", "affected", "affected_as", "recognised_by", "drop", BASIS, "confidence",
            "one_type_because", "status", "doubt", PLACEMENTS, TIMELINE_ROLE, TIMELINE_ROLE_FROM, TIMELINE_PERIOD,
            TIMELINE_PERIOD_KEY, KEPT_AS_DATA);
    /// Where a timeline role may come from.
    public static final List<String> ROLE_FROMS = List.of(TimelineRoles.FROM_SCHEMA, TimelineRoles.FROM_GIVEN,
            TimelineRoles.FROM_PROPOSED);

    /// Fills in empty lists for null ones, null for a blank doubt, no role's source for no role, and no period for a
    /// role that isn't a period's (nor a period role with no kind).
    public EventType {
        recognisedBy = List.copyOf(Objects.requireNonNullElse(recognisedBy, List.of()));
        placements = List.copyOf(Objects.requireNonNullElse(placements, List.of()));
        keptAsData = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNullElse(keptAsData,
                Map.of())));
        doubt = doubt == null || doubt.isBlank()
                ? null
                : doubt.strip();
        timelineRole = TimelineRole.of(timelineRole).map(TimelineRole::label).orElse(null);
        timelineRoleFrom = timelineRole == null
                ? null
                : Objects.requireNonNullElse(timelineRoleFrom, TimelineRoles.FROM_GIVEN);
        final boolean periodRole = TimelineRole.of(timelineRole).map(TimelineRole::isPeriod).orElse(false);
        timelinePeriod = periodRole && timelinePeriod != null && timelinePeriod.kind() != null
                ? timelinePeriod
                : null;
    }

    /// @return A builder of an event type, every part at its default (null, false or empty).
    public static Builder builder() {
        return new Builder();
    }

    /// @return A builder holding this event type's parts, for one that differs from it in a few.
    public Builder copy() {
        return new Builder(this);
    }

    /// Reads one from JSON-like values, laxly (strings, booleans as words, defaults for what isn't given), every
    /// error collected.
    ///
    /// @param reader The reader, collecting the errors.
    /// @param input  The value given.
    /// @param loc    Where it is.
    /// @return It, or null (with the errors noted) if it doesn't read.
    public static EventType read(final ModelReader reader, final Object input, final List<Object> loc) {
        final ModelReader.Fields fields = reader.fields(input, loc, "EventType");
        if (fields == null) {
            return null;
        }
        final EventType eventType = new EventType(fields.optionalString("type_id"),
                fields.optionalString("title"),
                fields.optionalString("description"),
                fields.optionalString("event_detail"),
                fields.optionalString("action"),
                textOrNull(fields, "success"),
                fields.optionalString("actor"),
                fields.optionalString("affected"),
                fields.optionalString("affected_as"),
                fields.models("recognised_by", (value, at) -> Way.read(reader, value, at)),
                fields.bool("drop", false),
                basis(reader, fields),
                confidence(fields),
                fields.optionalString("one_type_because"),
                fields.literal("status", PROPOSED, STATUSES),
                fields.optionalString("doubt"),
                fields.models(PLACEMENTS, (value, at) -> Placement.read(reader, value, at)),
                role(fields),
                fields.optionalString(TIMELINE_ROLE) == null
                        ? null
                        : fields.literal(TIMELINE_ROLE_FROM, TimelineRoles.FROM_GIVEN, ROLE_FROMS),
                period(fields),
                keptAsData(fields));
        return fields.ok()
                ? eventType
                : null;
    }

    // Its confidence: high where none is given with no doubt, medium where a doubt is given with none (otherwise a
    // confidence never given reads as medium, and every plain one-to-one event type is shown to the user as doubtful).
    private static String confidence(final ModelReader.Fields fields) {
        final String doubt = fields.optionalString("doubt");
        return fields.literal("confidence", doubt == null || doubt.isBlank()
                ? HIGH
                : MEDIUM, CONFIDENCES);
    }

    /// @param basis A basis, or null.
    /// @return True if an event type of it with no record in the sample is put to the user to search the whole feed
    /// for: [#DOCUMENTATION] or [#USER_NAMED].
    public static boolean searchedFor(final String basis) {
        return DOCUMENTATION.equals(basis) || USER_NAMED.equals(basis);
    }

    /// @param confidence A confidence, or null.
    /// @return True if it is one that needs a doubt said with it: medium or low.
    public static boolean needsDoubt(final String confidence) {
        return MEDIUM.equals(confidence) || LOW.equals(confidence);
    }

    // Its timeline role, one of the roles' names, any case (a period role's text form, `period_start on_site`,
    // too); null where not given.
    private static String role(final ModelReader.Fields fields) {
        final String given = fields.optionalString(TIMELINE_ROLE);
        if (given == null) {
            return null;
        }
        final Optional<TimelinePeriod.RoleText> period = TimelinePeriod.parse(given);
        if (period.isPresent()) {
            return period.get().role().label();
        }
        return fields.literal(TIMELINE_ROLE, TimelineRole.ACTION.label(), TimelineRole.NAMES);
    }

    // Its period: `timeline_period` (and `timeline_period_key`), else the kind its role's text gives; a period role
    // with no kind refused.
    private static TimelinePeriod period(final ModelReader.Fields fields) {
        final String given = fields.optionalString(TIMELINE_ROLE);
        final Optional<TimelineRole> role = given == null
                ? Optional.empty()
                : TimelinePeriod.role(given).map(TimelinePeriod.RoleText::role)
                        .or(() -> TimelineRole.of(given));
        if (role.isEmpty() || !role.get().isPeriod()) {
            return null;
        }
        final TimelinePeriod fromText = TimelinePeriod.parse(given).map(TimelinePeriod.RoleText::period)
                .orElse(null);
        final String kind = TimelinePeriod.kindOf(fields.optionalString(TIMELINE_PERIOD));
        final String key = fields.optionalString(TIMELINE_PERIOD_KEY);
        if (kind == null && fromText == null) {
            fields.valueError("a " + role.get().label() + " role needs its " + TIMELINE_PERIOD + ": one of "
                              + String.join(", ", TimelinePeriod.KINDS) + ", or a kind of your own");
            return null;
        }
        return new TimelinePeriod(kind != null
                ? kind
                : fromText.kind(), key != null
                ? key
                : NullSafe.get(fromText, TimelinePeriod::key));
    }

    // Where it comes from, one of the bases, agent_knowledge when not given; any other value refused plainly with the
    // five and what each is for (a basis written as a note, "Exchange Online audit records with Operation Send",
    // refused with only "Input should be 'draft', 'agent_knowledge', ...", would take the agent two rounds).
    private static String basis(final ModelReader reader, final ModelReader.Fields fields) {
        if (!fields.input().containsKey(BASIS)) {
            return AGENT_KNOWLEDGE;
        }
        final Object given = fields.input().get(BASIS);
        if (given instanceof final String text && BASES.contains(text)) {
            return text;
        }
        reader.error(ModelReader.at(fields.loc(), BASIS), "basis_error", "'" + given + "' is no basis: a basis "
                + "says only where the event type comes from, and is one of " + basesSaid() + ". What the records "
                + "are goes in description, a doubt in doubt", given);
        return null;
    }

    /// @return The bases an event type may have, each with what it is for, in words: what a refusal of a basis says.
    public static String basesSaid() {
        return DRAFT + " (the draft's seed, as the evidence lists it), " + AGENT_KNOWLEDGE + " (what you know of the "
               + "product), " + DOCUMENTATION + " (the vendor's documentation), " + USER_NAMED + " (the user named "
               + "this type in the chat), " + USER_CONFIRMED + " (the user's, "
               + "given only by their form, or with a drop they asked for) or " + EXISTING_PIPELINE + " (read back "
               + "from a pipeline the build started from)";
    }

    // The fields kept as Data, each with why: an object of field names to reasons, every reason given.
    private static Map<String, String> keptAsData(final ModelReader.Fields fields) {
        final Object given = fields.input().get(KEPT_AS_DATA);
        if (given == null) {
            return Map.of();
        }
        if (!(given instanceof final Map<?, ?> map)) {
            fields.valueError(KEPT_AS_DATA + " is an object of each field kept as Data and why, e.g. {\"<field>\": "
                              + "\"<why no element means it>\"}");
            return Map.of();
        }
        final Map<String, String> out = new LinkedHashMap<>();
        map.forEach((field, why) -> {
            final String reason = why == null
                    ? ""
                    : String.valueOf(why).strip();
            if (reason.isEmpty()) {
                fields.valueError(KEPT_AS_DATA + " '" + field + "' needs why it is kept as Data");
            } else {
                out.put(String.valueOf(field).strip(), reason);
            }
        });
        return out;
    }

    // An outcome may be given as a boolean (true, false) or a field's name: read as its text.
    private static String textOrNull(final ModelReader.Fields fields, final String key) {
        final Object given = fields.input().get(key);
        return given instanceof final Boolean bool
                ? String.valueOf(bool)
                : fields.optionalString(key);
    }

    /// @return It as JSON, in the catalogue's key order: every key, null ones too, but `doubt`, `placements`,
    /// `timeline_role` (with `timeline_role_from`) and `kept_as_data`, which are optional and given only when there
    /// are.
    public Map<String, Object> toJson() {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("type_id", typeId);
        out.put("title", title);
        out.put("description", description);
        out.put("event_detail", eventDetail);
        out.put("action", action);
        out.put("success", success);
        out.put("actor", actor);
        out.put("affected", affected);
        out.put("affected_as", affectedAs);
        out.put("recognised_by", recognisedBy.stream().map(Way::toJson).toList());
        out.put("drop", drop);
        out.put("basis", basis);
        out.put("confidence", confidence);
        out.put("one_type_because", oneTypeBecause);
        out.put("status", status);
        if (doubt != null) {
            out.put("doubt", doubt);
        }
        if (!placements.isEmpty()) {
            out.put(PLACEMENTS, placements.stream().map(Placement::entry).toList());
        }
        if (timelineRole != null) {
            out.put(TIMELINE_ROLE, timelineRole);
            out.put(TIMELINE_ROLE_FROM, timelineRoleFrom);
        }
        if (timelinePeriod != null) {
            out.put(TIMELINE_PERIOD, timelinePeriod.kind());
            if (timelinePeriod.key() != null) {
                out.put(TIMELINE_PERIOD_KEY, timelinePeriod.key());
            }
        }
        if (!keptAsData.isEmpty()) {
            out.put(KEPT_AS_DATA, new LinkedHashMap<>(keptAsData));
        }
        return out;
    }

    /// @return It confirmed by the user, in the user's form: the seed's (basis draft) becomes the user's; one from
    /// documentation or the agent's knowledge keeps its basis.
    public EventType confirmedByUser() {
        return copy()
                .basis(DRAFT.equals(basis)
                        ? USER_CONFIRMED
                        : basis)
                .status(CONFIRMED)
                .build();
    }

    /// @return It dropped by the user, in the user's form: its records left untranslated, on the user's word.
    public EventType droppedByUser() {
        return copy()
                .drop(true)
                .basis(USER_CONFIRMED)
                .status(CONFIRMED)
                .build();
    }

    /// @return It confirmed.
    public boolean confirmed() {
        return CONFIRMED.equals(status);
    }

    /// @return It read back from an existing pipeline a build starts from, proposed for the user to confirm as any
    /// proposal is, its TypeId kept as the pipeline writes it.
    public EventType readBack() {
        return copy()
                .basis(EXISTING_PIPELINE)
                .status(PROPOSED)
                .build();
    }

    /// @param typeId Its new TypeId.
    /// @return It with that TypeId.
    public EventType withTypeId(final String typeId) {
        return copy()
                .typeId(typeId)
                .build();
    }

    /// @param description Its new description.
    /// @return It with that description (the vendor's, from the documentation, say).
    public EventType withDescription(final String description) {
        return copy()
                .description(description)
                .build();
    }

    /// @param affectedAs Its new `affected_as`.
    /// @return It with that `affected_as` (written out to its leaf, say).
    public EventType withAffectedAs(final String affectedAs) {
        return copy()
                .affectedAs(affectedAs)
                .build();
    }

    /// @param ways Its new ways of being recognised.
    /// @return It recognised by those ways.
    public EventType withRecognisedBy(final List<Way> ways) {
        return copy()
                .recognisedBy(ways)
                .build();
    }

    /// @param role The role's name, or null for none.
    /// @param from Where it came from ([TimelineRoles#FROM_SCHEMA] or [TimelineRoles#FROM_GIVEN]), or null.
    /// @return It with that timeline role, its period kept (where the role is a period's).
    public EventType withTimelineRole(final String role, final String from) {
        return withTimelineRole(role, from, timelinePeriod);
    }

    /// @param role   The role's name, or null for none.
    /// @param from   Where it came from ([TimelineRoles#FROM_SCHEMA] or [TimelineRoles#FROM_GIVEN]), or null.
    /// @param period Its period, for a period role; else null.
    /// @return It with that timeline role and period.
    public EventType withTimelineRole(final String role, final String from, final TimelinePeriod period) {
        return copy()
                .timelineRole(role)
                .timelineRoleFrom(from)
                .timelinePeriod(period)
                .build();
    }

    /// Its placements, with what `affected` and `affected_as` say (the catalogue's form before placements, kept for
    /// catalogues written then) as one more, last, unless a placement already writes that path.
    ///
    /// @return Its placements, `affected`'s included.
    public List<Placement> allPlacements() {
        if (affected == null || affected.isBlank() || affectedAs == null || affectedAs.isBlank()) {
            return placements;
        }
        final Placement implied = Placement.affected(affected.strip(), affectedAs.strip());
        if (placements.stream().anyMatch(placement -> placement.path().equals(implied.path()))) {
            return placements;
        }
        final List<Placement> out = new ArrayList<>(placements);
        out.add(implied);
        return List.copyOf(out);
    }

    /// Builds an [EventType], each part at its default (null, false or empty) until given.
    public static final class Builder {

        private String typeId;
        private String title;
        private String description;
        private String eventDetail;
        private String action;
        private String success;
        private String actor;
        private String affected;
        private String affectedAs;
        private List<Way> recognisedBy = List.of();
        private boolean drop = false;
        private String basis;
        private String confidence;
        private String oneTypeBecause;
        private String status;
        private String doubt;
        private List<Placement> placements = List.of();
        private String timelineRole;
        private String timelineRoleFrom;
        private TimelinePeriod timelinePeriod;
        private Map<String, String> keptAsData = Map.of();

        private Builder() {
        }

        private Builder(final EventType eventType) {
            this.typeId = eventType.typeId;
            this.title = eventType.title;
            this.description = eventType.description;
            this.eventDetail = eventType.eventDetail;
            this.action = eventType.action;
            this.success = eventType.success;
            this.actor = eventType.actor;
            this.affected = eventType.affected;
            this.affectedAs = eventType.affectedAs;
            this.recognisedBy = eventType.recognisedBy;
            this.drop = eventType.drop;
            this.basis = eventType.basis;
            this.confidence = eventType.confidence;
            this.oneTypeBecause = eventType.oneTypeBecause;
            this.status = eventType.status;
            this.doubt = eventType.doubt;
            this.placements = eventType.placements;
            this.timelineRole = eventType.timelineRole;
            this.timelineRoleFrom = eventType.timelineRoleFrom;
            this.timelinePeriod = eventType.timelinePeriod;
            this.keptAsData = eventType.keptAsData;
        }

        /// @param typeId Its TypeId, or null.
        /// @return This builder.
        public Builder typeId(final String typeId) {
            this.typeId = typeId;
            return this;
        }

        /// @param title Its title.
        /// @return This builder.
        public Builder title(final String title) {
            this.title = title;
            return this;
        }

        /// @param description What happened.
        /// @return This builder.
        public Builder description(final String description) {
            this.description = description;
            return this;
        }

        /// @param eventDetail Its action element.
        /// @return This builder.
        public Builder eventDetail(final String eventDetail) {
            this.eventDetail = eventDetail;
            return this;
        }

        /// @param action Its Action, or null.
        /// @return This builder.
        public Builder action(final String action) {
            this.action = action;
            return this;
        }

        /// @param success Its outcome, or null.
        /// @return This builder.
        public Builder success(final String success) {
            this.success = success;
            return this;
        }

        /// @param actor Who acted, or null.
        /// @return This builder.
        public Builder actor(final String actor) {
            this.actor = actor;
            return this;
        }

        /// @param affected What was acted on, or null.
        /// @return This builder.
        public Builder affected(final String affected) {
            this.affected = affected;
            return this;
        }

        /// @param affectedAs What that is under the action element, or null.
        /// @return This builder.
        public Builder affectedAs(final String affectedAs) {
            this.affectedAs = affectedAs;
            return this;
        }

        /// @param recognisedBy The ways a record of it is told.
        /// @return This builder.
        public Builder recognisedBy(final List<Way> recognisedBy) {
            this.recognisedBy = recognisedBy;
            return this;
        }

        /// @param drop True when its records are dropped.
        /// @return This builder.
        public Builder drop(final boolean drop) {
            this.drop = drop;
            return this;
        }

        /// @param basis Where it came from.
        /// @return This builder.
        public Builder basis(final String basis) {
            this.basis = basis;
            return this;
        }

        /// @param confidence `high`, `medium` or `low`.
        /// @return This builder.
        public Builder confidence(final String confidence) {
            this.confidence = confidence;
            return this;
        }

        /// @param oneTypeBecause Why records that look like several event types are one, or null.
        /// @return This builder.
        public Builder oneTypeBecause(final String oneTypeBecause) {
            this.oneTypeBecause = oneTypeBecause;
            return this;
        }

        /// @param status `proposed` or `confirmed`.
        /// @return This builder.
        public Builder status(final String status) {
            this.status = status;
            return this;
        }

        /// @param doubt Why the agent is unsure of it, or null.
        /// @return This builder.
        public Builder doubt(final String doubt) {
            this.doubt = doubt;
            return this;
        }

        /// @param placements Its placements.
        /// @return This builder.
        public Builder placements(final List<Placement> placements) {
            this.placements = placements;
            return this;
        }

        /// @param timelineRole Its timeline role, or null.
        /// @return This builder.
        public Builder timelineRole(final String timelineRole) {
            this.timelineRole = timelineRole;
            return this;
        }

        /// @param timelineRoleFrom Where its timeline role came from, or null.
        /// @return This builder.
        public Builder timelineRoleFrom(final String timelineRoleFrom) {
            this.timelineRoleFrom = timelineRoleFrom;
            return this;
        }

        /// @param timelinePeriod Its period, for a period role; else null.
        /// @return This builder.
        public Builder timelinePeriod(final TimelinePeriod timelinePeriod) {
            this.timelinePeriod = timelinePeriod;
            return this;
        }

        /// @param keptAsData The fields it keeps as Data, each with why.
        /// @return This builder.
        public Builder keptAsData(final Map<String, String> keptAsData) {
            this.keptAsData = keptAsData;
            return this;
        }

        /// @return The event type built, normalised as the record's constructor normalises.
        public EventType build() {
            return new EventType(typeId, title, description, eventDetail, action, success, actor, affected, affectedAs,
                    recognisedBy, drop, basis, confidence, oneTypeBecause, status, doubt, placements, timelineRole,
                    timelineRoleFrom, timelinePeriod, keptAsData);
        }
    }
}
