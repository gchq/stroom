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

package stroom.ai.impl.tools.accounts;

import stroom.ai.api.ElasticDocumentPages;
import stroom.ai.api.ElasticEsql;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.instructions.AgentInstructions;
import stroom.ai.impl.tools.instructions.IdentityIndexes;
import stroom.ai.impl.tools.instructions.IdentityLine;
import stroom.ai.impl.tools.instructions.IndexFieldNames;
import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.query.DataSourceAccess;
import stroom.ai.impl.tools.query.IndexSearches;
import stroom.ai.impl.tools.timeline.TimelineFields;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.docref.DocRef;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.task.api.TaskTerminatedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// The identity source a call uses ([IdentityLine], decided by the user 2026-11-27): the call's own line (for the one
/// call), else the skill's (for its runs), else the AGENTS docs' where the activity indexes are (a fact of the site,
/// used unasked); resolved to its index and read ([IdentityReader]). Where no line names one, an index found to hold
/// a person id and an account (by the `## Fields` lines or the field conventions that apply to it, and no host: not
/// an activity index) is only offered, written in full, never used unasked ([#offer]), and only looked for when the
/// user asks (the call's `identity` given as [#FIND]; decided by the user 2026-11-27): no call scans the indexes
/// otherwise.
public class IdentitySources {

    /// The argument giving a call's own identity line, its text after `- identity:`.
    public static final String IDENTITY_ARG = "identity";
    /// The call's `identity` asking for an index to be looked for, to offer as the identity source.
    public static final String FIND = "find";
    /// The most indexes looked at for one to offer.
    public static final int MAX_SCANNED = 100;
    /// The longest a read may take where the call gives no limit.
    static final Duration DEFAULT_LIMIT = Duration.ofSeconds(60);

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IdentitySources.class);

    private final AgentInstructions agentInstructions;
    private final IndexFieldNames indexFieldNames;
    private final DataSourceAccess dataSourceAccess;
    private final Provider<ElasticDocumentPages> documentsProvider;
    private final Provider<ElasticEsql> esqlProvider;
    private final IndexSearches indexSearches;
    private final Provider<TimelineFields> timelineFieldsProvider;

    /// @param agentInstructions      The AGENTS docs' lines.
    /// @param indexFieldNames        Finds the index a line refers to.
    /// @param dataSourceAccess       Lists the indexes the user can use, for one to offer.
    /// @param documentsProvider      Reads an Elastic Index's documents.
    /// @param esqlProvider           Runs ES|QL on an Elastic Index.
    /// @param indexSearches          Searches a Lucene index through Stroom.
    /// @param timelineFieldsProvider Finds an index's person, user and host fields, for one to offer.
    @Inject
    public IdentitySources(final AgentInstructions agentInstructions,
                           final IndexFieldNames indexFieldNames,
                           final DataSourceAccess dataSourceAccess,
                           final Provider<ElasticDocumentPages> documentsProvider,
                           final Provider<ElasticEsql> esqlProvider,
                           final IndexSearches indexSearches,
                           final Provider<TimelineFields> timelineFieldsProvider) {
        this.agentInstructions = agentInstructions;
        this.indexFieldNames = indexFieldNames;
        this.dataSourceAccess = dataSourceAccess;
        this.documentsProvider = documentsProvider;
        this.esqlProvider = esqlProvider;
        this.indexSearches = indexSearches;
        this.timelineFieldsProvider = timelineFieldsProvider;
    }

    /// The line in force.
    ///
    /// @param context  The call.
    /// @param given    The call's own line (its text after `- identity:`, or the whole line), or null.
    /// @param skill    The skill's `## Accounts` section, or null.
    /// @param skillAs  Where the skill's section is, as a result names it, e.g. "the skill 'Leavers'".
    /// @param sources  The activity indexes read, in order: the first whose AGENTS docs name one gives it.
    /// @return The line, or empty if none names one.
    /// @throws WorkspaceException if the call's own line can't be read.
    public Optional<IdentityLine> line(final ToolCallContext context,
                                       final String given,
                                       final String skill,
                                       final String skillAs,
                                       final List<DocRef> sources) {
        if (NullSafe.isNonBlankString(given) && !finding(given)) {
            final String text = given.strip().startsWith("-")
                    ? given.strip()
                    : "- " + IdentityLine.KEY + ": " + given.strip();
            final String why = IdentityLine.problem(text);
            if (why != null || !IdentityLine.isIdentity(text)) {
                throw new WorkspaceException(IDENTITY_ARG + ": " + NullSafe.nonBlankStringElse(why, "'" + given
                        + "' isn't an identity line") + ". Write it as an ## Accounts line is written: <type> <name> "
                                             + "{<uuid>}, person <field>, accounts <field>.");
            }
            return IdentityLine.parse(text, "this call");
        }
        final Optional<IdentityLine> skills = IdentityLine.first(skill, skillAs);
        if (skills.isPresent()) {
            return skills;
        }
        for (final DocRef source : NullSafe.list(sources)) {
            final Optional<IdentityLine> docs = agentInstructions.identityRuled(context.session(), source);
            if (docs.isPresent()) {
                return docs;
            }
        }
        return Optional.empty();
    }

    /// Resolves the line and reads it.
    ///
    /// @param context  The call.
    /// @param line     The line.
    /// @param accounts The accounts whose people to read, or null for everyone.
    /// @param before   The period's end, or null.
    /// @return What was read, or why nothing was: never fails, but for a stop.
    public Found read(final ToolCallContext context,
                      final IdentityLine line,
                      final Collection<String> accounts,
                      final Instant before) {
        final IdentityIndexes.Resolved resolved = IdentityIndexes.resolve(line, indexFieldNames.identityIndexes());
        final List<String> notes = new ArrayList<>(resolved.notes());
        if (!resolved.resolved()) {
            notes.add(line.cited() + ": " + resolved.problem() + " (" + resolved.fix() + "), so no identity source "
                      + "was read.");
            return new Found(null, notes, null);
        }
        final IdentityReader reader = new IdentityReader(documentsProvider.get(), esqlProvider.get(),
                (index, expression, fields, max) -> lucene(context, index, expression, fields, max));
        try {
            context.progress().report("Reading the identity source " + resolved.index().name());
            final Identity identity = reader.read(line, resolved.index(), accounts, before,
                    ToolDeadline.remaining().orElse(DEFAULT_LIMIT), context.stopped());
            notes.addAll(identity.notes());
            if (accounts != null && identity.personOf(accounts).isEmpty()) {
                notes.add(identity.describe() + " holds none of " + String.join(", ", accounts.stream().limit(5)
                        .toList()) + " (as one person's): their other accounts are told by the other lines.");
            }
            return new Found(identity, notes, resolved.offered());
        } catch (final TaskTerminatedException e) {
            throw e;
        } catch (final ElasticDocumentPages.Refusal | ElasticEsql.Refusal e) {
            if (context.stopped().getAsBoolean()) {
                throw new TaskTerminatedException();
            }
            notes.add(line.cited() + " couldn't be read: " + e.getMessage() + ".");
            return new Found(null, notes, resolved.offered());
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read the identity source {}", line.text()), e);
            notes.add(line.cited() + " couldn't be read: " + NullSafe.nonBlankStringElse(e.getMessage(),
                    e.getClass().getSimpleName()) + ".");
            return new Found(null, notes, resolved.offered());
        }
    }

    /// @param given The call's `identity`, or null.
    /// @return True if it asks for an index to be looked for to offer ([#FIND], any case), not a line.
    public static boolean finding(final String given) {
        return FIND.equalsIgnoreCase(NullSafe.trim(given));
    }

    /// An index to offer as the identity source where no line names one, looked for only when the user asks
    /// ([#finding]): not one of the activity indexes, holding a
    /// person field and a user field (by the `## Fields` lines or the field conventions that apply to it) and no
    /// host field (not an activity index). Only offered: never read unasked.
    ///
    /// @param context The call.
    /// @param sources The activity indexes read.
    /// @return The line written in full for each found, at most a few.
    public List<String> offer(final ToolCallContext context, final List<DocRef> sources) {
        final List<String> out = new ArrayList<>();
        try {
            final Set<String> read = new HashSet<>();
            NullSafe.list(sources).forEach(source -> read.add(source.getUuid()));
            int scanned = 0;
            for (final DocRef index : dataSourceAccess.listUsable()) {
                if (scanned >= MAX_SCANNED || out.size() >= 3) {
                    break;
                }
                if (read.contains(index.getUuid()) || !(IdentityLine.ELASTIC.equals(index.getType())
                                                        || IdentityLine.LUCENE.equals(index.getType()))) {
                    continue;
                }
                scanned++;
                ToolDeadline.checkStop();
                NullSafe.consume(offered(context, index), out::add);
            }
        } catch (final TaskTerminatedException e) {
            throw e;
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to look for an identity source to offer", e);
        }
        return out;
    }

    // The line for an index holding a person and a user field and no host field, or null.
    private String offered(final ToolCallContext context, final DocRef index) {
        final Set<String> fields = indexFieldNames.fields(index);
        final TimelineFields timelineFields = timelineFieldsProvider.get();
        final Optional<TimelineFields.Found> person = timelineFields.find(context.session(), index,
                InstructionRules.PERSON_FIELD, List.of(), fields::contains);
        final Optional<TimelineFields.Found> user = timelineFields.find(context.session(), index,
                InstructionRules.USER_FIELD, List.of(), fields::contains);
        final Optional<TimelineFields.Found> host = timelineFields.find(context.session(), index,
                InstructionRules.HOST_FIELD, List.of(), fields::contains);
        if (person.isEmpty() || user.isEmpty() || host.isPresent()
            || person.get().field().equals(user.get().field())) {
            return null;
        }
        return "- " + IdentityLine.KEY + ": " + IdentityLine.reference(index.getType(), index.getName(),
                index.getUuid()) + ", person " + person.get().field() + ", accounts " + user.get().field();
    }

    // A Lucene index's rows, by Stroom's search: every row where the expression is null.
    private List<Map<String, String>> lucene(final ToolCallContext context,
                                             final DocRef index,
                                             final ExpressionOperator expression,
                                             final List<String> fields,
                                             final int max) {
        final ExpressionOperator query = expression != null
                ? expression
                : ExpressionOperator.builder().addTerm(fields.getFirst(), Condition.EQUALS, "*").build();
        final IndexSearches.Found found = indexSearches.search(context, new IndexSearches.Probe(index,
                "identity source", query, fields.stream().map(IndexSearches::column).toList(), max), max,
                "Reading the identity source " + index.getName());
        if (!found.errors().isEmpty() && found.rows().isEmpty()) {
            throw new IllegalStateException(String.join("; ", found.errors()));
        }
        LOGGER.debug(() -> LogUtil.message("Identity source {}: {} rows, complete {}, errors {}", index.getName(),
                found.rows().size(), found.complete(), found.errors()));
        return found.rows();
    }


    // --------------------------------------------------------------------------------


    /// Reads the identity source in force for some accounts: a person's own first, then theirs with the other
    /// accounts found, so an account another person holds is known to be theirs.
    @FunctionalInterface
    public interface Lookup {

        /// @param accounts The accounts whose people to read.
        /// @return What was read.
        Found read(Collection<String> accounts);
    }


    // --------------------------------------------------------------------------------


    /// What was read of an identity source.
    ///
    /// @param identity What it says, or null where it couldn't be read.
    /// @param notes    What to say of it (a stale name, why it couldn't be read, a read cut short).
    /// @param offered  Its line written in full (shown type, name, uuid) to offer in place of the one written, or
    ///                 null.
    public record Found(Identity identity, List<String> notes, String offered) {

        /// Nothing read: no line names a source.
        public static final Found NONE = new Found(null, List.of(), null);

        /// Copies the list.
        public Found {
            notes = List.copyOf(NullSafe.list(notes));
        }
    }
}
