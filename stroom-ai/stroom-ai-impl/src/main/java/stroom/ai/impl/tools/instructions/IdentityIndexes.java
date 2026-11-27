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

package stroom.ai.impl.tools.instructions;

import stroom.docref.DocRef;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/// Finds the index an `- identity:` line ([IdentityLine]) refers to, among those the user can use, and resolves the
/// line to one ([#resolve]): by its uuid where it has one (the uuid winning where the name is stale, said), else by
/// its name (none, or several, a problem whose fix is the uuid); its type, where written, narrowing the search; its
/// fields checked against the index's.
@FunctionalInterface
public interface IdentityIndexes {

    /// Finds none.
    IdentityIndexes NONE = (type, nameOrUuid) -> List.of();

    /// @param type       Stroom's type ([IdentityLine#ELASTIC] or [IdentityLine#LUCENE]), or null for either.
    /// @param nameOrUuid A uuid, or a name.
    /// @return The indexes of the type the user can use with that uuid, or that name; each with its fields.
    List<Candidate> find(String type, String nameOrUuid);

    /// Resolves a line to its index.
    ///
    /// @param line    The line.
    /// @param indexes Finds the indexes.
    /// @return The index, or the problem with its fix; with what to say (a stale name) and the line to offer (written
    /// in full) where it should be.
    static Resolved resolve(final IdentityLine line, final IdentityIndexes indexes) {
        final List<String> notes = new ArrayList<>();
        final String kind = line.type() == null
                ? "index"
                : IdentityLine.shown(line.type());
        Candidate found = null;
        if (line.uuid() != null) {
            final List<Candidate> byUuid = indexes.find(line.type(), line.uuid()).stream()
                    .filter(one -> line.uuid().equalsIgnoreCase(one.uuid()))
                    .toList();
            if (byUuid.isEmpty()) {
                final List<Candidate> named = line.name() == null
                        ? List.of()
                        : indexes.find(line.type(), line.name());
                return Resolved.problem("No " + kind + " with the uuid " + line.uuid() + " can be used by you",
                        named.size() == 1
                                ? "refer to " + line.name() + " by its uuid: '" + line.written(named.getFirst().type(),
                                named.getFirst().name(), named.getFirst().uuid()) + "'"
                                : "give the uuid of an index you can use (its type, name and {uuid})");
            }
            found = byUuid.getFirst();
            if (line.name() != null && !line.name().equalsIgnoreCase(found.name())) {
                notes.add("The uuid " + found.uuid() + " wins: the index is now named " + found.name() + ", not "
                          + line.name());
            }
        } else {
            final List<Candidate> named = indexes.find(line.type(), line.name());
            if (named.isEmpty()) {
                return Resolved.problem("No " + kind + " named " + line.name() + " can be used by you",
                        "refer to it by its type and uuid, e.g. '- identity: Elastic Index " + line.name()
                        + " {<uuid>}, ...'");
            }
            if (named.size() > 1) {
                return Resolved.problem(named.size() + " indexes are named " + line.name() + " ("
                                        + String.join("; ", named.stream()
                        .map(one -> IdentityLine.reference(one.type(), one.name(), one.uuid()))
                        .toList()) + ")", "refer to the one meant by its uuid, e.g. '"
                                                                       + line.written(named.getFirst().type(),
                        named.getFirst().name(), named.getFirst().uuid()) + "'");
            }
            found = named.getFirst();
        }
        final List<String> missing = missingFields(line, found.fields());
        if (!missing.isEmpty()) {
            return Resolved.problem(IdentityLine.reference(found.type(), found.name(), found.uuid()) + " has no field "
                                    + String.join(", ", missing), "write the fields as its mapping names them");
        }
        final String full = line.written(found.type(), found.name(), found.uuid());
        final boolean offer = line.type() == null || line.uuid() == null || !notes.isEmpty();
        return new Resolved(found, null, null, notes, offer
                ? full
                : null);
    }

    /// @param line   The line.
    /// @param fields The index's fields; empty where they aren't known (none is then missing).
    /// @return The line's fields the index doesn't have: a field, or the people array, which may be a field holding
    /// others.
    static List<String> missingFields(final IdentityLine line, final Set<String> fields) {
        final List<String> out = new ArrayList<>();
        if (NullSafe.isEmptyCollection(fields)) {
            return out;
        }
        final List<String> wanted = new ArrayList<>(line.paths());
        NullSafe.consume(line.peopleArray(), wanted::add);
        for (final String field : wanted) {
            if (!fields.contains(field) && fields.stream().noneMatch(one -> one.startsWith(field + "."))) {
                out.add(field);
            }
        }
        return out;
    }


    // --------------------------------------------------------------------------------


    /// An index an identity line may refer to.
    ///
    /// @param type   Stroom's type of it.
    /// @param name   Its name.
    /// @param uuid   Its uuid.
    /// @param fields Its fields; empty where they aren't known.
    record Candidate(String type, String name, String uuid, Set<String> fields) {

        /// Copies the set.
        public Candidate {
            fields = Set.copyOf(NullSafe.set(fields));
        }

        /// @return It as a document reference.
        public DocRef docRef() {
            return new DocRef(type, uuid, name);
        }
    }


    // --------------------------------------------------------------------------------


    /// A line resolved.
    ///
    /// @param index   The index, or null where the line can't be resolved.
    /// @param problem Why it can't be, or null.
    /// @param fix     How to fix that, or null.
    /// @param notes   What to say of it, e.g. a stale name.
    /// @param offered The line written in full (shown type, name, uuid) to offer in its place, or null where it is
    ///                written so already.
    record Resolved(Candidate index, String problem, String fix, List<String> notes, String offered) {

        /// Copies the list.
        public Resolved {
            notes = List.copyOf(NullSafe.list(notes));
        }

        static Resolved problem(final String problem, final String fix) {
            return new Resolved(null, problem, fix, List.of(), null);
        }

        /// @return True if it resolved to an index.
        public boolean resolved() {
            return index != null;
        }
    }
}
