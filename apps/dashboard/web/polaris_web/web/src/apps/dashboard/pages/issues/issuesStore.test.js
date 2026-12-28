/** @jest-environment jsdom */
import IssuesStore from './issuesStore'

afterEach(() => IssuesStore.getState().resetStore())

test('Jira fields remain editable when metadata exceeds the session storage quota', () => {
    const store = IssuesStore.getState()
    const metadata = { OT: { '10001': [{ fieldId: 'customfield_1', description: 'x'.repeat(6_000_000) }] } }

    store.setCreateJiraIssueFieldMetaData(metadata)
    store.setDisplayJiraIssueFieldValues({ customfield_1: '' })
    store.updateDisplayJiraIssueFieldValues('customfield_1', 'example')

    expect(IssuesStore.getState().createJiraIssueFieldMetaData).toBe(metadata)
    expect(IssuesStore.getState().displayJiraIssueFieldValues.customfield_1).toBe('example')
    expect(sessionStorage.getItem('Akto-jira-custom-fields')).toBeNull()
})

test('logout clears cached metadata and form values for both integrations', () => {
    const store = IssuesStore.getState()
    store.setCreateJiraIssueFieldMetaData({ OT: {} })
    store.setDisplayJiraIssueFieldValues({ customfield_1: 'example' })
    store.setCreateABWorkItemFieldMetaData({ Project: {} })
    store.setDisplayABWorkItemFieldValues({ 'System.Tags': 'example' })

    store.resetStore()

    expect(IssuesStore.getState()).toEqual(store)
})
