import React, { useEffect, useState } from 'react'
import CopyCommand from '../../../components/shared/CopyCommand';
import IntegrationsLayout from './IntegrationsLayout';
import { Autocomplete, Badge, Banner, Box, Button, Checkbox, Divider, Form, FormLayout, HorizontalStack, LegacyCard, Link, Text, TextField, VerticalStack } from '@shopify/polaris';
import { DeleteMinor, EditMinor, PlusMinor } from '@shopify/polaris-icons';
import func from "@/util/func"
import settingRequests from '../api';
import SpinnerCentered from "../../../components/progress/SpinnerCentered"
import StepsComponent from './components/StepsComponent';
import Details from './components/Details';
import DeleteModal from './components/DeleteModal';
import { rolesOptions, getRoleDisplayName } from '../roles/Roles';
import { usePermissions } from '@/util/permissions';
import AllowedAction from '../../../components/shared/AllowedAction';

function dashboardActionError(err, fallback) {
    const list = err?.response?.data?.actionErrors
    return (list && list[0]) || fallback
}

/** Masked value from API (e.g. Constants.ASTERISK); null if not configured. */
function managementApiTokenMaskedFromResponse(resp) {
    const t = resp?.managementApiToken
    if (t == null || String(t).trim() === '') return null
    return String(t)
}

function OktaIntegration() {
    const hostname = window.location.origin
    const { canCall } = usePermissions()

    const [componentType, setComponentType] = useState(0)
    const [loading, setLoading] = useState(false)
    const [clientId, setClientId] = useState('')
    const [clientSecret, setClientSecret] = useState('')
    const [setupApiToken, setSetupApiToken] = useState('')
    /** Masked Management API token string from server; null when not set. */
    const [managementApiTokenMasked, setManagementApiTokenMasked] = useState(null)
    const hasSavedManagementToken = Boolean(managementApiTokenMasked)
    const managementApiTokenDisplay = hasSavedManagementToken
        ? managementApiTokenMasked
        : 'Not set (optional)'
    const [editApiToken, setEditApiToken] = useState('')
    const [savingSettings, setSavingSettings] = useState(false)
    const [oktaDomain, setOktaDomain] = useState('')
    const [authorizationServerId, setAuthorizationServerId] = useState('')
    const [showDeleteModal, setShowDeleteModal] = useState(false)
    const [nextButtonActive, setNextButtonActive] = useState(true)

    /** Okta group → Akto user role (how that Okta user is represented in Akto) */
    const [oktaGroupToAktoUserRoleMap, setOktaGroupToAktoUserRoleMap] = useState({})
    const [editMode, setEditMode] = useState(false)
    const [newGroupName, setNewGroupName] = useState('')
    const [newAktoRole, setNewAktoRole] = useState('')
    /** Text shown in Akto role Autocomplete (matches Okta group name field UX). */
    const [aktoRoleText, setAktoRoleText] = useState('')
    const [savedOktaGroupToAktoUserRoleMap, setSavedOktaGroupToAktoUserRoleMap] = useState({})

    /** Master on/off switch for the background sync that writes Okta groups into device tags for
     * every org user. Disabled until a Management API token exists, since the sync needs one. */
    const [syncGroupsToUserTags, setSyncGroupsToUserTags] = useState(false)
    const [removeAccessWithoutGroup, setRemoveAccessWithoutGroup] = useState(false)
    // saved values, so Cancel puts the checkboxes back
    const [savedToggles, setSavedToggles] = useState({ syncGroupsToUserTags: false, removeAccessWithoutGroup: false })
    /** Fetched from Okta Management API (all groups) when Edit + API token; used to autosuggest group name. */
    const [oktaGroupNames, setOktaGroupNames] = useState([])
    const [loadingOktaGroups, setLoadingOktaGroups] = useState(false)
    /** Custom roles fetched from server; combined with standard rolesOptions for the Akto role autocomplete. */
    const [customRoleOptions, setCustomRoleOptions] = useState([])

    const redirectUri = `${hostname}/authorization-code/callback`
    const initiateLoginUri = `${hostname}/okta-initiate-login?accountId=${window.ACTIVE_ACCOUNT}`

    const integrationSteps = [
        { text: "Go to your Okta admin console. Go inside 'Applications' tab and click on 'Create App Integration' button." },
        { text: "In 'Sign-in Method', choose 'OIDC - OpenID Connect' and in 'Application type', choose 'Web Application'." },
        { text: "In 'App integration name' field, fill 'Akto'." },
        { text: "In 'Sign-in redirect URIs' field, fill the below URL below.", component: <CopyCommand command={redirectUri} /> },
        { text: "In 'Initiate login URI' field, fill the below URL below. (Required only if you are using 'Login initiated by Okta' option)", component: <CopyCommand command={initiateLoginUri} /> },
        { text: "In 'Assignments' choose the access you required and then click on 'Save'." },
        { text: "Copy the 'CLIENT_ID' and 'CLIENT_SECRET'." },
        { text: "Add a groups claim to your Okta authorization server access token so Akto can map Okta groups to Akto roles." },
        { text: "Optional API token (Security → API → Tokens): Akto reads groups from the access token first; if the token has no groups, it fetches membership from Okta’s Management API at login." },
    ]

    const resetMappingDraft = () => {
        setNewGroupName('')
        setNewAktoRole('')
        setAktoRoleText('')
    }

    const handleSubmit = async () => {
        if (!clientId || !clientSecret || !oktaDomain) {
            func.setToast(true, true, "Fill all required fields")
            return
        }
        const addResp = await settingRequests.addOktaSso(
            clientId,
            clientSecret,
            authorizationServerId,
            oktaDomain,
            redirectUri,
            setupApiToken.trim() || undefined
        )
        func.setToast(true, false, "Okta SSO saved successfully!")
        setManagementApiTokenMasked(managementApiTokenMaskedFromResponse(addResp))
        setSetupApiToken('')
        setComponentType(2)
    }

    const formComponent = (
        <LegacyCard.Section title="Fill details">
            <Form onSubmit={handleSubmit}>
                <FormLayout>
                    <TextField label={<Text fontWeight="medium" variant="bodySm">Client ID of Okta's Application</Text>}
                        placeholder="Enter your client Id" onChange={setClientId} value={clientId} />
                    <TextField label={<Text fontWeight="medium" variant="bodySm">Client Secret of Okta's Application</Text>}
                        placeholder="Enter your client secret" onChange={setClientSecret} value={clientSecret} type="password" />
                    <TextField label={<Text fontWeight="medium" variant="bodySm">Authorization server Id of Okta's Application</Text>}
                        placeholder="Enter your authorization server Id" onChange={setAuthorizationServerId} value={authorizationServerId} />
                    <TextField label={<Text fontWeight="medium" variant="bodySm">Domain name of Okta's Application</Text>}
                        placeholder="Enter the domain name of your Okta console" onChange={setOktaDomain} value={oktaDomain} />
                    <TextField
                        label={<Text fontWeight="medium" variant="bodySm">Okta API token (optional)</Text>}
                        placeholder="Security → API → Tokens — used if groups are not in the access token"
                        onChange={setSetupApiToken} value={setupApiToken} type="password"
                        autoComplete="new-password" name="okta-sso-management-api-token-setup"
                        helpText="Used only to read group membership from Okta when groups are not in the access token."
                    />
                    <HorizontalStack align="end">
                        <AllowedAction allowed={canCall('api/addOktaSso')}>
                        <Button submit primary size="medium">Submit</Button>
                        </AllowedAction>
                    </HorizontalStack>
                </FormLayout>
            </Form>
        </LegacyCard.Section>
    )

    const fetchData = async () => {
        setLoading(true)
        try {
            const resp = await settingRequests.fetchOktaSso()
            if (resp.clientId != null && resp.clientId.length > 0) {
                setClientId(resp.clientId)
                setAuthorizationServerId(resp.authorisationServerId)
                setOktaDomain(resp.oktaDomain)
                setManagementApiTokenMasked(managementApiTokenMaskedFromResponse(resp))
                const grpMap = resp.oktaGroupToAktoUserRoleMap || {}
                setOktaGroupToAktoUserRoleMap(grpMap)
                setSavedOktaGroupToAktoUserRoleMap(grpMap)
                setSyncGroupsToUserTags(resp.syncGroupsToUserTags === true)
                setRemoveAccessWithoutGroup(resp.removeAccessWithoutGroup === true)
                setSavedToggles({ syncGroupsToUserTags: resp.syncGroupsToUserTags === true, removeAccessWithoutGroup: resp.removeAccessWithoutGroup === true })
                setComponentType(2)
            }
        } catch {
            setNextButtonActive(false)
        } finally {
            setLoading(false)
        }
    }

    const handleAddMapping = () => {
        const trimmed = newGroupName.trim()
        if (!trimmed) {
            func.setToast(true, true, "Group name cannot be empty")
            return
        }
        if (!newAktoRole) {
            func.setToast(true, true, 'Select an Akto role from the suggestions or type the full role name.')
            return
        }
        const usedRoles = Object.values(oktaGroupToAktoUserRoleMap)
        if (usedRoles.includes(newAktoRole)) {
            func.setToast(true, true, "One-to-one mapping only: this Akto role is already assigned to another Okta group.")
            return
        }
        if (oktaGroupToAktoUserRoleMap[trimmed]) {
            func.setToast(true, true, "This Okta group is already mapped. Remove it first to change.")
            return
        }
        const nextMap = { ...oktaGroupToAktoUserRoleMap, [trimmed]: newAktoRole }
        setOktaGroupToAktoUserRoleMap(nextMap)
        resetMappingDraft()
    }

    const handleRemoveGroupMapping = (name) => {
        setOktaGroupToAktoUserRoleMap(prev => {
            const next = { ...prev }
            delete next[name]
            return next
        })
    }

    const handleSaveSettings = async () => {
        setSavingSettings(true)
        try {
            let toastMsg = 'Group mappings saved successfully!'
            let resp
            const removeAccess = removeAccessWithoutGroup && Object.keys(oktaGroupToAktoUserRoleMap).length > 0
            const baseOpts = { syncGroupsToUserTags, removeAccessWithoutGroup: removeAccess }
            if (!hasSavedManagementToken) {
                const t = editApiToken.trim()
                resp = await settingRequests.saveOktaGroupRoleMapping(
                    oktaGroupToAktoUserRoleMap,
                    t ? { ...baseOpts, managementApiToken: t } : baseOpts
                )
                if (t) toastMsg = 'Group mappings and API token saved.'
            } else {
                const trimmed = editApiToken.trim()
                if (trimmed === '') {
                    resp = await settingRequests.saveOktaGroupRoleMapping(oktaGroupToAktoUserRoleMap, { ...baseOpts, managementApiToken: null })
                    toastMsg = 'Group mappings saved. Management API token removed.'
                } else {
                    resp = await settingRequests.saveOktaGroupRoleMapping(oktaGroupToAktoUserRoleMap, { ...baseOpts, managementApiToken: trimmed })
                    const unchangedMask = managementApiTokenMasked != null && trimmed === String(managementApiTokenMasked).trim()
                    toastMsg = unchangedMask
                        ? 'Group mappings saved successfully!'
                        : 'Group mappings and API token updated.'
                }
            }
            setManagementApiTokenMasked(managementApiTokenMaskedFromResponse(resp))
            setSavedOktaGroupToAktoUserRoleMap({ ...oktaGroupToAktoUserRoleMap })
            setRemoveAccessWithoutGroup(removeAccess)
            setSavedToggles({ syncGroupsToUserTags, removeAccessWithoutGroup: removeAccess })
            setEditMode(false)
            resetMappingDraft()
            setEditApiToken('')
            func.setToast(true, false, toastMsg)
        } catch (e) {
            func.setToast(true, true, dashboardActionError(e, 'Could not save settings.'))
        } finally {
            setSavingSettings(false)
        }
    }

    const handleCancelEdit = () => {
        setOktaGroupToAktoUserRoleMap({ ...savedOktaGroupToAktoUserRoleMap })
        setSyncGroupsToUserTags(savedToggles.syncGroupsToUserTags)
        setRemoveAccessWithoutGroup(savedToggles.removeAccessWithoutGroup)
        setEditMode(false)
        setEditApiToken('')
        setOktaGroupNames([])
        setCustomRoleOptions([])
        resetMappingDraft()
    }

    const handleEditClick = async () => {
        setEditMode(true)
        setSavedOktaGroupToAktoUserRoleMap({ ...oktaGroupToAktoUserRoleMap })
        setEditApiToken(hasSavedManagementToken ? (managementApiTokenMasked || '') : '')
        setOktaGroupNames([])
        setNewGroupName('')
        setNewAktoRole('')
        setAktoRoleText('')

        const [oktaGroupsResult, customRolesResult] = await Promise.allSettled([
            hasSavedManagementToken ? (() => { setLoadingOktaGroups(true); return settingRequests.fetchOktaGroups() })() : Promise.resolve(null),
            settingRequests.getCustomRoles(),
        ])

        if (oktaGroupsResult.status === 'fulfilled' && oktaGroupsResult.value != null) {
            const names = oktaGroupsResult.value?.oktaGroupNames || []
            setOktaGroupNames(Array.isArray(names) ? names : [])
        } else if (oktaGroupsResult.status === 'rejected') {
            func.setToast(true, true, dashboardActionError(oktaGroupsResult.reason, 'Could not fetch Okta groups.'))
        }
        setLoadingOktaGroups(false)

        if (customRolesResult.status === 'fulfilled') {
            const roles = customRolesResult.value?.roles || []
            setCustomRoleOptions(roles.map(r => ({ label: r.name, value: r.name })))
        }
    }

    const handleDelete = async () => {
        await settingRequests.deleteOktaSso()
        func.setToast(true, false, "Okta SSO credentials deleted successfully.")
        setShowDeleteModal(false)
        setManagementApiTokenMasked(null)
        setComponentType(0)
    }

    const listValues = [
        { title: "Client Id", value: clientId },
        { title: "Authorisation server Id", value: authorizationServerId },
        { title: "Domain name", value: oktaDomain },
        { title: "Management API token", value: managementApiTokenDisplay },
    ]

    useEffect(() => { fetchData() }, [])

    // Clearing the API token mid-edit must turn group sync back off — it cannot run without one.
    useEffect(() => {
        if (editApiToken.trim() === '' && syncGroupsToUserTags) {
            setSyncGroupsToUserTags(false)
        }
    }, [editApiToken])

    const hasGroupMappings = Object.keys(oktaGroupToAktoUserRoleMap).length > 0
    const tokenWillBePresentInEdit = editApiToken.trim() !== ''

    const mappingRows = Object.entries(oktaGroupToAktoUserRoleMap).map(([name, role], index) => (
        <React.Fragment key={name}>
            {index > 0 && <Divider />}
            <Box paddingBlockStart="2" paddingBlockEnd="2">
                <HorizontalStack align="space-between" blockAlign="center">
                    <Box width="40%">
                        <Text variant="bodyMd" fontWeight="medium">{name}</Text>
                    </Box>
                    <HorizontalStack gap="3" blockAlign="center">
                        <Badge>{getRoleDisplayName(role)}</Badge>
                        {editMode && (
                            <Button plain destructive icon={DeleteMinor} onClick={() => handleRemoveGroupMapping(name)} accessibilityLabel="Remove mapping" />
                        )}
                    </HorizontalStack>
                </HorizontalStack>
            </Box>
        </React.Fragment>
    ))

    const viewModeContent = (
        <VerticalStack gap="4">
            {hasGroupMappings ? (
                <VerticalStack gap="2">
                    <Text fontWeight="semibold" variant="headingXs" color="subdued">Okta group → Akto role</Text>
                    <Box borderWidth="1" borderColor="border-subdued" borderRadius="2" padding="3">
                        <VerticalStack gap="0">
                            <Box paddingBlockEnd="2">
                                <HorizontalStack align="space-between" blockAlign="center">
                                    <Box width="40%"><Text variant="bodySm" fontWeight="semibold" color="subdued">Okta group</Text></Box>
                                    <Text variant="bodySm" fontWeight="semibold" color="subdued">Akto role</Text>
                                </HorizontalStack>
                            </Box>
                            <Divider />
                            {mappingRows}
                        </VerticalStack>
                    </Box>
                </VerticalStack>
            ) : (
                <Box padding="4" borderWidth="1" borderColor="border-subdued" borderRadius="2">
                    <Text variant="bodyMd" color="subdued" alignment="center">
                        No group mappings yet. Use Edit to add mappings and optional API access.
                    </Text>
                </Box>
            )}
            <HorizontalStack gap="2" blockAlign="center" wrap>
                <Text variant="bodySm" fontWeight="semibold" color="subdued">Management API token</Text>
                <Badge status={hasSavedManagementToken ? 'success' : 'info'}>
                    {hasSavedManagementToken ? 'Configured' : 'Not set'}
                </Badge>
                <Text variant="bodySm" color="subdued">
                    {hasSavedManagementToken
                        ? 'Required for the group sync setting below.'
                        : 'Set a token to unlock the group sync setting below.'}
                </Text>
            </HorizontalStack>
            <HorizontalStack gap="2" blockAlign="center" wrap>
                <Text variant="bodySm" fontWeight="semibold" color="subdued">Remove access for users not in a mapped group</Text>
                <Badge status={savedToggles.removeAccessWithoutGroup ? 'success' : 'info'}>
                    {savedToggles.removeAccessWithoutGroup ? 'On' : 'Off'}
                </Badge>
                <Text variant="bodySm" color="subdued">
                    {savedToggles.removeAccessWithoutGroup
                        ? 'Users not in any mapped group lose access at login. Admins keep their role.'
                        : 'Users not in any mapped group get the Security Engineer role at login.'}
                </Text>
            </HorizontalStack>
            {hasSavedManagementToken && (
                <HorizontalStack gap="2" blockAlign="center" wrap>
                    <Text variant="bodySm" fontWeight="semibold" color="subdued">Sync Okta groups to device tags</Text>
                    <Badge status={syncGroupsToUserTags ? 'success' : 'info'}>
                        {syncGroupsToUserTags ? 'On' : 'Off'}
                    </Badge>
                    <Text variant="bodySm" color="subdued">
                        {syncGroupsToUserTags
                            ? 'Every Okta group is kept in sync as a "group" tag for every user in the background.'
                            : 'Off — no group tags are written.'}
                    </Text>
                </HorizontalStack>
            )}
        </VerticalStack>
    )

    const allRoleOptions = [...rolesOptions, ...customRoleOptions]
    const usedRolesForAdd = Object.values(oktaGroupToAktoUserRoleMap)
    const availableRoleOptions = allRoleOptions.filter((r) => !usedRolesForAdd.includes(r.value))
    const roleAutocompleteQuery = (aktoRoleText || '').trim().toLowerCase()
    const roleAutocompleteOptions = availableRoleOptions
        .filter((r) => !roleAutocompleteQuery || r.label.toLowerCase().includes(roleAutocompleteQuery) || r.value.toLowerCase().includes(roleAutocompleteQuery))
        .map((r) => ({ label: r.label, value: r.value }))

    const editModeContent = (
        <VerticalStack gap="4">
            <Text fontWeight="semibold" variant="headingXs">Group → role mappings</Text>
            {hasGroupMappings ? (
                <Box borderWidth="1" borderColor="border-subdued" borderRadius="2" padding="3">
                    <VerticalStack gap="0">{mappingRows}</VerticalStack>
                </Box>
            ) : (
                <Text variant="bodySm" color="subdued">
                    Add mappings below, or save with only an API token if you use convention-based group names.
                </Text>
            )}
            <Text fontWeight="semibold" variant="headingXs">Add mapping</Text>
            <Text variant="bodySm" color="subdued">
                One-to-one mapping: each Okta group maps to one Akto role, and each role can be used only once.
                Use the exact Okta group name (from the access token or from Okta when using the Management API).
                {hasSavedManagementToken && oktaGroupNames.length > 0 && ' Suggestions are loaded from Okta.'}
            </Text>
            <HorizontalStack gap="3" blockAlign="end" wrap={false}>
                <Box minWidth="200px" width="100%">
                    {hasSavedManagementToken && oktaGroupNames.length > 0 ? (
                        <Autocomplete
                            options={oktaGroupNames
                                .filter((name) => {
                                    const q = (newGroupName || '').trim().toLowerCase()
                                    return !q || name.toLowerCase().includes(q)
                                })
                                .map((name) => ({ label: name, value: name }))}
                            selected={newGroupName && oktaGroupNames.includes(newGroupName) ? [newGroupName] : []}
                            onSelect={(selected) => setNewGroupName(selected.length > 0 ? selected[0] : '')}
                            textField={
                                <Autocomplete.TextField
                                    label="Okta group name"
                                    value={newGroupName}
                                    onChange={setNewGroupName}
                                    placeholder={loadingOktaGroups ? 'Loading groups…' : 'e.g. Akto Admin'}
                                    autoComplete="off"
                                    disabled={loadingOktaGroups}
                                />
                            }
                        />
                    ) : (
                        <TextField
                            label="Okta group name"
                            placeholder={loadingOktaGroups ? 'Loading groups…' : 'e.g. Akto Admin'}
                            value={newGroupName}
                            onChange={setNewGroupName}
                            autoComplete="off"
                            disabled={loadingOktaGroups}
                        />
                    )}
                </Box>
                <Box minWidth="200px" width="100%">
                    <Autocomplete
                        options={roleAutocompleteOptions}
                        selected={newAktoRole && allRoleOptions.some((r) => r.value === newAktoRole) ? [newAktoRole] : []}
                        onSelect={(selected) => {
                            const v = selected.length > 0 ? selected[0] : ''
                            setNewAktoRole(v)
                            setAktoRoleText(v ? getRoleDisplayName(v) : '')
                        }}
                        textField={
                            <Autocomplete.TextField
                                label="Akto role"
                                value={aktoRoleText}
                                onChange={(v) => {
                                    setAktoRoleText(v)
                                    const vTrim = v.trim()
                                    const exact = availableRoleOptions.find(
                                        (r) => r.label.toLowerCase() === vTrim.toLowerCase()
                                            || r.value.toLowerCase() === vTrim.toLowerCase()
                                    )
                                    if (exact) setNewAktoRole(exact.value)
                                    else setNewAktoRole('')
                                }}
                                placeholder="Search or select Akto role"
                                autoComplete="off"
                            />
                        }
                    />
                </Box>
                <Box paddingBlockStart="6"><Button onClick={handleAddMapping}>Add</Button></Box>
            </HorizontalStack>
            <Divider />
            <Text fontWeight="semibold" variant="headingXs">Management API token</Text>
            <Text variant="bodySm" color="subdued">
                Optional (Okta: Security → API → Tokens). Required to enable group sync below.
            </Text>
            <TextField
                label="API token"
                type="password"
                value={editApiToken}
                onChange={setEditApiToken}
                autoComplete="new-password"
                name="okta-sso-management-api-token-edit"
                placeholder={hasSavedManagementToken ? undefined : 'Paste SSWS token if needed'}
                helpText={hasSavedManagementToken ? undefined : 'Paste an SSWS token from Okta to unlock group sync below.'}
            />
            <Checkbox
                label="Sync Okta groups to device tags"
                checked={syncGroupsToUserTags}
                onChange={setSyncGroupsToUserTags}
                disabled={!tokenWillBePresentInEdit}
                helpText={tokenWillBePresentInEdit
                    ? 'Every Okta group is kept in sync as a "group" tag for every user in the background.'
                    : 'Set a Management API token above to enable this.'}
            />
            <Checkbox
                label="Remove access for users not in a mapped group"
                checked={removeAccessWithoutGroup && Object.keys(oktaGroupToAktoUserRoleMap).length > 0}
                onChange={setRemoveAccessWithoutGroup}
                disabled={Object.keys(oktaGroupToAktoUserRoleMap).length === 0}
                helpText={Object.keys(oktaGroupToAktoUserRoleMap).length === 0
                    ? "Map at least one Okta group to a role first."
                    : "At every Okta login, users get the role of their mapped group in all products (the highest role if they are in several groups). When on, users not in any mapped group lose access, and Admins keep their role. When off, users not in any mapped group get the Security Engineer role, and Admins are also updated from their groups."}
            />
            {removeAccessWithoutGroup && Object.keys(oktaGroupToAktoUserRoleMap).length > 0 ? (
                <Banner status="warning">
                    <Text as="p">Users not in any mapped Okta group will lose access at their next login. Admins are not affected.</Text>
                </Banner>
            ) : null}
            <HorizontalStack align="end" gap="2">
                <Button onClick={handleCancelEdit}>Cancel</Button>
                <AllowedAction allowed={canCall('api/saveOktaGroupRoleMapping')}>
                <Button primary loading={savingSettings} onClick={handleSaveSettings}>Save</Button>
                </AllowedAction>
            </HorizontalStack>
        </VerticalStack>
    )

    const roleMappingCard = (
        <LegacyCard>
            <LegacyCard.Section>
                <VerticalStack gap="3">
                    <HorizontalStack align="space-between" blockAlign="center" wrap={false}>
                        <VerticalStack gap="1">
                            <Text fontWeight="semibold" variant="headingSm">Group mapping &amp; API access</Text>
                            <Text variant="bodyMd" color="subdued">
                                Map Okta groups to Akto roles and device tags, and optionally set a Management API token. Edit updates everything in one place.
                            </Text>
                        </VerticalStack>
                        {!editMode && (
                            <Box flexShrink={0}>
                                <AllowedAction allowed={canCall('api/saveOktaGroupRoleMapping')}>
                                <Button
                                    icon={hasGroupMappings || hasSavedManagementToken ? EditMinor : PlusMinor}
                                    onClick={handleEditClick} primary size="medium"
                                >
                                    {hasGroupMappings || hasSavedManagementToken ? 'Edit' : 'Set up'}
                                </Button>
                                </AllowedAction>
                            </Box>
                        )}
                    </HorizontalStack>
                </VerticalStack>
            </LegacyCard.Section>
            <Divider />
            <LegacyCard.Section>
                {editMode ? editModeContent : viewModeContent}
            </LegacyCard.Section>
        </LegacyCard>
    )

    const oktaSSOComponent = loading ? <SpinnerCentered /> : (
        <VerticalStack gap="4">
            <LegacyCard title="Okta SSO">
                {componentType === 0 ? (
                    <StepsComponent integrationSteps={integrationSteps} onClickFunc={() => setComponentType(1)} buttonActive={nextButtonActive} />
                ) : componentType === 1 ? (
                    formComponent
                ) : (
                    <Details values={listValues} onClickFunc={() => setShowDeleteModal(true)} deleteAllowed={canCall('api/deleteOktaSso')} />
                )}
            </LegacyCard>
            {componentType === 2 && roleMappingCard}
        </VerticalStack>
    )

    return (
        <>
            <IntegrationsLayout
                title="Okta SSO"
                cardContent={(
                    <VerticalStack gap="2">
                        <Text>Enable login via Okta SSO in your dashboard.</Text>
                        <HorizontalStack gap="1">
                            <Text>Use</Text>
                            <Link>https://app.akto.io/sso-login</Link>
                            <Text>for signing into AKTO dashboard via SSO.</Text>
                        </HorizontalStack>
                    </VerticalStack>
                )}
                component={oktaSSOComponent}
                docsUrl="https://docs.akto.io/sso/okta-oidc"
                readOnly={!canCall('api/addOktaSso')}
            />
            <DeleteModal showDeleteModal={showDeleteModal} setShowDeleteModal={setShowDeleteModal} SsoType="Okta" onAction={handleDelete} allowed={canCall('api/deleteOktaSso')} />
        </>
    )
}

export default OktaIntegration
