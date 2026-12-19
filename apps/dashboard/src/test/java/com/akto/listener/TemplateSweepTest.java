package com.akto.listener;

import com.akto.billing.UsageMetricUtils;
import com.akto.dao.context.Context;
import com.akto.dto.Account;
import com.akto.util.DashboardMode;
import com.akto.utils.crons.PlanAccountFilter;
import org.junit.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class TemplateSweepTest {
    @Test
    public void nonMeteredAccountsEachReceiveBaseTemplatesAndRestoreContext() {
        Integer previous = Context.accountId.get();
        List<Integer> visited = new ArrayList<>();
        byte[] templates = new byte[0];
        try (MockedStatic<DashboardMode> mode = mockStatic(DashboardMode.class);
             MockedStatic<InitializerListener> listener = mockStatic(InitializerListener.class)) {
            listener.when(() -> InitializerListener.processTemplateFilesZip(eq(templates), anyString(), anyString(), anyString()))
                    .thenAnswer(call -> visited.add(Context.accountId.get()));
            listener.when(() -> InitializerListener.updateTemplateAccounts(anyList(), any(), anyMap(), anyMap()))
                    .thenCallRealMethod();
            InitializerListener.updateTemplateAccounts(Arrays.asList(1, 2), templates,
                    Collections.emptyMap(), Collections.emptyMap());
            assertEquals(Arrays.asList(1, 2), visited);
            assertEquals(previous, Context.accountId.get());
        }
    }

    @Test
    public void oneFilteredSelectionPreservesExclusionAndStopsAfterFirstGrant() {
        PlanAccountFilter filter = mock(PlanAccountFilter.class);
        doAnswer(call -> {
            Consumer<Account> visit = call.getArgument(0);
            for (int id : new int[]{1753372418, 1, 2, 3}) {
                visit.accept(new Account(id, "test"));
            }
            return null;
        }).when(filter).executeTask(any(), eq("update-test-editor-templates-github"));

        try (MockedStatic<UsageMetricUtils> access = mockStatic(UsageMetricUtils.class)) {
            access.when(() -> UsageMetricUtils.isSecurityTypeAgenticGranted(2)).thenReturn(true);
            List<Integer> ids = InitializerListener.templateAccountIds(filter);
            assertEquals(Arrays.asList(1, 2, 3), ids);
            Set<String> repos = InitializerListener.getAktoTestLibraryReposForZipFetch(ids);
            assertTrue(repos.containsAll(InitializerListener.getAktoDefaultTestLibs()));
            assertTrue(repos.contains(InitializerListener.AKTO_TESTS_LIBRARY_AGENTIC));
            access.verify(() -> UsageMetricUtils.isSecurityTypeAgenticGranted(1));
            access.verify(() -> UsageMetricUtils.isSecurityTypeAgenticGranted(2));
            access.verifyNoMoreInteractions();
            verify(filter).executeTask(any(), eq("update-test-editor-templates-github"));
            verifyNoMoreInteractions(filter);
        }
    }

    @Test
    public void noGrantKeepsOnlyStandardAndPro() {
        try (MockedStatic<UsageMetricUtils> access = mockStatic(UsageMetricUtils.class)) {
            assertEquals(InitializerListener.getAktoDefaultTestLibs(),
                    InitializerListener.getAktoTestLibraryReposForZipFetch(Collections.singletonList(7)));
            access.verify(() -> UsageMetricUtils.isSecurityTypeAgenticGranted(7));
        }
    }

    @Test
    public void emptySnapshotDoesNotFallBackToAllAccounts() {
        PlanAccountFilter filter = mock(PlanAccountFilter.class);
        assertTrue(InitializerListener.templateAccountIds(filter).isEmpty());
        verify(filter).executeTask(any(), eq("update-test-editor-templates-github"));
        verifyNoMoreInteractions(filter);
    }
}
