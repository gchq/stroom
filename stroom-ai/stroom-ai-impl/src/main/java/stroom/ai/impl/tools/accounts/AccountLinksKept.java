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

import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/// The links between a person's accounts kept for the chat (decided by the user 2026-11-27): those the user
/// confirmed or rejected, and those the evidence made (behaviour, an elevation), so the chat's later calls (a
/// timeline of another period, `compare_activity`) read them too. Kept for the chat only, never as per-person lines
/// of an AGENTS doc, which at scale would be a directory in a document; a shape several follow is offered as a rule
/// instead ([AccountLinking#offers]).
public final class AccountLinksKept {

    /// The file the chat's links are kept in.
    public static final String FILE = "/outputs/accounts/links.json";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AccountLinksKept.class);
    private static final String LINKS = "links";

    private AccountLinksKept() {
        // Static only.
    }

    /// @param workspace The chat's workspace, or null.
    /// @return The links kept in the chat; none if it has none, or they can't be read.
    public static Kept read(final SessionWorkspace workspace) {
        final WorkspacePath path = WorkspacePath.parse(FILE);
        if (workspace == null || workspace.find(path).isEmpty()) {
            return Kept.NONE;
        }
        try {
            final Object json = JsonUtil.readValue(String.join("\n", workspace.readLines(path, 0,
                    Integer.MAX_VALUE)), Map.class);
            final List<Entry> entries = new ArrayList<>();
            if (json instanceof final Map<?, ?> map && map.get(LINKS) instanceof final List<?> list) {
                for (final Object item : list) {
                    if (item instanceof final Map<?, ?> one) {
                        entry(one).ifPresent(entries::add);
                    }
                }
            }
            return new Kept(entries);
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to read the chat's account links", e);
            return Kept.NONE;
        }
    }

    /// Keeps links for the chat, each replacing one kept before of the same two accounts.
    ///
    /// @param workspace The chat's workspace, or null (nothing kept).
    /// @param entries   The links.
    public static void keep(final SessionWorkspace workspace, final Collection<Entry> entries) {
        if (workspace == null || NullSafe.isEmptyCollection(entries)) {
            return;
        }
        final List<Entry> all = new ArrayList<>(read(workspace).entries());
        for (final Entry entry : entries) {
            // A user's answer is never replaced by the evidence's.
            final boolean answered = all.stream().anyMatch(old -> old.same(entry) && old.by() == By.USER);
            if (entry.by() == By.EVIDENCE && answered) {
                continue;
            }
            all.removeIf(old -> old.same(entry));
            all.add(entry);
        }
        final List<Map<String, Object>> json = new ArrayList<>();
        for (final Entry entry : all) {
            final Map<String, Object> one = new LinkedHashMap<>();
            one.put("account", entry.account());
            one.put("to", entry.to());
            one.put("linked", entry.linked());
            one.put("by", entry.by().name().toLowerCase(Locale.ROOT));
            NullSafe.consume(entry.why(), why -> one.put("why", why));
            json.add(one);
        }
        try {
            workspace.write(WorkspacePath.parse(FILE), JsonUtil.writeValueAsString(Map.of(LINKS, json), true),
                    null);
        } catch (final RuntimeException e) {
            // Not kept: a later call finds them again, or asks again.
            LOGGER.debug("Unable to keep the chat's account links", e);
        }
    }

    private static Optional<Entry> entry(final Map<?, ?> map) {
        final Object account = map.get("account");
        final Object to = map.get("to");
        if (account == null || to == null) {
            return Optional.empty();
        }
        final By by = "user".equals(String.valueOf(map.get("by")))
                ? By.USER
                : By.EVIDENCE;
        return Optional.of(new Entry(String.valueOf(account), String.valueOf(to),
                Boolean.parseBoolean(String.valueOf(map.get("linked"))), by, map.get("why") == null
                ? null
                : String.valueOf(map.get("why"))));
    }


    // --------------------------------------------------------------------------------


    /// Who made a link.
    public enum By {
        /// The user, in the chat (a form, or their words given as the call's `account_links`).
        USER,
        /// The evidence of an earlier call in the chat (behaviour, an elevation).
        EVIDENCE
    }


    // --------------------------------------------------------------------------------


    /// One link kept.
    ///
    /// @param account The other account, e.g. `jsmith_a`.
    /// @param to      The person's account it is (or isn't) linked to, e.g. `jsmith`.
    /// @param linked  True if linked, false if the user said it isn't theirs.
    /// @param by      Who made it.
    /// @param why     What the evidence was, for [By#EVIDENCE]; else null.
    public record Entry(String account, String to, boolean linked, By by, String why) {

        /// @param other Another link.
        /// @return True if it is of the same two accounts.
        boolean same(final Entry other) {
            return AccountRules.sameAccount(account, other.account()) && AccountRules.sameAccount(to, other.to());
        }
    }


    // --------------------------------------------------------------------------------


    /// The links kept in a chat.
    ///
    /// @param entries Every link, in the order kept.
    public record Kept(List<Entry> entries) {

        /// None kept.
        public static final Kept NONE = new Kept(List.of());

        /// Copies the list.
        public Kept {
            entries = List.copyOf(NullSafe.list(entries));
        }

        /// @param account An account.
        /// @param own     The person's own accounts.
        /// @return The user's answer of it for one of them, if they gave one.
        public Optional<Entry> answered(final String account, final Collection<String> own) {
            return entries.stream()
                    .filter(entry -> entry.by() == By.USER && AccountRules.sameAccount(entry.account(), account)
                                     && AccountEvidence.isOwn(own, entry.to()))
                    .reduce((first, second) -> second);
        }

        /// @param account An account.
        /// @param own     The person's own accounts.
        /// @return The evidence's link of it to one of them made earlier in the chat, if one was.
        public Optional<Entry> evidenced(final String account, final Collection<String> own) {
            return entries.stream()
                    .filter(entry -> entry.by() == By.EVIDENCE && entry.linked()
                                     && AccountRules.sameAccount(entry.account(), account)
                                     && AccountEvidence.isOwn(own, entry.to()))
                    .reduce((first, second) -> second);
        }

        /// @param own The person's own accounts.
        /// @return The accounts linked to them in the chat (by the user or the evidence), each once.
        public List<String> linkedTo(final Collection<String> own) {
            final List<String> out = new ArrayList<>();
            for (final Entry entry : entries) {
                if (entry.linked() && AccountEvidence.isOwn(own, entry.to())
                    && out.stream().noneMatch(one -> AccountRules.sameAccount(one, entry.account()))
                    && answered(entry.account(), own).map(Entry::linked).orElse(true)) {
                    out.add(entry.account());
                }
            }
            return out;
        }
    }
}
