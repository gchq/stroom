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

package stroom.app.commands;

import stroom.config.app.Config;
import stroom.docref.DocRef;
import stroom.query.impl.StroomQLChecker;
import stroom.query.impl.StroomQLChecker.Finding;
import stroom.query.impl.StroomQLChecker.Fix;
import stroom.query.impl.StroomQLChecker.Report;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import com.google.inject.Injector;
import io.dropwizard.core.setup.Bootstrap;
import net.sourceforge.argparse4j.impl.Arguments;
import net.sourceforge.argparse4j.inf.MutuallyExclusiveGroup;
import net.sourceforge.argparse4j.inf.Namespace;
import net.sourceforge.argparse4j.inf.Subparser;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/// Runs the checker of StroomQL on everything that is saved, without starting the application, as
/// `stroomql <config> --check`, which lists what it finds and each fix that it would make, or `--fix`, which makes the
/// fixes and lists them with what is still found. The fixes are those that are certain, so what is saved means the
/// same after them. It is run as the processing user, so reads and saves everything.
public class StroomQLCommand extends AbstractStroomAppCommand {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(StroomQLCommand.class);

    private static final String COMMAND_NAME = "stroomql";
    private static final String COMMAND_DESCRIPTION = "Checks every saved query, expression, rule and filter by the "
                                                      + "rules of StroomQL, and fixes them where the fix is certain.";
    private static final String CHECK_ARG_NAME = "check";
    private static final String FIX_ARG_NAME = "fix";
    private static final Set<String> ARGUMENT_NAMES = Set.of(CHECK_ARG_NAME, FIX_ARG_NAME);

    /// @param configFile The configuration of the application.
    public StroomQLCommand(final Path configFile) {
        super(configFile, COMMAND_NAME, COMMAND_DESCRIPTION);
    }

    @Override
    public void configure(final Subparser subparser) {
        super.configure(subparser);
        final MutuallyExclusiveGroup group = subparser.addMutuallyExclusiveGroup().required(true);
        group.addArgument(asArg(CHECK_ARG_NAME))
                .dest(CHECK_ARG_NAME)
                .action(Arguments.storeTrue())
                .help("List what doesn't read or may mean something else, and each fix that would be made, "
                      + "changing nothing");
        group.addArgument(asArg(FIX_ARG_NAME))
                .dest(FIX_ARG_NAME)
                .action(Arguments.storeTrue())
                .help("Say that the upgrade of saved queries is not in this build, and list what is found, "
                      + "changing nothing");
    }

    @Override
    protected Set<String> getArgumentNames() {
        return ARGUMENT_NAMES;
    }

    @Override
    protected void runSecuredCommand(final Bootstrap<Config> bootstrap,
                                     final Namespace namespace,
                                     final Config config,
                                     final Injector injector) {
        final boolean fix = Boolean.TRUE.equals(namespace.getBoolean(FIX_ARG_NAME));
        if (fix) {
            // No fix is made to what is saved in this build, so --fix says so and lists what a check finds.
            info(LOGGER, StroomQLChecker.UPGRADE_NOT_IN_THIS_BUILD);
        }
        final Report report = injector.getInstance(StroomQLChecker.class).fix(false);
        for (final String line : describe(report, false)) {
            info(LOGGER, line);
        }
    }

    /// Gives what the checker found and fixed, a line at a time.
    ///
    /// @param report What it found and fixed.
    /// @param saved  Whether the fixes were made, or only listed.
    /// @return The lines.
    static List<String> describe(final Report report, final boolean saved) {
        final List<String> lines = new ArrayList<>();
        lines.add((saved
                ? "Fixes made: "
                : "Fixes that --fix would make: ") + report.fixes().size());
        for (final Fix fix : report.fixes()) {
            lines.add("  " + where(fix.doc(), fix.part()) + ": " + fix.was() + "  ->  " + fix.now());
        }
        lines.add("Found" + (saved
                ? " after the fixes"
                : " once they are made") + ": " + report.findings().size());
        for (final Finding finding : report.findings()) {
            lines.add("  " + finding.severity() + " " + where(finding.doc(), finding.part()) + ": "
                      + finding.message());
        }
        return lines;
    }

    // What something saved is and where the part is in it, as `Dashboard 'Logons' (uuid), Pane 'Table'`.
    private static String where(final DocRef doc, final String part) {
        final String what = doc == null
                ? ""
                : doc.getType() + " '" + doc.getName() + "' (" + doc.getUuid() + ")";
        if (part == null) {
            return what;
        }
        return what.isEmpty()
                ? part
                : what + ", " + part;
    }
}
