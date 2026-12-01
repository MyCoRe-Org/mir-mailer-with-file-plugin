/*
 * This file is part of ***  M y C o R e  ***
 * See https://www.mycore.de/ for details.
 *
 * MyCoRe is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * MyCoRe is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with MyCoRe.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.mycore.mir.handler;

import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.stream.Stream;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mycore.common.MCRException;
import org.mycore.common.MCRMailer;
import org.mycore.common.MCRUtils;
import org.mycore.common.config.MCRConfiguration2;
import org.mycore.common.config.MCRConfigurationException;
import org.mycore.common.config.annotation.MCRConfigurationProxy;
import org.mycore.common.config.annotation.MCRInstance;
import org.mycore.common.config.annotation.MCRProperty;

/**
 * Implementation of {@link MIRFormSubmissionHandler} that handles form submissions by generating and sending emails.
 */
@MCRConfigurationProxy(proxyClass = MIRFormSubmissionMailHandler.Factory.class)
public class MIRFormSubmissionMailHandler implements MIRFormSubmissionHandler {

    private static final Logger LOGGER = LogManager.getLogger();

    private static final String FIELD_SENDER_NAME = "name";
    private static final String FIELD_SENDER_EMAIL = "mail";
    private static final String FIELD_COPY = "copy";

    private static final String ERROR_FIELD = "field";
    private static final String ERROR_MAIL = "mail";
    private static final String ERROR_ATTACHMENT = "attachment";

    private final String sender;
    private final List<String> recipients;
    private final String subject;
    private final MIRMailBodyRenderer bodyRenderer;
    private final List<String> requiredFieldNames;
    private final AttachmentConfig attachmentConfig;
    private final boolean allowCopy;
    private final MailTransport mailTransport;

    /**
     * Constructs a MIRFormSubmissionMailHandler.
     *
     * @param config the config
     */
    public MIRFormSubmissionMailHandler(FormSubmissionHandlerConfig config) {
        this(config, skipIfMailDisabled(() -> MCRConfiguration2.getOrThrow("MCR.Mail.NumTries", Integer::parseInt),
            MIRFormSubmissionMailHandler::sendWithMailer));
    }

    MIRFormSubmissionMailHandler(FormSubmissionHandlerConfig config, MailTransport mailTransport) {
        this.mailTransport = mailTransport;
        this.sender = config.sender;
        this.recipients = config.recipients();
        this.subject = config.subject;
        this.bodyRenderer = config.bodyRenderer;
        this.requiredFieldNames = config.requiredFieldNames;
        this.attachmentConfig = config.attachmentConfig();
        this.allowCopy = config.allowCopy();
    }

    @Override
    public void handle(MIRFormSubmissionRequest formSubmissionRequest) {
        final Map<String, String> fields = formSubmissionRequest.fields();
        checkFields(fields);
        final List<MIRInboundAttachment> attachments = formSubmissionRequest.attachments();
        if (!attachments.isEmpty() && !attachmentConfig.isEnabled()) {
            throw new MIRFormSubmissionValidationException(ERROR_ATTACHMENT, "Attachments are not allowed");
        }
        validateAttachments(attachments);
        final List<Path> tempFiles = new ArrayList<>();
        Path uploadDir = null;
        try {
            final String body = renderBody(formSubmissionRequest);
            if (!attachments.isEmpty()) {
                final Path uploadBase = Files.createDirectories(Path.of(attachmentConfig.uploadPath()));
                uploadDir = Files.createTempDirectory(uploadBase, "mwf-");
                for (int i = 0; i < attachments.size(); i++) {
                    final Path attachmentDir = Files.createDirectory(uploadDir.resolve(String.valueOf(i)));
                    tempFiles.add(uploadFile(attachmentDir, attachments.get(i)));
                }
            }
            final List<String> parts = tempFiles.stream().map(Path::toUri).map(URI::toString).toList();
            final Optional<String> optFormSender = resolveFormSender(fields);
            final boolean sendCopy = resolveSendCopy(fields);
            if (sendCopy && optFormSender.isEmpty()) {
                throw new MIRFormSubmissionValidationException(ERROR_MAIL, "No sender found, check form");
            }
            final String mailSubject = stripInvalidXmlChars(subject);
            final String mailBody = stripInvalidXmlChars(body);
            if (optFormSender.isPresent()) {
                sendMail(new OutgoingMail(sender, List.of(optFormSender.get()), recipients, mailSubject, mailBody,
                    parts));
                if (sendCopy) {
                    sendCopy(new OutgoingMail(sender, null, List.of(optFormSender.get()), mailSubject, mailBody,
                        List.of()));
                }
            } else {
                sendMail(new OutgoingMail(sender, null, recipients, mailSubject, mailBody, parts));
            }
        } catch (IOException e) {
            throw new MIRFormSubmissionHandlerException("Failed to send mail: error handling attachments", e);
        } finally {
            if (uploadDir != null) {
                deleteQuietly(uploadDir);
            }
        }
    }

    private String renderBody(MIRFormSubmissionRequest formSubmissionRequest) {
        try {
            return bodyRenderer.render(formSubmissionRequest);
        } catch (MIRFormSubmissionHandlerException e) {
            throw e;
        } catch (MCRException e) {
            throw new MIRFormSubmissionHandlerException("Failed to render mail body: " + e.getMessage(), e);
        }
    }

    private void sendMail(OutgoingMail mail) {
        try {
            mailTransport.send(mail);
        } catch (Exception e) {
            throw new MIRFormSubmissionHandlerException("Failed to send mail: " + e.getMessage(), e);
        }
    }

    private void sendCopy(OutgoingMail mail) {
        try {
            mailTransport.send(mail);
        } catch (Exception e) {
            if (LOGGER.isWarnEnabled()) {
                LOGGER.warn("Failed to send copy to {}", mail.to(), e);
            }
        }
    }

    static String stripInvalidXmlChars(String value) {
        if (value == null) {
            return null;
        }
        final StringBuilder sb = new StringBuilder(value.length());
        value.codePoints().filter(MIRFormSubmissionMailHandler::isValidXmlChar).forEach(sb::appendCodePoint);
        return sb.toString();
    }

    private static boolean isValidXmlChar(int c) {
        return c == 0x9 || c == 0xA || c == 0xD || c >= 0x20 && c <= 0xD7FF || c >= 0xE000 && c <= 0xFFFD
            || c >= 0x10000 && c <= 0x10FFFF;
    }

    static MailTransport skipIfMailDisabled(IntSupplier numTries, MailTransport transport) {
        return mail -> {
            if (numTries.getAsInt() <= 0) {
                if (LOGGER.isInfoEnabled()) {
                    LOGGER.info("Mail is disabled by MCR.Mail.NumTries, not sending mail to {}", mail.to());
                }
                return;
            }
            transport.send(mail);
        };
    }

    private static void sendWithMailer(OutgoingMail outgoingMail) throws Exception {
        final MCRMailer.EMail mail = new MCRMailer.EMail();
        mail.from = outgoingMail.from();
        mail.replyTo = outgoingMail.replyTo();
        mail.to = outgoingMail.to();
        mail.subject = outgoingMail.subject();
        mail.msgParts = List.of(new MCRMailer.EMail.MessagePart(outgoingMail.body()));
        mail.parts = outgoingMail.parts();
        MCRMailer.send(mail.toXML().getRootElement(), true);
    }

    /**
     * A mail to be sent by a {@link MailTransport}.
     *
     * @param from the sender
     * @param replyTo the reply-to addresses, may be null
     * @param to the recipients
     * @param subject the subject
     * @param body the body
     * @param parts URIs of files to attach
     */
    record OutgoingMail(String from, List<String> replyTo, List<String> to, String subject, String body,
        List<String> parts) {
    }

    /**
     * Sends an {@link OutgoingMail} and throws an exception if sending fails.
     */
    @FunctionalInterface
    interface MailTransport {
        void send(OutgoingMail mail) throws Exception;
    }

    private static void deleteQuietly(Path dir) {
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    LOGGER.warn("Failed to delete temporary file {}", path, e);
                }
            });
        } catch (IOException e) {
            LOGGER.warn("Failed to delete temporary directory {}", dir, e);
        }
    }

    private void validateAttachments(List<MIRInboundAttachment> attachments) {
        final Integer minCount = attachmentConfig.minCount;
        if (minCount != null && attachments.size() < minCount) {
            throw new MIRFormSubmissionValidationException(ERROR_ATTACHMENT,
                "Not enough attachments: min allowed is " + minCount);
        }
        final Integer maxCount = attachmentConfig.maxCount();
        if (maxCount != null && attachments.size() > maxCount) {
            throw new MIRFormSubmissionValidationException(ERROR_ATTACHMENT,
                "Too many attachments: max allowed is " + maxCount);
        }
        long totalSize = 0;
        final Long maxFileSize = attachmentConfig.maxFileSize();
        final Long maxTotalSize = attachmentConfig.maxTotalSize();
        for (MIRInboundAttachment attachment : attachments) {
            final long size = attachment.size();
            if (maxFileSize != null && size > maxFileSize) {
                throw new MIRFormSubmissionValidationException(ERROR_ATTACHMENT,
                    "Attachment " + attachment.filename() + " exceeds max file size of " + maxFileSize + " bytes"
                );
            }
            totalSize += size;
        }
        if (maxTotalSize != null && totalSize > maxTotalSize) {
            throw new MIRFormSubmissionValidationException(ERROR_ATTACHMENT,
                "Total attachment size exceeds max allowed of " + maxTotalSize + " bytes");
        }
    }

    private Path uploadFile(Path uploadDir, MIRInboundAttachment attachment) throws IOException {
        final String filename = attachment.filename();
        if (filename == null || filename.isBlank() || filename.length() > 255 || filename.equals(".")
            || filename.equals("..")
            || filename.chars().anyMatch(MIRFormSubmissionMailHandler::isForbiddenFileNameChar)) {
            throw new MIRFormSubmissionValidationException(ERROR_ATTACHMENT, "Invalid file name");
        }
        final Path tempFile;
        try {
            tempFile = MCRUtils.safeResolve(uploadDir, filename);
        } catch (MCRException | InvalidPathException e) {
            throw new MIRFormSubmissionValidationException(ERROR_ATTACHMENT, "Invalid file name", e);
        }
        LOGGER.debug("Uploading file {} to {}", filename, tempFile);
        try (InputStream fileContent = attachment.openStream()) {
            Files.copy(fileContent, tempFile);
        }
        return tempFile;
    }

    private static boolean isForbiddenFileNameChar(int c) {
        return c == '/' || c == '\\' || c < 0x20 || c == 0x7F;
    }

    private void checkFields(Map<String, String> fields) {
        for (String name : requiredFieldNames) {
            String value = fields.get(name);
            if (value == null || value.isBlank()) {
                throw new MIRFormSubmissionValidationException(ERROR_FIELD, "Missing required field: " + name);
            }
        }
    }

    private Optional<String> resolveFormSender(Map<String, String> fields) {
        final String senderEmail = fields.get(FIELD_SENDER_EMAIL);
        if (senderEmail == null || senderEmail.isBlank()) {
            return Optional.empty();
        }
        try {
            final InternetAddress address = new InternetAddress(senderEmail.trim(), true);
            address.validate();
            final String senderName = fields.get(FIELD_SENDER_NAME);
            if (senderName != null && !senderName.isBlank()) {
                address.setPersonal(stripInvalidXmlChars(senderName.trim()), StandardCharsets.UTF_8.name());
            }
            return Optional.of(address.toString());
        } catch (AddressException | UnsupportedEncodingException e) {
            throw new MIRFormSubmissionValidationException(ERROR_MAIL, "Invalid sender address", e);
        }
    }

    private boolean resolveSendCopy(Map<String, String> fields) {
        final boolean copyRequested = Optional.ofNullable(fields.get(FIELD_COPY))
            .map(v -> v.equalsIgnoreCase("true") || v.equalsIgnoreCase("on"))
            .orElse(false);
        if (copyRequested && !allowCopy) {
            LOGGER.warn("Copy to sender requested but not allowed, ignoring");
            return false;
        }
        return copyRequested;
    }

     /**
     * Configuration for handling attachments in a form submission.
     *
     * @param uploadPath path where attachments should be uploaded
     * @param minCount optional minimum number of attachments allowed
     * @param maxCount optional maximum number of attachments allowed
     * @param maxFileSize optional maximum size of a single attachment in bytes
     * @param maxTotalSize optional maximum total size of all attachments in bytes
     */
    public record AttachmentConfig(String uploadPath, Integer minCount, Integer maxCount, Long maxFileSize,
         Long maxTotalSize) {

         /**
          * Returns whether attachments are enabled.
          *
          * @return true if attachments are allowed, false otherwise
          */
        public boolean isEnabled() {
            return uploadPath != null && (maxCount == null || maxCount > 0);
        }
    }

    /**
     * Configuration object for handling form submissions.
     *
     * @param sender the sender email address (From)
     * @param recipients list of recipient email addresses that will receive the form submission
     * @param subject the subject of the mail
     * @param bodyRenderer renderer responsible for creating the email body from the submitted form data
     * @param requiredFieldNames field names that must be present in the form submission
     * @param attachmentConfig attachment config for submission
     * @param allowCopy whether a copy of the mail may be sent to the form sender
     */
    public record FormSubmissionHandlerConfig(String sender, List<String> recipients, String subject,
        MIRMailBodyRenderer bodyRenderer, List<String> requiredFieldNames, AttachmentConfig attachmentConfig,
        boolean allowCopy) {
    }

    /**
     * Factory class for creating {@link MIRFormSubmissionMailHandler} instances from configuration.
     */
    public static final class Factory implements Supplier<MIRFormSubmissionMailHandler> {

        /**
         * Sender of the mail.
         */
        @MCRProperty(name = "Sender")
        public String sender;

        /**
         * Comma-separated list of default recipient mail addresses.
         */
        @MCRProperty(name = "Recipients")
        public String recipientsString;

        /**
         * Subject of the mail.
         */
        @MCRProperty(name = "Subject")
        public String subject;

        /**
         * The body renderer instance used to create the mail body.
         */
        @MCRInstance(name = "BodyRenderer", valueClass = MIRMailBodyRenderer.class)
        public MIRMailBodyRenderer bodyRenderer;

        /**
         * Comma-separated list of extra required fields.
         */
        @MCRProperty(name = "RequiredFieldNames", required = false)
        public String requiredFieldNamesString;

        /**
         * Path for attachment uploads.
         */
        @MCRProperty(name = "Attachment.UploadPath", required = false)
        public String uploadPath;

        /**
         * Optional maximum total size of all attachments in bytes.
         */
        @MCRProperty(name = "Attachment.MaxFileSize", required = false)
        public String maxFileSize;

        /**
         * Optional min number of attachments allowed.
         */
        @MCRProperty(name= "Attachment.MinCount", required = false)
        public String minCount;

        /**
         * Optional maximum number of attachments allowed.
         */
        @MCRProperty(name= "Attachment.MaxCount", required = false)
        public String maxCount;

        /**
         * Optional maximum size of a single attachment in bytes.
         */
        @MCRProperty(name = "Attachment.MaxTotalSize", required = false)
        public String maxTotalSize;

        /**
         * Whether a copy of the mail may be sent to the form sender, defaults to false.
         */
        @MCRProperty(name = "AllowCopy", required = false)
        public String allowCopy;

        @Override
        public MIRFormSubmissionMailHandler get() {
            final List<String> requiredFieldNames =
                Optional.ofNullable(requiredFieldNamesString).stream().flatMap(MCRConfiguration2::splitValue)
                    .distinct().toList();
            final List<String> recipients =
                Optional.of(recipientsString).stream().flatMap(MCRConfiguration2::splitValue).toList();
            final FormSubmissionHandlerConfig config = new FormSubmissionHandlerConfig(sender, recipients, subject,
                bodyRenderer, requiredFieldNames, getAttachmentConfig(), Boolean.parseBoolean(allowCopy));
            return new MIRFormSubmissionMailHandler(config);
        }

        private AttachmentConfig getAttachmentConfig() {
            final Integer attachmentMinCount = Optional.ofNullable(minCount).map(Integer::valueOf).orElse(null);
            final Integer attachmentMaxCount = Optional.ofNullable(maxCount).map(Integer::valueOf).orElse(null);
            if (attachmentMinCount != null && attachmentMaxCount != null && attachmentMinCount > attachmentMaxCount) {
                throw new MCRConfigurationException("Attachments min count can't be greater than max count");
            }
            final Long attachmentMaxFileSize = Optional.ofNullable(maxFileSize).map(Long::valueOf).orElse(null);
            final Long attachmentMaxTotalSize = Optional.ofNullable(maxTotalSize).map(Long::valueOf).orElse(null);
            if (attachmentMaxFileSize != null && attachmentMaxTotalSize != null
                && attachmentMaxFileSize > attachmentMaxTotalSize) {
                throw new MCRConfigurationException("Attachments max file size can't be greater than max total size");
            }
            if (uploadPath == null && attachmentMinCount != null && attachmentMinCount > 0) {
                throw new MCRConfigurationException("Attachments upload is required");
            }
            return new AttachmentConfig(uploadPath, attachmentMinCount, attachmentMaxCount, attachmentMaxFileSize,
                attachmentMaxTotalSize);
        }
    }
}
