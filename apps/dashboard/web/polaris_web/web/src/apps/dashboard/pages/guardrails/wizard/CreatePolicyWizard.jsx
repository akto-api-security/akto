import { useEffect, useMemo, useState } from 'react';
import { Box, Button, HorizontalStack, Text, VerticalStack, Badge } from '@shopify/polaris';
import { ArrowLeftMinor, ArrowRightMinor } from '@shopify/polaris-icons';
import AllowedAction from '../../../components/shared/AllowedAction';
import PolicyFields from '../components/PolicyFields';
import useGuardrailPolicyForm from '../components/useGuardrailPolicyForm';
import { ContentPolicyConfig, LanguageSafetyConfig, PolicyDetailsConfig, ServerSettingsConfig, } from '../components/steps';
import guardrailApi from '../api';
import WizardShell from './components/WizardShell';
import WizardStepFooter from './components/WizardStepFooter';
import PolicyPlayground from './components/PolicyPlayground';
import CoverageCard from './components/CoverageCard';
import PreflightCard from './components/PreflightCard';
import DraftSummaryCard from './components/DraftSummaryCard';
import PolicyStrengthCard from './components/PolicyStrengthCard';
import ViolationReplayPanel from '../components/ViolationReplayPanel';
import BlueprintStep from './steps/BlueprintStep';
import ProtectionsStep from './steps/ProtectionsStep';
import ScopeStep from './steps/ScopeStep';
import { buildNavGroups, getProgress } from './navGroups';
import { GENERAL_BLOCKS, toDeniedTopic } from '../generalBlocks';
import { computeCoverage, computePreflight, coveredOwaspIdsFromPolicy, strengthFromDraft, } from './coverage';
import { transformPolicyForBackend } from '../utils';
import { hasNewSection, renderSection } from './sections/renderSection';
export default function CreatePolicyWizard({ onClose, onSave, editingPolicy = null, isEditMode = false, readOnly = false, isPreset = false, isDraft = false, initialDraftId = null, initialStep = 1, oldLayout = false, onOldLayoutChange, }) {
    const form = useGuardrailPolicyForm({
        onClose,
        onSave,
        editingPolicy,
        isEditMode,
        readOnly,
        isPreset,
        isDraft,
        initialDraftId,
        initialStep,
    });
    const [existingPolicies, setExistingPolicies] = useState([]);
    useEffect(() => {
        let cancelled = false;
        guardrailApi.fetchAllGuardrailPolicies()
            .then((policies) => {
            if (!cancelled)
                setExistingPolicies(policies || []);
        })
            .catch(() => {
            if (!cancelled)
                setExistingPolicies([]);
        });
        return () => { cancelled = true; };
    }, []);
    const groups = buildNavGroups(form.steps, form.currentStep);
    const progress = getProgress(form.steps);
    const draftForCoverage = useMemo(() => ({
        enablePromptAttacks: form.enablePromptAttacks,
        promptAttackLevel: form.promptAttackLevel,
        enableContextPoisoning: form.enableContextPoisoning,
        enableDeniedTopics: form.enableDeniedTopics || form.selectedDefaultBlockKeys.size > 0,
        selectedDefaultBlockKeys: form.selectedDefaultBlockKeys,
        deniedTopics: form.enableDeniedTopics ? form.deniedTopics : [],
        enableHarmfulCategories: form.enableHarmfulCategories,
        harmfulCategoriesSettings: form.harmfulCategoriesSettings,
        enablePiiTypes: form.enablePiiTypes,
        piiTypes: form.piiTypes,
        enableSecrets: form.enableSecrets,
        enableAnonymize: form.enableAnonymize,
        regexPatterns: form.regexPatterns,
        enableCodeFilter: form.enableCodeFilter,
        enableBanCode: form.enableBanCode,
        enableToolMisuse: form.enableToolMisuse,
        enableMaliciousTools: form.enableMaliciousTools,
        enableToolNameDescriptionMismatch: form.enableToolNameDescriptionMismatch,
        enableAnomalyDetection: form.enableAnomalyDetection,
        enableTokenLimit: form.enableTokenLimit,
        enableGibberishDetection: form.enableGibberishDetection,
        enableSentiment: form.enableSentiment,
        enableLlmPrompt: form.enableLlmPrompt,
        enableExternalModel: form.enableExternalModel,
        applyToAllServers: form.applyToAllServers,
        selectedMcpServers: form.selectedMcpServers,
        selectedAgentServers: form.selectedAgentServers,
        selectedBrowserLlms: form.selectedBrowserLlms,
    }), [
        form.enablePromptAttacks,
        form.promptAttackLevel,
        form.enableContextPoisoning,
        form.enableDeniedTopics,
        form.selectedDefaultBlockKeys,
        form.deniedTopics,
        form.enableHarmfulCategories,
        form.harmfulCategoriesSettings,
        form.enablePiiTypes,
        form.piiTypes,
        form.enableSecrets,
        form.enableAnonymize,
        form.regexPatterns,
        form.enableCodeFilter,
        form.enableBanCode,
        form.enableToolMisuse,
        form.enableMaliciousTools,
        form.enableToolNameDescriptionMismatch,
        form.enableAnomalyDetection,
        form.enableTokenLimit,
        form.enableGibberishDetection,
        form.enableSentiment,
        form.enableLlmPrompt,
        form.enableExternalModel,
        form.applyToAllServers,
        form.selectedMcpServers,
        form.selectedAgentServers,
        form.selectedBrowserLlms,
    ]);
    // Strength is protection-only — scope (applyToAllServers) must not inflate the score.
    const strength = useMemo(() => strengthFromDraft({
        ...draftForCoverage,
        applyToAllServers: false,
        selectedMcpServers: [],
        selectedAgentServers: [],
        selectedBrowserLlms: [],
    }), [draftForCoverage]);
    const canTestPlayground = strength.checklist.length > 0 || coveredOwaspIdsFromPolicy({
        ...draftForCoverage,
        applyToAllServers: false,
        selectedMcpServers: [],
        selectedAgentServers: [],
        selectedBrowserLlms: [],
    }).size > 0;
    const excludeHexId = isEditMode && editingPolicy?.hexId
        ? editingPolicy.hexId
        : undefined;
    const coverage = useMemo(() => computeCoverage({ existingPolicies, draft: draftForCoverage, excludeHexId }), [existingPolicies, draftForCoverage, excludeHexId]);
    const preflight = useMemo(() => {
        const deniedTopics = form.enableDeniedTopics
            ? [
                ...GENERAL_BLOCKS.filter((b) => form.selectedDefaultBlockKeys.has(b.key)).map(toDeniedTopic),
                ...form.deniedTopics,
            ]
            : [];
        return computePreflight({
            existingPolicies,
            draft: { ...draftForCoverage, deniedTopics },
            excludeHexId,
        });
    }, [
        existingPolicies,
        draftForCoverage,
        form.enableDeniedTopics,
        form.selectedDefaultBlockKeys,
        form.deniedTopics,
        excludeHexId,
    ]);
    const existingCoverAsi06 = useMemo(() => {
        return existingPolicies.some((p) => {
            if (excludeHexId && p?.hexId === excludeHexId)
                return false;
            return coveredOwaspIdsFromPolicy(p).has('ASI06');
        });
    }, [existingPolicies, excludeHexId]);
    const summaryRows = useMemo(() => {
        const rows = [];
        if (form.name?.trim())
            rows.push({ label: 'Name', value: form.name.trim() });
        if (form.severity)
            rows.push({ label: 'Severity', value: String(form.severity) });
        const content = form.steps.find((s) => s.number === ContentPolicyConfig.number);
        if (content?.summary)
            rows.push({ label: 'Content', value: content.summary });
        const scope = form.steps.find((s) => s.number === ServerSettingsConfig.number);
        if (scope?.summary)
            rows.push({ label: 'Scope', value: scope.summary });
        if (form.policyBehaviour)
            rows.push({ label: 'Behaviour', value: String(form.policyBehaviour) });
        return rows;
    }, [form.name, form.severity, form.steps, form.policyBehaviour]);
    const serverSettingsProps = {
        applyToAllServers: form.applyToAllServers,
        setApplyToAllServers: form.setApplyToAllServers,
        selectedMcpServers: form.selectedMcpServers,
        setSelectedMcpServers: form.setSelectedMcpServers,
        selectedAgentServers: form.selectedAgentServers,
        setSelectedAgentServers: form.setSelectedAgentServers,
        selectedBrowserLlms: form.selectedBrowserLlms,
        setSelectedBrowserLlms: form.setSelectedBrowserLlms,
        negatedAgentServers: form.negatedAgentServers,
        setNegatedAgentServers: form.setNegatedAgentServers,
        negatedMcpServers: form.negatedMcpServers,
        setNegatedMcpServers: form.setNegatedMcpServers,
        negatedLlmServers: form.negatedLlmServers,
        setNegatedLlmServers: form.setNegatedLlmServers,
        applyOnResponse: form.applyOnResponse,
        setApplyOnResponse: form.setApplyOnResponse,
        applyOnRequest: form.applyOnRequest,
        setApplyOnRequest: form.setApplyOnRequest,
        mcpServers: form.mcpServers,
        agentServers: form.agentServers,
        browserLlmServers: form.browserLlmServers,
        collectionsLoading: form.collectionsLoading,
        policyBehaviour: form.policyBehaviour,
        setPolicyBehaviour: form.setPolicyBehaviour,
        targetTags: form.targetTags,
        setTargetTags: form.setTargetTags,
        targetDeviceIds: form.targetDeviceIds,
        setTargetDeviceIds: form.setTargetDeviceIds,
        targetUserNames: form.targetUserNames,
        setTargetUserNames: form.setTargetUserNames,
        negatedTargetTags: form.negatedTargetTags,
        setNegatedTargetTags: form.setNegatedTargetTags,
        negatedTargetDeviceIds: form.negatedTargetDeviceIds,
        setNegatedTargetDeviceIds: form.setNegatedTargetDeviceIds,
        negatedTargetUserNames: form.negatedTargetUserNames,
        setNegatedTargetUserNames: form.setNegatedTargetUserNames,
        availableTagKeyValues: form.availableTagKeyValues,
        availableDevices: form.availableDevices,
        availableUsers: form.availableUsers,
        matchingDeviceRows: form.matchingDeviceRows,
        usersLoading: form.usersLoading,
        applyToAllUsers: form.applyToAllUsers,
        setApplyToAllUsers: form.setApplyToAllUsers,
        deviceList: form.availableUsers,
        showConditionError: form.leftSteps.has(ServerSettingsConfig.number),
        showUserConditionError: form.leftSteps.has(ServerSettingsConfig.number),
        skipEnterpriseAccounts: form.skipEnterpriseAccounts,
        setSkipEnterpriseAccounts: form.setSkipEnterpriseAccounts,
    };
    const goToScope = () => form.setCurrentStep(ServerSettingsConfig.number);
    const goToLanguageSafety = () => {
        const lang = form.steps.find((s) => s.number === LanguageSafetyConfig.number);
        if (lang)
            form.setCurrentStep(lang.number);
        else
            form.handleNext();
    };
    const stepIndex = form.steps.findIndex((s) => s.number === form.currentStep);
    const stepFooter = (<WizardStepFooter wrap={false} left={<Button icon={ArrowLeftMinor} onClick={form.handlePrevious} disabled={stepIndex <= 0}>
        Previous
      </Button>} right={<>
        <Button icon={ArrowRightMinor} onClick={form.handleNext} disabled={stepIndex >= form.steps.length - 1 || (!readOnly && stepIndex === 0 && !form.steps[0].isValid)}>
          Next
        </Button>
        {!readOnly && <AllowedAction allowed={form.canCall('api/createGuardrailPolicy')}>
          <Button primary onClick={() => form.handleSave({ active: true })} loading={form.loading} disabled={!form.allStepsValid}>
            {form.isEditMode ? 'Update policy' : 'Create policy'}
          </Button>
        </AllowedAction>}
      </>}/>);
    let main = null;
    let footer = null;
    if (form.currentStep === PolicyDetailsConfig.number) {
        main = (<Box padding="5">
        <BlueprintStep readOnly={readOnly} name={form.name} setName={form.setName} description={form.description} setDescription={form.setDescription} blockedMessage={form.blockedMessage} setBlockedMessage={form.setBlockedMessage} severity={form.severity} setSeverity={form.setSeverity} applyToResponses={form.applyToResponses} setApplyToResponses={form.setApplyToResponses} applyBlueprint={form.applyBlueprint} onCancel={form.handleClose} onNext={form.handleNext} onCreate={() => form.handleSave({ active: true })} creating={form.loading} canCreate={form.allStepsValid && form.canCall('api/createGuardrailPolicy')}/>
      </Box>);
    }
    else if (form.currentStep === ContentPolicyConfig.number) {
        main = (<Box padding="5">
        <ProtectionsStep readOnly={readOnly} onPrevious={form.handlePrevious} onNext={goToScope} onNextSection={goToLanguageSafety} enablePromptAttacks={form.enablePromptAttacks} setEnablePromptAttacks={form.setEnablePromptAttacks} promptAttackLevel={form.promptAttackLevel} setPromptAttackLevel={form.setPromptAttackLevel} enableContextPoisoning={form.enableContextPoisoning} setEnableContextPoisoning={form.setEnableContextPoisoning} enableDeniedTopics={form.enableDeniedTopics} setEnableDeniedTopics={form.setEnableDeniedTopics} selectedDefaultBlockKeys={form.selectedDefaultBlockKeys} setSelectedDefaultBlockKeys={form.setSelectedDefaultBlockKeys} deniedTopics={form.deniedTopics} setDeniedTopics={form.setDeniedTopics} enableHarmfulCategories={form.enableHarmfulCategories} setEnableHarmfulCategories={form.setEnableHarmfulCategories} harmfulCategoriesSettings={form.harmfulCategoriesSettings} setHarmfulCategoriesSettings={form.setHarmfulCategoriesSettings} existingPolicyCount={existingPolicies.filter((p) => !(excludeHexId && p?.hexId === excludeHexId)).length} existingCoverAsi06={existingCoverAsi06}/>
      </Box>);
    }
    else if (form.currentStep === ServerSettingsConfig.number) {
        main = (<Box padding="5">
        <ScopeStep readOnly={readOnly} onPrevious={form.handlePrevious} onCreate={(opts) => form.handleSave(opts)} creating={form.loading} canCreate={form.allStepsValid && form.canCall('api/createGuardrailPolicy')} isEditMode={form.isEditMode} serverSettingsProps={serverSettingsProps}/>
      </Box>);
    }
    else if (hasNewSection(form.currentStep)) {
        main = (<Box padding="5">
        {renderSection(form.currentStep, form)}
      </Box>);
        footer = stepFooter;
    }
    else {
        // Steps without a toggle-card section yet (Tools, Blocked hosts, Exceptions).
        main = (<Box padding="5">
        <VerticalStack gap="4">
          <HorizontalStack gap="2" blockAlign="center">
            <Text variant="headingMd" as="h2" fontWeight="semibold">
              {form.currentStepMeta?.title}
            </Text>
            {form.currentStepMeta?.beta ? <Badge status="info">Beta</Badge> : null}
          </HorizontalStack>
          <Box>{form.renderExistingStep(form.currentStep)}</Box>
        </VerticalStack>
      </Box>);
        footer = stepFooter;
    }
    if (readOnly) {
        main = <PolicyFields readOnly>{main}</PolicyFields>;
        footer = stepFooter;
    }
    const isBlueprintStep = form.currentStep === PolicyDetailsConfig.number;
    const isScopeStep = form.currentStep === ServerSettingsConfig.number;
    const isSectionStep = !isBlueprintStep && !isScopeStep;
    const playground = (<PolicyPlayground readOnly={readOnly} playgroundInput={form.playgroundInput} setPlaygroundInput={form.setPlaygroundInput} playgroundLoading={form.playgroundLoading} playgroundMessages={form.playgroundMessages} playgroundScrollRef={form.playgroundScrollRef} handleSamplePayloadClick={form.handleSamplePayloadClick} handlePlaygroundTest={form.handlePlaygroundTest} canTest={canTestPlayground} currentStep={form.currentStep} selectedPrompt={form.playgroundInput}/>);
    // Change impact analysis is available on every step (blueprint, sections and scope).
    const impactPanel = !readOnly && (!form.isEditMode || form.editingPolicy?.name) ? (<ViolationReplayPanel variant="card" policyName={form.isEditMode ? form.editingPolicy.name : form.name} hexId={form.isEditMode ? form.editingPolicy.hexId : ''} isNewPolicy={!form.isEditMode} buildPolicy={() => transformPolicyForBackend(form.buildPlaygroundPolicyData())} policyState={form.getStoredStateData()} seedVersion={form.formSeedVersion}/>) : null;
    let aside = null;
    if (isScopeStep) {
        aside = (<>
        <CoverageCard beforePct={coverage.beforePct} afterPct={coverage.afterPct} delta={coverage.delta} tiles={coverage.tiles} newlyCovered={coverage.newlyCovered}/>
        {impactPanel}
        <PreflightCard checks={preflight}/>
        <DraftSummaryCard rows={summaryRows}/>
      </>);
    }
    else if (isBlueprintStep) {
        aside = (<>
        <PolicyStrengthCard score={strength.score} label={strength.label} lit={strength.lit} total={strength.total} checklist={strength.checklist} tip={strength.tip}/>
        {impactPanel}
        {playground}
      </>);
    }
    else if (isSectionStep) {
        aside = (<>
        {impactPanel}
        {playground}
      </>);
    }
    const draftName = form.name.trim() || 'Untitled draft';
    const autosaveLabel = form.autosaveStatus === 'saving' ? 'Saving…'
        : form.autosaveStatus === 'saved' ? 'autosaved just now'
            : form.autosaveStatus === 'error' ? 'Couldn’t autosave'
                : null;
    const title = readOnly ? 'Guardrail Policy' : form.isEditMode ? 'Edit Guardrail Policy' : 'Create Guardrail Policy';
    const headerSubtitle = readOnly
        ? [form.name, editingPolicy?.active ? 'Active' : 'Inactive'].join(' · ')
        : form.isEditMode
            ? (form.name.trim() || 'Edit policy')
            : ['Draft', draftName, autosaveLabel].filter(Boolean).join(' · ');
    return (<WizardShell title={title} subtitle={headerSubtitle} readOnly={readOnly} groups={groups} progressLabel={progress.label} progressPct={progress.pct} progressComplete={progress.complete} onSelectStep={form.setCurrentStep} main={main} aside={aside} footer={footer} onClose={form.handleClose} oldLayout={oldLayout} onOldLayoutChange={onOldLayoutChange}/>);
}
