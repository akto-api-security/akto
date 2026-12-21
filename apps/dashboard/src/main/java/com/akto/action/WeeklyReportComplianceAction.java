package com.akto.action;

import com.akto.dao.context.Context;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.service.posture.WeeklyReportComplianceService;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.mongodb.BasicDBObject;
import com.opensymphony.xwork2.Action;

import lombok.Getter;
import lombok.Setter;

/** Compliance coverage for one weekly report week; the product comes from the request's context source. */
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
            CONTEXT_SOURCE contextSource = Context.contextSource.get() != null
                    ? Context.contextSource.get() : CONTEXT_SOURCE.API;
            response = WeeklyReportComplianceService.build(startTimestamp, endTimestamp, contextSource);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error building weekly report compliance: " + e.getMessage());
            addActionError("Error building weekly report compliance");
            return ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }
}
