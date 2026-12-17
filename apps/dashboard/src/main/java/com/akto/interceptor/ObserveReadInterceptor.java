package com.akto.interceptor;

import com.akto.dao.AgentUsersDao;
import com.akto.dao.ApiInfoDao;
import com.akto.dao.CodeAnalysisApiInfoDao;
import com.akto.dao.CodeAnalysisCollectionDao;
import com.akto.dao.EndpointInfoViewDao;
import com.akto.dao.MCollection;
import com.akto.dao.McpAuditInfoDao;
import com.akto.dao.SensitiveParamInfoDao;
import com.akto.dao.SingleTypeInfoDao;
import com.akto.dao.TagConfigsDao;
import com.akto.dao.agentic_sessions.UserAnalysisDataDao;
import com.akto.dao.monitoring.ModuleInfoDao;
import com.akto.dao.test_editor.YamlTemplateDao;
import com.akto.dao.testing.TestingRunResultSummariesDao;
import com.akto.dao.testing.sources.TestSourceConfigsDao;
import com.akto.dao.testing_run_findings.TestingRunIssuesDao;
import com.opensymphony.xwork2.ActionInvocation;
import com.opensymphony.xwork2.interceptor.AbstractInterceptor;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Runs after authorization. Collection permissions and redaction use the default client,
 * so ApiCollectionsDao display queries opt in explicitly at their call sites. */
public class ObserveReadInterceptor extends AbstractInterceptor {
    private static final Set<Class<?>> DATA = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            AgentUsersDao.class, ApiInfoDao.class, CodeAnalysisApiInfoDao.class, CodeAnalysisCollectionDao.class,
            EndpointInfoViewDao.class, McpAuditInfoDao.class, SensitiveParamInfoDao.class, SingleTypeInfoDao.class,
            TagConfigsDao.class, UserAnalysisDataDao.class, ModuleInfoDao.class, YamlTemplateDao.class,
            TestSourceConfigsDao.class, TestingRunIssuesDao.class, TestingRunResultSummariesDao.class)));

    @Override
    public String intercept(ActionInvocation invocation) throws Exception {
        return MCollection.withSecondaryReads(DATA, invocation::invoke);
    }
}
