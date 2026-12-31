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

package stroom.query.impl;

import stroom.docref.DocRef;
import stroom.query.impl.StroomQLChecker.Finding;
import stroom.query.impl.StroomQLChecker.Severity;
import stroom.security.api.SecurityContext;
import stroom.util.shared.NullSafe;
import stroom.util.sysinfo.HasSystemInfo;
import stroom.util.sysinfo.SystemInfoResult;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// Shows, in System Info, what the checker of StroomQL finds in everything that is saved: each query, expression,
/// date term and time range that no longer reads, and each that reads but may mean something else. It is run when
/// it is asked for, changes nothing, and is shown only to an administrator, as it shows the queries of every
/// document.
public class StroomQLCheckerSystemInfo implements HasSystemInfo {

    static final String NAME = "stroomql-checker";
    static final String CHECK_PARAM = "check";

    private static final String DESCRIPTION = "What no longer reads by the grammar of StroomQL (errors), and what "
                                              + "reads but may mean something else (warnings), in every query, "
                                              + "analytic rule, report, dashboard, view, processor filter and rule "
                                              + "that is saved. Nothing is changed.";

    private final Provider<StroomQLChecker> checkerProvider;
    private final SecurityContext securityContext;

    /// @param checkerProvider The checker.
    /// @param securityContext Tells whether the user is an administrator.
    @Inject
    public StroomQLCheckerSystemInfo(final Provider<StroomQLChecker> checkerProvider,
                                     final SecurityContext securityContext) {
        this.checkerProvider = checkerProvider;
        this.securityContext = securityContext;
    }

    @Override
    public String getSystemInfoName() {
        return NAME;
    }

    /// Says how to run the checker without running it, as this is also asked for when all system info is, and the
    /// checker reads every document and looks up the fields of every data source.
    ///
    /// @return How to run it.
    @Override
    public SystemInfoResult getSystemInfo() {
        return SystemInfoResult.builder(this)
                .description(DESCRIPTION + " Give the parameter " + CHECK_PARAM + "=true to run it.")
                .build();
    }

    /// Runs the checker if the parameter `check` is `true`.
    ///
    /// @param params The parameters.
    /// @return What it finds, or how to run it.
    @Override
    public SystemInfoResult getSystemInfo(final Map<String, String> params) {
        if (params == null || !"true".equalsIgnoreCase(params.get(CHECK_PARAM))) {
            return getSystemInfo();
        }
        if (securityContext.getUserRef() == null || !securityContext.isAdmin()) {
            return SystemInfoResult.builder(this)
                    .addError("Only an administrator can run the StroomQL checker, as it shows the queries of "
                              + "every document")
                    .build();
        }
        final List<Finding> findings = checkerProvider.get().check();
        return SystemInfoResult.builder(this)
                .description(DESCRIPTION)
                .addDetail("errors", count(findings, Severity.ERROR))
                .addDetail("warnings", count(findings, Severity.WARNING))
                .addDetail("findings", findings.stream().map(StroomQLCheckerSystemInfo::toMap).toList())
                .build();
    }

    @Override
    public List<ParamInfo> getParamInfo() {
        return List.of(new ParamInfo(CHECK_PARAM,
                "'true' to run the checker, which reads every saved query, expression and rule",
                ParamType.MANDATORY));
    }

    private static long count(final List<Finding> findings, final Severity severity) {
        return findings.stream().filter(finding -> finding.severity() == severity).count();
    }

    private static Map<String, Object> toMap(final Finding finding) {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("severity", finding.severity().name());
        map.put("type", NullSafe.get(finding.doc(), DocRef::getType));
        map.put("name", NullSafe.get(finding.doc(), DocRef::getName));
        map.put("uuid", NullSafe.get(finding.doc(), DocRef::getUuid));
        map.put("part", finding.part());
        map.put("message", finding.message());
        return map;
    }
}
