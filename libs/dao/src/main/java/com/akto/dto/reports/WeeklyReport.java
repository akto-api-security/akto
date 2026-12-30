package com.akto.dto.reports;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.bson.codecs.pojo.annotations.BsonId;

/** A weekly report PDF someone downloaded or was emailed. It shows only what that person could see at the time. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class WeeklyReport {

    public enum Source { DOWNLOAD, EMAIL }

    // The download's job id, or a new id for each email
    @BsonId
    private String id;
    public static final String ID = "_id";

    // Who downloaded or received it
    private int userId;

    // Dashboard category the PDF covers, e.g. AGENTIC (Argus)
    private String category;

    // Monday of the reported week, YYYY-MM-DD
    private String weekStart;

    private Source source;

    private int createdAt;

    // base64, as in TestReports
    private String pdfReportString;
}
