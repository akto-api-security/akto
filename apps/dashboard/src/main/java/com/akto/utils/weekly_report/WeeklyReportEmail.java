package com.akto.utils.weekly_report;

import com.akto.dto.User;
import com.akto.notifications.email.SendgridEmail;
import com.sendgrid.helpers.mail.Mail;
import com.sendgrid.helpers.mail.objects.Attachments;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.text.StringSubstitutor;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.function.UnaryOperator;

/** Builds the weekly report email for one recipient from the templates in resources/email. */
public final class WeeklyReportEmail {

    // The sender must be allowed by the SendGrid account (akto.io domain authenticated, or a verified sender);
    // overridable for testing with another allowed address.
    private static final String FROM_NAME = "Akto";
    private static final String FROM_EMAIL = StringUtils.defaultIfBlank(System.getenv("WEEKLY_REPORT_FROM_EMAIL"), "no-reply@akto.io");

    private static final String HTML_TEMPLATE = readTemplate("email/weekly_report.html");
    private static final String TEXT_TEMPLATE = readTemplate("email/weekly_report.txt");
    // Sent inside the email (cid:akto-logo) so it shows without loading remote images; most clients block SVG
    private static final String LOGO_CONTENT_ID = "akto-logo";
    private static final String LOGO_BASE64 = Base64.getEncoder().encodeToString(readResource("email/akto_logo.png"));

    private WeeklyReportEmail() {}

    /** Everything about one week's report that is the same for every recipient (each gets their own PDF). */
    public static final class Report {
        public final WeeklyReportCategory category;
        public final String accountName;
        public final LocalDate weekStart;
        public final String dashboardUrl;

        public Report(WeeklyReportCategory category, String accountName, LocalDate weekStart, String dashboardUrl) {
            this.category = category;
            this.accountName = accountName;
            this.weekStart = weekStart;
            this.dashboardUrl = dashboardUrl;
        }
    }

    public static Mail build(Report report, User recipient, String pdfBase64) {
        Map<String, String> values = new HashMap<>();
        values.put("firstName", firstName(recipient.getName()));
        values.put("productName", report.category.getProductName());
        values.put("shortName", report.category.getShortName());
        values.put("summary", report.category.getSummary());
        values.put("accountName", report.accountName);
        values.put("period", WeeklyReportTimes.longPeriod(report.weekStart));
        values.put("dashboardUrl", report.dashboardUrl);
        values.put("year", String.valueOf(report.weekStart.plusDays(6).getYear()));

        String subject = "Your " + report.category.getProductName() + " weekly security report: "
                + WeeklyReportTimes.shortPeriod(report.weekStart);
        String attachmentName = report.category.getProductName().replace(' ', '-')
                + "-Weekly-Report-" + report.weekStart + ".pdf";

        Mail mail = SendgridEmail.getInstance().buildMailWithAttachment(FROM_NAME, FROM_EMAIL, recipient.getLogin(), subject,
                fill(TEXT_TEMPLATE, values, UnaryOperator.identity()),
                fill(HTML_TEMPLATE, values, WeeklyReportEmail::escapeHtml),
                attachmentName, "application/pdf", pdfBase64);
        mail.addAttachments(inlineLogo());
        return mail;
    }

    private static Attachments inlineLogo() {
        Attachments logo = new Attachments();
        logo.setFilename("akto_logo.png");
        logo.setType("image/png");
        logo.setDisposition("inline");
        logo.setContentId(LOGO_CONTENT_ID);
        logo.setContent(LOGO_BASE64);
        return logo;
    }

    /** First word of the user's name; "there" when the name is empty or is really an email address. */
    static String firstName(String name) {
        if (StringUtils.isBlank(name) || name.contains("@")) return "there";
        return name.trim().split("\\s+")[0];
    }

    // Names come from users and admins: escape what could change the markup, leave other characters as they are
    static String escapeHtml(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String fill(String template, Map<String, String> values, UnaryOperator<String> escape) {
        Map<String, String> escaped = new HashMap<>();
        values.forEach((key, value) -> escaped.put(key, escape.apply(value)));
        return new StringSubstitutor(escaped).replace(template);
    }

    private static String readTemplate(String path) {
        return new String(readResource(path), StandardCharsets.UTF_8);
    }

    private static byte[] readResource(String path) {
        try (InputStream in = WeeklyReportEmail.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException("Missing email resource " + path);
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
