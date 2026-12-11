package com.akto.notifications.slack;

import com.mongodb.BasicDBList;
import com.mongodb.BasicDBObject;

import java.util.ArrayList;
import java.util.List;

import static com.akto.notifications.slack.SlackAlertType.USER_BLOCKED_DOMAIN_NOT_ALLOWED_ALERT;

/**
 * Slack alert for a login that the Auth0 post-login Action denied because the email domain
 * is not on the allowed list
 */
public class UserBlockedDomainNotAllowedAlert extends SlackAlerts {
    private final String color;
    private final List<FieldsModel> fieldsModelList = new ArrayList<>();

    public UserBlockedDomainNotAllowedAlert(String userEmail, String domain) {
        super(USER_BLOCKED_DOMAIN_NOT_ALLOWED_ALERT);
        this.color = "#FF6B6B"; // Red color for warning/error
        fieldsModelList.add(new FieldsModel("User Email", userEmail));
        fieldsModelList.add(new FieldsModel("Domain", domain));
        fieldsModelList.add(new FieldsModel("Issue", "Email domain is not on the Auth0 allowed domain list"));
    }

    @Override
    public String toJson() {
        long unixTime = System.currentTimeMillis() / 1000L;
        String dateText = "<!date^"+unixTime+"^{date_pretty} at {time_secs}|Month Date, Year at Time TimeZone>";

        BasicDBList blocksList = new BasicDBList();
        blocksList.add(createHeader("🚫 User Blocked - Domain Not Allowed"));
        blocksList.add(createTextContext("Auth0 blocked a login because the user's email domain is not allowed."));
        blocksList.add(createFieldSection(fieldsModelList));
        blocksList.add(createTextContext("⚠️ *Action Required:* If this user should get access, add the domain to ALLOWED_DOMAINS in the Auth0 Action."));
        blocksList.add(createTextContext(dateText));

        BasicDBObject blockObj = new BasicDBObject("blocks", blocksList).append("color", color);

        return toAttachment(blockObj).toJson();
    }
}
