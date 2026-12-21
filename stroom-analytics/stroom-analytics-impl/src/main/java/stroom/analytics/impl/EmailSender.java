/*
 * Copyright 2023 Crown Copyright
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

package stroom.analytics.impl;

import stroom.analytics.api.EmailMessage;
import stroom.analytics.api.EmailService;
import stroom.analytics.shared.EmailContent;
import stroom.analytics.shared.NotificationEmailDestination;
import stroom.analytics.shared.ReportDoc;
import stroom.util.date.DateUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import com.google.common.base.Preconditions;
import jakarta.activation.FileDataSource;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.mail.Message.RecipientType;
import org.jspecify.annotations.NonNull;
import org.simplejavamail.api.email.AttachmentResource;
import org.simplejavamail.api.email.Email;
import org.simplejavamail.api.email.EmailPopulatingBuilder;
import org.simplejavamail.api.email.Recipient;
import org.simplejavamail.api.mailer.Mailer;
import org.simplejavamail.email.EmailBuilder;
import org.simplejavamail.mailer.MailerBuilder;
import org.simplejavamail.mailer.internal.MailerRegularBuilderImpl;
import org.simplejavamail.recipient.RecipientBuilder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class EmailSender implements EmailService {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(EmailSender.class);

    // Detects tags in a string
    private static final Pattern HTML_PATTERN = Pattern.compile("<[^<>]+>");
    private static final Predicate<String> HTML_PREDICATE = HTML_PATTERN.asPredicate();

    private final Provider<AnalyticsConfig> analyticsConfigProvider;
    private final RuleEmailTemplatingService ruleEmailTemplatingService;

    @Inject
    EmailSender(final Provider<AnalyticsConfig> analyticsConfigProvider,
                final RuleEmailTemplatingService ruleEmailTemplatingService) {
        this.analyticsConfigProvider = analyticsConfigProvider;
        this.ruleEmailTemplatingService = ruleEmailTemplatingService;
    }

    public void sendDetection(final NotificationEmailDestination emailDestination,
                              final Detection detection) {
        final EmailContent renderedEmail = ruleEmailTemplatingService.renderDetectionEmail(
                detection,
                emailDestination);
        send(emailDestination, renderedEmail, detection.getDetectorName(), Collections.emptyList());
    }

    public void sendReport(final ReportDoc reportDoc,
                           final NotificationEmailDestination emailDestination,
                           final ReportFile reportFile,
                           final Instant executionTime,
                           final Instant effectiveExecutionTime,
                           final ZoneId zoneId) {
        Objects.requireNonNull(reportDoc);
        Objects.requireNonNull(emailDestination);
        Objects.requireNonNull(reportFile);
        final Path file = reportFile.file();
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException(LogUtil.message("file '{}' does not exist or is not a regular file",
                    file.toAbsolutePath().normalize()));
        }

        // Set the context map for the templates to use
        final Map<String, Object> context = createTemplateContext(
                reportDoc,
                reportFile,
                executionTime,
                effectiveExecutionTime,
                zoneId);

        final EmailContent renderedEmail = ruleEmailTemplatingService.renderEmail(emailDestination, context);
        final List<AttachmentResource> attachmentResources = createAttachments(reportFile);
        if (LOGGER.isTraceEnabled()) {
            logContentsOfFile(file);
        }
        send(emailDestination, renderedEmail, reportDoc.getName(), attachmentResources);
    }

    private static void logContentsOfFile(final Path file) {
        try {
            final String contents = Files.readString(file);
            LOGGER.trace("sendReport() - file: {}, contents:\n{}", file, contents);
        } catch (final Exception e) {
            // Swallow
            LOGGER.trace("Error logging file contents, file: {} - {}", file, LogUtil.exceptionMessage(e), e);
        }
    }

    /**
     * @return The report, and its summary too where the summary could not go inside the report. Separate
     * attachments rather than an archive, so the recipient does not have to unpack anything.
     */
    static List<AttachmentResource> createAttachments(final ReportFile reportFile) {
        final List<AttachmentResource> attachmentResources = new ArrayList<>();
        attachmentResources.add(new AttachmentResource(
                reportFile.file().getFileName().toString(),
                new FileDataSource(reportFile.file().toFile())));
        if (reportFile.summaryFile() != null) {
            attachmentResources.add(new AttachmentResource(
                    reportFile.summaryFile().getFileName().toString(),
                    new FileDataSource(reportFile.summaryFile().toFile())));
        }
        return attachmentResources;
    }

    static @NonNull Map<String, Object> createTemplateContext(final ReportDoc reportDoc,
                                                              final ReportFile reportFile,
                                                              final Instant executionTime,
                                                              final Instant effectiveExecutionTime,
                                                              final ZoneId zoneId) {
        // Can't use Map.of() cos of null values
        final Map<String, Object> context = new HashMap<>();
        context.put("reportName", reportDoc.getName());
        context.put("description", reportDoc.getDescription());
        // In the time zone of the report
        context.put("executionTime", DateUtil.createNormalDateTimeString(executionTime, zoneId));
        context.put("effectiveExecutionTime", DateUtil.createNormalDateTimeString(effectiveExecutionTime, zoneId));
        context.put("rowCount", reportFile.rowCount());
        context.put("fileType", reportFile.fileType().name());
        context.put("fileName", reportFile.file().getFileName().toString());
        // Always present, so that a template using it renders whether or not there was a summary to make.
        // Jinjava is configured to fail on unknown tokens, so the key has to be here even when the value
        // is not.
        context.put("aiSummary", Objects.requireNonNullElse(reportFile.aiSummary(), ""));
        LOGGER.debug("createTemplateContext() - {}", context);
        return Collections.unmodifiableMap(context);
    }

    /// Sends a fully formed email, i.e. one whose subject and body are not templates.
    ///
    /// @param emailMessage The email to send.
    /// @throws IllegalArgumentException If the email has no recipients, or its subject is blank or spans
    ///                                  more than one line.
    /// @throws RuntimeException         If the email could not be sent.
    @Override
    public void sendEmail(final EmailMessage emailMessage) {
        Objects.requireNonNull(emailMessage, "emailMessage");
        final List<String> errors = validate(emailMessage);
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(buildValidationMessage("email", errors));
        }
        send(emailMessage, Collections.emptyList());
    }

    private void send(final NotificationEmailDestination emailDestination,
                      final EmailContent renderedEmail,
                      final String defaultSubject,
                      final List<AttachmentResource> attachmentResources) {
        validate(emailDestination);

        final String subject = NullSafe.nonBlankStringElse(
                renderedEmail.getSubject(),
                defaultSubject);
        final String body = Objects.requireNonNullElse(renderedEmail.getBody(), "");
        final EmailMessage emailMessage = new EmailMessage(
                emailDestination.getTo(),
                emailDestination.getCc(),
                emailDestination.getBcc(),
                subject,
                body);
        send(emailMessage, attachmentResources);
    }

    private void send(final EmailMessage emailMessage,
                      final List<AttachmentResource> attachmentResources) {
        final AnalyticsConfig analyticsConfig = analyticsConfigProvider.get();
        final EmailConfig emailConfig = analyticsConfig.getEmailConfig();
        Preconditions.checkNotNull(emailConfig, "Missing 'email' section in config");
        final SmtpConfig smtpConfig = Preconditions.checkNotNull(emailConfig.getSmtpConfig(),
                "Missing 'smtp' section in email config");

        final Email email;
        try {
            email = buildEmail(emailConfig, emailMessage, attachmentResources);
        } catch (final Exception e) {
            final String message = LogUtil.message("Error sending email using user ({}) at {}:{} - {}",
                    smtpConfig.getUsername(),
                    smtpConfig.getHost(),
                    smtpConfig.getPort(),
                    e.getMessage());
            LOGGER.error(message, e);
            throw new RuntimeException(message, e);
        }

        try {
            final MailerRegularBuilderImpl mailerBuilder = MailerBuilder
                    .withTransportStrategy(smtpConfig.getTransportStrategy());

            if (!NullSafe.isEmptyString(smtpConfig.getUsername())
                && !NullSafe.isEmptyString(smtpConfig.getPassword())) {
                mailerBuilder.withSMTPServer(
                        smtpConfig.getHost(),
                        smtpConfig.getPort(),
                        smtpConfig.getUsername(),
                        smtpConfig.getPassword());
            } else {
                mailerBuilder.withSMTPServer(
                        smtpConfig.getHost(),
                        smtpConfig.getPort());
            }

            LOGGER.info(() -> LogUtil.message(
                    "Sending email to recipients {} with subject '{}'. See DEBUG for full detail.",
                    recipientsToString(email), email.getSubject()));

            LOGGER.debug(() -> LogUtil.message("Sending email {} using user ({}) at {}:{}",
                    email,
                    smtpConfig.getUsername(),
                    smtpConfig.getHost(),
                    smtpConfig.getPort()));
            try (final Mailer mailer = mailerBuilder.buildMailer()) {
                mailer.sendMail(email);
            }
        } catch (final Exception e) {
            final String message = LogUtil.message("Error sending email {} using user ({}) at {}:{} - {}",
                    email,
                    smtpConfig.getUsername(),
                    smtpConfig.getHost(),
                    smtpConfig.getPort(),
                    e.getMessage());
            LOGGER.error(message, e);
            throw new RuntimeException(message, e);
        }
    }

    private static boolean looksLikeHtml(final String str) {
        if (NullSafe.isBlankString(str)) {
            return false;
        } else {
            return HTML_PREDICATE.test(str);
        }
    }

    private String recipientsToString(final Email email) {
        final List<String> strings = new ArrayList<>();
        if (NullSafe.hasItems(email.getToRecipients())) {
            strings.add("To: " + recipientsToString(email.getToRecipients()));
        }
        if (NullSafe.hasItems(email.getCcRecipients())) {
            strings.add("Cc: " + recipientsToString(email.getCcRecipients()));
        }
        if (NullSafe.hasItems(email.getBccRecipients())) {
            strings.add("Bcc: " + recipientsToString(email.getBccRecipients()));
        }
        return String.join(", ", strings);
    }

    private String recipientsToString(final List<Recipient> recipients) {
        return NullSafe.stream(recipients)
                .map(Recipient::getAddress)
                .collect(Collectors.joining(";"));
    }

    private void validate(final NotificationEmailDestination emailDestination) {
        final List<String> msgs = new ArrayList<>(validateSubject(emailDestination.getSubjectTemplate()));
        if (NullSafe.isBlankString(emailDestination.getBodyTemplate())) {
            msgs.add("Body cannot be blank.");
        }
        final boolean hasRecipients = Stream.of(
                        emailDestination.getTo(),
                        emailDestination.getCc(),
                        emailDestination.getBcc())
                .anyMatch(str -> !NullSafe.isBlankString(str));

        if (!hasRecipients) {
            msgs.add("You must enter at least one recipient (To, Cc, Bcc).");
        }

        if (!msgs.isEmpty()) {
            throw new RuntimeException(buildValidationMessage("email notification settings", msgs));
        }
    }

    /// Checks that an email has a single line subject and at least one recipient.
    ///
    /// @param emailMessage The email to check.
    /// @return The problems with emailMessage, or an empty list if there are none.
    static List<String> validate(final EmailMessage emailMessage) {
        final List<String> msgs = new ArrayList<>(validateSubject(emailMessage.subject()));
        final List<String> recipients = new ArrayList<>();
        Stream.of(emailMessage.to(), emailMessage.cc(), emailMessage.bcc())
                .forEach(addresses -> addAddresses(addresses, recipients::add));
        if (recipients.isEmpty()) {
            msgs.add("There must be at least one recipient (To, Cc, Bcc).");
        }
        return msgs;
    }

    private static List<String> validateSubject(final String subject) {
        final List<String> msgs = new ArrayList<>();
        if (NullSafe.isBlankString(subject)) {
            msgs.add("Subject cannot be blank.");
        } else if (subject.contains("\n") || subject.contains("\r")) {
            msgs.add("Subject contains line breaks or carriage returns. It must be one line only.");
        }
        return msgs;
    }

    private static String buildValidationMessage(final String subjectOfValidation,
                                                 final List<String> msgs) {
        final String prefix = msgs.size() > 1
                ? "The following errors were found with the " + subjectOfValidation + ":"
                : "The following error was found with the " + subjectOfValidation + ":";
        return prefix + "\n\n" + String.join("\n", msgs);
    }

    /// Builds the email to send, from the configured sender and the given message.
    ///
    /// @param emailConfig         The configuration holding the sender's name and address.
    /// @param emailMessage        The recipients, subject and body of the email.
    /// @param attachmentResources Any files to attach to the email.
    /// @return The built email.
    static Email buildEmail(final EmailConfig emailConfig,
                            final EmailMessage emailMessage,
                            final List<AttachmentResource> attachmentResources) {
        final EmailPopulatingBuilder emailBuilder = EmailBuilder.startingBlank()
                .from(emailConfig.getFromName(), emailConfig.getFromAddress())
                .withReplyTo(emailConfig.getFromName(), emailConfig.getFromAddress());

        addAddresses(emailMessage.to(), address ->
                emailBuilder.withRecipients(createRecipient(address, RecipientType.TO)));
        addAddresses(emailMessage.cc(), address ->
                emailBuilder.withRecipients(createRecipient(address, RecipientType.CC)));
        addAddresses(emailMessage.bcc(), address ->
                emailBuilder.withRecipients(createRecipient(address, RecipientType.BCC)));

        final String body = Objects.requireNonNullElse(emailMessage.body(), "");
        emailBuilder.withSubject(emailMessage.subject());
        if (looksLikeHtml(body)) {
            emailBuilder.withHTMLText(body);
        } else {
            emailBuilder.withPlainText(body);
        }
        emailBuilder.withAttachments(attachmentResources);
        return emailBuilder.buildEmail();
    }

    private static Recipient createRecipient(final String emailAddress,
                                             final RecipientType recipientType) {
        return new RecipientBuilder()
                .withAddress(emailAddress)
                .withType(Objects.requireNonNull(recipientType))
                .build();
    }

    private static void addAddresses(final String addresses,
                                     final Consumer<String> consumer) {
        if (addresses != null) {
            final String[] emailAddresses = addresses.split(";");
            for (final String emailAddress : emailAddresses) {
                final String trimmed = emailAddress.trim();
                if (!trimmed.isEmpty()) {
                    consumer.accept(trimmed);
                }
            }
        }
    }
}
