const { test, expect } = require('./fixtures');

const mock = (page, endpoint, json) =>
  page.route('**/api/' + endpoint, route => route.fulfill({ json }));
const button = (page, name) => page.getByRole('button', { name, exact: true }).first();

test('Claude CLI shows the component grid total before opening the tab', async ({ page }) => {
  const agent = { id: 'agent|claude', groupKey: 'claude', rowType: 'agent', clientType: 'AI Agent', name: 'Claude CLI' };
  await mock(page, 'fetchAgenticAssetsSummary', { rows: [agent], total: 1 });
  await mock(page, 'fetchAgenticAssetDetail', { assetCollectionIds: [11], assetPluginCollectionIds: [22], assetSkillCount: 1 });
  await page.route('**/api/fetchAgenticComponentsPage', route => {
    const { apiCollectionIds, limit } = route.request().postDataJSON();
    const components = apiCollectionIds.includes(22) ? ['A', 'B', 'C'] : ['A'];
    return route.fulfill({ json: { components: components.slice(0, limit).map(name => ({ name, _type: 'Tool' })), total: components.length } });
  });

  await page.goto('/dashboard/observe/agentic-assets?category=ENDPOINT&asset=Claude%20CLI');
  const tab = page.getByRole('tab', { name: 'Components (3)', exact: true });
  await expect(tab).toHaveAttribute('aria-selected', 'false');
  await tab.click();
  await expect(tab).toHaveAttribute('aria-selected', 'true');
  await expect(page.locator('.flyLayout.show .ag-paging-row-summary-panel')).toContainText('of 3');
});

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
  await expect(page.getByPlaceholder('Search sessions...')).toBeVisible();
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
  await expect(page.getByText('Monitoring coverage', { exact: true }).first()).toBeVisible();
  await expect(page.getByText('Unavailable', { exact: true })).toHaveCount(0);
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
    await page.keyboard.press('Tab');
    await expect(button(page, 'Send message')).toBeFocused();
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

test.describe('Ask Akto regression checks', () => {
  const home = '/dashboard/ask-ai?category=ENDPOINT';
  const history = [1, 2, 3].map(i => ({
    _id: 'saved-' + i, title: 'Saved question ' + i, firstPrompt: 'Opening prompt ' + i,
    conversationType: 'COMMAND_PALETTE', lastUpdatedAt: 1790000000 - i,
  }));
  const data = { history, total: 3, users: [] };
  const draft = page => page.getByPlaceholder('How can I help you today?');
  const send = page => button(page, 'Send message');

  test.beforeEach(async ({ page }) => {
    await mock(page, 'fetchHistory', data);
    await mock(page, 'chatAndStore', { conversationId: 'created', title: 'Test', response: 'Test reply' });
  });

  test('Send submits once by keyboard and Back clears the submitted prompt', async ({ page }) => {
    const messages = [];
    page.on('request', req => {
      if (req.url().endsWith('/api/chatAndStore')) messages.push(req.postDataJSON().message);
    });
    await page.goto(home);
    await expect(send(page)).toBeDisabled();
    await draft(page).fill('Test prompt');
    await page.keyboard.press('Tab');
    await expect(send(page)).toBeFocused();
    await page.keyboard.press('Space');
    await expect(page).toHaveURL(/conversation=created/);
    await page.goBack();
    await expect(draft(page)).toHaveValue('');
    expect(messages).toEqual(['Test prompt']);
  });

  test('Tab reaches all starters and all recent cards, Enter opens a starter', async ({ page }) => {
    await page.goto(home);
    await button(page, 'View all').waitFor();
    await draft(page).focus();
    await page.keyboard.press('Tab');
    if (await page.locator('a:focus').count()) await page.keyboard.press('Tab');
    for (const name of [/Help me understand/, /Summarize my agentic/, /What attacks/, 'View all',
      /Saved question 1/, /Saved question 2/, /Saved question 3/]) {
      await expect(page.getByRole('button', { name })).toBeFocused();
      await page.keyboard.press('Tab');
    }
    await button(page, /What attacks/).press('Enter');
    await expect(page).toHaveURL(/conversation=created/);
    await page.goBack();
    await expect(draft(page)).toHaveValue('');
  });

  test('Space opens a recent card and missing conversations block follow-ups', async ({ page }) => {
    await page.route('**/api/fetchHistory', route => route.request().postDataJSON().conversationId
      ? route.fulfill({ json: { history: [] } }) : route.fallback());
    await page.goto(home);
    await button(page, /Saved question 2/).press('Space');
    await expect(page).toHaveURL(/conversation=saved-2/);
    await expect(page.getByText(/This conversation could not be found/)).toBeVisible();
    await expect(page.getByPlaceholder('Ask a follow up...')).toBeDisabled();
    await expect(send(page)).toBeDisabled();
  });

  test('Retry reloads a conversation without sending a prompt', async ({ page }) => {
    let failed = true;
    const sends = [];
    page.on('request', req => {
      if (req.url().endsWith('/api/chatAndStore')) sends.push(req);
    });
    await page.route('**/api/fetchHistory', route => failed && route.request().postDataJSON().conversationId
      ? route.fulfill({ status: 500, json: {} }) : route.fallback());
    await page.goto(home + '&conversation=saved-1');
    const error = page.getByRole('alert').filter({ hasText: 'Failed to load this conversation.' });
    await expect(error).toBeVisible();
    failed = false;
    await button(error, 'Retry').press('Enter');
    await expect(error).toHaveCount(0);
    await expect(page.getByPlaceholder('Ask a follow up...')).toBeEnabled();
    expect(sends).toHaveLength(0);
  });

  test('An existing conversation accepts a follow-up after loading', async ({ page }) => {
    await page.goto(home + '&conversation=saved-1');
    const followUp = page.getByPlaceholder('Ask a follow up...');
    await expect(followUp).toBeEnabled();
    await followUp.fill('Follow up');
    const request = page.waitForRequest('**/api/chatAndStore');
    await send(page).press('Space');
    expect((await request).postDataJSON()).toMatchObject({ conversationId: 'saved-1', message: 'Follow up' });
  });

  test('An empty successful history response still shows the empty state', async ({ page }) => {
    await page.route('**/api/fetchHistory', route => route.request().postDataJSON().limit === 50
      ? route.fulfill({ json: { history: [], total: 0 } }) : route.fallback());
    await page.goto(home);
    await button(page, 'View all').click();
    await expect(page.getByText(/No conversations found/)).toBeVisible();
    await expect(button(page, 'Retry')).toHaveCount(0);
  });

  test('Home and follow-up composers fit narrow screens', async ({ page }) => {
    for (const url of [home, home + '&conversation=missing']) {
      await mock(page, 'fetchHistory', { history: [] });
      await page.goto(url);
      for (const width of [1024, 768, 400, 320]) {
        await page.setViewportSize({ width, height: 800 });
        await expect(send(page)).toBeVisible();
        for (const control of [send(page), page.getByPlaceholder(/How can I help|Ask a follow up/)]) {
          const box = await control.boundingBox();
          expect(box.x).toBeGreaterThanOrEqual(0);
          expect(box.x + box.width).toBeLessThanOrEqual(width);
          expect(box.width).toBeGreaterThan(20);
        }
      }
    }
  });

  test('Recent history failure keeps View all and Retry restores cards', async ({ page }) => {
    let fail = true;
    await page.route('**/api/fetchHistory', route => fail && route.request().postDataJSON().limit === 3
      ? route.fulfill({ status: 500, json: {} }) : route.fallback());
    await page.goto(home);
    await expect(page.getByRole('alert').filter({ hasText: 'Could not load recent conversations.' })).toBeVisible();
    await expect(button(page, 'View all')).toBeVisible();
    fail = false;
    await button(page, 'Retry').click();
    await expect(button(page, /Saved question 1/)).toBeVisible();
    await expect(button(page, 'Retry')).toHaveCount(0);
  });

  for (const failure of [422, 500, 'timeout']) {
    test('Full history shows loading, retries ' + failure + ' and renders friendly types', async ({ page }) => {
      let release;
      const pending = new Promise(resolve => { release = resolve; });
      let fail = true;
      await page.route('**/api/fetchHistory', async route => {
        if (route.request().postDataJSON().limit !== 50 || !fail) return route.fallback();
        await pending;
        return failure === 'timeout' ? route.abort('timedout') : route.fulfill({ status: failure, json: {} });
      });
      await page.goto(home);
      await button(page, 'View all').click();
      const drawer = page.locator('.flyLayout.show');
      await expect(drawer.getByText(/Loading conversations/)).toBeVisible();
      await expect(drawer.getByText(/No conversations found/)).toHaveCount(0);
      release();
      await expect(drawer.getByRole('alert').filter({ hasText: 'Could not load conversations.' })).toBeVisible();
      await expect(drawer.getByText(/No conversations found/)).toHaveCount(0);
      fail = false;
      await button(drawer, 'Retry').click();
      await expect(drawer.getByText('Opening prompt 1', { exact: true })).toBeVisible();
      await expect(drawer.getByText('Command palette').first()).toBeVisible();
      await expect(button(drawer, 'Retry')).toHaveCount(0);
    });
  }
});

test('Identity filters work after reloading failed counts', async ({ page }) => {
  let failed = true;
  const filters = [];
  await page.route('**/api/fetchNhiIdentitiesStats', route => route.fulfill(failed
    ? { status: 500, json: {} }
    : { json: {
      statTotal: 12,
      statLifecycle: { HEALTHY: 5, EXPIRED: 3, EXPIRING_SOON: 2, NO_EXPIRY: 2 },
      statViolationsBySeverity: [{ _id: 'High', count: 2 }],
      statByType: [{ _id: 'OAuth', count: 12 }],
    } }
  ));
  await page.route('**/api/fetchAllNhiIdentities', route => {
    filters.push(route.request().postDataJSON());
    return route.fulfill({ json: { identities: [], total: 0 } });
  });
  await page.goto('/dashboard/nhi/identities?category=ENDPOINT');
  await expect(page.getByPlaceholder('Filter by identity or AI agent')).toBeVisible();
  await expect(button(page, 'Retry')).toHaveCount(0);
  failed = false;
  await page.reload();
  const expired = page.getByText('Expired (3)', { exact: true });
  await expired.click();
  await expect.poll(() => filters.at(-1)?.lifecycle).toBe('EXPIRED');
  await expired.click();
  await expect.poll(() => filters.at(-1)?.lifecycle).toBeUndefined();
  await page.getByText('OAuth (12)', { exact: true }).click();
  await expect.poll(() => filters.at(-1)?.identityType).toBe('OAuth');
  await expect(page.getByText('High (2)', { exact: true })).toBeVisible();
  await expect(button(page, 'High (2)')).toHaveCount(0);
});

for (const layout of ['new', 'old']) {
  test('Restricted users can inspect guardrail settings without editing in the ' + layout + ' layout', async ({ page }) => {
    await page.addInitScript(value => localStorage.setItem('akto.guardrailCreateLayout', value), layout);
    await mock(page, 'fetchUserPermissions', { deniedActions: ['api/createGuardrailPolicy'] });
    const policy = {
      name: 'Protect-credentials', hexId: '123456789012345678901234', active: true, severity: 'HIGH',
      description: 'Keep credentials out of prompts.', blockedMessage: 'Remove sensitive information.',
      contentFiltering: { promptAttacks: { level: 'high' } },
    };
    await mock(page, 'fetchGuardrailPolicies', { guardrailPolicies: [policy] });
    await mock(page, 'fetchGuardrailPolicyDrafts', { drafts: [] });
    const writes = [];
    await page.route(/\/api\/(createGuardrailPolicy|saveGuardrailPolicyDraft)$/, route => {
      writes.push(route.request().url());
      return route.fulfill({ status: 403, json: {} });
    });
    await page.goto('/dashboard/guardrails/policies?category=ENDPOINT');
    await page.getByText(policy.name, { exact: true }).first().click();
    const header = page.locator('.guardrail-page-header');
    const settings = page.locator('.guardrail-content-inner');
    await expect(header.getByText('Read only')).toBeVisible();
    const name = settings.getByRole('textbox', { name: /^Name/ }).first();
    await expect(name).toHaveValue(policy.name);
    await expect(name).toBeDisabled();
    const sections = page.locator('.guardrail-sidebar .guardrail-nav-item');
    const count = await sections.count();
    expect(count).toBeGreaterThan(1);
    for (let i = 0; i < count; i++) {
      await sections.nth(i).click();
      await expect(sections.nth(i)).toHaveClass(/active/);
      await expect(settings.locator('input:enabled, select:enabled, textarea:enabled, button:enabled')).toHaveCount(0);
      await expect(page.locator('.guardrail-content').getByRole('button', { name: /^(Update policy|Create policy|Save as inactive)$/, disabled: false })).toHaveCount(0);
    }
    await button(header, 'Close').click();
    await expect(header).toHaveCount(0);
    expect(writes).toEqual([]);
  });
}
