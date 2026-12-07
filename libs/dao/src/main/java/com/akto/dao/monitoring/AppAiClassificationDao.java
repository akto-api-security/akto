package com.akto.dao.monitoring;

import com.akto.dao.CommonContextDao;
import com.akto.dto.monitoring.AppAiClassification;

// Whether an app name is AI-based is the same for everyone, so the names added to the default AI app list are kept in the shared "common" DB.
public class AppAiClassificationDao extends CommonContextDao<AppAiClassification> {

    public static final AppAiClassificationDao instance = new AppAiClassificationDao();

    private AppAiClassificationDao() {}

    @Override
    public String getCollName() {
        return "app_ai_classifications";
    }

    @Override
    public Class<AppAiClassification> getClassT() {
        return AppAiClassification.class;
    }
}
