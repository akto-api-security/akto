const { test, expect } = require('./fixtures');

const mock = (page, endpoint, json) =>
  page.route('**/api/' + endpoint, route => route.fulfill({ json }));
const button = (page, name) => page.getByRole('button', { name, exact: true }).first();

test('Traces clears stale statistics on error and recovers on the next range', async ({ page }) => {
  let count = 129;
  await mock(page, 'fetchLLMSessions', { sessions: [], total: 0 });
  await page.route('**/api/fetchLLMSessionStats', route => route.fulfill(
    count === null ? { status: 500, json: {} } : { json: { aggTotalSessions: count } }
  ));
  await page.goto('/dashboard/observe/llm-observability?category=ENDPOINT');
  const changeRange = async range => {
    await button(page, /^(Last .*|Yesterday|All time)$/).click();
    await page.getByText(range, { exact: true }).first().click();
    await button(page, 'Apply').click();
  };
  const oldTotal = page.getByText('129', { exact: true });
  await expect(oldTotal).toBeVisible();
  count = null;
  await changeRange('Yesterday');
  await expect(page.getByText(/Session statistics are unavailable/)).toBeVisible();
  await expect(oldTotal).toHaveCount(0);
  count = 32;
  await changeRange('Last 7 days');
  await expect(page.getByText('32', { exact: true })).toBeVisible();
});

test('Monitoring coverage never substitutes policy coverage for an unavailable roster', async ({ page }) => {
  await mock(page, 'fetchPostureSummary', {
    kpis: [{ id: 'monitoringCoverage', label: 'Monitoring coverage', value: 100, unit: 'percent' }],
  });
  const agents = [{ lastHeartbeatReceived: Math.floor(Date.now() / 1000) }, { lastHeartbeatReceived: 1 }];
  let failed = true;
  await page.route('**/api/fetchEndpointShieldAgents', route => route.fulfill(
    failed ? { status: 500, json: {} } : { json: { moduleInfos: agents, total: agents.length } }
  ));
  await page.goto('/dashboard/security-posture?category=ENDPOINT');
  await expect(page.getByText('Unavailable', { exact: true }).first()).toBeVisible();
  await expect(page.getByText('100%', { exact: true })).toHaveCount(0);
  failed = false;
  await page.reload();
  await expect(page.getByText('50%', { exact: true }).first()).toBeVisible();
  agents[0].lastHeartbeatReceived = 1;
  await page.reload();
  await expect(page.getByText('0%', { exact: true }).first()).toBeVisible();
});

test('Endpoint Shield saves only the edited agent and keeps a rejected draft', async ({ page }) => {
  const agents = ['first', 'other'].map(id => ({ id, name: 'Device-' + id, additionalData: { deviceId: id } }));
  const writes = [];
  await mock(page, 'fetchEndpointShieldAgents', { moduleInfos: agents, total: agents.length });
  await page.route('**/api/updateEndpointShieldDescription', route => {
    const change = route.request().postDataJSON();
    writes.push(change);
    if (writes.length > 1) return route.fulfill({ status: 422, json: {} });
    agents.find(agent => agent.id === change.moduleId).agentDescription = change.agentDescription;
    return route.fulfill({ json: {} });
  });
  await page.goto('/dashboard/observe/endpoint-shield?category=ENDPOINT');
  const open = id => page.getByText('Device-' + id, { exact: true }).first().click();
  const close = () => page.locator('.flyLayout.show').last().getByRole('button', { name: /^close/i }).first().click();
  const input = page.getByPlaceholder('Add a brief description');
  await open('first');
  await button(page, 'Add description').click();
  await input.fill('Test note');
  await input.press('Enter');
  await expect(button(page, 'Test note')).toBeVisible();
  expect(writes).toEqual([{ moduleId: 'first', agentDescription: 'Test note' }]);
  await close();
  await open('first');
  await expect(button(page, 'Test note')).toBeVisible();
  await close();
  await open('other');
  await expect(button(page, 'Add description')).toBeVisible();
  await page.reload();
  await open('first');
  await button(page, 'Test note').click();
  await input.fill('Rejected draft');
  await input.press('Enter');
  await expect.poll(() => writes.length).toBe(2);
  await expect(input).toHaveValue('Rejected draft');
  await input.press('Escape');
  await expect(button(page, 'Test note')).toBeVisible();
});

for (const [key, api, fields] of [
  ['microsoft_defender', 'MicrosoftDefender', [0, 1, 2, 3]],
  ['sentinelone', 'SentinelOne', [0, 1, 2]],
  ['crowdstrike', 'CrowdStrike', [0, 1, 3, 4]],
]) {
  test(api + ' rejects whitespace in every required field', async ({ page }) => {
    await mock(page, 'fetchQuickStartPageState', { configuredItems: ['QA'] });
    await mock(page, 'fetch' + api + 'Integration', {});
    await page.goto('/dashboard/quick-start?category=ENDPOINT&connector=' + key);
    const supported = await page.evaluate(() => window.IS_SAAS === 'true' || window.DASHBOARD_MODE === 'ON_PREM');
    test.skip(!supported, 'Local-only mode exposes manual connectors only.');
    const panel = page.locator('.flyLayout.show').last();
    const inputs = panel.locator('input:visible');
    const save = button(panel, 'Save');
    await expect(save).toBeDisabled();
    for (const i of fields) await inputs.nth(i).fill('https://qa.invalid');
    await expect(save).toBeEnabled();
    for (const i of fields) {
      for (const blank of ['', '   ']) {
        await inputs.nth(i).fill(blank);
        await expect(save).toBeDisabled();
      }
      await inputs.nth(i).fill('https://qa.invalid');
      await expect(save).toBeEnabled();
    }
  });
}

for (const change of ['status', 'framework']) {
  test('Threat Reports clears hidden selections after changing ' + change, async ({ page }) => {
    const templates = ['QA0', 'QA1'].map(id => ({ id, category: { name: 'MCP' } }));
    await mock(page, 'fetchFilterYamlTemplate', { templates });
    await mock(page, 'fetchGuardrailComplianceInfos', {
      guardrailComplianceInfos: ['SOC 2', 'HIPAA'].map((name, i) => ({
        _id: 'guardrails/QA' + i + '.conf', mapComplianceToListClauses: { [name]: ['QA'] },
      })),
    });
    await page.route('**/api/fetchSuspectSampleData', route => {
      const { statusFilter } = route.request().postDataJSON();
      const maliciousEvents = templates.map(({ id }, i) => ({
        filterId: id, id: statusFilter + i, status: statusFilter, severity: 'HIGH',
        timestamp: Math.floor(Date.now() / 1000), url: '/qa', method: 'POST',
      }));
      return route.fulfill({ json: { total: maliciousEvents.length, maliciousEvents } });
    });
    await page.goto('/dashboard/reports/threat?category=ENDPOINT');
    const rows = page.locator('tbody tr:visible');
    await rows.first().locator('td').first().click();
    const selected = page.getByText('1 selected', { exact: true });
    await expect(selected).toBeVisible();
    if (change === 'status') {
      await page.getByRole('tab', { name: /^Ignored/ }).click();
      await expect(page.getByRole('tab', { name: /^Ignored/ })).toHaveAttribute('aria-selected', 'true');
    } else {
      await button(page, 'SOC 2').click();
      await page.getByText('HIPAA', { exact: true }).first().click();
      await expect(button(page, 'HIPAA')).toBeVisible();
    }
    await expect(rows).toHaveCount(1);
    await expect(selected).toHaveCount(0);
    await expect(page.locator('tbody input:checked')).toHaveCount(0);
    await expect(page.getByText(/\d+ selected events?/)).toHaveCount(0);
  });
}

test.describe('Ask Akto history', () => {
  test.beforeEach(async ({ page }) => {
    await mock(page, 'fetchHistory', {
      history: [{ _id: 'qa-history', title: 'Saved question', firstPrompt: 'Saved question', lastUpdatedAt: 1790000000 }],
      total: 1,
      users: [],
    });
    await page.goto('/dashboard/ask-ai?category=ENDPOINT');
  });

  test('Tab reaches View all and Enter opens the history drawer', async ({ page }) => {
    const viewAll = button(page, 'View all');
    await expect(viewAll).toBeVisible();
    await page.getByPlaceholder('How can I help you today?').fill('Unsent draft');
    // The contact support link can precede View all in the tab order.
    await page.keyboard.press('Tab');
    if (await page.getByRole('link', { name: /contact support/i }).and(page.locator(':focus')).count()) {
      await page.keyboard.press('Tab');
    }
    await expect(viewAll).toBeFocused();
    await page.keyboard.press('Enter');
    await expect(page.locator('.flyLayout.show').getByText('Saved question', { exact: true })).toBeVisible();
  });

  test('Escape closes history, restores focus and preserves the draft', async ({ page }) => {
    const draft = page.getByPlaceholder('How can I help you today?');
    await draft.fill('Unsent draft');
    const viewAll = button(page, 'View all');
    await viewAll.press('Space');
    const drawer = page.locator('.flyLayout.show').filter({ hasText: 'History' });
    await expect(drawer).toBeVisible();
    await button(drawer, 'Close').focus();
    await page.keyboard.press('Escape');
    await expect(drawer).toHaveCount(0);
    await expect(viewAll).toBeFocused();
    await expect(draft).toHaveValue('Unsent draft');
  });
});
