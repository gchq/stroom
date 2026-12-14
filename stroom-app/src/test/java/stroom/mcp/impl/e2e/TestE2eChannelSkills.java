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

import stroom.mcp.impl.McpTestClient;
import stroom.mcp.impl.e2e.InsiderDataset.Options;
import stroom.mcp.impl.e2e.InsiderDataset.Source;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// The data-loss channel skill templates (`removable-media`, `external-email`, `print-volume`) filled in as a site
/// would from the insider-risk dataset's indexes (its reduced form with the channels' events,
/// [InsiderDataset#channelActs]), saved as skills and run by `run_skill` over `/mcp` on a real Stroom and
/// Elasticsearch, for each channel's plant and its decoy: each runs by code (no model), its findings gathered into one
/// `skill-findings.csv` in the convention, citing the plant's events (StreamId:EventId), and none of the decoy's (an
/// approved backup drive, a partner's domain, a large print in working hours).
class TestE2eChannelSkills extends AbstractInsiderE2eTest {

    private static final String TEMPLATES = "/stroom/ai/impl/tools/skills/skill-templates/";
    private static final Pattern RUN_DIR = Pattern.compile("(/outputs/skill-runs/[^ ]+)/skill-findings\\.csv");
    private static final Pattern EVIDENCE = Pattern.compile("\\d+:\\d+");
    // The reduced form's plant days, 14 to 18 September 2026 in Sydney, and its baseline week from November 2025.
    private static final String WINDOW_FROM = "2026-09-13T14:00:00Z";
    private static final String WINDOW_TO = "2026-09-18T14:00:00Z";
    private static final String BASELINE_FROM = "2025-11-01T00:00:00Z";

    @Test
    void theRemovableMediaSkillFindsTheNewDeviceAndNotTheApprovedBackup() {
        final Loaded loaded = load(Options.reduced(), false, true);
        final String endpoint = loaded.index(Source.ENDPOINT);
        final String skill = save("removable-media", "Removable media", Map.ofEntries(
                Map.entry("the index of device and file events, by name", endpoint),
                Map.entry("the event type field", "event.code"),
                Map.entry("the host field", "host.name"),
                Map.entry("the device field", "device.name"),
                Map.entry("the file name field", "file.name"),
                Map.entry("its value for removable media attached, the Events schema's Install of Media",
                        "usb.insert"),
                Map.entry("its value for a file written to removable media, the Events schema's Copy to Media",
                        "usb.copy"),
                Map.entry("the removable media attached type", "usb.insert"),
                Map.entry("the file written to removable media type", "usb.copy"),
                Map.entry("the site's working days and hours, e.g. Mon-Fri 08:00-18:00", "Mon-Fri 08:00-18:00")));

        final List<String> rows = runForPlantAndDecoy(skill, InsiderDataset.MEDIA_PLANT, InsiderDataset.MEDIA_DECOY,
                Map.of("approved_devices", InsiderDataset.BACKUP_DEVICE));

        assertThat(rows).singleElement().asString()
                .startsWith("removable_media_write," + InsiderDataset.MEDIA_PLANT + ",")
                .contains(InsiderDataset.NEW_DEVICE)
                .endsWith(",medium,Removable media");
    }

    @Test
    void theExternalEmailSkillFindsMailToAPersonalDomainAndNotThePartnersInvoices() {
        final Loaded loaded = load(Options.reduced(), false, true);
        final String cloud = loaded.index(Source.CLOUD);
        final String skill = save("external-email", "External email", Map.ofEntries(
                Map.entry("the mail index, by name", cloud),
                Map.entry("the endpoint index", loaded.index(Source.ENDPOINT)),
                Map.entry("the event type field", "event.code"),
                Map.entry("its value for mail sent, the Events schema's Send of an Email", "mail.send"),
                Map.entry("the mail sent type", "mail.send"),
                Map.entry("the archive created type", "file.archive"),
                Map.entry("the recipient domain field", "email.to.domain"),
                Map.entry("the attachment count field", "email.attachments.count"),
                Map.entry("the attachments' size field", "email.attachments.file.size"),
                Map.entry("the site's working days and hours, e.g. Mon-Fri 08:00-18:00", "Mon-Fri 08:00-18:00")));

        final List<String> rows = runForPlantAndDecoy(skill, InsiderDataset.MAIL_PLANT, InsiderDataset.MAIL_DECOY,
                Map.of("internal_domains", InsiderDataset.MAIL_DOMAIN, "partner_domains", InsiderDataset.PARTNER_MAIL,
                        "personal_domains", InsiderDataset.PERSONAL_MAIL));

        // The plant's three mails on one day to one domain: one finding citing the three.
        assertThat(rows).singleElement().asString()
                .startsWith("mail_to_personal_domain," + InsiderDataset.MAIL_PLANT + ",")
                .contains("3 mail(s) with 3 attachment(s)")
                .contains(InsiderDataset.PERSONAL_MAIL)
                .endsWith(",medium,External email");
        assertThat(rows.getFirst().split(",")[5].split(";")).hasSize(3).allMatch(EVIDENCE.asMatchPredicate());
    }

    @Test
    void thePrintSkillFindsTheLargePrintOutOfHoursAndNotTheWeeklyPackInHours() {
        final Loaded loaded = load(Options.reduced(), false, true);
        final String endpoint = loaded.index(Source.ENDPOINT);
        final String skill = save("print-volume", "Print volume", Map.ofEntries(
                Map.entry("the print index, by name", endpoint),
                Map.entry("the event type field", "event.code"),
                Map.entry("its value for a print job, the Events schema's Print", "print.job"),
                Map.entry("the print job type", "print.job"),
                Map.entry("the pages field", "print.pages"),
                Map.entry("the field of the repository a printed document came from", "file.directory"),
                Map.entry("the site's working days and hours, e.g. Mon-Fri 08:00-18:00", "Mon-Fri 08:00-18:00")));

        final List<String> rows = runForPlantAndDecoy(skill, InsiderDataset.PRINT_PLANT, InsiderDataset.PRINT_DECOY,
                Map.of("min_pages", "100"));

        assertThat(rows).singleElement().asString()
                .startsWith("print_outside_hours," + InsiderDataset.PRINT_PLANT + ",")
                .contains(" in 6 job(s) outside working hours on " + InsiderDataset.PRINT_DAY)
                .contains(InsiderDataset.EXECUTIVE_SITE)
                .endsWith(",medium,Print volume");
        assertThat(rows.getFirst().split(",")[5].split(";")).hasSize(6).allMatch(EVIDENCE.asMatchPredicate());
    }

    // The template filled in, saved as a skill in a folder of its own, and check_skill's word that it runs by code.
    private String save(final String template, final String name, final Map<String, String> fills) {
        final Matcher placeholder = Pattern.compile("\\[\\[([^\\]\\n]+)]]").matcher(template(template));
        final StringBuilder sb = new StringBuilder();
        while (placeholder.find()) {
            final String fill = fills.get(placeholder.group(1));
            assertThat(fill).as("[[" + placeholder.group(1) + "]]").isNotNull();
            placeholder.appendReplacement(sb, Matcher.quoteReplacement(fill));
        }
        placeholder.appendTail(sb);
        documentationDoc(folder("System/E2E channel skills " + template + " " + System.nanoTime()), "SKILLS",
                sb.toString());
        final String check = replyText("check_skill", Map.of("name", name));
        show("check_skill", check);
        assertThat(check).contains("runs: code");
        return name;
    }

    // Runs the skill for the plant and the decoy, and gives the gathered findings' rows: the plant's alone, as the
    // summary says the decoy ran with none.
    private List<String> runForPlantAndDecoy(final String skill,
                                             final String plant,
                                             final String decoy,
                                             final Map<String, String> more) {
        final Map<String, Object> values = new LinkedHashMap<>(more);
        values.put("window_from", WINDOW_FROM);
        values.put("window_to", WINDOW_TO);
        values.put("baseline_from", BASELINE_FROM);
        values.put("time_zone", InsiderDataset.ZONE.getId());
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("name", skill);
        arguments.put("people", List.of(plant, decoy));
        arguments.put("arguments", values);
        arguments.put("run_anyway", true);
        final String ran = replyText("run_skill", arguments);
        show("run_skill", ran);
        assertThat(ran).startsWith("Ran '" + skill + "' (runs: code) for 2 people");
        final Matcher dir = RUN_DIR.matcher(ran);
        assertThat(dir.find()).as(ran).isTrue();
        final String summary = read(dir.group(1) + "/summary.csv");
        show("summary", summary);
        assertThat(summary.lines().toList()).hasSize(3)
                .anySatisfy(line -> assertThat(line).startsWith(plant + ",ran,1,"))
                .anySatisfy(line -> assertThat(line).startsWith(decoy + ",ran,0,"));
        final String gathered = read(dir.group(1) + "/skill-findings.csv");
        show("gathered", gathered);
        final List<String> rows = gathered.lines().toList();
        assertThat(rows.getFirst()).isEqualTo("indicator,person,time,end,source,evidence,why,confidence,skill");
        return rows.subList(1, rows.size());
    }

    private static String template(final String name) {
        try (final InputStream in = TestE2eChannelSkills.class.getResourceAsStream(TEMPLATES + name + ".md")) {
            assertThat(in).as(name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void show(final String what, final String text) {
        dump(what, Map.of("text", text));
    }

    // A workspace file's text, read through read_file as a client would.
    private String read(final String path) {
        final StringBuilder sb = new StringBuilder();
        int start = 1;
        while (true) {
            final String page = McpTestClient.text(client.call("read_file", Map.of("path", path,
                    "start_line", start, "line_count", 500)));
            int last = -1;
            for (final String line : page.split("\n")) {
                final int tab = line.indexOf('\t');
                if (tab > 0 && line.substring(0, tab).strip().matches("\\d+")) {
                    last = Integer.parseInt(line.substring(0, tab).strip());
                    sb.append(line.substring(tab + 1)).append('\n');
                }
            }
            if (last < start) {
                return sb.toString();
            }
            start = last + 1;
        }
    }
}
