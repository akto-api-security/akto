package com.akto.dto.reports;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.bson.codecs.pojo.annotations.BsonId;

import java.util.Date;

/** Who started a manual weekly report PDF, and what they could see then. Only they can fetch it. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class WeeklyReportPdfJob {

    @BsonId
    private String id;
    public static final String ID = "_id";

    public static final String USER_ID = "userId";
    private int userId;

    // Dashboard category the PDF covers, e.g. AGENTIC (Argus)
    public static final String CATEGORY = "category";
    private String category;

    // Monday of the reported week, YYYY-MM-DD
    private String weekStart;

    private String accessFingerprint;

    public static final String EXPIRE_AT = "expireAt";
    private Date expireAt;
}
