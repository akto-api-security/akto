package com.akto.service.user_analysis;

import com.akto.dto.agentic_sessions.UserAnalysisData;

import java.util.List;

/** A new rollup summary for one (app, device) and the traces it cites. */
public final class UserSummaryUpdate {
    public final String summary;
    public final List<UserAnalysisData.SummaryRef> refs;

    public UserSummaryUpdate(String summary, List<UserAnalysisData.SummaryRef> refs) {
        this.summary = summary;
        this.refs = refs;
    }
}
