import React, { useEffect, useRef, useState } from 'react'
import { Badge, Box, Button, ButtonGroup, Checkbox, HorizontalGrid, HorizontalStack, Icon, LegacyCard, Modal, ProgressBar, Tag, Text, TextField, Tooltip, VerticalStack } from '@shopify/polaris'
import { ChevronDownMinor, ChevronUpMinor, DeleteMinor, EditMinor, InfoMinor, NoteMinor } from '@shopify/polaris-icons'
import settingFunctions from '../module'
import PageWithMultipleCards from '../../../components/layouts/PageWithMultipleCards'
import AllowedAction from '../../../components/shared/AllowedAction'
import MarkdownViewer from '../../../components/shared/MarkdownViewer'
import func from "@/util/func"
import { usePermissions } from "@/util/permissions"

const LINEAR_DESCRIPTION_LIMIT = 250000
const PREVIEW_DELAY_MS = 800
const MAX_CUSTOM_SECTIONS = 10
const PLACEHOLDERS = ['testName', 'severity', 'method', 'endpoint', 'host', 'category', 'testRunName', 'aktoLink']
const SEVERITY_STATUS = { CRITICAL: 'critical', HIGH: 'critical', MEDIUM: 'warning', LOW: 'info' }
const DEFAULT_TYPES = ['SUMMARY', 'AKTO_LINK', 'DESCRIPTION', 'IMPACT', 'REMEDIATION', 'TAGS', 'CWE', 'CVE', 'REFERENCES', 'REQUEST_RESPONSE']
const DETAILS_FILE_TIP = "Stays in the ticket while it fits. If the ticket goes over Linear's 250,000-character limit, this section goes whole into the attached akto-finding-details.md."
const DEFAULT_SECTION_TIP = 'Always stays in the ticket description.'
const SAMPLE_SECTION = {
    type: 'CUSTOM',
    enabled: true,
    heading: 'AppSec sign-off',
    body: 'Owning team confirms the fix is live in production.\nAkto re-test of {{testName}} on {{endpoint}} passes.\nAppSec reviews and closes within the {{severity}} SLA.'
}

const SECTION_INFO = {
    SUMMARY: { label: 'Summary', help: 'Host, endpoint, HTTP method and severity' },
    AKTO_LINK: { label: 'Akto issue link', help: 'Link back to the finding in Akto' },
    DESCRIPTION: { label: 'Description', help: 'What the test checks, from the test template' },
    IMPACT: { label: 'Impact', help: 'From the test template' },
    REMEDIATION: { label: 'Remediation', help: 'From the test template, the same for every finding of this test' },
    TAGS: { label: 'Tags', help: 'From the test template' },
    CWE: { label: 'CWE', help: 'From the test template' },
    CVE: { label: 'CVE', help: 'From the test template' },
    REFERENCES: { label: 'References', help: 'From the test template' },
    REQUEST_RESPONSE: { label: 'Request and response', help: 'Test and original curl with their responses' },
    ATTACK_CONVERSATION: { label: 'Attack conversation', help: 'Every prompt Akto sent the agent, its reply and the verdict for each turn', redTeam: true, isNew: true },
    VALIDATION_REASON: { label: 'Why it was flagged', help: 'The reason this finding was marked vulnerable', redTeam: true, isNew: true },
    FINDING_REMEDIATION: { label: 'Remediation for this finding', help: 'Written for this exact finding during the test run', redTeam: true, isNew: true },
    TEST_RUN_DETAILS: { label: 'Test run details', help: 'Test run name, category, confidence and time', isNew: true }
}

const errorMessageOf = (error, fallback) => error?.response?.data?.actionErrors?.[0] || fallback

const placeholder = (name) => '{{' + name + '}}'

const LinearTicketTemplate = () => {

    const { canCall } = usePermissions()
    const nextUid = useRef(0)
    const previewRequest = useRef(0)

    const withUids = (template) => ({
        ...template,
        sections: (template?.sections || []).map(section => ({ ...section, uid: nextUid.current++ }))
    })

    const [draft, setDraft] = useState(null)
    const [loadError, setLoadError] = useState(null)
    const [isSaving, setIsSaving] = useState(false)
    const [editingUid, setEditingUid] = useState(null)
    const [editHeading, setEditHeading] = useState('')
    const [editBody, setEditBody] = useState('')
    const [showFile, setShowFile] = useState(false)
    const [preview, setPreview] = useState(null)
    const [previewError, setPreviewError] = useState(null)
    const [isPreviewLoading, setIsPreviewLoading] = useState(false)
    const [showMarkdown, setShowMarkdown] = useState(false)

    async function loadTemplate() {
        try {
            const integration = await settingFunctions.fetchLinearIntegration()
            if (!integration?.ticketTemplate) {
                setLoadError('Set up the Linear integration first.')
                return
            }
            setDraft(withUids(integration.ticketTemplate))
        } catch (error) {
            setLoadError(errorMessageOf(error, 'Could not load the ticket template'))
        }
    }

    useEffect(() => {
        loadTemplate()
    }, [])

    const toRequest = (template) => ({
        titleFormat: template.titleFormat,
        sections: template.sections.map(({ type, enabled, heading, body }) => ({ type, enabled, heading, body }))
    })

    async function refreshPreview(template) {
        const requestId = ++previewRequest.current
        setIsPreviewLoading(true)
        try {
            const result = await settingFunctions.previewLinearTicket(toRequest(template), window.location.origin)
            if (requestId === previewRequest.current) {
                setPreview(result)
                setPreviewError(null)
            }
        } catch (error) {
            if (requestId === previewRequest.current) {
                setPreview(null)
                setPreviewError(errorMessageOf(error, 'Could not build the preview'))
            }
        } finally {
            if (requestId === previewRequest.current) {
                setIsPreviewLoading(false)
            }
        }
    }

    useEffect(() => {
        if (!draft?.sections?.length) {
            return
        }
        const timer = setTimeout(() => refreshPreview(draft), PREVIEW_DELAY_MS)
        return () => clearTimeout(timer)
    }, [draft])

    function updateSections(update) {
        setDraft(prev => ({ ...prev, sections: update(prev.sections) }))
    }

    function toggleSection(uid, enabled) {
        updateSections(sections => sections.map(section => section.uid === uid ? { ...section, enabled } : section))
    }

    function moveSection(index, offset) {
        updateSections(sections => {
            const target = index + offset
            if (target < 0 || target >= sections.length) {
                return sections
            }
            const reordered = [...sections]
            const [moved] = reordered.splice(index, 1)
            reordered.splice(target, 0, moved)
            return reordered
        })
    }

    function removeSection(uid) {
        updateSections(sections => sections.filter(section => section.uid !== uid))
    }

    function openEditor(section) {
        const source = section || (customCount === 0 ? SAMPLE_SECTION : null)
        setEditingUid(section ? section.uid : 'new')
        setEditHeading(source?.heading || '')
        setEditBody(source?.body || '')
    }

    function closeEditor() {
        setEditingUid(null)
        setEditHeading('')
        setEditBody('')
    }

    function saveCustomSection() {
        const heading = editHeading.trim()
        const body = editBody.trim()
        if (editingUid === 'new') {
            updateSections(sections => [...sections, { type: 'CUSTOM', enabled: true, heading, body, uid: nextUid.current++ }])
        } else {
            updateSections(sections => sections.map(section => section.uid === editingUid ? { ...section, heading, body } : section))
        }
        closeEditor()
    }

    function insertIntoBody(name) {
        setEditBody(prev => (prev && !prev.endsWith(' ') && !prev.endsWith('\n') ? prev + ' ' : prev) + placeholder(name))
    }

    function insertIntoTitle(name) {
        setDraft(prev => ({ ...prev, titleFormat: (prev.titleFormat || '') + ' ' + placeholder(name) }))
    }

    async function save(template) {
        setIsSaving(true)
        try {
            const integration = await settingFunctions.saveLinearTicketTemplate(template ? toRequest(template) : null)
            setDraft(withUids(integration?.ticketTemplate))
            func.setToast(true, false, template ? 'Ticket template saved' : 'Ticket template reset to the Akto default')
        } catch (error) {
            func.setToast(true, true, errorMessageOf(error, 'Failed to save the ticket template'))
        } finally {
            setIsSaving(false)
        }
    }

    const canEdit = canCall('api/saveLinearTicketTemplate')
    const sections = draft?.sections || []
    const enabledCount = sections.filter(section => section.enabled).length
    const customCount = sections.filter(section => section.type === 'CUSTOM').length
    const emptyIndexes = new Set(preview?.emptySectionIndexes || [])
    const fileIndexes = new Set(preview?.fileSectionIndexes || [])
    const usedPercent = preview ? Math.min(100, Math.max(1, Math.round((preview.descriptionLength * 100) / LINEAR_DESCRIPTION_LIMIT))) : 0

    const renderPlaceholderTags = (onPick) => (
        <HorizontalStack gap="1">
            {PLACEHOLDERS.map(name => (
                <Tag key={name} onClick={() => onPick(name)}>{placeholder(name)}</Tag>
            ))}
        </HorizontalStack>
    )

    const SectionRows = sections.map((section, index) => {
        const isCustom = section.type === 'CUSTOM'
        const info = SECTION_INFO[section.type] || {}
        const label = isCustom ? (section.heading || 'Untitled section') : info.label
        const help = isCustom ? (section.body || '').split('\n')[0] : info.help
        const isEmpty = section.enabled && emptyIndexes.has(index)
        const inFile = section.enabled && fileIndexes.has(index)
        return (
            <Box
                key={section.uid}
                paddingBlockStart="3"
                paddingBlockEnd="3"
                paddingInlineStart="4"
                paddingInlineEnd="4"
                borderBlockStartWidth="1"
                borderColor="border-subdued"
                background={section.enabled ? 'bg-surface' : 'bg-subdued'}
            >
                <HorizontalStack align="space-between" blockAlign="start" wrap={false} gap="3">
                    <VerticalStack gap="1">
                        <Checkbox
                            label={
                                <HorizontalStack gap="2" blockAlign="center">
                                    <Text as="span" fontWeight="medium">{label}</Text>
                                    <Tooltip content={DEFAULT_TYPES.includes(section.type) ? DEFAULT_SECTION_TIP : DETAILS_FILE_TIP} dismissOnMouseOut>
                                        <Icon source={InfoMinor} color="subdued" />
                                    </Tooltip>
                                    {info.redTeam ? <Badge status="info" size="small">Red-team</Badge> : null}
                                    {info.isNew ? <Badge status="success" size="small">New</Badge> : null}
                                    {isCustom ? <Badge status="attention" size="small">Your section</Badge> : null}
                                    {inFile ? <Badge status="warning" size="small">In attached file</Badge> : null}
                                </HorizontalStack>
                            }
                            helpText={help}
                            checked={section.enabled}
                            disabled={!canEdit}
                            onChange={(checked) => toggleSection(section.uid, checked)}
                        />
                        {isEmpty ? <Text variant="bodySm" color="warning">Left out of this sample: it has no data for it</Text> : null}
                    </VerticalStack>
                    <HorizontalStack gap="2" wrap={false} blockAlign="center">
                        {isCustom ? (
                            <AllowedAction allowed={canEdit}>
                                <HorizontalStack gap="1" wrap={false}>
                                    <Button plain monochrome icon={EditMinor} accessibilityLabel={`Edit ${label}`} onClick={() => openEditor(section)} />
                                    <Button plain destructive icon={DeleteMinor} accessibilityLabel={`Remove ${label}`} onClick={() => removeSection(section.uid)} />
                                </HorizontalStack>
                            </AllowedAction>
                        ) : null}
                        <ButtonGroup segmented>
                            <Button size="micro" icon={ChevronUpMinor} accessibilityLabel={`Move ${label} up`} disabled={!canEdit || index === 0} onClick={() => moveSection(index, -1)} />
                            <Button size="micro" icon={ChevronDownMinor} accessibilityLabel={`Move ${label} down`} disabled={!canEdit || index === sections.length - 1} onClick={() => moveSection(index, 1)} />
                        </ButtonGroup>
                    </HorizontalStack>
                </HorizontalStack>
            </Box>
        )
    })

    const EditorColumn = (
        <VerticalStack gap="4">
            <LegacyCard>
                <LegacyCard.Section>
                    <VerticalStack gap="2">
                        <VerticalStack gap="1">
                            <Text variant="headingSm">Title</Text>
                            <Text variant="bodySm" color="subdued">Click a field to add it to the title.</Text>
                        </VerticalStack>
                        <TextField
                            label="Title format"
                            labelHidden
                            value={draft?.titleFormat || ''}
                            onChange={(titleFormat) => setDraft(prev => ({ ...prev, titleFormat }))}
                            disabled={!canEdit}
                            monospaced
                            autoComplete="off"
                        />
                        {canEdit ? renderPlaceholderTags(insertIntoTitle) : null}
                    </VerticalStack>
                </LegacyCard.Section>
            </LegacyCard>
            <LegacyCard>
                <Box padding="4">
                    <HorizontalStack align="space-between" blockAlign="center" gap="2">
                        <VerticalStack gap="1">
                            <Text variant="headingSm">Sections</Text>
                            <Text variant="bodySm" color="subdued">{`${enabledCount} of ${sections.length} on. The ticket follows this order.`}</Text>
                        </VerticalStack>
                        <AllowedAction allowed={canEdit}>
                            <Button size="slim" onClick={() => openEditor(null)} disabled={customCount >= MAX_CUSTOM_SECTIONS}>Add your own section</Button>
                        </AllowedAction>
                    </HorizontalStack>
                </Box>
                {SectionRows}
                <Box padding="4" borderBlockStartWidth="1" borderColor="border-subdued" background="bg-subdued">
                    <Text variant="bodySm" color="subdued">
                        {`Linear allows ${LINEAR_DESCRIPTION_LIMIT.toLocaleString()} characters in a description. Sections that are on by default always stay in the ticket. Other sections are added in this order while they fit, and the rest go whole into an attached akto-finding-details.md.`}
                    </Text>
                </Box>
            </LegacyCard>
        </VerticalStack>
    )

    const hasFile = preview?.fileSections?.length > 0

    const AttachmentBox = (
        <VerticalStack gap="2">
            <Text variant="headingSm">Attachments</Text>
            {hasFile ? (
                <Box borderWidth="1" borderColor="border-subdued" borderRadius="2">
                    <Box padding="3">
                        <HorizontalStack align="space-between" blockAlign="center" gap="2">
                            <HorizontalStack gap="2" blockAlign="center" wrap={false}>
                                <Icon source={NoteMinor} color="subdued" />
                                <VerticalStack gap="0">
                                    <Text fontWeight="medium">{preview.fileName}</Text>
                                    <Text variant="bodySm" color="subdued">{`${(preview.fileSizeBytes / 1024).toFixed(1)} KB · ${preview.fileSections.join(', ')}`}</Text>
                                </VerticalStack>
                            </HorizontalStack>
                            <Button size="slim" onClick={() => setShowFile(prev => !prev)}>{showFile ? 'Hide file' : 'View file'}</Button>
                        </HorizontalStack>
                    </Box>
                    {showFile ? (
                        <Box padding="4" borderBlockStartWidth="1" borderColor="border-subdued" background="bg-subdued">
                            <MarkdownViewer markdown={preview.fileContent} noPadding />
                        </Box>
                    ) : null}
                </Box>
            ) : (
                <Text variant="bodySm" color="subdued">No attachment. Turn on Attack conversation to see how a long section is attached as akto-finding-details.md.</Text>
            )}
        </VerticalStack>
    )

    const TicketCard = preview ? (
        <LegacyCard>
            <Box paddingBlockStart="3" paddingBlockEnd="3" paddingInlineStart="5" paddingInlineEnd="5" background="bg-subdued" borderBlockEndWidth="1" borderColor="border-subdued">
                <HorizontalStack gap="2" blockAlign="center">
                    <Text variant="bodySm" fontWeight="semibold">Linear ticket</Text>
                    <Badge status={SEVERITY_STATUS[preview.severity]} size="small">{func.toSentenceCase(preview.severity)}</Badge>
                    <Badge size="small">Todo</Badge>
                </HorizontalStack>
            </Box>
            <Box padding="5">
                <VerticalStack gap="4">
                    <Text variant="headingLg" breakWord>{preview.title}</Text>
                    {showMarkdown ? (
                        <TextField label="Markdown sent to Linear" labelHidden value={preview.description} multiline={30} readOnly monospaced autoComplete="off" />
                    ) : (
                        <MarkdownViewer markdown={preview.description} noPadding />
                    )}
                </VerticalStack>
            </Box>
            <Box padding="5" borderBlockStartWidth="1" borderColor="border-subdued">
                {AttachmentBox}
            </Box>
            <Box paddingBlockStart="3" paddingBlockEnd="3" paddingInlineStart="5" paddingInlineEnd="5" background="bg-subdued" borderBlockStartWidth="1" borderColor="border-subdued">
                <VerticalStack gap="2">
                    <ProgressBar progress={usedPercent} size="small" color={usedPercent >= 100 ? 'critical' : 'primary'} animated={false} />
                    <Text variant="bodySm" color="subdued">
                        {`${preview.descriptionLength.toLocaleString()} of ${LINEAR_DESCRIPTION_LIMIT.toLocaleString()} characters in the description`}
                    </Text>
                </VerticalStack>
            </Box>
        </LegacyCard>
    ) : null

    const PreviewColumn = (
        <Box position="sticky" insetBlockStart="4">
            <VerticalStack gap="3">
                <HorizontalStack align="space-between" blockAlign="center" gap="2">
                    <VerticalStack gap="1">
                        <Text variant="headingSm">Sample ticket</Text>
                        <Text variant="bodySm" color="subdued">
                            Sample red-team finding. In this sample the attack conversation is treated as too long, to show how an attached file looks.
                        </Text>
                    </VerticalStack>
                    <ButtonGroup segmented>
                        <Button size="slim" pressed={!showMarkdown} onClick={() => setShowMarkdown(false)}>Rendered</Button>
                        <Button size="slim" pressed={showMarkdown} onClick={() => setShowMarkdown(true)}>Markdown</Button>
                    </ButtonGroup>
                </HorizontalStack>
                {previewError ? <Text color="critical">{previewError}</Text> : null}
                {isPreviewLoading && !preview ? <Text color="subdued">Building preview...</Text> : TicketCard}
            </VerticalStack>
        </Box>
    )

    const components = loadError
        ? [<LegacyCard key="error" sectioned><Text color="critical">{loadError}</Text></LegacyCard>]
        : draft
            ? [
                <HorizontalGrid key="editor" columns={{ xs: 1, lg: 'minmax(0, 2fr) minmax(0, 3fr)' }} gap="5" alignItems="start">
                    {EditorColumn}
                    {PreviewColumn}
                </HorizontalGrid>,
                <Modal
                    key="section-editor"
                    open={editingUid !== null}
                    onClose={closeEditor}
                    title={editingUid === 'new' ? 'Add your own section' : 'Edit your section'}
                    primaryAction={{
                        content: 'Done',
                        onAction: saveCustomSection,
                        disabled: editHeading.trim().length === 0 && editBody.trim().length === 0
                    }}
                    secondaryActions={[{ content: 'Cancel', onAction: closeEditor }]}
                >
                    <Modal.Section>
                        <VerticalStack gap="4">
                            <TextField label="Heading" value={editHeading} onChange={setEditHeading} maxLength={200} autoComplete="off" />
                            <TextField
                                label="Text"
                                helpText="Plain English or markdown. Click a field below to add it; it is filled in for each finding."
                                value={editBody}
                                onChange={setEditBody}
                                multiline={6}
                                maxLength={10000}
                                autoComplete="off"
                            />
                            {renderPlaceholderTags(insertIntoBody)}
                        </VerticalStack>
                    </Modal.Section>
                </Modal>
            ]
            : [<LegacyCard key="loading" sectioned><Text color="subdued">Loading ticket template...</Text></LegacyCard>]

    return (
        <PageWithMultipleCards
            title="Linear ticket template"
            subtitle="Used for every Linear ticket Akto creates: from the issue page, Akto MCP and auto-create after test runs."
            backUrl="/dashboard/settings/integrations/linear"
            primaryAction={{
                content: 'Save template',
                onAction: () => save(draft),
                loading: isSaving,
                disabled: isSaving || !draft,
                requires: 'api/saveLinearTicketTemplate'
            }}
            secondaryActions={
                <AllowedAction allowed={canEdit}>
                    <Button onClick={() => save(null)} disabled={isSaving || !draft}>Reset to Akto default</Button>
                </AllowedAction>
            }
            components={components}
            fullWidth={true}
        />
    )
}

export default LinearTicketTemplate
