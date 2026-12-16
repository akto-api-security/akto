package com.akto.utils.weekly_report;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.time.LocalDate;

import org.junit.Test;

import com.akto.dto.User;
import com.sendgrid.helpers.mail.Mail;
import com.sendgrid.helpers.mail.objects.Attachments;

public class TestWeeklyReportEmail {

    private static Mail build(String accountName, String userName) {
        User user = new User();
        user.setLogin("someone@example.com");
        user.setName(userName);
        WeeklyReportEmail.Report report = new WeeklyReportEmail.Report(WeeklyReportCategory.AGENTIC, accountName,
                LocalDate.of(2026, 11, 23), "https://app.akto.io/dashboard/agentic-dashboard");
        return WeeklyReportEmail.build(report, user, "UERG");
    }

    private static String content(Mail mail, String type) {
        return mail.getContent().stream().filter(c -> c.getType().equals(type)).findFirst().get().getValue();
    }

    @Test
    public void theEmailNamesTheProductPeriodAndRecipient() {
        Mail mail = build("Acme", "Ankush Jain");
        assertEquals("Your Akto Argus weekly security report: Nov 23 – Nov 29, 2026", mail.getPersonalization().get(0).getSubject());
        assertEquals("someone@example.com", mail.getPersonalization().get(0).getTos().get(0).getEmail());
        assertEquals("Akto", mail.getFrom().getName());
        assertEquals("no-reply@akto.io", mail.getFrom().getEmail());
        String html = content(mail, "text/html");
        assertTrue(html.contains("Hi Ankush,"));
        assertTrue(html.contains("Monday, Nov 23 – Sunday, Nov 29, 2026"));
        assertTrue(html.contains("https://app.akto.io/dashboard/agentic-dashboard"));
        assertTrue(html.contains(WeeklyReportCategory.AGENTIC.getSummary()));
        assertTrue(content(mail, "text/plain").startsWith("Hi Ankush,"));
        assertFalse("no placeholder left unfilled", html.contains("${"));
    }

    @Test
    public void atlasEmailUsesItsOwnSummaryAndDashboard() {
        User user = new User();
        user.setLogin("someone@example.com");
        user.setName("Ankush");
        WeeklyReportEmail.Report report = new WeeklyReportEmail.Report(WeeklyReportCategory.ENDPOINT, "Acme",
                LocalDate.of(2026, 11, 23), "https://app.akto.io/dashboard/endpoint-dashboard");
        Mail mail = WeeklyReportEmail.build(report, user, "UERG");
        assertEquals("Your Akto Atlas weekly security report: Nov 23 – Nov 29, 2026", mail.getPersonalization().get(0).getSubject());
        String html = content(mail, "text/html");
        assertTrue(html.contains(WeeklyReportCategory.ENDPOINT.getSummary()));
        assertTrue(html.contains("https://app.akto.io/dashboard/endpoint-dashboard"));
        assertFalse(html.contains("${"));
        assertEquals("Akto-Atlas-Weekly-Report-2026-11-23.pdf", mail.getAttachments().get(0).getFilename());
    }

    @Test
    public void thePdfIsAttachedWithADatedName() {
        Attachments attachment = build("Acme", "Ankush").getAttachments().get(0);
        assertEquals("Akto-Argus-Weekly-Report-2026-11-23.pdf", attachment.getFilename());
        assertEquals("application/pdf", attachment.getType());
        assertEquals("UERG", attachment.getContent());
    }

    @Test
    public void theLogoIsSentInsideTheEmail() {
        Mail mail = build("Acme", "Ankush");
        Attachments logo = mail.getAttachments().get(1);
        assertEquals("inline", logo.getDisposition());
        assertEquals("akto-logo", logo.getContentId());
        assertEquals("image/png", logo.getType());
        assertTrue(content(mail, "text/html").contains("src=\"cid:akto-logo\""));
    }

    @Test
    public void accountAndUserNamesCannotInjectHtml() {
        String html = content(build("<b>Acme</b> & Co", "<script>x</script>"), "text/html");
        assertTrue(html.contains("&lt;b&gt;Acme&lt;/b&gt; &amp; Co"));
        assertFalse(html.contains("<script>"));
    }

    @Test
    public void firstNameFallsBackWhenUnknown() {
        assertEquals("Aanchal", WeeklyReportEmail.firstName("  Aanchal Sharma "));
        assertEquals("there", WeeklyReportEmail.firstName(""));
        assertEquals("there", WeeklyReportEmail.firstName(null));
        assertEquals("there", WeeklyReportEmail.firstName("someone@example.com"));
    }
}
