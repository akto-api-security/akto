package com.akto.action;

import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.service.posture.WeeklyReportComplianceService;
import com.mongodb.BasicDBObject;
import com.opensymphony.xwork2.Action;

import lombok.Getter;
import lombok.Setter;

/** Compliance and red-team open-issue counts for one Argus weekly report week. */
public class WeeklyReportComplianceAction extends UserAction {

    private static final LoggerMaker loggerMaker = new LoggerMaker(WeeklyReportComplianceAction.class, LogDb.DASHBOARD);

    @Setter
    private int startTimestamp;

    @Setter
    private int endTimestamp;

    @Getter
    private BasicDBObject response = new BasicDBObject();

    public String fetchWeeklyReportCompliance() {
        if (startTimestamp <= 0 || endTimestamp <= startTimestamp) {
            addActionError("A valid startTimestamp/endTimestamp window is required");
            return ERROR.toUpperCase();
        }
        try {
            response = WeeklyReportComplianceService.build(startTimestamp, endTimestamp);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error building weekly report compliance: " + e.getMessage());
            addActionError("Error building weekly report compliance");
            return ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }
}
