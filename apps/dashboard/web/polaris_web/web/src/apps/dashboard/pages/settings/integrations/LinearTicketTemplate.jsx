import React, { useEffect, useRef, useState } from 'react'
import { Badge, Box, Button, ButtonGroup, Checkbox, HorizontalGrid, HorizontalStack, LegacyCard, Modal, ProgressBar, Tag, Text, TextField, VerticalStack } from '@shopify/polaris'
import { ArrowDownMinor, ArrowUpMinor, DeleteMinor, EditMinor } from '@shopify/polaris-icons'
import settingFunctions from '../module'
import AllowedAction from '../../../components/shared/AllowedAction'
import MarkdownViewer from '../../../components/shared/MarkdownViewer'
import func from "@/util/func"
import { usePermissions, whenAllowed } from "@/util/permissions"

const LINEAR_DESCRIPTION_LIMIT = 250000
const PREVIEW_DELAY_MS = 800
const MAX_CUSTOM_SECTIONS = 10
const PLACEHOLDERS = ['testName', 'severity', 'method', 'endpoint', 'host', 'category', 'testRunName', 'aktoLink']
const SEVERITY_STATUS = { CRITICAL: 'critical', HIGH: 'critical', MEDIUM: 'warning', LOW: 'info' }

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

const LinearTicketTemplate = ({ savedTemplate, onSaved }) => {

    const { canCall } = usePermissions()
    const nextUid = useRef(0)
    const previewRequest = useRef(0)

    const withUids = (template) => ({
        ...template,
        sections: (template?.sections || []).map(section => ({ ...section, uid: nextUid.current++ }))
    })

    const [draft, setDraft] = useState(() => withUids(savedTemplate))
    const [isSaving, setIsSaving] = useState(false)
    const [editingUid, setEditingUid] = useState(null)
    const [editHeading, setEditHeading] = useState('')
    const [editBody, setEditBody] = useState('')
    const [findingRef, setFindingRef] = useState('')
    const [preview, setPreview] = useState(null)
    const [previewError, setPreviewError] = useState(null)
    const [isPreviewLoading, setIsPreviewLoading] = useState(false)
    const [showMarkdown, setShowMarkdown] = useState(false)

    useEffect(() => {
        setDraft(withUids(savedTemplate))
    }, [savedTemplate])

    const toRequest = (template) => ({
        titleFormat: template.titleFormat,
        sections: template.sections.map(({ type, enabled, heading, body }) => ({ type, enabled, heading, body }))
    })

    async function refreshPreview(template, ref) {
        const requestId = ++previewRequest.current
        setIsPreviewLoading(true)
        try {
            const result = await settingFunctions.previewLinearTicket(toRequest(template), ref.trim(), window.location.origin)
            if (requestId === previewRequest.current) {
                setPreview(result)
                setPreviewError(null)
            }
        } catch (error) {
            if (requestId === previewRequest.current) {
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
        const timer = setTimeout(() => refreshPreview(draft, findingRef), PREVIEW_DELAY_MS)
        return () => clearTimeout(timer)
    }, [draft, findingRef])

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
        setEditingUid(section ? section.uid : 'new')
        setEditHeading(section?.heading || '')
        setEditBody(section?.body || '')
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
            onSaved(integration?.ticketTemplate)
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
                paddingBlockStart="2"
                paddingBlockEnd="2"
                paddingInlineStart="2"
                paddingInlineEnd="4"
                borderBlockStartWidth="1"
                borderColor="border-subdued"
                background={section.enabled ? 'bg-surface' : 'bg-subdued'}
            >
                <HorizontalStack align="space-between" blockAlign="start" wrap={false} gap="2">
                    <HorizontalStack blockAlign="start" wrap={false} gap="2">
                        <VerticalStack>
                            <Button plain monochrome size="slim" icon={ArrowUpMinor} accessibilityLabel={`Move ${label} up`} disabled={!canEdit || index === 0} onClick={() => moveSection(index, -1)} />
                            <Button plain monochrome size="slim" icon={ArrowDownMinor} accessibilityLabel={`Move ${label} down`} disabled={!canEdit || index === sections.length - 1} onClick={() => moveSection(index, 1)} />
                        </VerticalStack>
                        <VerticalStack gap="1">
                            <Checkbox
                                label={
                                    <HorizontalStack gap="2" blockAlign="center">
                                        <Text as="span" fontWeight="medium">{label}</Text>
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
                            {isEmpty ? <Text variant="bodySm" color="warning">Not in the preview ticket: this finding has no data for it</Text> : null}
                        </VerticalStack>
                    </HorizontalStack>
                    {isCustom ? (
                        <AllowedAction allowed={canEdit}>
                            <ButtonGroup>
                                <Button plain monochrome icon={EditMinor} accessibilityLabel={`Edit ${label}`} onClick={() => openEditor(section)} />
                                <Button plain destructive icon={DeleteMinor} accessibilityLabel={`Remove ${label}`} onClick={() => removeSection(section.uid)} />
                            </ButtonGroup>
                        </AllowedAction>
                    ) : null}
                </HorizontalStack>
            </Box>
        )
    })

    const TitleBox = (
        <Box padding="4" borderWidth="1" borderColor="border-subdued" borderRadius="3">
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
        </Box>
    )

    const SectionsBox = (
        <Box borderWidth="1" borderColor="border-subdued" borderRadius="3" overflowX="hidden" overflowY="hidden">
            <Box padding="4">
                <HorizontalStack align="space-between" blockAlign="center" gap="2">
                    <VerticalStack gap="1">
                        <Text variant="headingSm">Sections</Text>
                        <Text variant="bodySm" color="subdued">{`${enabledCount} of ${sections.length} on. Reorder with the arrows.`}</Text>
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
        </Box>
    )

    const TicketCard = preview ? (
        <Box borderWidth="1" borderColor="border" borderRadius="3" background="bg-surface" overflowX="hidden" overflowY="hidden">
            <Box paddingBlockStart="3" paddingBlockEnd="3" paddingInlineStart="4" paddingInlineEnd="4" background="bg-subdued" borderBlockEndWidth="1" borderColor="border-subdued">
                <HorizontalStack align="space-between" blockAlign="center" gap="2">
                    <HorizontalStack gap="2" blockAlign="center">
                        <Text variant="bodySm" fontWeight="semibold">Linear ticket</Text>
                        {preview.severity ? <Badge status={SEVERITY_STATUS[preview.severity]} size="small">{func.toSentenceCase(preview.severity)}</Badge> : null}
                    </HorizontalStack>
                    {preview.fileSections?.length > 0 ? <Badge size="small">{`1 attached file: ${preview.fileName}`}</Badge> : null}
                </HorizontalStack>
            </Box>
            <Box padding="5">
                <VerticalStack gap="4">
                    <Text variant="headingLg" breakWord>{preview.title}</Text>
                    {showMarkdown ? (
                        <TextField label="Markdown sent to Linear" labelHidden value={preview.description} multiline={24} readOnly monospaced autoComplete="off" />
                    ) : (
                        <MarkdownViewer markdown={preview.description} noPadding inertLinks />
                    )}
                </VerticalStack>
            </Box>
            <Box paddingBlockStart="3" paddingBlockEnd="3" paddingInlineStart="4" paddingInlineEnd="4" background="bg-subdued" borderBlockStartWidth="1" borderColor="border-subdued">
                <VerticalStack gap="2">
                    <ProgressBar progress={usedPercent} size="small" color={usedPercent >= 100 ? 'critical' : 'primary'} animated={false} />
                    <Text variant="bodySm" color="subdued">
                        {`${preview.descriptionLength.toLocaleString()} of ${LINEAR_DESCRIPTION_LIMIT.toLocaleString()} characters`}
                    </Text>
                    {preview.fileSections?.length > 0 ? (
                        <Text variant="bodySm">{`Moved whole to ${preview.fileName}: ${preview.fileSections.join(', ')}`}</Text>
                    ) : null}
                </VerticalStack>
            </Box>
        </Box>
    ) : null

    const PreviewColumn = (
        <Box position="sticky" insetBlockStart="4">
            <VerticalStack gap="3">
                <HorizontalStack align="space-between" blockAlign="end" gap="2">
                    <VerticalStack gap="1">
                        <Text variant="headingSm">Preview</Text>
                        <Text variant="bodySm" color="subdued">
                            {preview ? `Built from "${preview.findingName}", exactly as it will be sent to Linear.` : 'Built from a real finding in your account.'}
                        </Text>
                    </VerticalStack>
                    <ButtonGroup segmented>
                        <Button size="slim" pressed={!showMarkdown} onClick={() => setShowMarkdown(false)}>Rendered</Button>
                        <Button size="slim" pressed={showMarkdown} onClick={() => setShowMarkdown(true)}>Markdown</Button>
                    </ButtonGroup>
                </HorizontalStack>
                <TextField
                    label="Preview with a finding"
                    labelHidden
                    placeholder="Paste an Akto issue link, or leave empty for the latest open issue"
                    value={findingRef}
                    onChange={setFindingRef}
                    clearButton
                    onClearButtonClick={() => setFindingRef('')}
                    autoComplete="off"
                />
                {previewError ? <Text color="critical">{previewError}</Text> : null}
                {isPreviewLoading && !preview ? <Text color="subdued">Building preview...</Text> : TicketCard}
            </VerticalStack>
        </Box>
    )

    return (
        <LegacyCard
            primaryFooterAction={{
                content: isSaving ? 'Saving...' : 'Save template',
                onAction: () => save(draft),
                disabled: isSaving,
                loading: isSaving,
                ...whenAllowed(canEdit)
            }}
            secondaryFooterActions={[{
                content: 'Reset to Akto default',
                onAction: () => save(null),
                disabled: isSaving,
                ...whenAllowed(canEdit)
            }]}
        >
            <LegacyCard.Section>
                <VerticalStack gap="2">
                    <Text variant="headingMd">Ticket template</Text>
                    <Text variant="bodyMd" color="subdued">
                        Pick what goes into every Linear ticket Akto creates and add your own sections. Sections without data for a finding are left out.
                    </Text>
                    <HorizontalStack gap="2">
                        <Badge>Issue page</Badge>
                        <Badge>Akto MCP</Badge>
                        <Badge>Auto-create after test runs</Badge>
                    </HorizontalStack>
                </VerticalStack>
            </LegacyCard.Section>
            <LegacyCard.Section>
                <HorizontalGrid columns={{ xs: 1, lg: 2 }} gap="5" alignItems="start">
                    <VerticalStack gap="4">
                        {TitleBox}
                        {SectionsBox}
                    </VerticalStack>
                    {PreviewColumn}
                </HorizontalGrid>
            </LegacyCard.Section>
            <Modal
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
                        <TextField label="Heading" value={editHeading} onChange={setEditHeading} maxLength={200} placeholder="AppSec sign-off" autoComplete="off" />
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
        </LegacyCard>
    )
}

export default LinearTicketTemplate
